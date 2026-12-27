#!/usr/bin/env python3
"""Verify that required test cases executed and passed in fresh JUnit XML reports."""

from __future__ import annotations

import argparse
import json
import stat
import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path, PurePosixPath


EPOCH_UTC = datetime(1970, 1, 1, tzinfo=timezone.utc)


@dataclass(frozen=True)
class RequiredEntry:
    store: str
    class_name: str
    report_dir: Path | None
    case_name: str


@dataclass(frozen=True)
class TestCaseRecord:
    class_name: str
    name: str
    status: str
    detail: str = ""


@dataclass(frozen=True)
class SuiteRecord:
    path: Path
    name: str
    timestamp_raw: str | None
    mtime_ns: int
    testcases: tuple[TestCaseRecord, ...]


@dataclass(frozen=True)
class InvalidReportRecord:
    path: Path
    detail: str


class ManifestError(ValueError):
    """Raised when the required-cases manifest is missing or malformed."""


def normalize_case_name(name: str) -> str:
    stripped = name.strip()
    while stripped.endswith("()"):
        stripped = stripped[:-2].strip()
    return stripped


def parse_iso_utc(raw: str) -> datetime:
    text = raw.strip()
    if not text:
        raise ValueError("empty timestamp")
    if text.endswith("Z") or text.endswith("z"):
        text = text[:-1] + "+00:00"
    try:
        dt = datetime.fromisoformat(text)
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return dt.astimezone(timezone.utc)
    except OverflowError as exc:
        raise ValueError(f"timestamp out of range: {raw}") from exc


def datetime_to_ns(dt: datetime) -> int:
    utc = dt.astimezone(timezone.utc)
    delta = utc - EPOCH_UTC
    return ((delta.days * 86400 + delta.seconds) * 1_000_000 + delta.microseconds) * 1_000


def format_utc(dt: datetime) -> str:
    return dt.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%f")[:-3] + "Z"


def format_ns_utc(ns: int) -> str:
    seconds, rem_ns = divmod(ns, 1_000_000_000)
    try:
        dt = datetime.fromtimestamp(seconds, tz=timezone.utc)
    except (OverflowError, OSError, ValueError):
        return f"{ns}ns"
    ms = rem_ns // 1_000_000
    return dt.strftime("%Y-%m-%dT%H:%M:%S") + f".{ms:03d}Z"


def parse_report_dir(store: str, raw: object) -> Path | None:
    if raw is None:
        return None
    if not isinstance(raw, str) or not raw.strip():
        raise ManifestError(f"store '{store}' 'reportDir' must be a non-empty relative path")
    posix = PurePosixPath(raw.strip())
    if posix.is_absolute() or ".." in posix.parts or Path(raw.strip()).is_absolute():
        raise ManifestError(
            f"store '{store}' 'reportDir' must be a relative path without '..': {raw}"
        )
    return Path(*posix.parts)


def extract_detail(elem: ET.Element) -> str:
    message = elem.attrib.get("message", "").strip()
    if message:
        return message.splitlines()[0].strip()
    err_type = elem.attrib.get("type", "").strip()
    if err_type:
        return err_type
    text = (elem.text or "").strip()
    if text:
        return text.splitlines()[0].strip()
    return ""


def parse_testcase(tc: ET.Element, default_class: str) -> TestCaseRecord:
    tc_class = tc.attrib.get("classname", "").strip() or default_class
    tc_name = tc.attrib.get("name", "").strip()
    failure = tc.find("failure")
    if failure is not None:
        return TestCaseRecord(class_name=tc_class, name=tc_name, status="FAILED", detail=extract_detail(failure))
    error = tc.find("error")
    if error is not None:
        return TestCaseRecord(class_name=tc_class, name=tc_name, status="FAILED", detail=extract_detail(error))
    skipped = tc.find("skipped")
    if skipped is not None:
        return TestCaseRecord(class_name=tc_class, name=tc_name, status="SKIPPED", detail=extract_detail(skipped))
    return TestCaseRecord(class_name=tc_class, name=tc_name, status="PASS")


def reject_duplicate_keys(pairs: list[tuple[str, object]]) -> dict[str, object]:
    result: dict[str, object] = {}
    for key, value in pairs:
        if key in result:
            raise ManifestError(f"duplicate key in required cases file: '{key}'")
        result[key] = value
    return result


def load_required(path: Path) -> list[RequiredEntry]:
    if not path.is_file():
        raise ManifestError(f"required cases file not found: {path}")
    try:
        data = json.loads(
            path.read_text(encoding="utf-8"), object_pairs_hook=reject_duplicate_keys
        )
    except OSError as exc:
        raise ManifestError(f"cannot read required cases file {path}: {exc}") from exc
    except UnicodeDecodeError as exc:
        raise ManifestError(f"invalid UTF-8 in required cases file {path}") from exc
    except json.JSONDecodeError as exc:
        raise ManifestError(f"invalid JSON in {path}: {exc}") from exc
    if not isinstance(data, dict):
        raise ManifestError("manifest root must be a JSON object")

    stores = data.get("stores")
    if not isinstance(stores, dict) or not stores:
        raise ManifestError("manifest must define a non-empty 'stores' object")

    shared_cases = data.get("cases", [])
    if not isinstance(shared_cases, list) or not all(
        isinstance(c, str) and normalize_case_name(c) for c in shared_cases
    ):
        raise ManifestError("manifest 'cases' must be a list of non-empty strings")

    entries: list[RequiredEntry] = []
    seen: set[tuple[str, str]] = set()
    for store, spec in stores.items():
        if not isinstance(store, str) or not store.strip():
            raise ManifestError("store key must be a non-empty string")
        if not isinstance(spec, dict):
            raise ManifestError(f"store '{store}' definition must be an object")
        class_name = spec.get("class")
        if not isinstance(class_name, str) or not class_name.strip():
            raise ManifestError(f"store '{store}' must define a non-empty 'class' string")
        report_dir = parse_report_dir(store, spec.get("reportDir"))
        store_cases = spec.get("cases", [])
        if not isinstance(store_cases, list) or not all(
            isinstance(c, str) and normalize_case_name(c) for c in store_cases
        ):
            raise ManifestError(f"store '{store}' 'cases' must be a list of non-empty strings")

        if not shared_cases and not store_cases:
            raise ManifestError(f"store '{store}' has no required cases")

        store_key = store.strip()
        for case_name in list(shared_cases) + list(store_cases):
            normalized = normalize_case_name(case_name)
            key = (store_key, normalized)
            if key in seen:
                raise ManifestError(f"duplicate required case: {key[0]} {normalized}")
            seen.add(key)
            entries.append(
                RequiredEntry(
                    store=store_key,
                    class_name=class_name.strip(),
                    report_dir=report_dir,
                    case_name=normalized,
                )
            )

    return entries


def load_store_reports(
    reports_dirs: list[Path],
    class_name: str,
    report_dir: Path | None,
) -> tuple[list[SuiteRecord], list[InvalidReportRecord]]:
    suites: list[SuiteRecord] = []
    invalid_reports: list[InvalidReportRecord] = []
    seen_paths: set[Path] = set()
    filename = f"TEST-{class_name}.xml"

    for root_dir in reports_dirs:
        candidate = (root_dir / report_dir / filename) if report_dir is not None else (root_dir / filename)
        try:
            st = candidate.stat()
        except (FileNotFoundError, NotADirectoryError):
            continue
        except OSError as exc:
            invalid_reports.append(
                InvalidReportRecord(
                    path=candidate,
                    detail=f"cannot stat report {candidate.name}: {exc}",
                )
            )
            continue
        if not stat.S_ISREG(st.st_mode):
            continue
        try:
            resolved = candidate.resolve()
        except OSError as exc:
            invalid_reports.append(
                InvalidReportRecord(
                    path=candidate,
                    detail=f"cannot access report {candidate.name}: {exc}",
                )
            )
            continue
        if resolved in seen_paths:
            continue
        seen_paths.add(resolved)

        mtime_ns = st.st_mtime_ns
        try:
            tree = ET.parse(candidate)
        except OSError as exc:
            invalid_reports.append(
                InvalidReportRecord(
                    path=candidate,
                    detail=f"cannot read report {candidate.name}: {exc}",
                )
            )
            continue
        except (ET.ParseError, LookupError, UnicodeError, ValueError) as exc:
            invalid_reports.append(
                InvalidReportRecord(
                    path=candidate,
                    detail=f"invalid XML report {candidate.name}: {exc}",
                )
            )
            continue

        root = tree.getroot()
        if root.tag == "testsuite":
            elements = [root]
        elif root.tag == "testsuites":
            elements = list(root.findall("testsuite"))
        else:
            invalid_reports.append(
                InvalidReportRecord(
                    path=candidate,
                    detail=f"unexpected root element <{root.tag}> in {candidate.name}",
                )
            )
            continue

        matched_any = False
        for elem in elements:
            suite_name = elem.attrib.get("name", "").strip()
            cases = [parse_testcase(tc, suite_name) for tc in elem.findall("testcase")]
            if suite_name != class_name and not any(tc.class_name == class_name for tc in cases):
                continue
            matched_any = True
            ts_raw = elem.attrib.get("timestamp")
            ts_clean = ts_raw.strip() if ts_raw is not None else None
            suites.append(
                SuiteRecord(
                    path=candidate,
                    name=suite_name,
                    timestamp_raw=ts_clean or None,
                    mtime_ns=mtime_ns,
                    testcases=tuple(cases),
                )
            )
        if not matched_any:
            invalid_reports.append(
                InvalidReportRecord(
                    path=candidate,
                    detail=f"no testsuite for {class_name} in {candidate.name}",
                )
            )

    return suites, invalid_reports


def check_freshness(suite: SuiteRecord, not_before: datetime) -> str | None:
    if not suite.timestamp_raw:
        return f"missing testsuite timestamp in {suite.path.name}"
    try:
        suite_ts = parse_iso_utc(suite.timestamp_raw)
    except ValueError:
        return f"invalid testsuite timestamp '{suite.timestamp_raw}' in {suite.path.name}"
    if suite_ts < not_before:
        return f"report timestamp {format_utc(suite_ts)} predates {format_utc(not_before)}"
    not_before_ns = datetime_to_ns(not_before)
    if suite.mtime_ns < not_before_ns:
        return f"report mtime {format_ns_utc(suite.mtime_ns)} predates {format_utc(not_before)}"
    return None


def matches_case(xml_name: str, required_name: str) -> bool:
    return normalize_case_name(xml_name) == normalize_case_name(required_name)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Verify required test cases against JUnit XML reports."
    )
    parser.add_argument("--required", required=True, type=Path, help="Path to required cases JSON")
    parser.add_argument(
        "--reports-dir",
        required=True,
        action="append",
        type=Path,
        help="Root directory containing Gradle JUnit XML report outputs",
    )
    parser.add_argument(
        "--not-before",
        type=str,
        default=None,
        help="Reject reports older than this ISO-8601 UTC timestamp",
    )
    args = parser.parse_args(argv)

    not_before: datetime | None = None
    if args.not_before is not None:
        try:
            not_before = parse_iso_utc(args.not_before)
        except ValueError as exc:
            print(f"Error: invalid --not-before timestamp '{args.not_before}': {exc}", file=sys.stderr)
            return 2

    try:
        required = load_required(args.required)
    except ManifestError as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 2

    for report_dir in args.reports_dir:
        if report_dir.exists() and not report_dir.is_dir():
            print(f"Error: reports path is not a directory: {report_dir}", file=sys.stderr)
            return 2

    store_cache: dict[tuple[str, Path | None], tuple[list[SuiteRecord], list[InvalidReportRecord]]] = {}

    passed = 0
    failed = 0
    skipped = 0
    missing = 0
    stale = 0
    invalid = 0
    store_width = max(len(e.store) for e in required)

    for entry in required:
        cache_key = (entry.class_name, entry.report_dir)
        if cache_key not in store_cache:
            store_cache[cache_key] = load_store_reports(
                args.reports_dir, entry.class_name, entry.report_dir
            )
        matching_suites, bad_reports = store_cache[cache_key]

        if bad_reports:
            invalid += 1
            reasons = "; ".join(r.detail for r in bad_reports)
            print(f"{'INVALID_REPORT':<16} {entry.store:<{store_width}}  {entry.case_name} ({reasons})")
            continue

        if not matching_suites:
            missing += 1
            expected = (
                str(entry.report_dir / f"TEST-{entry.class_name}.xml")
                if entry.report_dir is not None
                else f"TEST-{entry.class_name}.xml"
            )
            print(
                f"{'MISSING_REPORT':<16} {entry.store:<{store_width}}  {entry.case_name} "
                f"(no JUnit XML report at {expected})"
            )
            continue

        if len(matching_suites) > 1:
            invalid += 1
            paths = ", ".join(str(s.path) for s in matching_suites)
            print(
                f"{'DUPLICATE_REPORT':<16} {entry.store:<{store_width}}  {entry.case_name} "
                f"(multiple reports for {entry.class_name}: {paths})"
            )
            continue

        suite = matching_suites[0]
        if not_before is not None:
            stale_reason = check_freshness(suite, not_before)
            if stale_reason is not None:
                stale += 1
                print(
                    f"{'STALE_REPORT':<16} {entry.store:<{store_width}}  {entry.case_name} "
                    f"({stale_reason})"
                )
                continue

        matching_cases = [
            tc
            for tc in suite.testcases
            if tc.class_name == entry.class_name and matches_case(tc.name, entry.case_name)
        ]
        if not matching_cases:
            missing += 1
            print(
                f"{'MISSING_CASE':<16} {entry.store:<{store_width}}  {entry.case_name} "
                f"(not present in report for {entry.class_name})"
            )
            continue

        if len(matching_cases) > 1:
            failed_match = next((tc for tc in matching_cases if tc.status == "FAILED"), None)
            if failed_match is not None:
                failed += 1
                suffix = f" ({failed_match.detail})" if failed_match.detail else ""
                print(f"{'FAILED':<16} {entry.store:<{store_width}}  {entry.case_name}{suffix}")
                continue
            skipped_match = next((tc for tc in matching_cases if tc.status == "SKIPPED"), None)
            if skipped_match is not None:
                skipped += 1
                suffix = f" ({skipped_match.detail})" if skipped_match.detail else ""
                print(f"{'SKIPPED':<16} {entry.store:<{store_width}}  {entry.case_name}{suffix}")
                continue
            invalid += 1
            print(
                f"{'DUPLICATE_CASE':<16} {entry.store:<{store_width}}  {entry.case_name} "
                f"({len(matching_cases)} entries in {suite.path.name})"
            )
            continue

        tc = matching_cases[0]
        if tc.status == "PASS":
            passed += 1
            print(f"{'PASS':<16} {entry.store:<{store_width}}  {entry.case_name}")
        elif tc.status == "SKIPPED":
            skipped += 1
            suffix = f" ({tc.detail})" if tc.detail else ""
            print(f"{'SKIPPED':<16} {entry.store:<{store_width}}  {entry.case_name}{suffix}")
        else:
            failed += 1
            suffix = f" ({tc.detail})" if tc.detail else ""
            print(f"{tc.status:<16} {entry.store:<{store_width}}  {entry.case_name}{suffix}")

    summary = (
        f"Summary: {passed} passed, {failed} failed, {skipped} skipped, "
        f"{missing} missing, {stale} stale"
    )
    if invalid:
        summary += f", {invalid} invalid"
    summary += f" ({len(required)} required)"
    print(summary)
    return 0 if passed == len(required) else 1


if __name__ == "__main__":
    raise SystemExit(main())

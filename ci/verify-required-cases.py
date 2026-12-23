#!/usr/bin/env python3
"""Verify that required test cases executed and passed in fresh JUnit XML reports."""

from __future__ import annotations

import argparse
import json
import math
import os
import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path


@dataclass(frozen=True)
class RequiredEntry:
    store: str
    class_name: str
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
    mtime: float
    testcases: tuple[TestCaseRecord, ...]


@dataclass(frozen=True)
class InvalidReportRecord:
    path: Path
    class_name: str
    detail: str


class ManifestError(ValueError):
    """Raised when the required-cases manifest is missing or malformed."""


def parse_iso_utc(raw: str) -> datetime:
    text = raw.strip()
    if not text:
        raise ValueError("empty timestamp")
    if text.endswith("Z") or text.endswith("z"):
        text = text[:-1] + "+00:00"
    dt = datetime.fromisoformat(text)
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone.utc)
    return dt.astimezone(timezone.utc)


def format_utc(dt: datetime) -> str:
    return dt.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%f")[:-3] + "Z"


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


def load_required(path: Path) -> list[RequiredEntry]:
    if not path.is_file():
        raise ManifestError(f"required cases file not found: {path}")
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except json.JSONDecodeError as exc:
        raise ManifestError(f"invalid JSON in {path}: {exc}") from exc
    if not isinstance(data, dict):
        raise ManifestError("manifest root must be a JSON object")

    stores = data.get("stores")
    if not isinstance(stores, dict) or not stores:
        raise ManifestError("manifest must define a non-empty 'stores' object")

    shared_cases = data.get("cases", [])
    if not isinstance(shared_cases, list) or not all(
        isinstance(c, str) and c.strip() for c in shared_cases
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
        store_cases = spec.get("cases", [])
        if not isinstance(store_cases, list) or not all(
            isinstance(c, str) and c.strip() for c in store_cases
        ):
            raise ManifestError(f"store '{store}' 'cases' must be a list of non-empty strings")

        for case_name in list(shared_cases) + list(store_cases):
            key = (store.strip(), case_name.strip())
            if key in seen:
                raise ManifestError(f"duplicate required case: {key[0]} {key[1]}")
            seen.add(key)
            entries.append(
                RequiredEntry(
                    store=key[0],
                    class_name=class_name.strip(),
                    case_name=key[1],
                )
            )

    if not entries:
        raise ManifestError("manifest produced zero required cases")
    return entries


def discover_reports(
    reports_dirs: list[Path],
) -> tuple[list[SuiteRecord], list[InvalidReportRecord]]:
    suites: list[SuiteRecord] = []
    invalid_reports: list[InvalidReportRecord] = []
    seen_paths: set[Path] = set()
    for root_dir in reports_dirs:
        for dirpath, dirnames, filenames in os.walk(root_dir):
            dirnames[:] = sorted(d for d in dirnames if d not in {".git", ".gradle"})
            for filename in sorted(filenames):
                if not filename.endswith(".xml"):
                    continue
                xml_path = Path(dirpath) / filename
                resolved = xml_path.resolve()
                if resolved in seen_paths:
                    continue
                seen_paths.add(resolved)
                try:
                    tree = ET.parse(xml_path)
                except ET.ParseError as exc:
                    if filename.startswith("TEST-"):
                        inferred_class = filename[len("TEST-") : -len(".xml")]
                        invalid_reports.append(
                            InvalidReportRecord(
                                path=xml_path,
                                class_name=inferred_class,
                                detail=f"XML parse error in {xml_path.name}: {exc}",
                            )
                        )
                    continue
                root = tree.getroot()
                if root.tag == "testsuite":
                    elements = [root]
                elif root.tag == "testsuites":
                    elements = list(root.findall("testsuite"))
                else:
                    continue
                file_mtime = xml_path.stat().st_mtime
                for elem in elements:
                    suite_name = elem.attrib.get("name", "").strip()
                    ts_raw = elem.attrib.get("timestamp")
                    ts_clean = ts_raw.strip() if ts_raw is not None else None
                    cases = [parse_testcase(tc, suite_name) for tc in elem.findall("testcase")]
                    suites.append(
                        SuiteRecord(
                            path=xml_path,
                            name=suite_name,
                            timestamp_raw=ts_clean or None,
                            mtime=file_mtime,
                            testcases=tuple(cases),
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
    not_before_floor = math.floor(not_before.timestamp())
    if suite.mtime < not_before_floor:
        mtime_dt = datetime.fromtimestamp(suite.mtime, tz=timezone.utc)
        return f"report mtime {format_utc(mtime_dt)} predates {format_utc(not_before)}"
    return None


def matches_case(xml_name: str, required_name: str) -> bool:
    normalized_xml = xml_name[:-2] if xml_name.endswith("()") else xml_name
    normalized_req = required_name[:-2] if required_name.endswith("()") else required_name
    return normalized_xml == normalized_req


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
        help="Directory containing JUnit XML reports (searched recursively)",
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
        if not report_dir.is_dir():
            print(f"Error: reports directory not found: {report_dir}", file=sys.stderr)
            return 2

    suites, invalid_reports = discover_reports(args.reports_dir)

    passed = 0
    failed = 0
    skipped = 0
    missing = 0
    stale = 0
    invalid = 0
    store_width = max(len(e.store) for e in required)

    for entry in required:
        bad_reports = [r for r in invalid_reports if r.class_name == entry.class_name]
        if bad_reports:
            invalid += 1
            reasons = "; ".join(r.detail for r in bad_reports)
            print(f"{'INVALID_REPORT':<16} {entry.store:<{store_width}}  {entry.case_name} ({reasons})")
            continue

        matching_suites = [
            s
            for s in suites
            if s.name == entry.class_name or any(tc.class_name == entry.class_name for tc in s.testcases)
        ]
        if not matching_suites:
            missing += 1
            print(
                f"{'MISSING_REPORT':<16} {entry.store:<{store_width}}  {entry.case_name} "
                f"(no JUnit XML report for {entry.class_name})"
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

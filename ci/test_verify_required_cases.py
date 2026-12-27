from __future__ import annotations

import json
import os
import subprocess
import sys
import tempfile
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path


REPO_ROOT = Path(__file__).resolve().parent.parent
SCRIPT = REPO_ROOT / "ci" / "verify-required-cases.py"
MANIFEST = REPO_ROOT / "ci" / "required-persistence-cases.json"

MANDATORY_STORES = {
    "memory": (
        "org.springframework.statemachine.data.MemoryAcquisitionContractTests",
        "spring-statemachine-data/build/test-results/test",
    ),
    "jpa": (
        "org.springframework.statemachine.data.jpa.JpaAcquisitionContractTests",
        "spring-statemachine-data/jpa/build/test-results/test",
    ),
    "redis": (
        "org.springframework.statemachine.data.redis.RedisAcquisitionContractTests",
        "spring-statemachine-data/redis/build/test-results/test",
    ),
    "mongodb": (
        "org.springframework.statemachine.data.mongodb.MongoDbAcquisitionContractTests",
        "spring-statemachine-data/mongodb/build/test-results/test",
    ),
}

MANDATORY_CASES = [
    "reacquireRestoresBeforeAutoStart",
    "deferredStartupKeepsMissingAndExistingRecordsIndependent",
]

FIXTURE_MANIFEST_DATA = {
    "stores": {
        store: {"class": class_name, "reportDir": report_dir}
        for store, (class_name, report_dir) in MANDATORY_STORES.items()
    },
    "cases": list(MANDATORY_CASES),
}


def format_utc(dt: datetime) -> str:
    return dt.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%f")[:-3] + "Z"


def datetime_to_ns(dt: datetime) -> int:
    utc = dt.astimezone(timezone.utc)
    epoch = datetime(1970, 1, 1, tzinfo=timezone.utc)
    delta = utc - epoch
    return ((delta.days * 86400 + delta.seconds) * 1_000_000 + delta.microseconds) * 1_000


def write_fixture_manifest(root: Path, data: dict | None = None) -> Path:
    manifest_path = root / "required-cases.json"
    manifest_path.write_text(
        json.dumps(FIXTURE_MANIFEST_DATA if data is None else data, indent=2) + "\n",
        encoding="utf-8",
    )
    return manifest_path


def write_suite_xml(
    target_dir: Path,
    class_name: str,
    cases: list[tuple[str, str, str]],
    timestamp: str | None = None,
    filename: str | None = None,
) -> Path:
    """Write a Gradle-style JUnit XML report.

    cases: list of (method_name, outcome, message) where outcome is
    'pass', 'skip', 'failure', or 'error'.
    """
    target_dir.mkdir(parents=True, exist_ok=True)
    failures = sum(1 for _, o, _ in cases if o == "failure")
    errors = sum(1 for _, o, _ in cases if o == "error")
    skipped = sum(1 for _, o, _ in cases if o == "skip")
    ts_attr = f' timestamp="{timestamp}"' if timestamp is not None else ""
    lines = [
        '<?xml version="1.0" encoding="UTF-8"?>',
        (
            f'<testsuite name="{class_name}" tests="{len(cases)}" '
            f'skipped="{skipped}" failures="{failures}" errors="{errors}"'
            f'{ts_attr} hostname="test-host" time="0.100">'
        ),
        "  <properties/>",
    ]
    for name, outcome, message in cases:
        tc_name = name if name.endswith("()") else f"{name}()"
        if outcome == "pass":
            lines.append(
                f'  <testcase name="{tc_name}" classname="{class_name}" time="0.010"/>'
            )
        elif outcome == "skip":
            msg_attr = f' message="{message}"' if message else ""
            lines.append(
                f'  <testcase name="{tc_name}" classname="{class_name}" time="0.0">'
            )
            lines.append(f"    <skipped{msg_attr}/>")
            lines.append("  </testcase>")
        elif outcome == "failure":
            lines.append(
                f'  <testcase name="{tc_name}" classname="{class_name}" time="0.010">'
            )
            lines.append(
                f'    <failure message="{message}" type="org.opentest4j.AssertionFailedError">'
                f"{message}</failure>"
            )
            lines.append("  </testcase>")
        elif outcome == "error":
            lines.append(
                f'  <testcase name="{tc_name}" classname="{class_name}" time="0.010">'
            )
            lines.append(
                f'    <error message="{message}" type="java.lang.IllegalStateException">'
                f"{message}</error>"
            )
            lines.append("  </testcase>")
        else:
            raise ValueError(f"Unknown outcome: {outcome}")
    lines.append("</testsuite>")
    xml_path = target_dir / (filename or f"TEST-{class_name}.xml")
    xml_path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return xml_path


def write_store_report(
    reports_root: Path,
    store_spec: dict,
    cases: list[tuple[str, str, str]],
    timestamp: str | None = None,
    filename: str | None = None,
) -> Path:
    report_dir = store_spec.get("reportDir")
    target_dir = reports_root / report_dir if report_dir else reports_root
    return write_suite_xml(
        target_dir,
        store_spec["class"],
        cases,
        timestamp=timestamp,
        filename=filename,
    )


def run_verifier(
    reports_dirs: Path | list[Path],
    manifest: Path,
    not_before: str | None = None,
) -> subprocess.CompletedProcess[str]:
    dirs = [reports_dirs] if isinstance(reports_dirs, Path) else reports_dirs
    cmd = [sys.executable, str(SCRIPT), "--required", str(manifest)]
    for d in dirs:
        cmd.extend(["--reports-dir", str(d)])
    if not_before is not None:
        cmd.extend(["--not-before", not_before])
    return subprocess.run(cmd, capture_output=True, text=True)


class ReviewedManifestTests(unittest.TestCase):
    def test_reviewed_manifest_contains_eight_mandatory_identities(self) -> None:
        data = json.loads(MANIFEST.read_text(encoding="utf-8"))
        stores = data["stores"]
        shared_cases = data.get("cases", [])
        for store, (expected_class, expected_report_dir) in MANDATORY_STORES.items():
            self.assertIn(store, stores)
            spec = stores[store]
            self.assertEqual(spec["class"], expected_class)
            self.assertEqual(spec["reportDir"], expected_report_dir)
            effective_cases = {
                case.removesuffix("()") for case in shared_cases + spec.get("cases", [])
            }
            for case in MANDATORY_CASES:
                self.assertIn(case, effective_cases)

    def test_reviewed_manifest_passing_control_uses_manifest_inventory(self) -> None:
        data = json.loads(MANIFEST.read_text(encoding="utf-8"))
        stores = data["stores"]
        shared_cases = data.get("cases", [])
        expected_pairs: list[tuple[str, str]] = []
        with tempfile.TemporaryDirectory() as tmp:
            reports_root = Path(tmp)
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for store, spec in stores.items():
                cases = list(shared_cases) + list(spec.get("cases", []))
                for case in cases:
                    expected_pairs.append((store, case))
                write_store_report(
                    reports_root,
                    spec,
                    [(case, "pass", "") for case in cases],
                    timestamp=report_ts,
                )

            result = run_verifier(reports_root, manifest=MANIFEST, not_before=not_before)

            self.assertEqual(result.returncode, 0, msg=result.stdout + result.stderr)
            for store, case in expected_pairs:
                self.assertRegex(result.stdout, rf"PASS\s+{store}\s+{case}\b")
            total = len(expected_pairs)
            self.assertIn(f"{total} passed", result.stdout)
            self.assertIn("0 skipped", result.stdout)
            self.assertIn(f"{total} required", result.stdout)


class VerifyRequiredCasesCommandTests(unittest.TestCase):
    def test_passing_control_exits_zero_and_names_all_eight_executions(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            manifest = write_fixture_manifest(root)
            reports_root = root / "reports"
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for spec in FIXTURE_MANIFEST_DATA["stores"].values():
                write_store_report(
                    reports_root,
                    spec,
                    [(case, "pass", "") for case in MANDATORY_CASES],
                    timestamp=report_ts,
                )

            result = run_verifier(reports_root, manifest=manifest, not_before=not_before)

            self.assertEqual(result.returncode, 0, msg=result.stdout + result.stderr)
            for store in FIXTURE_MANIFEST_DATA["stores"]:
                for case in MANDATORY_CASES:
                    self.assertRegex(result.stdout, rf"PASS\s+{store}\s+{case}\b")
            self.assertIn("8 passed", result.stdout)
            self.assertIn("0 skipped", result.stdout)
            self.assertIn("8 required", result.stdout)

    def test_failed_case_exits_nonzero_and_names_store_and_case(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            manifest = write_fixture_manifest(root)
            reports_root = root / "reports"
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for store, spec in FIXTURE_MANIFEST_DATA["stores"].items():
                if store == "jpa":
                    cases = [
                        ("reacquireRestoresBeforeAutoStart", "failure", "expected B but was A"),
                        ("deferredStartupKeepsMissingAndExistingRecordsIndependent", "error", "boom"),
                    ]
                else:
                    cases = [(case, "pass", "") for case in MANDATORY_CASES]
                write_store_report(reports_root, spec, cases, timestamp=report_ts)

            result = run_verifier(reports_root, manifest=manifest, not_before=not_before)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            self.assertRegex(result.stdout, r"FAILED\s+jpa\s+reacquireRestoresBeforeAutoStart\b")
            self.assertRegex(
                result.stdout,
                r"FAILED\s+jpa\s+deferredStartupKeepsMissingAndExistingRecordsIndependent\b",
            )
            self.assertIn("6 passed", result.stdout)
            self.assertIn("2 failed", result.stdout)

    def test_disabled_case_fails_even_with_zero_suite_failures(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            manifest = write_fixture_manifest(root)
            reports_root = root / "reports"
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for store, spec in FIXTURE_MANIFEST_DATA["stores"].items():
                if store == "redis":
                    cases = [
                        ("reacquireRestoresBeforeAutoStart", "skip", "Redis not found"),
                        ("deferredStartupKeepsMissingAndExistingRecordsIndependent", "pass", ""),
                    ]
                else:
                    cases = [(case, "pass", "") for case in MANDATORY_CASES]
                write_store_report(reports_root, spec, cases, timestamp=report_ts)

            result = run_verifier(reports_root, manifest=manifest, not_before=not_before)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            self.assertRegex(result.stdout, r"SKIPPED\s+redis\s+reacquireRestoresBeforeAutoStart\b")
            self.assertIn("Redis not found", result.stdout)
            self.assertIn("7 passed", result.stdout)
            self.assertIn("1 skipped", result.stdout)

    def test_filtered_case_fails_as_missing_case_with_zero_suite_failures(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            manifest = write_fixture_manifest(root)
            reports_root = root / "reports"
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for store, spec in FIXTURE_MANIFEST_DATA["stores"].items():
                if store == "memory":
                    cases = [("reacquireRestoresBeforeAutoStart", "pass", "")]
                else:
                    cases = [(case, "pass", "") for case in MANDATORY_CASES]
                write_store_report(reports_root, spec, cases, timestamp=report_ts)

            result = run_verifier(reports_root, manifest=manifest, not_before=not_before)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            self.assertRegex(
                result.stdout,
                r"MISSING_CASE\s+memory\s+deferredStartupKeepsMissingAndExistingRecordsIndependent\b",
            )
            self.assertIn("7 passed", result.stdout)
            self.assertIn("1 missing", result.stdout)

    def test_absent_report_fails_as_missing_report_naming_store_and_cases(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            manifest = write_fixture_manifest(root)
            reports_root = root / "reports"
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for store, spec in FIXTURE_MANIFEST_DATA["stores"].items():
                if store == "mongodb":
                    continue
                write_store_report(
                    reports_root,
                    spec,
                    [(case, "pass", "") for case in MANDATORY_CASES],
                    timestamp=report_ts,
                )

            result = run_verifier(reports_root, manifest=manifest, not_before=not_before)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            for case in MANDATORY_CASES:
                self.assertRegex(result.stdout, rf"MISSING_REPORT\s+mongodb\s+{case}\b")
            self.assertIn("6 passed", result.stdout)
            self.assertIn("2 missing", result.stdout)

    def test_stale_report_timestamp_fails_naming_store_and_cases(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            manifest = write_fixture_manifest(root)
            reports_root = root / "reports"
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            fresh_ts = format_utc(now)
            stale_ts = format_utc(now - timedelta(seconds=60))
            for store, spec in FIXTURE_MANIFEST_DATA["stores"].items():
                ts = stale_ts if store == "jpa" else fresh_ts
                write_store_report(
                    reports_root,
                    spec,
                    [(case, "pass", "") for case in MANDATORY_CASES],
                    timestamp=ts,
                )

            result = run_verifier(reports_root, manifest=manifest, not_before=not_before)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            for case in MANDATORY_CASES:
                self.assertRegex(result.stdout, rf"STALE_REPORT\s+jpa\s+{case}\b")
            self.assertIn("6 passed", result.stdout)
            self.assertIn("2 stale", result.stdout)

    def test_same_second_stale_report_mtime_fails_even_with_later_suite_timestamp(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            manifest = write_fixture_manifest(root)
            reports_root = root / "reports"
            base_sec = datetime.now(timezone.utc).replace(microsecond=0) - timedelta(seconds=10)
            not_before = format_utc(base_sec + timedelta(milliseconds=900))
            later_ts = format_utc(base_sec + timedelta(seconds=1))
            stale_mtime_ns = datetime_to_ns(base_sec + timedelta(milliseconds=100))
            fresh_mtime_ns = datetime_to_ns(base_sec + timedelta(milliseconds=950))
            for store, spec in FIXTURE_MANIFEST_DATA["stores"].items():
                xml_path = write_store_report(
                    reports_root,
                    spec,
                    [(case, "pass", "") for case in MANDATORY_CASES],
                    timestamp=later_ts,
                )
                mtime_ns = stale_mtime_ns if store == "jpa" else fresh_mtime_ns
                os.utime(xml_path, ns=(mtime_ns, mtime_ns))

            result = run_verifier(reports_root, manifest=manifest, not_before=not_before)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            for case in MANDATORY_CASES:
                self.assertRegex(result.stdout, rf"STALE_REPORT\s+jpa\s+{case}\b")
            self.assertIn("6 passed", result.stdout)
            self.assertIn("2 stale", result.stdout)

    def test_missing_timestamp_fails_as_stale_when_not_before_is_set(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            manifest = write_fixture_manifest(root)
            reports_root = root / "reports"
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            fresh_ts = format_utc(now)
            for store, spec in FIXTURE_MANIFEST_DATA["stores"].items():
                ts = None if store == "memory" else fresh_ts
                write_store_report(
                    reports_root,
                    spec,
                    [(case, "pass", "") for case in MANDATORY_CASES],
                    timestamp=ts,
                )

            result = run_verifier(reports_root, manifest=manifest, not_before=not_before)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            for case in MANDATORY_CASES:
                self.assertRegex(result.stdout, rf"STALE_REPORT\s+memory\s+{case}\b")
            self.assertIn("6 passed", result.stdout)
            self.assertIn("2 stale", result.stdout)

    def test_non_output_xml_in_resources_or_other_task_cannot_satisfy_store(self) -> None:
        jpa_class = MANDATORY_STORES["jpa"][0]
        jpa_cases = [(case, "pass", "") for case in MANDATORY_CASES]
        decoy_locations = [
            ("resources-copied", "spring-statemachine-data/src/test/resources", "copied.xml"),
            ("jpa-resources", "spring-statemachine-data/jpa/src/test/resources", None),
            ("other-task", "spring-statemachine-data/jpa/build/test-results/otherTest", None),
            ("other-module", "spring-statemachine-data/build/test-results/test", None),
            ("wrong-filename", "spring-statemachine-data/jpa/build/test-results/test", "copied.xml"),
        ]
        for label, rel_dir, filename in decoy_locations:
            with self.subTest(decoy=label):
                with tempfile.TemporaryDirectory() as tmp:
                    root = Path(tmp)
                    manifest = write_fixture_manifest(root)
                    reports_root = root / "reports"
                    now = datetime.now(timezone.utc)
                    not_before = format_utc(now - timedelta(seconds=5))
                    report_ts = format_utc(now)
                    for store, spec in FIXTURE_MANIFEST_DATA["stores"].items():
                        if store == "jpa":
                            continue
                        write_store_report(
                            reports_root,
                            spec,
                            [(case, "pass", "") for case in MANDATORY_CASES],
                            timestamp=report_ts,
                        )

                    write_suite_xml(
                        reports_root / rel_dir,
                        jpa_class,
                        jpa_cases,
                        timestamp=report_ts,
                        filename=filename,
                    )

                    result = run_verifier(reports_root, manifest=manifest, not_before=not_before)

                    self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
                    for case in MANDATORY_CASES:
                        self.assertRegex(result.stdout, rf"MISSING_REPORT\s+jpa\s+{case}\b")
                    self.assertIn("6 passed", result.stdout)
                    self.assertIn("2 missing", result.stdout)

    def test_extra_non_required_tests_and_non_junit_xml_are_ignored(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            manifest = write_fixture_manifest(root)
            reports_root = root / "reports"
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for spec in FIXTURE_MANIFEST_DATA["stores"].values():
                cases = [(case, "pass", "") for case in MANDATORY_CASES] + [
                    ("reacquireRestoresThreeLevelNonInitialLeaf", "pass", "")
                ]
                write_store_report(reports_root, spec, cases, timestamp=report_ts)
            (reports_root / "logback.xml").write_text("<configuration/>", encoding="utf-8")
            (reports_root / "index-docinfo.xml").write_text("<a/><b/>", encoding="utf-8")

            result = run_verifier(reports_root, manifest=manifest, not_before=not_before)

            self.assertEqual(result.returncode, 0, msg=result.stdout + result.stderr)
            self.assertIn("8 passed", result.stdout)
            self.assertIn("8 required", result.stdout)

    def test_corrupt_junit_xml_report_fails_as_invalid_report(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            manifest = write_fixture_manifest(root)
            reports_root = root / "reports"
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for store, spec in FIXTURE_MANIFEST_DATA["stores"].items():
                if store == "redis":
                    target_dir = reports_root / spec["reportDir"]
                    target_dir.mkdir(parents=True, exist_ok=True)
                    (target_dir / f"TEST-{spec['class']}.xml").write_text(
                        "<testsuite name='broken'", encoding="utf-8"
                    )
                else:
                    write_store_report(
                        reports_root,
                        spec,
                        [(case, "pass", "") for case in MANDATORY_CASES],
                        timestamp=report_ts,
                    )

            result = run_verifier(reports_root, manifest=manifest, not_before=not_before)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            for case in MANDATORY_CASES:
                self.assertRegex(result.stdout, rf"INVALID_REPORT\s+redis\s+{case}\b")

    def test_duplicate_reports_across_roots_for_same_store_fail(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            manifest = write_fixture_manifest(root)
            root_a = root / "a"
            root_b = root / "b"
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for spec in FIXTURE_MANIFEST_DATA["stores"].values():
                write_store_report(
                    root_a,
                    spec,
                    [(case, "pass", "") for case in MANDATORY_CASES],
                    timestamp=report_ts,
                )
            write_store_report(
                root_b,
                FIXTURE_MANIFEST_DATA["stores"]["jpa"],
                [(case, "pass", "") for case in MANDATORY_CASES],
                timestamp=report_ts,
            )

            result = run_verifier([root_a, root_b], manifest=manifest, not_before=not_before)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            for case in MANDATORY_CASES:
                self.assertRegex(result.stdout, rf"DUPLICATE_REPORT\s+jpa\s+{case}\b")

    def test_absent_reports_dir_is_treated_as_empty_for_mixed_and_absent_roots(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            manifest = write_fixture_manifest(root)
            partial_root = root / "partial"
            missing_root = root / "does-not-exist"
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for store, spec in FIXTURE_MANIFEST_DATA["stores"].items():
                if store in {"memory", "jpa"}:
                    write_store_report(
                        partial_root,
                        spec,
                        [(case, "pass", "") for case in MANDATORY_CASES],
                        timestamp=report_ts,
                    )

            mixed_res = run_verifier(
                [partial_root, missing_root], manifest=manifest, not_before=not_before
            )
            self.assertEqual(mixed_res.returncode, 1, msg=mixed_res.stdout + mixed_res.stderr)
            for store in ("memory", "jpa"):
                for case in MANDATORY_CASES:
                    self.assertRegex(mixed_res.stdout, rf"PASS\s+{store}\s+{case}\b")
            for store in ("redis", "mongodb"):
                for case in MANDATORY_CASES:
                    self.assertRegex(mixed_res.stdout, rf"MISSING_REPORT\s+{store}\s+{case}\b")
            self.assertIn("4 passed", mixed_res.stdout)
            self.assertIn("4 missing", mixed_res.stdout)

            # Complete root plus nonexistent second root still passes.
            for store in ("redis", "mongodb"):
                write_store_report(
                    partial_root,
                    FIXTURE_MANIFEST_DATA["stores"][store],
                    [(case, "pass", "") for case in MANDATORY_CASES],
                    timestamp=report_ts,
                )
            complete_mixed = run_verifier(
                [partial_root, missing_root], manifest=manifest, not_before=not_before
            )
            self.assertEqual(
                complete_mixed.returncode, 0, msg=complete_mixed.stdout + complete_mixed.stderr
            )
            self.assertIn("8 passed", complete_mixed.stdout)

            # Only nonexistent root reports all 8 cases as MISSING_REPORT (exit 1).
            only_missing = run_verifier(missing_root, manifest=manifest, not_before=not_before)
            self.assertEqual(only_missing.returncode, 1, msg=only_missing.stdout + only_missing.stderr)
            for store in FIXTURE_MANIFEST_DATA["stores"]:
                for case in MANDATORY_CASES:
                    self.assertRegex(only_missing.stdout, rf"MISSING_REPORT\s+{store}\s+{case}\b")
            self.assertIn("8 missing", only_missing.stdout)

    def test_alias_case_names_in_manifest_are_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            aliased_shared = write_fixture_manifest(
                root,
                {
                    "stores": FIXTURE_MANIFEST_DATA["stores"],
                    "cases": [
                        "reacquireRestoresBeforeAutoStart",
                        "reacquireRestoresBeforeAutoStart()",
                    ],
                },
            )
            shared_res = run_verifier(root, manifest=aliased_shared)
            self.assertEqual(shared_res.returncode, 2, msg=shared_res.stdout + shared_res.stderr)
            self.assertIn("duplicate required case", shared_res.stderr)

            aliased_store = write_fixture_manifest(
                root,
                {
                    "stores": {
                        "memory": {
                            "class": MANDATORY_STORES["memory"][0],
                            "reportDir": MANDATORY_STORES["memory"][1],
                            "cases": ["reacquireRestoresBeforeAutoStart()"],
                        }
                    },
                    "cases": ["reacquireRestoresBeforeAutoStart"],
                },
            )
            store_res = run_verifier(root, manifest=aliased_store)
            self.assertEqual(store_res.returncode, 2, msg=store_res.stdout + store_res.stderr)
            self.assertIn("duplicate required case", store_res.stderr)

            whitespace_alias = write_fixture_manifest(
                root,
                {
                    "stores": FIXTURE_MANIFEST_DATA["stores"],
                    "cases": [
                        "reacquireRestoresBeforeAutoStart",
                        "reacquireRestoresBeforeAutoStart ()",
                    ],
                },
            )
            ws_res = run_verifier(root, manifest=whitespace_alias)
            self.assertEqual(ws_res.returncode, 2, msg=ws_res.stdout + ws_res.stderr)
            self.assertIn("duplicate required case", ws_res.stderr)

    def test_unreadable_xml_reports_invalid_and_continues_other_stores(self) -> None:
        if os.geteuid() == 0:
            self.skipTest("chmod 000 does not block root reads")
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            manifest = write_fixture_manifest(root)
            reports_root = root / "reports"
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            unreadable_path: Path | None = None
            for store, spec in FIXTURE_MANIFEST_DATA["stores"].items():
                xml_path = write_store_report(
                    reports_root,
                    spec,
                    [(case, "pass", "") for case in MANDATORY_CASES],
                    timestamp=report_ts,
                )
                if store == "memory":
                    unreadable_path = xml_path
            assert unreadable_path is not None
            os.chmod(unreadable_path, 0)
            try:
                result = run_verifier(reports_root, manifest=manifest, not_before=not_before)
            finally:
                os.chmod(unreadable_path, 0o600)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            self.assertEqual(result.stderr, "", msg=result.stderr)
            for case in MANDATORY_CASES:
                self.assertRegex(result.stdout, rf"INVALID_REPORT\s+memory\s+{case}\b")
            for store in ("jpa", "redis", "mongodb"):
                for case in MANDATORY_CASES:
                    self.assertRegex(result.stdout, rf"PASS\s+{store}\s+{case}\b")
            self.assertIn("6 passed", result.stdout)
            self.assertIn("2 invalid", result.stdout)

    def test_timestamp_offset_underflow_is_handled_for_xml_and_cutoff(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            manifest = write_fixture_manifest(root)
            reports_root = root / "reports"
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for store, spec in FIXTURE_MANIFEST_DATA["stores"].items():
                ts = "0001-01-01T00:00:00+01:00" if store == "memory" else report_ts
                write_store_report(
                    reports_root,
                    spec,
                    [(case, "pass", "") for case in MANDATORY_CASES],
                    timestamp=ts,
                )

            xml_res = run_verifier(reports_root, manifest=manifest, not_before=not_before)
            self.assertEqual(xml_res.returncode, 1, msg=xml_res.stdout + xml_res.stderr)
            self.assertEqual(xml_res.stderr, "", msg=xml_res.stderr)
            for case in MANDATORY_CASES:
                self.assertRegex(xml_res.stdout, rf"STALE_REPORT\s+memory\s+{case}\b")
            for store in ("jpa", "redis", "mongodb"):
                for case in MANDATORY_CASES:
                    self.assertRegex(xml_res.stdout, rf"PASS\s+{store}\s+{case}\b")
            self.assertIn("6 passed", xml_res.stdout)
            self.assertIn("2 stale", xml_res.stdout)

            cutoff_res = run_verifier(
                reports_root, manifest=manifest, not_before="0001-01-01T00:00:00+01:00"
            )
            self.assertEqual(cutoff_res.returncode, 2, msg=cutoff_res.stdout + cutoff_res.stderr)
            self.assertIn("invalid --not-before timestamp", cutoff_res.stderr)

    def test_unknown_xml_encoding_reports_invalid_and_continues_other_stores(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            manifest = write_fixture_manifest(root)
            reports_root = root / "reports"
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for store, spec in FIXTURE_MANIFEST_DATA["stores"].items():
                xml_path = write_store_report(
                    reports_root,
                    spec,
                    [(case, "pass", "") for case in MANDATORY_CASES],
                    timestamp=report_ts,
                )
                if store == "memory":
                    xml_path.write_text(
                        xml_path.read_text(encoding="utf-8").replace(
                            'encoding="UTF-8"', 'encoding="bogus-no-encoding"'
                        ),
                        encoding="utf-8",
                    )

            result = run_verifier(reports_root, manifest=manifest, not_before=not_before)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            self.assertEqual(result.stderr, "", msg=result.stderr)
            for case in MANDATORY_CASES:
                self.assertRegex(result.stdout, rf"INVALID_REPORT\s+memory\s+{case}\b")
            for store in ("jpa", "redis", "mongodb"):
                for case in MANDATORY_CASES:
                    self.assertRegex(result.stdout, rf"PASS\s+{store}\s+{case}\b")
            self.assertIn("6 passed", result.stdout)
            self.assertIn("2 invalid", result.stdout)

    def test_wrong_class_report_at_required_path_fails_naming_store_and_cases(self) -> None:
        unrelated_class = "org.springframework.statemachine.data.UnrelatedContractTests"
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            manifest = write_fixture_manifest(root)
            reports_root = root / "reports"
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for store, spec in FIXTURE_MANIFEST_DATA["stores"].items():
                if store == "memory":
                    write_suite_xml(
                        reports_root / spec["reportDir"],
                        unrelated_class,
                        [(case, "pass", "") for case in MANDATORY_CASES],
                        timestamp=report_ts,
                        filename=f"TEST-{spec['class']}.xml",
                    )
                else:
                    write_store_report(
                        reports_root,
                        spec,
                        [(case, "pass", "") for case in MANDATORY_CASES],
                        timestamp=report_ts,
                    )

            result = run_verifier(reports_root, manifest=manifest, not_before=not_before)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            for case in MANDATORY_CASES:
                self.assertRegex(result.stdout, rf"INVALID_REPORT\s+memory\s+{case}\b")
            for store in ("jpa", "redis", "mongodb"):
                for case in MANDATORY_CASES:
                    self.assertRegex(result.stdout, rf"PASS\s+{store}\s+{case}\b")
            self.assertIn("6 passed", result.stdout)
            self.assertIn("2 invalid", result.stdout)

        # Also check matching suite name with wrong testcase classname.
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            manifest = write_fixture_manifest(root)
            reports_root = root / "reports"
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for store, spec in FIXTURE_MANIFEST_DATA["stores"].items():
                xml_path = write_store_report(
                    reports_root,
                    spec,
                    [(case, "pass", "") for case in MANDATORY_CASES],
                    timestamp=report_ts,
                )
                if store == "memory":
                    xml_path.write_text(
                        xml_path.read_text(encoding="utf-8").replace(
                            f'classname="{spec["class"]}"',
                            f'classname="{unrelated_class}"',
                        ),
                        encoding="utf-8",
                    )

            result = run_verifier(reports_root, manifest=manifest, not_before=not_before)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            for case in MANDATORY_CASES:
                self.assertRegex(result.stdout, rf"MISSING_CASE\s+memory\s+{case}\b")
            for store in ("jpa", "redis", "mongodb"):
                for case in MANDATORY_CASES:
                    self.assertRegex(result.stdout, rf"PASS\s+{store}\s+{case}\b")
            self.assertIn("6 passed", result.stdout)
            self.assertIn("2 missing", result.stdout)

    def test_per_store_cases_manifest_supports_smoke_suite_reuse(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            manifest = root / "smoke.json"
            manifest.write_text(
                json.dumps(
                    {
                        "stores": {
                            "end-smoke": {
                                "class": "org.springframework.statemachine.buildtests.EndSmokeTests",
                                "cases": ["testEndSmoke"],
                            },
                            "timer-smoke": {
                                "class": "org.springframework.statemachine.buildtests.TimerSmokeTests",
                                "cases": ["testTimerSmoke"],
                            },
                        }
                    }
                ),
                encoding="utf-8",
            )
            now = datetime.now(timezone.utc)
            report_ts = format_utc(now)
            write_suite_xml(
                root / "reports",
                "org.springframework.statemachine.buildtests.EndSmokeTests",
                [("testEndSmoke", "pass", "")],
                timestamp=report_ts,
            )
            write_suite_xml(
                root / "reports",
                "org.springframework.statemachine.buildtests.TimerSmokeTests",
                [("testTimerSmoke", "skip", "excluded")],
                timestamp=report_ts,
            )

            result = run_verifier(root / "reports", manifest=manifest)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            self.assertRegex(result.stdout, r"PASS\s+end-smoke\s+testEndSmoke\b")
            self.assertRegex(result.stdout, r"SKIPPED\s+timer-smoke\s+testTimerSmoke\b")

    def test_manifest_accepts_gradle_style_case_names(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            now = datetime.now(timezone.utc)
            for spec in FIXTURE_MANIFEST_DATA["stores"].values():
                write_store_report(
                    root, spec, [(f"{c}()", "pass", "") for c in MANDATORY_CASES], format_utc(now)
                )
            manifest = write_fixture_manifest(
                root, {**FIXTURE_MANIFEST_DATA, "cases": [f"{c}()" for c in MANDATORY_CASES]}
            )
            result = run_verifier(root, manifest=manifest)
            self.assertEqual(result.returncode, 0, msg=result.stdout + result.stderr)
            self.assertIn("8 passed", result.stdout)

    def test_store_without_required_cases_is_rejected(self) -> None:
        for jpa_cases in ({}, {"cases": []}):
            with self.subTest(jpa_cases=jpa_cases), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                stores = {
                    store: {**spec, "cases": list(MANDATORY_CASES)}
                    for store, spec in FIXTURE_MANIFEST_DATA["stores"].items()
                }
                now = datetime.now(timezone.utc)
                for spec in stores.values():
                    write_store_report(
                        root, spec, [(c, "pass", "") for c in MANDATORY_CASES], format_utc(now)
                    )
                control = run_verifier(root, manifest=write_fixture_manifest(root, {"stores": stores}))
                self.assertEqual(control.returncode, 0, msg=control.stdout + control.stderr)

                stores["jpa"] = {**FIXTURE_MANIFEST_DATA["stores"]["jpa"], **jpa_cases}
                result = run_verifier(root, manifest=write_fixture_manifest(root, {"stores": stores}))
                self.assertEqual(result.returncode, 2, msg=result.stdout + result.stderr)
                self.assertIn("store 'jpa' has no required cases", result.stderr)

    def test_duplicate_manifest_keys_are_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            now = datetime.now(timezone.utc)
            for spec in FIXTURE_MANIFEST_DATA["stores"].values():
                write_store_report(
                    root, spec, [(c, "pass", "") for c in MANDATORY_CASES], format_utc(now)
                )
            manifest = write_fixture_manifest(root)
            control = run_verifier(root, manifest=manifest)
            self.assertEqual(control.returncode, 0, msg=control.stdout + control.stderr)

            text = manifest.read_text(encoding="utf-8")
            for key, duplicate in (
                ("cases", text.replace('"cases": [', '"cases": ["mustFail"],\n  "cases": [', 1)),
                ("jpa", text.replace('"jpa": {', '"jpa": {"class": "missing"},\n    "jpa": {', 1)),
            ):
                with self.subTest(key=key):
                    self.assertNotEqual(duplicate, text)
                    manifest.write_text(duplicate, encoding="utf-8")
                    result = run_verifier(root, manifest=manifest)
                    self.assertEqual(result.returncode, 2, msg=result.stdout + result.stderr)
                    self.assertIn(f"duplicate key in required cases file: '{key}'", result.stderr)

    def test_empty_manifest_or_file_as_reports_dir_exits_two(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            empty_manifest = root / "empty.json"
            empty_manifest.write_text(json.dumps({"stores": {}, "cases": []}), encoding="utf-8")

            empty_res = run_verifier(root, manifest=empty_manifest)
            self.assertEqual(empty_res.returncode, 2, msg=empty_res.stdout + empty_res.stderr)

            not_a_dir = root / "regular-file.txt"
            not_a_dir.write_text("hi", encoding="utf-8")
            file_res = run_verifier(not_a_dir, manifest=write_fixture_manifest(root))
            self.assertEqual(file_res.returncode, 2, msg=file_res.stdout + file_res.stderr)

    def test_invalid_utf8_manifest_exits_two_with_concise_diagnostic(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            manifest = root / "invalid-utf8.json"
            manifest.write_bytes(b'{"stores":{"memory":{"class":"Example","cases":["a\xff"]}}}')
            result = run_verifier(root, manifest=manifest)
            with self.subTest("status"):
                self.assertEqual(result.returncode, 2, msg=result.stdout + result.stderr)
            with self.subTest("diagnostic"):
                lines = result.stderr.splitlines()
                self.assertEqual(len(lines), 1, msg=result.stderr)
                self.assertRegex(lines[0], r"(?i)invalid\s+utf-8")
                self.assertIn(str(manifest), lines[0])
                self.assertNotIn("json", lines[0].replace(str(manifest), "").lower())
                self.assertNotIn("unicodedecodeerror", lines[0].lower())
            with self.subTest("no_traceback"):
                self.assertNotIn("Traceback", result.stderr)
                self.assertNotIn("Traceback", result.stdout)

    def test_malformed_json_and_missing_manifests_exit_two(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            malformed = root / "malformed.json"
            malformed.write_text("{not valid json", encoding="utf-8")
            missing = root / "missing.json"
            cases = [
                ("malformed_json", malformed, "invalid json", "not found"),
                ("missing_manifest", missing, "not found", "invalid json"),
            ]
            for label, manifest, expected, forbidden in cases:
                result = run_verifier(root, manifest=manifest)
                with self.subTest(case=label, check="status"):
                    self.assertEqual(result.returncode, 2, msg=result.stdout + result.stderr)
                with self.subTest(case=label, check="diagnostic"):
                    self.assertIn(expected, result.stderr.lower())
                    self.assertIn(str(manifest), result.stderr)
                    self.assertNotIn(forbidden, result.stderr.lower())
                    self.assertNotIn("Traceback", result.stderr)
                    self.assertNotIn("Traceback", result.stdout)


if __name__ == "__main__":
    unittest.main()

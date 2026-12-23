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

STORE_CLASSES = {
    "memory": "org.springframework.statemachine.data.MemoryAcquisitionContractTests",
    "jpa": "org.springframework.statemachine.data.jpa.JpaAcquisitionContractTests",
    "redis": "org.springframework.statemachine.data.redis.RedisAcquisitionContractTests",
    "mongodb": "org.springframework.statemachine.data.mongodb.MongoDbAcquisitionContractTests",
}

REQUIRED_CASES = [
    "reacquireRestoresBeforeAutoStart",
    "deferredStartupKeepsMissingAndExistingRecordsIndependent",
]


def format_utc(dt: datetime) -> str:
    return dt.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%f")[:-3] + "Z"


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


def run_verifier(
    reports_dir: Path,
    manifest: Path = MANIFEST,
    not_before: str | None = None,
) -> subprocess.CompletedProcess[str]:
    cmd = [
        sys.executable,
        str(SCRIPT),
        "--required",
        str(manifest),
        "--reports-dir",
        str(reports_dir),
    ]
    if not_before is not None:
        cmd.extend(["--not-before", not_before])
    return subprocess.run(cmd, capture_output=True, text=True)


class VerifyRequiredCasesCommandTests(unittest.TestCase):
    def test_passing_control_exits_zero_and_names_all_eight_executions(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            reports_dir = Path(tmp)
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for class_name in STORE_CLASSES.values():
                write_suite_xml(
                    reports_dir,
                    class_name,
                    [(case, "pass", "") for case in REQUIRED_CASES],
                    timestamp=report_ts,
                )

            result = run_verifier(reports_dir, not_before=not_before)

            self.assertEqual(result.returncode, 0, msg=result.stdout + result.stderr)
            for store in STORE_CLASSES:
                for case in REQUIRED_CASES:
                    self.assertRegex(result.stdout, rf"PASS\s+{store}\s+{case}\b")
            self.assertIn("8 passed", result.stdout)
            self.assertIn("0 skipped", result.stdout)
            self.assertIn("8 required", result.stdout)

    def test_failed_case_exits_nonzero_and_names_store_and_case(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            reports_dir = Path(tmp)
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for store, class_name in STORE_CLASSES.items():
                if store == "jpa":
                    cases = [
                        ("reacquireRestoresBeforeAutoStart", "failure", "expected B but was A"),
                        ("deferredStartupKeepsMissingAndExistingRecordsIndependent", "error", "boom"),
                    ]
                else:
                    cases = [(case, "pass", "") for case in REQUIRED_CASES]
                write_suite_xml(reports_dir, class_name, cases, timestamp=report_ts)

            result = run_verifier(reports_dir, not_before=not_before)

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
            reports_dir = Path(tmp)
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for store, class_name in STORE_CLASSES.items():
                if store == "redis":
                    cases = [
                        ("reacquireRestoresBeforeAutoStart", "skip", "Redis not found"),
                        ("deferredStartupKeepsMissingAndExistingRecordsIndependent", "pass", ""),
                    ]
                else:
                    cases = [(case, "pass", "") for case in REQUIRED_CASES]
                write_suite_xml(reports_dir, class_name, cases, timestamp=report_ts)

            result = run_verifier(reports_dir, not_before=not_before)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            self.assertRegex(result.stdout, r"SKIPPED\s+redis\s+reacquireRestoresBeforeAutoStart\b")
            self.assertIn("Redis not found", result.stdout)
            self.assertIn("7 passed", result.stdout)
            self.assertIn("1 skipped", result.stdout)

    def test_filtered_case_fails_as_missing_case_with_zero_suite_failures(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            reports_dir = Path(tmp)
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for store, class_name in STORE_CLASSES.items():
                if store == "memory":
                    cases = [("reacquireRestoresBeforeAutoStart", "pass", "")]
                else:
                    cases = [(case, "pass", "") for case in REQUIRED_CASES]
                write_suite_xml(reports_dir, class_name, cases, timestamp=report_ts)

            result = run_verifier(reports_dir, not_before=not_before)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            self.assertRegex(
                result.stdout,
                r"MISSING_CASE\s+memory\s+deferredStartupKeepsMissingAndExistingRecordsIndependent\b",
            )
            self.assertIn("7 passed", result.stdout)
            self.assertIn("1 missing", result.stdout)

    def test_absent_report_fails_as_missing_report_naming_store_and_cases(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            reports_dir = Path(tmp)
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for store, class_name in STORE_CLASSES.items():
                if store == "mongodb":
                    continue
                write_suite_xml(
                    reports_dir,
                    class_name,
                    [(case, "pass", "") for case in REQUIRED_CASES],
                    timestamp=report_ts,
                )

            result = run_verifier(reports_dir, not_before=not_before)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            for case in REQUIRED_CASES:
                self.assertRegex(result.stdout, rf"MISSING_REPORT\s+mongodb\s+{case}\b")
            self.assertIn("6 passed", result.stdout)
            self.assertIn("2 missing", result.stdout)

    def test_stale_report_timestamp_fails_naming_store_and_cases(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            reports_dir = Path(tmp)
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            fresh_ts = format_utc(now)
            stale_ts = format_utc(now - timedelta(seconds=60))
            for store, class_name in STORE_CLASSES.items():
                ts = stale_ts if store == "jpa" else fresh_ts
                write_suite_xml(
                    reports_dir,
                    class_name,
                    [(case, "pass", "") for case in REQUIRED_CASES],
                    timestamp=ts,
                )

            result = run_verifier(reports_dir, not_before=not_before)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            for case in REQUIRED_CASES:
                self.assertRegex(result.stdout, rf"STALE_REPORT\s+jpa\s+{case}\b")
            self.assertIn("6 passed", result.stdout)
            self.assertIn("2 stale", result.stdout)

    def test_stale_report_mtime_fails_naming_store_and_cases(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            reports_dir = Path(tmp)
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            fresh_ts = format_utc(now)
            old_epoch = (now - timedelta(seconds=60)).timestamp()
            for store, class_name in STORE_CLASSES.items():
                xml_path = write_suite_xml(
                    reports_dir,
                    class_name,
                    [(case, "pass", "") for case in REQUIRED_CASES],
                    timestamp=fresh_ts,
                )
                if store == "redis":
                    os.utime(xml_path, (old_epoch, old_epoch))

            result = run_verifier(reports_dir, not_before=not_before)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            for case in REQUIRED_CASES:
                self.assertRegex(result.stdout, rf"STALE_REPORT\s+redis\s+{case}\b")
            self.assertIn("6 passed", result.stdout)
            self.assertIn("2 stale", result.stdout)

    def test_missing_timestamp_fails_as_stale_when_not_before_is_set(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            reports_dir = Path(tmp)
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            fresh_ts = format_utc(now)
            for store, class_name in STORE_CLASSES.items():
                ts = None if store == "memory" else fresh_ts
                write_suite_xml(
                    reports_dir,
                    class_name,
                    [(case, "pass", "") for case in REQUIRED_CASES],
                    timestamp=ts,
                )

            result = run_verifier(reports_dir, not_before=not_before)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            for case in REQUIRED_CASES:
                self.assertRegex(result.stdout, rf"STALE_REPORT\s+memory\s+{case}\b")
            self.assertIn("6 passed", result.stdout)
            self.assertIn("2 stale", result.stdout)

    def test_nested_gradle_layout_ignores_extra_tests_and_non_junit_xml(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            module_dirs = {
                "memory": root / "spring-statemachine-data/build/test-results/test",
                "jpa": root / "spring-statemachine-data/jpa/build/test-results/test",
                "redis": root / "spring-statemachine-data/redis/build/test-results/test",
                "mongodb": root / "spring-statemachine-data/mongodb/build/test-results/test",
            }
            for store, class_name in STORE_CLASSES.items():
                cases = [(case, "pass", "") for case in REQUIRED_CASES] + [
                    ("reacquireRestoresThreeLevelNonInitialLeaf", "pass", "")
                ]
                write_suite_xml(module_dirs[store], class_name, cases, timestamp=report_ts)
            (root / "logback.xml").write_text("<configuration/>", encoding="utf-8")
            (root / "index-docinfo.xml").write_text("<a/><b/>", encoding="utf-8")

            result = run_verifier(root, not_before=not_before)

            self.assertEqual(result.returncode, 0, msg=result.stdout + result.stderr)
            self.assertIn("8 passed", result.stdout)
            self.assertIn("8 required", result.stdout)

    def test_corrupt_junit_xml_report_fails_as_invalid_report(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            reports_dir = Path(tmp)
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for store, class_name in STORE_CLASSES.items():
                if store == "redis":
                    bad = reports_dir / f"TEST-{class_name}.xml"
                    bad.write_text("<testsuite name='broken'", encoding="utf-8")
                else:
                    write_suite_xml(
                        reports_dir,
                        class_name,
                        [(case, "pass", "") for case in REQUIRED_CASES],
                        timestamp=report_ts,
                    )

            result = run_verifier(reports_dir, not_before=not_before)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            for case in REQUIRED_CASES:
                self.assertRegex(result.stdout, rf"INVALID_REPORT\s+redis\s+{case}\b")

    def test_duplicate_reports_for_same_class_fail(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            reports_dir = Path(tmp)
            now = datetime.now(timezone.utc)
            not_before = format_utc(now - timedelta(seconds=5))
            report_ts = format_utc(now)
            for store, class_name in STORE_CLASSES.items():
                write_suite_xml(
                    reports_dir / "a",
                    class_name,
                    [(case, "pass", "") for case in REQUIRED_CASES],
                    timestamp=report_ts,
                )
            write_suite_xml(
                reports_dir / "b",
                STORE_CLASSES["jpa"],
                [(case, "pass", "") for case in REQUIRED_CASES],
                timestamp=report_ts,
            )

            result = run_verifier(reports_dir, not_before=not_before)

            self.assertEqual(result.returncode, 1, msg=result.stdout + result.stderr)
            for case in REQUIRED_CASES:
                self.assertRegex(result.stdout, rf"DUPLICATE_REPORT\s+jpa\s+{case}\b")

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

    def test_empty_manifest_or_missing_reports_dir_exits_two(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            empty_manifest = root / "empty.json"
            empty_manifest.write_text(json.dumps({"stores": {}, "cases": []}), encoding="utf-8")

            empty_res = run_verifier(root, manifest=empty_manifest)
            self.assertEqual(empty_res.returncode, 2, msg=empty_res.stdout + empty_res.stderr)

            missing_dir_res = run_verifier(root / "does-not-exist")
            self.assertEqual(
                missing_dir_res.returncode, 2, msg=missing_dir_res.stdout + missing_dir_res.stderr
            )


if __name__ == "__main__":
    unittest.main()

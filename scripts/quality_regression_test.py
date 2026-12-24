#!/usr/bin/env python3
"""Exercise baseline matching without running a build or either analyzer."""

from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path
import tempfile
import unittest
import xml.etree.ElementTree as ET

import quality_regression as regression


class QualityRegressionTest(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name)
        self.reports = self.root / "reports"
        self.reports.mkdir()
        self.source = self.root / "src/main/kotlin/Sample.kt"
        self.source.parent.mkdir(parents=True)
        self.source.write_text("package gemel\nprivate val value = 17\n", encoding="utf-8")
        self.config = self.root / "config/quality"
        self.config.mkdir(parents=True)
        for name in regression.SETTINGS:
            (self.config / name).write_text(name, encoding="utf-8")
        self.write_reports((self.source, 2))
        self.baseline = regression.snapshot(self.root, self.reports, "test-release", self.root)

    def write_reports(self, *locations):
        for tool, findings_exit in regression.ANALYZERS.items():
            report = ET.Element("checkstyle")
            for path, line in locations:
                file = ET.SubElement(report, "file", name=path.relative_to(self.root).as_posix())
                ET.SubElement(file, "error", line=str(line), severity="warning", message="Numeric value", source="rule")
            ET.ElementTree(report).write(self.reports / f"{tool}.xml", encoding="utf-8")
            (self.reports / f"{tool}RegressionReport.exit").write_text(str(findings_exit if locations else 0))

    def run_check(self):
        output = StringIO()
        with redirect_stdout(output):
            status = regression.check(self.root, self.reports, self.baseline)
        return status, output.getvalue()

    def test_moved_finding_is_baselined(self):
        self.source.write_text("package gemel\n\nprivate val value = 17\n", encoding="utf-8")
        self.write_reports((self.source, 3))
        status, report = self.run_check()
        self.assertEqual(status, 0)
        self.assertIn("2 existing findings", report)

    def test_same_fingerprint_added_twice_is_new(self):
        self.source.write_text(self.source.read_text() + "private val value = 17\n", encoding="utf-8")
        self.write_reports((self.source, 2), (self.source, 3))
        status, report = self.run_check()
        self.assertEqual(status, 1)
        self.assertIn("2 new/changed findings", report)

    def test_new_production_file_is_checked_but_tests_are_outside_scope(self):
        new = self.root / "src/main/kotlin/New.kt"
        new.write_text("private val value = 17\n", encoding="utf-8")
        test = self.root / "src/test/kotlin/Test.kt"
        test.parent.mkdir(parents=True)
        test.write_text("private val value = 17\n", encoding="utf-8")
        self.write_reports((new, 1), (test, 1))
        status, report = self.run_check()
        self.assertEqual(status, 1)
        self.assertIn("New.kt", report)
        self.assertNotIn("Test.kt", report)

    def test_changed_analyzer_config_requires_review(self):
        (self.config / "detekt.yml").write_text("altered", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "settings differ"):
            self.run_check()

    def test_analyzer_error_is_not_a_clean_report(self):
        self.write_reports()
        (self.reports / "diktatRegressionReport.exit").write_text("1", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "does not match"):
            self.run_check()


if __name__ == "__main__":
    unittest.main()

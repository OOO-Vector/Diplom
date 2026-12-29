import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from application_report import REQUIRED_STEPS, collect
from stack import LOCAL, resolve, write_json


REVISION = "1" * 40


class ApplicationReportTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.folder = Path(work.name)
        (self.folder / "source-revision.txt").write_text(REVISION)
        self.images = {service: {"build_source_revision": REVISION} for service in LOCAL}
        self.write_images()
        for step in REQUIRED_STEPS:
            (self.folder / f"{step}.status").write_text("success")

    def write_images(self):
        write_json(self.folder / "images.json", self.images)

    @patch("application_report.assess_scan", return_value={"blockers": []})
    def test_pass_never_authorizes_release(self, assess):
        result = collect(self.folder)
        self.assertEqual("PASS", result["technical_qualification"])
        self.assertEqual("NO-GO", result["application_release_gate"])
        self.assertFalse(result["deployment_authorized"])
        self.assertEqual(4, assess.call_count)
        self.assertEqual(3, len(result["release_acceptance_required"]))

    @patch("application_report.assess_scan", return_value={"blockers": ["0 Critical and 1 High findings"]})
    def test_raw_high_blocks_the_application(self, _):
        result = collect(self.folder)
        self.assertEqual("BLOCKED", result["technical_qualification"])
        self.assertIn("ml-inference: 0 Critical and 1 High findings", result["blockers"])

    @patch("application_report.assess_scan", return_value={"blockers": []})
    def test_observability_image_wrong_revision_and_skipped_recovery_block(self, _):
        self.images["grafana"] = self.images["edge"].copy()
        self.images["edge"]["build_source_revision"] = "2" * 40
        self.write_images()
        (self.folder / "stack-verification.status").write_text("skipped")
        result = collect(self.folder)
        self.assertEqual("BLOCKED", result["technical_qualification"])
        self.assertIn("Expected exactly backend, edge, postgres and ml-inference", result["blockers"])
        self.assertIn("edge: Build source revision differs", result["blockers"])
        self.assertIn("stack-verification: skipped", result["blockers"])

    def test_full_scope_rejects_application_only_inventory(self):
        config = '{"services": {"backend": {}, "edge": {}, "postgres": {}, "ml-inference": {}}}'
        with self.assertRaises(AssertionError):
            resolve(self.folder, config, self.folder / "pins.json")

    def test_application_scope_rejects_observability_injection(self):
        config = '{"services": {"backend": {}, "edge": {}, "postgres": {}, "ml-inference": {}, "tempo": {}}}'
        with self.assertRaises(AssertionError):
            resolve(self.folder, config, self.folder / "pins.json", application_only=True)

import importlib.util
import json
import tempfile
import unittest
from pathlib import Path

spec = importlib.util.spec_from_file_location("gate", Path(__file__).with_name("check-release-scans.py"))
gate = importlib.util.module_from_spec(spec)
spec.loader.exec_module(gate)


class ReleaseScanTests(unittest.TestCase):
    def test_complete_clean_scans_pass_and_high_or_critical_blocks(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            report = {"Metadata": {"ImageID": "sha256:test"}, "Results": [{"Target": "test"}]}
            for name in ("backend", "frontend", "postgres", "ml-inference"):
                (directory / f"{name}.json").write_text(json.dumps(report))
            self.assertEqual(0, gate.check(directory))
            for severity in ("HIGH", "CRITICAL"):
                report["Results"][0]["Vulnerabilities"] = [{"Severity": severity}]
                (directory / "postgres.json").write_text(json.dumps(report))
                self.assertEqual(1, gate.check(directory))

    def test_missing_and_incomplete_reports_fail_closed(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            with self.assertRaises(FileNotFoundError):
                gate.check(directory)
            (directory / "backend.json").write_text('{}')
            with self.assertRaises(ValueError):
                gate.check(directory)


if __name__ == "__main__":
    unittest.main()

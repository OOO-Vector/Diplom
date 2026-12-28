from pathlib import Path
import tempfile
import unittest
from types import SimpleNamespace
from unittest.mock import patch

from seal_application_images import ARCHIVE_NAME, DISK_MARGIN, export, seal
from stack import LOCAL


class SealApplicationImagesTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.folder = Path(work.name)
        self.images = {service: {"image": {"config_id": service, "diff_ids": ["diff"]}}
                       for service in sorted(LOCAL)}
        self.assessment = {"technical_qualification": "PASS", "deployment_authorized": False,
                           "component_evidence": self.images}
        self.running = {service: {"config_id": service} for service in LOCAL}

    @patch("seal_application_images.subprocess.Popen")
    @patch("seal_application_images.collect")
    def test_rejects_failed_qualification_before_export(self, collect, save):
        collect.return_value = self.assessment | {"technical_qualification": "BLOCKED"}
        with self.assertRaisesRegex(ValueError, "qualification is required"):
            seal(self.folder, self.folder, "age1test")
        save.assert_not_called()

    @patch("seal_application_images.subprocess.Popen")
    @patch("seal_application_images.inspect")
    @patch("seal_application_images.read_json")
    @patch("seal_application_images.collect")
    def test_rejects_different_runtime_or_layer_bytes(self, collect, read, inspect, save):
        collect.return_value = self.assessment
        read.return_value = self.running
        inspect.side_effect = lambda name: {"config_id": name, "diff_ids": ["other"], "bytes": 100}
        with self.assertRaisesRegex(ValueError, "local image differs"):
            seal(self.folder, self.folder, "age1test")
        inspect.side_effect = lambda name: {"config_id": name, "diff_ids": ["diff"], "bytes": 100}
        self.running["postgres"]["config_id"] = "other"
        with self.assertRaisesRegex(ValueError, "runtime image differs"):
            seal(self.folder, self.folder, "age1test")
        save.assert_not_called()

    @patch("seal_application_images.export")
    @patch("seal_application_images.shutil.disk_usage")
    @patch("seal_application_images.inspect")
    @patch("seal_application_images.read_json")
    @patch("seal_application_images.collect")
    def test_requires_capacity_and_authentic_age_format(self, collect, read, inspect, disk, save):
        collect.return_value = self.assessment
        read.return_value = self.running
        inspect.side_effect = lambda name: {"config_id": name, "diff_ids": ["diff"], "bytes": 100}
        disk.return_value = SimpleNamespace(free=DISK_MARGIN)
        with self.assertRaisesRegex(RuntimeError, "available bytes"):
            seal(self.folder, self.folder, "age1test")
        save.assert_not_called()
        disk.return_value = SimpleNamespace(free=2 * DISK_MARGIN)
        save.side_effect = lambda ids, recipient, path: path.write_bytes(b"mock plaintext")
        with self.assertRaisesRegex(RuntimeError, "Invalid age ciphertext"):
            seal(self.folder, self.folder, "age1test")
        self.assertFalse((self.folder / "SHA256SUMS").exists())
        save.side_effect = lambda ids, recipient, path: path.write_bytes(b"age-encryption.org/v1\nmock")
        with patch("seal_application_images.subprocess.run"), \
                patch("seal_application_images.subprocess.check_output", return_value="hash  SHA256SUMS\n"):
            seal(self.folder, self.folder, "age1test")
        save.assert_called_with(sorted(LOCAL), "age1test", self.folder / ARCHIVE_NAME)
        self.assertEqual("hash  SHA256SUMS\n",
                         (self.folder / "qualification-ledger.sha256").read_text())

    def test_image_save_and_gzip_feed_age_without_a_plaintext_file(self):
        with patch("seal_application_images.subprocess.Popen") as popen, \
                patch("seal_application_images.subprocess.run") as run:
            child = popen.return_value.__enter__.return_value
            child.wait.return_value = 0
            export(sorted(LOCAL), "age1test", self.folder / ARCHIVE_NAME)
        self.assertEqual(["docker", "image", "save", *sorted(LOCAL)], popen.call_args_list[0].args[0])
        self.assertEqual(["gzip", "-1", "-n"], popen.call_args_list[1].args[0])
        self.assertEqual(["age", "--encrypt", "--recipient", "age1test", "--output",
                          str(self.folder / ARCHIVE_NAME)], run.call_args.args[0])
        self.assertIs(child.stdout, run.call_args.kwargs["stdin"])

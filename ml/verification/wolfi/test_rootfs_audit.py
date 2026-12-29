import importlib.util
import io
import hashlib
import json
from pathlib import Path
import tarfile
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
import zipfile


SPEC = importlib.util.spec_from_file_location("rootfs_audit", Path(__file__).with_name("audit-rootfs.py"))
rootfs = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(rootfs)


class RootfsAuditTests(unittest.TestCase):
    def setUp(self):
        work = TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.inventory = io.StringIO()
        self.elf = io.StringIO()
        self.audit = rootfs.Audit(Path(work.name), self.inventory, self.elf)

    def test_records_unowned_names_and_symlink_targets(self):
        self.audit.path("opt/venv/vendor/renamed.so", "/usr/local/lib/libmount.so.1")
        self.audit.path("opt/tools/systemd-homed")
        self.assertEqual(self.audit.hits["CVE-2026-76642"], {"opt/venv/vendor/renamed.so"})
        self.assertEqual(self.audit.hits["CVE-2026-16742"], {"opt/tools/systemd-homed"})

    def test_inspects_renamed_elf_and_records_linkage(self):
        path = "opt/venv/lib/unowned.so"
        with patch.object(rootfs.subprocess, "check_output", return_value="SONAME example"):
            _, kind = self.audit.file(path, io.BytesIO(b"\x7fELF\x00acl_get_file"))
        self.assertEqual(kind, "elf")
        self.assertEqual(self.audit.hits["CVE-2026-54369"], {path})
        self.assertIn("SONAME example", self.elf.getvalue())

    def test_scans_members_of_nested_zip(self):
        inner = io.BytesIO()
        with zipfile.ZipFile(inner, "w") as archive:
            archive.writestr("renamed.pm", b"package Archive::Tar;")
        outer = io.BytesIO()
        with zipfile.ZipFile(outer, "w") as archive:
            archive.writestr("bundle.whl", inner.getvalue())
        self.audit.file("opt/venv/outer.zip", outer)
        self.assertEqual(self.audit.hits["CVE-2026-9538"], {"opt/venv/outer.zip!/bundle.whl!/renamed.pm"})
        self.assertIn("renamed.pm", self.inventory.getvalue())

    def test_unsupported_archive_leaves_absence_open(self):
        self.audit.file("opt/vendor.tar.zst", io.BytesIO(b"archive bytes"))
        self.assertEqual(self.audit.unsupported, {"opt/vendor.tar.zst"})

    @staticmethod
    def ar_fixture(members):
        data = bytearray(b"!<arch>\n")
        for name, payload in members:
            label = name if name.startswith("/") else name + "/"
            data.extend(f"{label:16}{0:<12}{0:<6}{0:<6}{'100644':8}{len(payload):<10}\x60\n".encode("ascii"))
            data.extend(payload)
            if len(payload) % 2:
                data.extend(b"\n")
        return io.BytesIO(data)

    def test_reads_static_archive_members_and_flags_embedded_elf(self):
        payload = self.ar_fixture([("//", b"long-name-for-object.o/\n"),
                                   ("/0", b"\x7fELF\x00acl_get_file"), ("plain.o", b"fixture")])
        with patch.object(rootfs.subprocess, "check_output", return_value="ELF object"):
            self.audit.file("opt/vendor.a", payload)
        self.assertEqual(self.audit.hits["CVE-2026-54369"], {"opt/vendor.a!/long-name-for-object.o"})
        self.assertIn("opt/vendor.a!/plain.o", self.inventory.getvalue())
        self.assertFalse(self.audit.unsupported)

    def test_duplicate_ar_names_and_thin_archives_remain_unresolved(self):
        self.audit.file("opt/duplicates.a", self.ar_fixture([("same.o", b"one"), ("same.o", b"two")]))
        self.audit.file("opt/thin.a", io.BytesIO(b"!<thin>\n"))
        self.audit.file("opt/truncated.a", io.BytesIO(self.ar_fixture([("one.o", b"abc")]).getvalue()[:-2]))
        self.assertEqual(self.audit.unsupported, {"opt/duplicates.a", "opt/thin.a", "opt/truncated.a"})

    def test_records_busybox_link_separately_from_a_binary(self):
        self.audit.path("usr/bin/nsenter", "busybox")
        self.assertEqual(self.audit.implementations["usr/bin/nsenter"], {"target": "busybox"})
        self.assertNotIn("sha256", self.audit.implementations["usr/bin/nsenter"])

    def test_exact_image_report_accounts_for_all_original_findings(self):
        root = self.audit.work
        image_id = "sha256:" + "1" * 64
        (root / "image-inspect.json").write_text(json.dumps([{"Id": image_id}]))
        (root / "container-inspect.json").write_text(json.dumps([{"Image": image_id}]))
        (root / "runtime.json").write_text(json.dumps({"configDigest": image_id}))
        (root / "source-provenance.json").write_text(json.dumps({
            "configDigest": image_id, "ncurses": {"verifiedFix": rootfs.FIXED[0]},
            "sqlite": {"verifiedUpstreamPatches": {cve: [] for cve in rootfs.FIXED[1:]}},
        }))
        (root / "apk-installed").write_text("P:busybox\no:busybox\nF:usr/bin\nR:busybox\n")
        (root / "archive.sha256").write_text("b" * 64)
        (root / "source-revision.txt").write_text("c" * 40)
        payload = b"fixture binary"
        binary = tarfile.TarInfo("usr/bin/busybox")
        binary.size = len(payload)
        alias = tarfile.TarInfo("usr/bin/nsenter")
        alias.type = tarfile.SYMTYPE
        alias.linkname = "busybox"
        tar_path = root / "rootfs.tar"
        component_paths = {"busybox": binary.name, "ncurses": "usr/bin/infocmp",
                           "sqlite-libs": "usr/lib/libsqlite3.so.3.55.0", "libuuid": "usr/lib/libuuid.so.1.3.0"}
        with tarfile.open(tar_path, "w") as archive:
            for name in component_paths.values():
                member = tarfile.TarInfo(name)
                member.size = len(payload)
                archive.addfile(member, io.BytesIO(payload))
            archive.addfile(alias)
        checksum = root / "rootfs-export.sha256"
        checksum.write_text(hashlib.sha256(tar_path.read_bytes()).hexdigest())
        components = root / "components.json"
        components.write_text(json.dumps({"configDigest": image_id, "components": {
            key: {"binaryPath": name, "binarySha256": hashlib.sha256(payload).hexdigest()}
            for key, name in component_paths.items()
        }}))
        matrix = Path(__file__).resolve().parents[3] / "docs/security/public-release/evidence/ml-cve-elimination-matrix.csv"
        self.assertTrue(rootfs.audit_image(tar_path, root, matrix, components))
        actual = json.loads((root / "rootfs-cve-matrix.json").read_bytes())
        self.assertEqual(len(actual["cves"]), 11)
        self.assertEqual(sum(row["originalHighRows"] for row in actual["cves"].values()), 43)
        self.assertEqual(actual["cves"]["CVE-2026-78408"]["status"], "replaced")
        self.assertIn('"apkOwner": "busybox"', (root / "rootfs-inventory.jsonl").read_text())
        checksum.write_text("0" * 64)
        with self.assertRaisesRegex(ValueError, "Rootfs export checksum differs"):
            rootfs.audit_image(tar_path, root, matrix, components)


if __name__ == "__main__":
    unittest.main()

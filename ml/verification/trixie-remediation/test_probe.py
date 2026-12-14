from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from probe import verify_runtime_artifacts


class RuntimeArtifactTests(unittest.TestCase):
    def test_forbidden_files_and_services(self):
        for name in ("usr/bin/infocmp", "usr/bin/nsenter.distrib", "usr/lib/systemd/systemd-homed",
                     "usr/bin/homectl", "usr/share/perl/5.40/Archive/Tar.pm",
                     "etc/systemd/system/systemd-homed.service", "usr/share/dbus-1/system-services/org.freedesktop.home1.service",
                     "run/systemd/userdb/io.systemd.Home"):
            with self.subTest(name=name), TemporaryDirectory() as work:
                path = Path(work) / name
                path.parent.mkdir(parents=True)
                path.touch()
                with self.assertRaisesRegex(ValueError, "Forbidden runtime artifact"):
                    verify_runtime_artifacts(Path(work))

    def test_registered_diverted_copy_at_an_unusual_path(self):
        with TemporaryDirectory() as work:
            root = Path(work)
            database = root / "var/lib/dpkg/diversions"
            database.parent.mkdir(parents=True)
            database.write_text("/usr/bin/infocmp\n/opt/archived-infocmp\n:\n")
            self.assertEqual(len(verify_runtime_artifacts(root)["diversions"]), 1)
            copy = root / "opt/archived-infocmp"
            copy.parent.mkdir()
            copy.touch()
            with self.assertRaisesRegex(ValueError, "/opt/archived-infocmp"):
                verify_runtime_artifacts(root)

    def test_documentation_and_unrelated_names_are_ignored(self):
        with TemporaryDirectory() as work:
            root = Path(work)
            for name in ("usr/share/doc/ncurses/infocmp", "usr/share/man/man1/infocmp.1.gz",
                         "usr/share/bash-completion/completions/nsenter", "usr/bin/infocmp-helper",
                         "usr/share/perl/Other/Tar.pm"):
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.touch()
            self.assertEqual(verify_runtime_artifacts(root)["present"], [])

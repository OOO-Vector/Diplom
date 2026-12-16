from pathlib import Path, PurePosixPath
import subprocess
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from probe import apk_ownership, verify_runtime_artifacts


class RuntimeArtifactTests(unittest.TestCase):
    def test_apk_ownership_resolves_the_complete_executable_symlink(self):
        observed = Path("/usr/bin/nsenter")
        installed = "/usr/bin/busybox"
        with patch.object(Path, "resolve", return_value=PurePosixPath(installed)) as resolve, \
                patch("probe.subprocess.run", return_value=subprocess.CompletedProcess(
                    [], 0, stdout=f"{installed} is owned by busybox\n")) as apk:
            result = apk_ownership(str(observed))
        resolve.assert_called_once_with(strict=True)
        apk.assert_called_once_with(["apk", "info", "--who-owns", installed],
                                    capture_output=True, text=True, check=False)
        self.assertEqual(result["observedPath"], str(observed))
        self.assertEqual(result["resolvedPath"], installed)
        self.assertEqual(result["ownership"], [f"{installed} is owned by busybox"])
        self.assertEqual(result["ownershipLookup"], "PACKAGE_OWNED")
        self.assertEqual(result["lookupExitCode"], 0)

    def test_apk_ownership_preserves_missing_owner_as_explicit_evidence(self):
        with patch.object(Path, "resolve", return_value=PurePosixPath("/usr/bin/unowned")), \
                patch("probe.subprocess.run", return_value=subprocess.CompletedProcess(
                    [], 1, stdout="", stderr="")):
            result = apk_ownership("/bin/tool")
        self.assertEqual(result["resolvedPath"], "/usr/bin/unowned")
        self.assertEqual(result["ownership"], [])
        self.assertEqual(result["ownershipLookup"], "NOT_REPORTED_BY_APK")
        self.assertEqual(result["lookupExitCode"], 1)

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

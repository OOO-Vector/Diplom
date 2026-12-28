import contextlib
from copy import deepcopy
from io import StringIO
import unittest

from compare import compare


class CrossOsParityTests(unittest.TestCase):
    def setUp(self):
        prediction = {"model": {"id": "test"}, "predictedClass": "conflict",
                      "threshold": 0.375, "score": 0.5}
        self.baseline = {
            "readiness": prediction["model"], "artifactHashes": {"model.onnx": "sample"},
            "dependencies": {"torch": "2.14.1+cpu"}, "health": {"status": "live"},
            "routeContract": [["POST", "/predict"]], "predictionFields": ["model"],
            "rejectedInputs": {"path": 400}, "process": {"Uid": "10001"},
            "mounts": {"/": ["ro"]}, "servingProcessMaps": {"sqlite": ["/usr/lib/debian/libsqlite3.so.0"]},
            "python": "3.13.17", "suidOrSgid": {},
            "predictions": {name: dict(prediction) for name in ("contradiction", "matching", "unicode")},
        }
        self.candidate = deepcopy(self.baseline)
        self.candidate["python"] = "3.13.18"
        self.candidate["servingProcessMaps"] = {"sqlite": ["/usr/lib/libsqlite3.so.0"]}

    def result(self, cross_os=True):
        with contextlib.redirect_stdout(StringIO()):
            return compare(self.baseline, self.candidate, cross_os=cross_os)

    def test_only_cross_os_mode_permits_changed_python_patch_version_and_library_paths(self):
        self.assertEqual(self.result(), 0)
        self.assertEqual(self.result(cross_os=False), 1)

    def test_rejects_different_python_minor_version(self):
        self.candidate["python"] = "3.14.0"
        self.assertEqual(self.result(), 1)

    def test_embedded_cache_cannot_be_shadowed_by_a_bind_mount(self):
        self.candidate["embeddedNli"] = {"files": 7}
        self.candidate["mounts"] = {"/": ["ro"], "/tmp": ["rw"]}
        self.assertEqual(self.result(), 0)
        self.candidate["mounts"]["/cache/huggingface"] = ["ro"]
        self.assertEqual(self.result(), 1)

    def test_checks_exact_identity_class_threshold_and_one_ulp_tolerance(self):
        for field, value in (("model", {"id": "other"}), ("predictedClass", "no_conflict"),
                             ("threshold", 0.4), ("score", 0.5000001192092896)):
            with self.subTest(field=field):
                original = self.candidate["predictions"]["matching"][field]
                self.candidate["predictions"]["matching"][field] = value
                self.assertEqual(self.result(), 1)
                self.candidate["predictions"]["matching"][field] = original
        self.candidate["predictions"]["matching"]["score"] = 0.5000000596046448
        self.assertEqual(self.result(), 0)

    def test_rejects_added_privileged_executable(self):
        self.candidate["suidOrSgid"]["/usr/bin/example"] = {"mode": "0o4755"}
        self.assertEqual(self.result(), 1)

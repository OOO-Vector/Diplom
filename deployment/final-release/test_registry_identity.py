import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

SPEC = importlib.util.spec_from_file_location("registry_identity", Path(__file__).with_name("verify-registry-identity.py"))
registry = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(registry)


class RegistryIdentityTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.repo = "ghcr.io/ooo-vector/diplom/candidates/tempo"
        self.layers = ["sha256:" + "1" * 64]
        self.config = self.write("registry-config.json", {"os": "linux", "architecture": "amd64",
                                                         "rootfs": {"diff_ids": self.layers}})
        self.expected = {"config_id": registry.digest(self.config), "diff_ids": self.layers}
        self.manifest_data = {
            "mediaType": "application/vnd.oci.image.manifest.v1+json",
            "config": {"digest": self.expected["config_id"], "size": self.config.stat().st_size},
            "layers": [{"digest": "sha256:" + "2" * 64, "size": 20}],
        }
        self.manifest = self.write("registry-platform.json", self.manifest_data)
        self.platform_digest = registry.digest(self.manifest)
        self.platform_ref = self.repo + "@" + self.platform_digest
        self.top = self.write("registry-top.json", self.manifest_data)
        self.pulled = {"Os": "linux", "Architecture": "amd64", "Id": self.expected["config_id"],
                       "RootFS": {"Layers": self.layers}, "RepoDigests": [self.platform_ref]}
        self.write("post-pull-image.json", [self.pulled])

    def write(self, name, obj):
        path = self.root / name
        path.write_text(json.dumps(obj), encoding="utf-8")
        return path

    def check(self):
        return registry.verify(self.expected, self.repo + "@" + registry.digest(self.top), self.root)

    def test_single_platform_manifest(self):
        result = self.check()
        self.assertEqual(self.platform_ref, result["platform_reference"])
        self.assertFalse(result["deployment_authorized"])

    def test_index_with_only_its_attestation(self):
        index = {"mediaType": "application/vnd.oci.image.index.v1+json", "manifests": [{
            "digest": self.platform_digest, "size": self.manifest.stat().st_size,
            "platform": {"os": "linux", "architecture": "amd64"},
        }, {
            "digest": "sha256:" + "3" * 64, "size": 200,
            "platform": {"os": "unknown", "architecture": "unknown"},
            "annotations": {"vnd.docker.reference.type": "attestation-manifest",
                            "vnd.docker.reference.digest": self.platform_digest},
        }]}
        self.write("registry-top.json", index)
        self.assertEqual(self.platform_ref, self.check()["platform_reference"])
        index["manifests"].append({"platform": {"os": "linux", "architecture": "arm64"}})
        self.write("registry-top.json", index)
        with self.assertRaisesRegex(ValueError, "unexpected runtime"):
            self.check()

    def test_rejects_replaced_config_and_changed_post_pull_id(self):
        self.pulled["Id"] = "sha256:" + "3" * 64
        self.write("post-pull-image.json", [self.pulled])
        with self.assertRaisesRegex(ValueError, "Post-pull config ID"):
            self.check()
        self.write("registry-config.json", {"os": "linux", "architecture": "amd64", "rootfs": {"diff_ids": []}})
        with self.assertRaisesRegex(ValueError, "qualified image"):
            self.check()


if __name__ == "__main__":
    unittest.main()

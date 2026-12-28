"""Verify registry objects and a post-pull image against a qualified image inventory."""
import hashlib
from pathlib import Path
import re
import sys

from stack import read_json, write_json

DIGEST = re.compile(r"sha256:[0-9a-f]{64}")
IMAGE_MANIFESTS = {"application/vnd.oci.image.manifest.v1+json",
                   "application/vnd.docker.distribution.manifest.v2+json"}
IMAGE_INDEXES = {"application/vnd.oci.image.index.v1+json",
                 "application/vnd.docker.distribution.manifest.list.v2+json"}
PLATFORM = ("linux", "amd64")


def digest(path):
    with path.open("rb") as stream:
        return "sha256:" + hashlib.file_digest(stream, "sha256").hexdigest()


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def verify(expected, immutable, evidence):
    repo, separator, top_digest = immutable.rpartition("@")
    require(bool(repo and separator and DIGEST.fullmatch(top_digest)), "Expected repository@sha256 digest")
    top_path = evidence / "registry-top.json"
    manifest_path = evidence / "registry-platform.json"
    config_path = evidence / "registry-config.json"
    require(digest(top_path) == top_digest, "Registry root bytes differ from the requested digest")
    root = read_json(top_path)
    platform_digest = digest(manifest_path)
    manifest = read_json(manifest_path)
    require(manifest.get("mediaType") in IMAGE_MANIFESTS, "Unsupported runtime manifest media type")
    if root.get("mediaType") in IMAGE_INDEXES:
        matches = []
        for entry in root["manifests"]:
            node = entry.get("platform") or {}
            annotations = entry.get("annotations") or {}
            if (node.get("os"), node.get("architecture")) == PLATFORM and not node.get("variant"):
                matches.append(entry)
            else:
                require((node.get("os"), node.get("architecture")) == ("unknown", "unknown")
                        and annotations.get("vnd.docker.reference.type") == "attestation-manifest"
                        and annotations.get("vnd.docker.reference.digest") == platform_digest,
                        "Index contains an unexpected runtime or unrelated attachment")
        require(len(matches) == 1 and matches[0]["digest"] == platform_digest,
                "Index does not contain one exact linux/amd64 image")
        require(matches[0]["size"] == manifest_path.stat().st_size, "Platform manifest size mismatch")
    else:
        require(root.get("mediaType") in IMAGE_MANIFESTS and top_digest == platform_digest,
                "Registry root must be the runtime manifest or its declared index")

    config_digest = digest(config_path)
    require(manifest["config"]["digest"] == config_digest == expected["config_id"],
            "Manifest or config does not match the qualified image")
    require(manifest["config"]["size"] == config_path.stat().st_size, "Config descriptor size mismatch")
    config = read_json(config_path)
    require((config["os"], config["architecture"]) == PLATFORM, "Unexpected config platform")
    require(config["rootfs"]["diff_ids"] == expected["diff_ids"], "Qualified DiffID order differs")
    require(len(manifest["layers"]) == len(expected["diff_ids"]), "Missing layer descriptors")
    require(all(DIGEST.fullmatch(layer["digest"]) and layer["size"] > 0 for layer in manifest["layers"]),
            "Invalid compressed layer descriptor")

    pulled, = read_json(evidence / "post-pull-image.json")
    require((pulled["Os"], pulled["Architecture"]) == PLATFORM, "Unexpected pulled image platform")
    require(pulled["Id"] == config_digest and pulled["RootFS"]["Layers"] == expected["diff_ids"],
            "Post-pull config ID or DiffIDs differ from qualification")
    reference = repo + "@" + platform_digest
    refs = {item.removeprefix("docker.io/") for item in pulled.get("RepoDigests") or []}
    require(reference.removeprefix("docker.io/") in refs, "Post-pull inspect lacks the exact platform digest")
    return {"registry_index_or_manifest": immutable, "platform_reference": reference,
            "config_id": config_digest, "diff_ids": expected["diff_ids"], "deployment_authorized": False}


if __name__ == "__main__":
    inventory, service, reference, directory = sys.argv[1:]
    location = Path(directory)
    mapping = verify(read_json(Path(inventory))[service], reference, location)
    write_json(location / "registry-identity.json", mapping)
    print(mapping["platform_reference"])

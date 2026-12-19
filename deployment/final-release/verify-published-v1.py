"""Verify the approved four-image set on an independent, read-only runner."""
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.error
import urllib.parse
import urllib.request
import zipfile

from report import assess_scan

SHA = "61fdfc81f22e08a910b0bae03c43bb46d5f16194"
TREE = "78eaf2bddd7ea25e8c54ce3ab7408858802d1766"
TAG = f"app-v1-{SHA}-50384066983-2"
APPROVAL = "768bd56cb243d25fc29f4fde5caa1d9d6e4a19ef02cba2ce9103076ad6841d08"
COMMITMENT = "30f0daf2f300fc7b7216e009debcdc6f4152a21b77b724862fe3ff9665c0659d"
OCI = "application/vnd.oci.image.manifest.v1+json"
DOCKER = "application/vnd.docker.distribution.manifest.v2+json"
COMPONENTS = {"backend": "backend", "edge": "frontend", "postgres": "postgres", "ml-inference": "ml-inference"}


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def fetch(url, headers, *, blob=False):
    for attempt in range(2 if blob else 1):
        try:
            request = urllib.request.Request(url, headers={"User-Agent": "teamai-v1-verifier", **headers})
            with urllib.request.build_opener(NoRedirect).open(request, timeout=30) as reply:
                return reply.headers, reply.read()
        except urllib.error.HTTPError as error:
            if not blob or attempt or error.code not in {301, 302, 307, 308}:
                raise RuntimeError(f"Registry read HTTP {error.code}") from None
            destination = urllib.parse.urlsplit(error.headers["Location"])
            assert destination.scheme == "https" and destination.hostname and not destination.username
            assert not destination.password and destination.hostname != "localhost"
            url = destination.geturl()
            headers = {}
        except (urllib.error.URLError, TimeoutError):
            raise RuntimeError("Registry read failed") from None
    raise RuntimeError("Missing registry response")


def run(*args, data=None, label):
    result = subprocess.run(args, input=data, capture_output=True)
    if result.returncode:
        raise RuntimeError(f"{label} exited {result.returncode}")
    return result.stdout


def qualification(archive):
    with zipfile.ZipFile(archive) as package:
        [root] = [n.removesuffix("application-release-assessment.json")
                  for n in package.namelist() if n.endswith("/application-release-assessment.json")]
        checksums = {}
        for line in package.read(root + "SHA256SUMS").decode().splitlines():
            digest, name = line.split(maxsplit=1)
            checksums[name.removeprefix("./")] = digest

        def sealed(name):
            raw = package.read(root + name)
            assert hashlib.sha256(raw).hexdigest() == checksums[name]
            return raw

        assert sealed("source-revision.txt").decode().strip() == SHA
        assert sealed("source-tree.txt").decode().strip() == TREE
        assert json.loads(sealed("application-release-assessment.json"))["technical_qualification"] == "PASS"
        images = json.loads(sealed("images.json"))
        assert set(images) == set(COMPONENTS)
        return images


def checked_json(data, digest):
    assert re.fullmatch(r"sha256:[0-9a-f]{64}", digest)
    assert "sha256:" + hashlib.sha256(data).hexdigest() == digest
    return json.loads(data)


def main(folder):
    evidence = folder / "evidence"
    evidence.mkdir()
    images = qualification(folder / "qualification.zip")
    username, password = os.environ["GITHUB_ACTOR"], os.environ.pop("GH_TOKEN")
    basic = base64.b64encode(f"{username}:{password}".encode()).decode()
    registry = {}
    for service, component in sorted(COMPONENTS.items()):
        package = "ooo-vector/diplom/candidates/" + component
        query = urllib.parse.urlencode({"service": "ghcr.io", "scope": f"repository:{package}:pull"})
        _, response = fetch(f"https://ghcr.io/token?{query}", {"Authorization": "Basic "+basic})
        auth = {"Authorization": "Bearer " + json.loads(response)["token"], "Accept": f"{OCI}, {DOCKER}"}
        root = f"https://ghcr.io/v2/{package}/"
        headers, body = fetch(root + "manifests/" + TAG, auth)
        digest = headers["Docker-Content-Digest"]
        manifest = checked_json(body, digest)
        assert manifest["mediaType"] in {OCI, DOCKER}
        _, pinned = fetch(root + "manifests/" + digest, auth)
        assert pinned == body
        config_id = manifest["config"]["digest"]
        assert config_id == images[service]["config_id"]
        _, raw_config = fetch(root + "blobs/" + config_id, auth, blob=True)
        config = checked_json(raw_config, config_id)
        assert len(raw_config) == manifest["config"]["size"]
        assert (config["os"], config["architecture"]) == ("linux", "amd64")
        assert config["rootfs"]["diff_ids"] == images[service]["diff_ids"]
        ref = f"ghcr.io/{package}@{digest}"
        print(f"::add-mask::{digest}", flush=True)
        output = evidence / service
        output.mkdir()
        (output / "platform-manifest.json").write_bytes(pinned)
        (output / "registry-config.json").write_bytes(raw_config)
        registry[service] = {"reference": ref, "registry_manifest_digest": digest,
                             "platform_manifest_digest": digest, "config_id": config_id}
    ordered = "".join(f"{s} {v['platform_manifest_digest']}\n" for s, v in registry.items())
    assert hashlib.sha256(ordered.encode()).hexdigest() == COMMITMENT
    assert shutil.disk_usage(folder).free >= 10 * 1024**3
    summary = {}
    with tempfile.TemporaryDirectory(dir=folder) as temp:
        scratch = Path(temp)
        (scratch / "cache").mkdir()
        credentials = scratch / "docker"
        credentials.mkdir(mode=0o700)
        docker = ("docker", "--config", str(credentials))
        run(*docker, "login", "ghcr.io", "-u", username, "--password-stdin",
            data=password.encode(), label="Read-only registry login")
        del password, basic
        trivy = (*docker,"run","--rm","--user",f"{os.getuid()}:{os.getgid()}",
                 "-v",f"{scratch}:/scratch","-v",f"{evidence}:/out",
                 "ghcr.io/aquasecurity/trivy:0.74.0","--cache-dir","/scratch/cache")
        for service, image in registry.items():
            ref, cfg = image["reference"], image["config_id"]
            output = evidence / service
            run(*docker,"pull","--platform=linux/amd64",ref,label=f"{service} pull")
            [native] = json.loads(run(*docker,"image","inspect",ref,label=f"{service} inspect"))
            assert native["Os"] == "linux" and native["Architecture"] == "amd64"
            assert ref in native["RepoDigests"] and native["RootFS"]["Layers"] == images[service]["diff_ids"]
            assert native["Id"] == cfg or (native["Id"] == image["platform_manifest_digest"]
                                          and native["Descriptor"]["digest"] == native["Id"])
            keys = ("Id", "Os", "Architecture", "RootFS", "RepoDigests", "Descriptor")
            (output/"native-inspect.json").write_text(json.dumps({key:native.get(key) for key in keys}))
            archive = scratch/"image.tar"
            run(*docker,"image","save","--output",str(archive),ref,label=f"{service} archive")
            with archive.open("rb") as stream:
                (output/"archive.sha256").write_text(hashlib.file_digest(stream,"sha256").hexdigest()+"  image.tar\n")
            run(*trivy,"image","--input","/scratch/image.tar","--scanners","vuln","--list-all-pkgs",
                "--ignorefile","/dev/null","--timeout","10m","--format","json","--output",f"/out/{service}/trivy.json",
                label=f"{service} Trivy")
            run(*trivy,"image","--input","/scratch/image.tar","--timeout","10m","--format","cyclonedx",
                "--output",f"/out/{service}/sbom.cdx.json",label=f"{service} SBOM")
            (output/"trivy-version.json").write_bytes(run(*trivy,"version","--format","json",label="Trivy version"))
            summary[service] = assess_scan(output,images[service])
            archive.unlink()
            print(f"{service}: fresh raw assessment {summary[service]['counts']}", flush=True)
    complete = not any(item["blockers"] for item in summary.values())
    result = {"source_revision":SHA,"source_tree":TREE,"run":"50384066983","attempt":2,
              "approval_manifest_sha256":APPROVAL,"images":registry,"scans":summary,
              "independent_verification_complete":complete,"deployment_authorized":False}
    (evidence/"independent-verification.json").write_text(json.dumps(result,indent=2)+"\n")
    return 0 if complete else 1


if __name__ == "__main__":
    raise SystemExit(main(Path(sys.argv[1])))

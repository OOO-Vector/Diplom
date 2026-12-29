"""Inspect exact component archives and relate them to a qualified Wolfi image."""

import hashlib
import io
import json
from pathlib import Path
import subprocess
import sys
import tarfile
from tempfile import TemporaryDirectory

from apk_snapshot import LOCK, REPOSITORY, download, gzip_member, identity, require, verified_apk, verify_index

COMPONENTS = {
    "busybox": "usr/bin/busybox",
    "ncurses": "usr/bin/infocmp",
    "libuuid": "usr/lib/libuuid.so.1.3.0",
    "sqlite-libs": "usr/lib/libsqlite3.so.3.55.0",
}
BUSYBOX_COMMIT = "fc71374dfccd46448c62947269a35f1420d7ee28"
BUSYBOX_SOURCE = f"https://raw.githubusercontent.com/vda-linux/busybox_mirror/{BUSYBOX_COMMIT}/util-linux/nsenter.c"


def main(evidence, output):
    indices = evidence / "apk-snapshot" / "x86_64"
    records = {(row["P"], row["V"]): row for row in verify_index((indices / "APKINDEX.tar.gz").read_bytes())}
    runtime = json.loads((evidence / "runtime.json").read_bytes())
    scan = json.loads((evidence / "trivy.json").read_bytes())
    image, = json.loads((evidence / "image-inspect.json").read_bytes())
    require(image["Id"] == runtime["configDigest"] == scan["Metadata"]["ImageID"]
            and image["RootFS"]["Layers"] == scan["Metadata"]["DiffIDs"], "Evidence refers to different images")
    packages = next(target["Packages"] for target in scan["Results"] if target["Class"] == "os-pkgs")
    inventory = {package["Name"]: package for package in packages}
    output.mkdir(parents=True, exist_ok=True)
    findings = {}
    with TemporaryDirectory() as work:
        for name, binary_path in COMPONENTS.items():
            spec = LOCK[name]
            row = records[name, spec["version"]]
            installed = inventory[name]
            require(identity(row["C"]) == spec["identity"] and row["o"] == spec["origin"]
                    and installed["Digest"] == f'sha1:{spec["identity"]}'
                    and installed["Version"] == spec["version"], f"Unexpected installed identity for {name}")
            filename = f'{name}-{spec["version"]}.apk'
            path = indices / filename
            data = path.read_bytes() if path.is_file() else download(f"{REPOSITORY}/{filename}", 24 * 1024 * 1024)
            archive_hash = hashlib.sha256(data).hexdigest()
            meta, control = verified_apk(data, {"archiveSha256": archive_hash, **spec})
            require(meta["commit"] == row["c"] and meta["origin"] == spec["origin"], f"Provenance differs for {name}")
            first, payload = gzip_member(data)
            if first != control:
                _, payload = gzip_member(payload)
            with tarfile.open(fileobj=io.BytesIO(payload), mode="r:gz") as archive:
                binary = archive.extractfile(binary_path).read()
            binary_file = Path(work) / name
            binary_file.write_bytes(binary)
            elf = subprocess.check_output(["readelf", "--wide", "-h", "-d", str(binary_file)])
            (output / f"{name}.readelf.txt").write_bytes(elf)
            findings[name] = {"version": spec["version"], "origin": spec["origin"],
                              "archiveSha256": archive_hash, "binaryPath": binary_path,
                              "binarySha256": hashlib.sha256(binary).hexdigest()}
            if name == "busybox":
                with tarfile.open(fileobj=io.BytesIO(control), mode="r:") as archive:
                    recipe = archive.extractfile(".melange.yaml").read()
                require(BUSYBOX_COMMIT.encode() in recipe and b"join-cgroup" not in binary,
                        "Unexpected BusyBox source or binary")
                source = download(BUSYBOX_SOURCE, 1024 * 1024)
                require(b"nsenter_main" in source and b"join-cgroup" not in source and b"cgroup.procs" not in source,
                        "Unexpected BusyBox nsenter source")
                (output / "busybox-nsenter.c").write_bytes(source)
                findings[name].update(source=BUSYBOX_SOURCE, sourceSha256=hashlib.sha256(source).hexdigest())
    result = {"configDigest": image["Id"], "components": findings,
              "filesystemProbe": runtime["runtimeArtifacts"], "servingProcessMaps": runtime["servingProcessMaps"],
              "sqliteProbeLinkage": runtime["embeddedNli"]["probeSqliteLinkage"]}
    (output / "components.json").write_text(json.dumps(result, indent=2) + "\n")


if __name__ == "__main__":
    main(Path(sys.argv[1]), Path(sys.argv[2]))

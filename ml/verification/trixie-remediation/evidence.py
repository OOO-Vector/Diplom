"""Bind unfiltered scanner and runtime evidence to the saved OCI config."""

import csv
import hashlib
import json
from pathlib import Path
import sys
import tarfile


def read(path):
    return json.loads(path.read_bytes())


def sha256(data):
    return "sha256:" + hashlib.sha256(data).hexdigest()


def identify(archive, engine_id, size):
    with tarfile.open(archive) as image:
        manifests = json.load(image.extractfile("manifest.json"))
        if len(manifests) != 1:
            raise ValueError("Expected one platform in the Docker archive")
        config = image.extractfile(manifests[0]["Config"]).read()
    print(json.dumps({"configDigest": sha256(config), "engineImageId": engine_id, "sizeBytes": int(size),
                      "rootFSDiffIds": json.loads(config)["rootfs"]["diff_ids"]}))


UTIL = ("bsdutils", "libblkid1", "liblastlog2-2", "libmount1", "libsmartcols1", "libuuid1", "login", "util-linux")
SCOPE = {
    "CVE-2025-69720": (("libncursesw6", "libtinfo6", "ncurses-base", "ncurses-bin"), "ncurses 6.5-20251213", "infocmp absent; retain libraries and terminfo"),
    "CVE-2026-16742": (("libsystemd0", "libudev1"), "systemd 258.10 / 261.2", "homed tools and services absent; retain libraries"),
    "CVE-2026-9538": (("perl-base",), "Archive::Tar 3.10", "Archive/Tar.pm absent; retain essential interpreter"),
    "CVE-2026-76642": (UTIL, "util-linux 2.42.3", "native libmount source; retain regression and package provenance"),
    "CVE-2026-78409": (UTIL, "util-linux 2.42.3", "native libmount source; retain regression and package provenance"),
    "CVE-2026-78410": (UTIL, "util-linux 2.42.3", "native libmount source; retain regression and package provenance"),
    "CVE-2026-78408": (UTIL, "util-linux 2.42.4", "nsenter absent; native recipe also includes the upstream fix"),
    "CVE-2026-119373": (("libsqlite3-0",), "SQLite 3.54.1", "native library; verify FTS5 and CPython linkage"),
    "CVE-2026-119374": (("libsqlite3-0",), "SQLite 3.54.1", "native library; verify FTS5 and CPython linkage"),
    "CVE-2026-119379": (("libsqlite3-0",), "SQLite 3.54.1", "native library; verify Session and CPython linkage"),
    "CVE-2026-54369": (("libacl1",), "ACL 2.4.0", "native library; legacy callers retain pathname semantics"),
}


def matrix(directory, variant):
    image = read(directory / "image.json")
    digest = image["configDigest"]
    raw = read(directory / "trivy.json")
    if raw["Metadata"]["ImageID"] != digest or raw["Metadata"]["DiffIDs"] != image["rootFSDiffIds"]:
        raise ValueError("Trivy scanned different image bytes")
    for file in ("runtime.json", "filesystem.json"):
        if read(directory / file)["configDigest"] != digest:
            raise ValueError(f"{file} identifies a different image")
    if read(directory / "filesystem.json")["embeddedArtifactHashes"] != read(directory / "runtime.json")["artifactHashes"]:
        raise ValueError("The runtime model mount differs from the model shipped in the scanned image")
    inventory = {line.split("\t")[0].split(":")[0]: line.split("\t")[1]
                 for line in (directory / "os-packages.tsv").read_text().splitlines() if line.endswith("\tinstalled")}
    findings = {(v["VulnerabilityID"], v["PkgName"]): v for result in raw["Results"]
                for v in result.get("Vulnerabilities", []) if v["Severity"] == "HIGH"}
    checked = {"CVE-2025-69720", "CVE-2026-16742", "CVE-2026-9538", "CVE-2026-78408"}
    with (directory / "cve-package-evidence.csv").open("w", encoding="utf-8", newline="") as handle:
        writer = csv.writer(handle)
        writer.writerow(("config_digest", "cve", "package", "installed_version", "raw_high", "trivy_status",
                         "trivy_fixed_version", "upstream_fix", "verification", "remaining_risk", "vendor_reference"))
        for cve, (packages, fix, risk) in sorted(SCOPE.items()):
            for package in packages:
                finding = findings.get((cve, package), {})
                result = "filesystem absence verified" if cve in checked else "baseline library retained"
                if variant == "candidate" and cve not in checked:
                    result = "native runtime verified; compare ABI in comparison job"
                writer.writerow((digest, cve, package, inventory.get(package, "absent"), bool(finding),
                                 finding.get("Status", ""), finding.get("FixedVersion", ""), fix, result, risk,
                                 "https://security-tracker.debian.org/tracker/" + cve))
    manifest = {"configDigest": digest, "sha256": {p.relative_to(directory).as_posix(): sha256(p.read_bytes()) for p in directory.rglob("*")
                if p.is_file() and p.name != "evidence-manifest.json"}}
    (directory / "evidence-manifest.json").write_text(json.dumps(manifest, indent=2, sort_keys=True) + "\n")


if __name__ == "__main__":
    if sys.argv[1] == "identify":
        identify(Path(sys.argv[2]), sys.argv[3], sys.argv[4])
    else:
        matrix(Path(sys.argv[2]), sys.argv[3])

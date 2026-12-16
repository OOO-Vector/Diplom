"""Fail the Wolfi CI job on missing evidence, mixed images or a blocked scan."""

from collections import Counter
import json
from pathlib import Path
import sys
import xml.etree.ElementTree as ET


def require(condition, message):
    if not condition:
        raise ValueError(message)


def main(reports):
    def load(name):
        return json.loads((reports / f"{name}.json").read_bytes())

    image, = load("image-inspect")
    container, = load("container-inspect")
    runtime = load("runtime")
    raw = load("trivy")
    provenance = load("runtime-build")
    image_id = image["Id"]
    require(image["Os"] == "linux" and image["Architecture"] == "amd64" and image["Size"] > 0,
            "Expected a linux/amd64 image with a measured size")
    require(image["Config"]["User"] == "10001:10001", "Unexpected default image user")
    require(image_id == container["Image"] == runtime["configDigest"] == raw["Metadata"]["ImageID"]
            == provenance["containerimage.config.digest"], "Evidence refers to different images")
    require(image["RootFS"]["Layers"] == raw["Metadata"]["DiffIDs"], "Scan layer inventory differs from the runtime")
    require(provenance.get("buildx.build.provenance"), "Missing Buildx provenance")
    controls = container["HostConfig"]
    require(controls["NetworkMode"] == "none" and controls["ReadonlyRootfs"]
            and controls["CapDrop"] == ["ALL"] and controls["SecurityOpt"] == ["no-new-privileges:true"]
            and controls["Tmpfs"] == {"/tmp": "rw,noexec,nosuid,nodev,size=64m"}
            and all(mount["Type"] == "tmpfs" and mount["Destination"] == "/tmp"
                    for mount in container["Mounts"]), "Unexpected runtime controls or bind mounts")
    shutdown = load("shutdown")
    require(not shutdown["Running"] and not shutdown["OOMKilled"] and not shutdown["Error"]
            and shutdown["ExitCode"] in (0, 143), "Runtime failed to shut down gracefully")
    require(runtime["embeddedNli"]["files"] == 7, "Missing verification of the full NLI cache")
    usage = runtime["diskUsage"]
    require(usage["/cache/huggingface"]["files"] == 7 and usage["/cache/huggingface"]["bytes"] > 0,
            "Missing measured embedded NLI cache size")
    require(usage["/opt/venv"]["bytes"] > 0 and usage["/app/model"]["bytes"] > 0,
            "Missing measured Python environment or model size")
    require((reports / "image-history.txt").is_file() and
            (reports / "image-history.txt").stat().st_size > 0,
            "Missing per-layer image history")

    require(raw["Metadata"]["OS"]["Family"] == "wolfi", "Trivy did not identify Wolfi")
    targets = raw["Results"]
    for package_type in ("wolfi", "python-pkg"):
        require(any(target["Type"] == package_type and target.get("Packages") for target in targets),
                f"Missing Trivy package inventory for {package_type}")
    levels = ("CRITICAL", "HIGH", "MEDIUM", "LOW", "UNKNOWN")
    counts = Counter(v["Severity"] for target in targets for v in target.get("Vulnerabilities") or [])
    require(set(counts).issubset(levels), "Unexpected vulnerability severity")
    version = load("trivy-version")
    require(version["Version"] == "0.74.0" and version["VulnerabilityDB"]["UpdatedAt"]
            and version["VulnerabilityDB"]["DownloadedAt"], "Trivy version or database metadata missing")
    sbom = load("sbom.cdx")
    require(sbom["bomFormat"] == "CycloneDX" and sbom["specVersion"]
            and isinstance(sbom["components"], list) and sbom["components"], "Missing CycloneDX component data")
    apk_inventory = (reports / "apk-installed").read_text().splitlines()
    require(any(line.startswith("P:python-3.13-base") for line in apk_inventory)
            and any(line.startswith("o:") for line in apk_inventory), "Missing APK inventory and origins")
    tests = ET.parse(reports / "pytest.xml").findall("testsuite")
    require(tests and sum(int(suite.attrib["tests"]) - int(suite.attrib["skipped"])
                          for suite in tests) >= 24
            and all(suite.attrib["failures"] == suite.attrib["errors"] == "0" for suite in tests),
            "Missing or failing ML test suite")
    coverage = ET.parse(reports / "coverage.xml").getroot()
    require(float(coverage.attrib["line-rate"]) >= 0.70, "ML line coverage below 70%")
    print(json.dumps({"imageId": image_id, "bytes": image["Size"], "trivy": dict.fromkeys(levels, 0) | counts,
                      "sbomComponents": len(sbom["components"])}, indent=2))
    require(not (counts["CRITICAL"] or counts["HIGH"]), "Raw Trivy security gate failed")


if __name__ == "__main__":
    main(Path(sys.argv[1]))

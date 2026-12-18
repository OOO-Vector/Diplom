"""Summarize exact-image release qualification without authorizing deployment."""

from collections import Counter
from datetime import datetime
import json
from pathlib import Path
import re
import sys

from stack import EXTERNAL, LOCAL, read_json, write_json


SEVERITIES = ("CRITICAL", "HIGH", "MEDIUM", "LOW", "UNKNOWN")


def timestamp(value):
    return datetime.fromisoformat(value.replace("Z", "+00:00"))


def assess_scan(folder, image):
    report = read_json(folder / "trivy.json")
    scanner = read_json(folder / "trivy-version.json")
    sbom = read_json(folder / "sbom.cdx.json")
    metadata = report["Metadata"]
    assert metadata["ImageID"] == image["config_id"] and metadata["DiffIDs"] == image["diff_ids"], "Trivy identity mismatch"
    assert sbom["bomFormat"] == "CycloneDX" and sbom["components"], "Missing SBOM components"
    properties = sbom["metadata"]["component"]["properties"]
    assert [item["value"] for item in properties if item["name"] == "aquasecurity:trivy:ImageID"] == [image["config_id"]], "SBOM identity mismatch"
    layers = sorted(item["value"] for item in properties if item["name"] == "aquasecurity:trivy:DiffID")
    assert layers == sorted(image["diff_ids"]), "SBOM layer mismatch"
    database = scanner["VulnerabilityDB"]
    assert scanner["Version"] == "0.74.0" and database["DownloadedAt"], "Missing Trivy database metadata"
    assert timestamp(database["UpdatedAt"]) <= timestamp(report["CreatedAt"]) <= timestamp(database["NextUpdate"]), "Stale vulnerability database"
    archive = (folder / "archive.sha256").read_text().split()[0]
    assert re.fullmatch(r"[a-f0-9]{64}", archive), "Invalid image archive checksum"
    findings = [(target["Target"], row) for target in report.get("Results", [])
                for row in target.get("Vulnerabilities") or []]
    counts = Counter(row["Severity"] for _, row in findings)
    assert set(counts) <= set(SEVERITIES), "Unknown severity field"
    os_info = metadata.get("OS") or {}
    blockers = []
    if not os_info.get("Family") or not any(target.get("Class") == "os-pkgs" and target.get("Packages")
                                           for target in report.get("Results", [])):
        blockers.append("OS coverage could not be established")
    if os_info.get("EOSL"):
        blockers.append("Image OS is past end of support")
    if counts["CRITICAL"] or counts["HIGH"]:
        blockers.append(f'{counts["CRITICAL"]} Critical and {counts["HIGH"]} High findings')
    return {"archive_sha256": archive, "scanner": scanner, "sbom_components": len(sbom["components"]),
            "counts": dict.fromkeys(SEVERITIES, 0) | counts, "blockers": blockers,
            "critical_high": [{"target": target, **row} for target, row in findings
                              if row["Severity"] in {"CRITICAL", "HIGH"}]}


def collect(reports):
    images_path = reports / "images.json"
    images = read_json(images_path) if images_path.is_file() else {}
    results = {}
    blockers = []
    for service in sorted(LOCAL | EXTERNAL):
        image = images.get(service)
        try:
            assert image is not None, "Image identity unavailable"
            measured = assess_scan(reports / "scans" / service, image)
        except (OSError, KeyError, TypeError, ValueError, AssertionError) as error:
            measured = {"blockers": [str(error)], "counts": None}
        results[service] = {"image": image, **measured}
        blockers.extend(f"{service}: {reason}" for reason in measured["blockers"])
    integration = {}
    for step in ("builds", "backend-tests", "frontend-tests", "wolfi-qualification", "stack-verification", "scans",
                 "observability-inventory", "loki-binary"):
        path = reports / f"{step}.status"
        integration[step] = path.read_text().strip() if path.is_file() else "unverified"
        if integration[step] != "success":
            blockers.append(f"{step}: {integration[step]}")
    acceptable = not blockers
    local = [service for service, image in images.items() if image["build_source_revision"]]
    if any(not images[service].get("registry_manifest_references") for service in local):
        blockers.append("Locally built images lack verified registry manifest digests")
    return {"deployment_authorized": False, "public_release_gate": "NO-GO",
            "technical_qualification": "PASS" if acceptable else "BLOCKED",
            "source_revision": (reports / "source-revision.txt").read_text().strip(),
            "integration": integration, "images": results, "blockers": blockers}


def main(reports):
    report = collect(reports)
    write_json(reports / "final-release-assessment.json", report)
    print("# Final release qualification evidence\n")
    print(f"Source revision {report['source_revision']}. Technical qualification {report['technical_qualification']}.\n")
    print("| Service | Critical | High | Medium | Low | Unknown |")
    print("| --- | ---: | ---: | ---: | ---: | ---: |")
    for service, result in report["images"].items():
        counts = result["counts"]
        row = " | ".join(str(counts[level]) if counts is not None else "unverified" for level in SEVERITIES)
        print(f"| {service} | {row} |")
    print("\n| Service | Config ID | Registry manifest reference | Bytes |")
    print("| --- | --- | --- | ---: |")
    for service, result in report["images"].items():
        image = result["image"] or {}
        refs = ", ".join(image.get("registry_manifest_references") or []) or "unavailable"
        print(f"| {service} | {image.get('config_id', 'unavailable')} | {refs} | {image.get('bytes', 'unavailable')} |")
    print("\n## Verification")
    for name, status in report["integration"].items():
        print(f"- {name} auditable outcome {status}")
    print("\nEvidence files include backend and frontend coverage reports, Wolfi pytest and parity, "
          "stack/summary.txt, stack/backend-network-to-wolfi.json and stack/telemetry.json when their steps complete.")
    print("\n**Public Release Gate NO-GO. deployment_authorized=false.**")
    for blocker in report["blockers"]:
        print(f"- {blocker}")
    return int(report["technical_qualification"] != "PASS")


if __name__ == "__main__":
    raise SystemExit(main(Path(sys.argv[1])))

"""Evaluate only the four application images, without authorizing release."""

from pathlib import Path
import re
import sys

from report import SEVERITIES, assess_scan
from stack import LOCAL, read_json, write_json


REQUIRED_STEPS = ("backend-targeted", "backend-tests", "frontend-tests", "wolfi-qualification", "inventory",
                  "stack-verification", "scans")


def collect(folder):
    images_path = folder / "images.json"
    images = read_json(images_path) if images_path.is_file() else {}
    source = (folder / "source-revision.txt").read_text().strip()
    blockers = []
    if not re.fullmatch(r"[a-f0-9]{40}", source):
        blockers.append("Missing exact source commit")
    if set(images) != LOCAL:
        blockers.append("Expected exactly backend, edge, postgres and ml-inference")
    result = {}
    for service in sorted(LOCAL):
        image = images.get(service)
        try:
            assert image is not None, "Missing image identity"
            assert image["build_source_revision"] == source, "Build source revision differs"
            scan = assess_scan(folder / "scans" / service, image)
        except (OSError, KeyError, TypeError, ValueError, AssertionError) as error:
            scan = {"blockers": [str(error)], "counts": None}
        result[service] = {"image": image, **scan}
        blockers.extend(f"{service}: {reason}" for reason in scan["blockers"])

    integration = {}
    for step in REQUIRED_STEPS:
        status = folder / f"{step}.status"
        integration[step] = status.read_text().strip() if status.is_file() else "unverified"
        if integration[step] != "success":
            blockers.append(f"{step}: {integration[step]}")

    acceptance = [
        "Obtain explicit owner approval of the independent application release scope.",
        "Verify exact published platform manifests, signed provenance and post-pull raw security evidence.",
        "Complete isolated provider acceptance and read-only production topology and database preflight.",
    ]
    return {"scope": "application-only", "source_revision": source, "deployment_authorized": False,
            "application_release_gate": "NO-GO", "technical_qualification": "BLOCKED" if blockers else "PASS",
            "component_evidence": result, "integration": integration, "blockers": blockers,
            "release_acceptance_required": acceptance}


def main(folder):
    data = collect(folder)
    write_json(folder / "application-release-assessment.json", data)
    print("# Application-only qualification")
    print(f"\nSource `{data['source_revision']}`. Technical result **{data['technical_qualification']}**.\n")
    print("| Service | Critical | High | Medium | Low | Unknown |\n|---|---:|---:|---:|---:|---:|")
    for service, evidence in data["component_evidence"].items():
        counts = evidence["counts"]
        row = " | ".join(str(counts[key]) if counts is not None else "unverified" for key in SEVERITIES)
        print(f"| {service} | {row} |")
    for reason in data["blockers"] + data["release_acceptance_required"]:
        print(f"- {reason}")
    print("\n**Application Release Gate NO-GO. deployment_authorized=false.**")
    return int(data["technical_qualification"] != "PASS")


if __name__ == "__main__":
    raise SystemExit(main(Path(sys.argv[1])))

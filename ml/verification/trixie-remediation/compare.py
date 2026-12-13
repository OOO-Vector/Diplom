"""Summarize raw Trivy reports or compare responses from the same offline fixtures."""

from collections import Counter
import json
from pathlib import Path
import sys

FOCUS = {
    "CVE-2026-76642", "CVE-2026-78409", "CVE-2026-78410", "CVE-2026-119373",
    "CVE-2026-119374", "CVE-2026-119379", "CVE-2026-54369",
}


def load(path):
    return json.loads(path.read_text(encoding="utf-8"))


def scan_summary(directory):
    report = load(directory / "trivy.json")
    image = load(directory / "image.json")
    packages = {}
    tracked_sources = {"util-linux", "sqlite3", "acl", "ncurses", "systemd", "perl", "python3.13"}
    for line in (directory / "os-packages.tsv").read_text(encoding="utf-8").splitlines():
        name, installed, source, source_version, status = line.split("\t")
        if status == "installed" and source in tracked_sources:
            packages[name] = {"installed": installed, "source": source, "sourceVersion": source_version}
    results = report.get("Results", [])
    findings = [(result, vulnerability) for result in results
                for vulnerability in (result.get("Vulnerabilities") or [])]
    counts = Counter(vulnerability["Severity"] for _, vulnerability in findings)
    return {
        "image": image,
        "os": report["Metadata"].get("OS"),
        "osTargets": [{"target": result["Target"], "type": result.get("Type"),
                       "inventoryRows": len(result.get("Packages", []))}
                      for result in results if result.get("Class") == "os-pkgs"],
        "counts": {level: counts[level] for level in ("CRITICAL", "HIGH", "MEDIUM", "LOW", "UNKNOWN")},
        "uniqueIds": sorted({vulnerability["VulnerabilityID"] for _, vulnerability in findings}),
        "uniqueHighIds": sorted({vulnerability["VulnerabilityID"] for _, vulnerability in findings
                                 if vulnerability["Severity"] == "HIGH"}),
        "trackedOsPackages": packages,
        "focusFindings": {cve: [{"package": v["PkgName"], "installed": v["InstalledVersion"],
                                  "fixed": v.get("FixedVersion"), "severity": v["Severity"], "target": result["Target"]}
                                 for result, v in findings if v["VulnerabilityID"] == cve]
                          for cve in sorted(FOCUS)},
    }


def compare(baseline, candidate):
    keys = ("readiness", "artifactHashes", "dependencies", "predictions", "health", "routeContract",
            "predictionFields", "rejectedInputs")
    equality = {key: baseline[key] == candidate[key] for key in keys}
    report = {"exactEquality": equality, "python": {"baseline": baseline["python"], "candidate": candidate["python"]},
              "predictions": {name: {"baseline": prediction["score"], "candidate": candidate["predictions"][name]["score"],
                                     "baselineClass": prediction["predictedClass"],
                                     "candidateClass": candidate["predictions"][name]["predictedClass"]}
                              for name, prediction in baseline["predictions"].items()}}
    print(json.dumps(report, indent=2, sort_keys=True))
    return 0 if all(equality.values()) else 1


if __name__ == "__main__":
    if sys.argv[1] == "--parity":
        raise SystemExit(compare(load(Path(sys.argv[2])), load(Path(sys.argv[3]))))
    print(json.dumps(scan_summary(Path(sys.argv[1])), indent=2, sort_keys=True))

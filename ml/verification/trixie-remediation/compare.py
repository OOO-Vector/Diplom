"""Summarize raw Trivy reports or compare responses from the same offline fixtures."""

from collections import Counter
import json
from pathlib import Path
import struct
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


def score_ulp_distance(before, after):
    assert 0.0 <= before <= 1.0 and 0.0 <= after <= 1.0
    before_bits = struct.unpack(">I", struct.pack(">f", before))[0]
    after_bits = struct.unpack(">I", struct.pack(">f", after))[0]
    return abs(before_bits - after_bits)


def compare(baseline, candidate, cross_os=False):
    keys = ("readiness", "artifactHashes", "dependencies", "health", "routeContract",
            "predictionFields", "rejectedInputs", "process", "mounts")
    if not cross_os:
        keys += ("servingProcessMaps", "python")
    embedded_nli = cross_os and candidate.get("embeddedNli")
    if embedded_nli:
        keys = tuple(key for key in keys if key != "mounts")
    equality = {key: baseline[key] == candidate[key] for key in keys}
    if embedded_nli:
        mounts = candidate["mounts"]
        equality["embeddedNli"] = set(mounts) == {"/", "/tmp"} and "ro" in mounts["/"] and "rw" in mounts["/tmp"]
    if cross_os:
        equality["python313"] = all(runtime["python"].split(".")[:2] == ["3", "13"]
                                   for runtime in (baseline, candidate))
    before_predictions, after_predictions = baseline["predictions"], candidate["predictions"]
    equality["predictionCases"] = before_predictions.keys() == after_predictions.keys() == {
        "contradiction", "matching", "unicode",
    }
    predictions = {}
    for name in sorted(before_predictions.keys() & after_predictions.keys()):
        before, after = dict(before_predictions[name]), dict(after_predictions[name])
        before_score, after_score = before.pop("score"), after.pop("score")
        predictions[name] = {
            "baselineScore": before_score, "candidateScore": after_score,
            "absoluteScoreDelta": abs(before_score - after_score),
            "scoreULPDistance": score_ulp_distance(before_score, after_score),
            "exactNonScoreFields": before == after,
        }
    extra_privileged = sorted(name for name, mode in candidate["suidOrSgid"].items()
                              if baseline["suidOrSgid"].get(name) != mode)
    report = {"baselineConfigDigest": baseline.get("configDigest"),
              "candidateConfigDigest": candidate.get("configDigest"), "exactEquality": equality, "maxScoreULP": 1,
              "newOrChangedPrivilegedExecutables": extra_privileged, "predictions": predictions}
    if cross_os:
        report["crossOsEvidence"] = {
            name: {key: runtime[key] for key in ("python", "servingProcessMaps")}
            for name, runtime in (("baseline", baseline), ("candidate", candidate))
        }
    print(json.dumps(report, indent=2, sort_keys=True))
    passed = all(equality.values()) and not extra_privileged and all(
        result["exactNonScoreFields"] and result["scoreULPDistance"] <= 1 for result in predictions.values()
    )
    return 0 if passed else 1


if __name__ == "__main__":
    if sys.argv[1] in ("--parity", "--cross-os-parity"):
        raise SystemExit(compare(load(Path(sys.argv[2])), load(Path(sys.argv[3])),
                                 cross_os=sys.argv[1] == "--cross-os-parity"))
    print(json.dumps(scan_summary(Path(sys.argv[1])), indent=2, sort_keys=True))

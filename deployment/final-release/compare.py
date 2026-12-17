"""Compare remediated images with the verified PR #109 baseline."""

from collections import Counter
from pathlib import Path
import sys

from report import SEVERITIES
from stack import read_json, write_json


BASELINE = Path("docs/security/public-release/evidence/final-release-triage")
CORE = ("backend", "edge", "postgres")
LOKI_CVE = "CVE-2026-33186"


def counts_text(counts):
    return "/".join(str(counts[level]) for level in SEVERITIES) if counts is not None else "unverified"


def compare(reports):
    baseline = read_json(BASELINE / "image-scans.json")
    assessment = read_json(reports / "final-release-assessment.json")
    before = {name: Counter() for name in (*CORE, "loki")}
    for finding in read_json(BASELINE / "cve-matrix.json")["findings"]:
        for item in finding["observations"]:
            if item["service"] in before:
                before[item["service"]][finding["id"]] += sum(item["targets"].values())
    outcomes = {}
    for name, old in sorted(baseline["images"].items()):
        new = assessment["images"][name]
        row = {"before": old["counts"], "after": new["counts"],
               "before_config_id": old["config_id"],
               "after_config_id": (new["image"] or {}).get("config_id"),
               "after_blockers": new["blockers"]}
        if name in before and new["counts"] is not None:
            raw = read_json(reports / "scans" / name / "trivy.json")
            current = Counter(record["VulnerabilityID"] for target in raw.get("Results", [])
                              for record in target.get("Vulnerabilities") or [])
            row["before_advisory_records"] = dict(sorted(before[name].items()))
            row["after_advisory_records"] = dict(sorted(current.items()))
        outcomes[name] = row

    core_passed = all(outcomes[name]["after"] is not None and not outcomes[name]["after_blockers"]
                      for name in CORE)
    loki = outcomes["loki"]
    loki_binary = (reports / "loki-binary.status").read_text().strip() == "success"
    loki_passed = (loki_binary and loki["after"] is not None and loki["after"]["CRITICAL"] == 0
                   and LOKI_CVE not in loki["after_advisory_records"])
    write_json(reports / "core-loki-before-after.json", {
        "baseline_source_revision": baseline["scanned_merge_ref"], "baseline_artifact": 17159006219,
        "candidate_source_revision": assessment["source_revision"], "images": outcomes,
        "core_scan_target_met": core_passed, "loki_critical_target_met": loki_passed,
        "deployment_authorized": False,
    })
    print("\n## Core and Loki remediation comparison\n")
    print("Counts are Critical / High / Medium / Low / Unknown.\n")
    print("| Service | Baseline | Candidate |")
    print("| --- | --- | --- |")
    for name, row in outcomes.items():
        print(f"| {name} | {counts_text(row['before'])} | {counts_text(row['after'])} |")
    print(f"\nCore scan target met: {core_passed}. Loki Critical target met: {loki_passed}.")
    print("Full findings and image IDs are retained in the evidence. deployment_authorized=false.")
    return int(not (core_passed and loki_passed))


if __name__ == "__main__":
    raise SystemExit(compare(Path(sys.argv[1])))

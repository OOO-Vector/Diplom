"""Fail closed before publication; keep unfiltered Trivy reports as release evidence."""
import json
import sys
from pathlib import Path


def check(directory):
    blocked = False
    for component in ("backend", "frontend", "postgres", "ml-inference"):
        report = json.loads((directory / f"{component}.json").read_text(encoding="utf-8"))
        if not report.get("Results") or not report.get("Metadata", {}).get("ImageID"):
            raise ValueError(f"Incomplete image scan: {component}")
        findings = [v for result in report["Results"] for v in result.get("Vulnerabilities", [])]
        counts = {severity: sum(v["Severity"] == severity for v in findings)
                  for severity in ("CRITICAL", "HIGH", "MEDIUM", "LOW", "UNKNOWN")}
        print(f"{component}: {counts}")
        blocked |= counts["CRITICAL"] > 0 or counts["HIGH"] > 0
    return 1 if blocked else 0


if __name__ == "__main__":
    sys.exit(check(Path(sys.argv[1])))

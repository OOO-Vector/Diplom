"""Summarize downloaded CI XML without copying logs, credentials or payloads.

Run from the repository root with an extracted artifact and output JSON path.
Classification is deliberately 'integration' versus 'other JVM', not unit-only.
"""
import hashlib
import json
from pathlib import Path
import sys
import xml.etree.ElementTree as ET


def summarize(artifact, repo):
    rows = []
    for suite in ("test", "schemaTest", "securitySpike"):
        files = sorted((artifact / "test-results" / suite).glob("TEST-*.xml"))
        if not files:
            raise ValueError(f"Missing JUnit suite: {suite}")
        for path in files:
            root = ET.parse(path).getroot()
            name = root.attrib["name"]
            category = suite
            if suite == "test":
                source = repo / "backend/src/test/java" / Path(*name.split(".")).with_suffix(".java")
                content = source.read_text(encoding="utf-8")
                bases = ("ProjectApiTestSupport", "AuthApiTestSupport", "PostgresTestSupport")
                category = "postgres_integration" if any("extends " + b in content for b in bases) else "other_jvm"
            rows.append({"suite": suite, "class": name, "category": category,
                         **{key: int(root.get(key, 0)) for key in ("tests", "failures", "errors", "skipped")},
                         "xml_sha256": hashlib.sha256(path.read_bytes()).hexdigest()})
    totals = {}
    for row in rows:
        counts = totals.setdefault(row["category"], dict.fromkeys(("tests", "failures", "errors", "skipped"), 0))
        for key in counts:
            counts[key] += row[key]
    coverage_file = artifact / "reports/jacoco/test/jacocoTestReport.xml"
    root = ET.parse(coverage_file).getroot()
    def line_counter(element):
        counter = next(c for c in element.findall("counter") if c.get("type") == "LINE")
        return int(counter.get("covered")), int(counter.get("missed"))
    scopes = {"whole_backend": line_counter(root)}
    modules = ("core", "operations", "planning", "github", "memory", "ai", "analytics")
    covered = missed = 0
    for package in root.findall("package"):
        if any(package.get("name") == "com/teamai/orchestrator/" + m or
               package.get("name").startswith("com/teamai/orchestrator/" + m + "/") for m in modules):
            c, m = line_counter(package)
            covered += c
            missed += m
    scopes["business_modules"] = covered, missed
    return {"method": "JUnit counters; test source inheritance classification; JaCoCo LINE counters. No unit-only attribution.",
            "totals_by_category": totals, "total_tests": sum(r["tests"] for r in rows),
            "coverage": {k: {"covered": c, "missed": m, "total": c+m, "percent": round(100*c/(c+m), 2)} for k, (c, m) in scopes.items()},
            "jacoco_xml_sha256": hashlib.sha256(coverage_file.read_bytes()).hexdigest(), "classes": rows}


if __name__ == "__main__":
    result = summarize(Path(sys.argv[1]), Path.cwd())
    Path(sys.argv[2]).write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({k: v for k, v in result.items() if k != "classes"}, indent=2))

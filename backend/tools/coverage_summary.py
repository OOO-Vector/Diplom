"""Report JaCoCo executable-line counters using explicit package and source scopes."""
import argparse
from pathlib import Path
import xml.etree.ElementTree as ET

ROOT = "com/teamai/orchestrator/"
BUSINESS = ("ai", "analytics", "core", "github", "memory", "operations", "planning")
AUDIT_COUNTERS = ("LINE", "BRANCH", "METHOD", "INSTRUCTION")


def coverage_count(entry, counter_type):
    counter = next((node for node in entry.findall("counter") if node.get("type") == counter_type), None)
    if counter is None:
        return 0, 0
    return int(counter.attrib["covered"]), int(counter.attrib["missed"])


def counts(entries, counter_type="LINE"):
    total = [0, 0]
    for entry in entries:
        for index, value in enumerate(coverage_count(entry, counter_type)):
            total[index] += value
    return total


def business_module(package):
    return package.attrib["name"].removeprefix(ROOT).split("/")[0]


def audit(report):
    packages = report.findall("package")
    business = [package for package in packages if business_module(package) in BUSINESS]
    audit_scopes = {
        "Business modules": business,
        "Whole backend": [report],
        **{module.title(): [package for package in business if business_module(package) == module]
           for module in BUSINESS},
    }

    def format_count(entries, counter_type):
        covered, missed = counts(entries, counter_type)
        total = covered + missed
        return f"{covered}/{total} ({100 * covered / total:.2f}%)" if total else "N/A"

    print("| Scope | Lines | Branches | Methods | Instructions |")
    print("| --- | ---: | ---: | ---: | ---: |")
    for scope, entries in audit_scopes.items():
        cells = " | ".join(format_count(entries, counter) for counter in AUDIT_COUNTERS)
        print(f"| {scope} | {cells} |")

    ranked = sorted(
        ((coverage_count(cls, "LINE")[1], cls.attrib["name"]) for package in business for cls in package.findall("class")),
        key=lambda item: (-item[0], item[1]),
    )
    print("\n| Production class | Missed executable lines |")
    print("| --- | ---: |")
    for missed, name in ranked[:15]:
        print(f"| `{name.removeprefix(ROOT).replace('/', '.')}` | {missed} |")


def scopes(report):
    packages = report.findall("package")
    for title, entries in {
        "Whole backend": [report],
        "Business modules (80% gate)": [p for p in packages if business_module(p) in BUSINESS],
        **{module.title(): [p for p in packages if p.attrib["name"] == ROOT + module
                            or p.attrib["name"].startswith(ROOT + module + "/")] for module in BUSINESS},
        "Infrastructure security": [p for p in packages if p.attrib["name"] == ROOT + "infrastructure/security"],
    }.items():
        yield title, counts(entries)

    sources = [file for package in packages for file in package.findall("sourcefile")]
    focused = {
        "Context Engine": {"ContextEngine.java"},
        "Conflict detection and ADR freshness": {"ConflictCheckHandler.java", "ConflictExplanations.java",
                                                 "ConflictRecords.java", "AdrReviews.java", "FrozenConflictInference.java"},
        "Assistant": {"AssistantRateLimit.java", "AssistantScenario.java", "ChatController.java", "PrivateChats.java",
                      "ChatAnswerHandler.java", "ChatRecords.java", "ContextEngine.java", "GenerativeMemory.java"},
        "New telemetry and scrape security": {"MetricsSecurity.java", "RequestTelemetry.java", "OperationTelemetry.java"},
    }
    for title, names in focused.items():
        yield title, counts(file for file in sources if file.attrib["name"] in names)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--unit-audit", action="store_true", help="Print all four audit counters and largest gaps.")
    parser.add_argument("report", type=Path)
    args = parser.parse_args()
    report = ET.parse(args.report).getroot()
    if args.unit_audit:
        audit(report)
        raise SystemExit(0)
    print("| Scope | Covered lines | Total lines | Coverage |")
    print("| --- | ---: | ---: | ---: |")
    for scope, (covered, missed) in scopes(report):
        total = covered + missed
        percent = f"{100 * covered / total:.2f}%" if total else "Unavailable"
        print(f"| {scope} | {covered} | {total} | {percent} |")

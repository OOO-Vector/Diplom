"""Report JaCoCo executable-line counters using explicit package and source scopes."""
import argparse
from pathlib import Path
import xml.etree.ElementTree as ET

ROOT = "com/teamai/orchestrator/"
BUSINESS = ("ai", "analytics", "core", "github", "memory", "operations", "planning")


def line_count(entry):
    counter = next((node for node in entry.findall("counter") if node.get("type") == "LINE"), None)
    if counter is None:
        return 0, 0
    return int(counter.attrib["covered"]), int(counter.attrib["missed"])


def counts(entries):
    total = [0, 0]
    for entry in entries:
        for index, value in enumerate(line_count(entry)):
            total[index] += value
    return total


def scopes(report):
    packages = report.findall("package")
    for title, entries in {
        "Whole backend": [report],
        "Business modules (80% gate)": [p for p in packages if p.attrib["name"].removeprefix(ROOT).split("/")[0] in BUSINESS],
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
    parser.add_argument("report", type=Path)
    args = parser.parse_args()
    print("| Scope | Covered lines | Total lines | Coverage |")
    print("| --- | ---: | ---: | ---: |")
    for scope, (covered, missed) in scopes(ET.parse(args.report).getroot()):
        total = covered + missed
        percent = f"{100 * covered / total:.2f}%" if total else "Unavailable"
        print(f"| {scope} | {covered} | {total} | {percent} |")

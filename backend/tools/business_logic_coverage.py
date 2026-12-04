"""Reproduce the separate business-responsibility denominator from JaCoCo XML."""
import argparse
import csv
from pathlib import Path
import xml.etree.ElementTree as ET

from coverage_summary import AUDIT_COUNTERS, ROOT, counts

TOOLS = Path(__file__).resolve().parent
SOURCE = TOOLS.parent / "src/main/java" / ROOT


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report", type=Path)
    args = parser.parse_args()
    with (TOOLS / "business_logic_scope.tsv").open(encoding="utf-8") as file:
        rows = list(csv.DictReader(file, delimiter="\t"))
    scope = {row["source"]: row for row in rows}
    sources = {path.relative_to(SOURCE).as_posix() for path in SOURCE.rglob("*.java")}
    if len(scope) != len(rows) or set(scope) != sources:
        raise SystemExit(f"Scope inventory differs from source tree: {sorted(set(scope) ^ sources)}")
    if any(row["decision"] not in {"include", "exclude"} or not row["responsibility"] for row in rows):
        raise SystemExit("Every source needs an explicit scope decision and rationale")

    report = ET.parse(args.report).getroot()
    files = {
        package.attrib["name"].removeprefix(ROOT.rstrip("/")).lstrip("/") + "/" + source.attrib["name"]:
        source for package in report.findall("package") for source in package.findall("sourcefile")
    }
    files = {path.lstrip("/"): source for path, source in files.items()}
    if unknown := set(files) - sources:
        raise SystemExit(f"Report includes unknown source files: {sorted(unknown)}")
    selected = [source for path, source in files.items() if scope[path]["decision"] == "include"]
    if not selected:
        raise SystemExit("No selected source files recorded in the report")
    print("| Counter | Covered | Total | Coverage |")
    print("| --- | ---: | ---: | ---: |")
    for counter in AUDIT_COUNTERS:
        covered, missed = counts(selected, counter)
        total = covered + missed
        percentage = f"{100 * covered / total:.2f}%" if total else "N/A"
        print(f"| {counter} | {covered} | {total} | {percentage} |")


if __name__ == "__main__":
    main()

"""Validate the released CSVs and optionally export a blind test review sheet."""

import argparse
from collections import Counter, defaultdict
import csv
from pathlib import Path
import re
import sys
import unicodedata

sys.dont_write_bytecode = True
from generate_dataset import ADR_URLS, CATEGORIES, DIRECTORY, FIELDS, SPLIT_COUNTS, scenario_cards

MODEL_INPUTS = ("decision_a", "decision_b", "project_context")
REVIEW_FIELDS = ("id", *MODEL_INPUTS, "review_label", "review_notes")
EXPECTED_GROUPS = {"train": 28, "validation": 7, "test": 7}
VALID_SOURCES = {"manual_specification", "llm_synthetic"} | {
    "github_adr_adaptation:" + url for url in ADR_URLS.values()
}


def normalize(value):
    value = unicodedata.normalize("NFKC", value).casefold()
    return " ".join(re.findall(r"\w+", value))


def read_rows(path):
    with path.open(encoding="utf-8", newline="") as stream:
        reader = csv.DictReader(stream, strict=True)
        if tuple(reader.fieldnames or ()) != FIELDS:
            raise ValueError(f"{path.name}: header must be {', '.join(FIELDS)}")
        for row in reader:
            if None in row or any(not value or value != value.strip() for value in row.values()):
                raise ValueError(f"{path.name}:{reader.line_num}: missing, extra or untrimmed field")
            yield reader.line_num, row


def validate(directory):
    known_groups = {key: category for category, key, *_ in scenario_cards()}
    ids = set()
    exact_pairs = set()
    group_splits = {}
    reports = {}
    test_rows = []
    for split, expected_size in SPLIT_COUNTS.items():
        labels = Counter()
        categories = defaultdict(Counter)
        groups = defaultdict(Counter)
        sources = Counter()
        for line, row in read_rows(directory / f"{split}.csv"):
            location = f"{split}.csv:{line}"

            def require(condition, message):
                if not condition:
                    raise ValueError(f"{location}: {message}")

            identifier, label, group, category, source = (
                row[field] for field in ("id", "label", "group_id", "conflict_type", "source")
            )
            require(re.fullmatch(r"[0-9a-f]{24}", identifier), "invalid ID")
            require(identifier not in ids, "duplicate ID")
            require(label in {"0", "1"}, "label must be 0 or 1")
            require(category in CATEGORIES, "unrecognized conflict_type")
            require(known_groups.get(group) == category, "unknown group or inconsistent category")
            require(source in VALID_SOURCES, "unrecognized source")
            if source.startswith("github_adr_adaptation:"):
                require(source.removeprefix("github_adr_adaptation:") == ADR_URLS.get(group),
                        "ADR source does not match the family")
            require(group_splits.setdefault(group, split) == split, "group appears in multiple splits")
            decision_a, decision_b, context = (normalize(row[field]) for field in MODEL_INPUTS)
            require(all((decision_a, decision_b, context)), "empty normalized input")
            require(decision_a != decision_b, "identical decisions")
            pair = tuple(sorted((decision_a, decision_b)))
            require(pair not in exact_pairs, "duplicate normalized decision pair, including reversed order")
            exact_pairs.add(pair)
            ids.add(identifier)
            labels[label] += 1
            categories[category][label] += 1
            groups[group][label] += 1
            sources[source] += 1
            if split == "test":
                test_rows.append(row)

        expected_labels = Counter({"0": expected_size // 2, "1": expected_size // 2})
        if labels != expected_labels:
            raise ValueError(f"{split}: expected {dict(expected_labels)}, found {dict(labels)}")
        if set(categories) != set(CATEGORIES) or len(groups) != EXPECTED_GROUPS[split]:
            raise ValueError(f"{split}: incomplete category or group coverage")
        for group, counts in groups.items():
            if counts["0"] != counts["1"]:
                raise ValueError(f"{split}: unbalanced group {group}")
        reports[split] = labels, categories, groups, sources

    return reports, test_rows


def export_review(path, rows):
    with path.open("x", encoding="utf-8", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=REVIEW_FIELDS)
        writer.writeheader()
        for row in rows:
            writer.writerow({field: row[field] for field in ("id", *MODEL_INPUTS)})


def check_review(path, test_rows):
    expected = {row["id"]: row for row in test_rows}
    reviewed = set()
    disagreements = []
    with path.open(encoding="utf-8-sig", newline="") as stream:
        reader = csv.DictReader(stream, strict=True)
        if tuple(reader.fieldnames or ()) != REVIEW_FIELDS:
            raise ValueError("Unexpected review sheet header")
        for row in reader:
            if None in row or None in row.values():
                raise ValueError(f"Malformed review row at line {reader.line_num}")
            identifier = row["id"]
            if identifier not in expected or identifier in reviewed:
                raise ValueError(f"Unknown or duplicate review ID: {identifier}")
            original = expected[identifier]
            if any(row[field] != original[field] for field in MODEL_INPUTS):
                raise ValueError(f"Edited review inputs for {identifier}")
            if row["review_label"] not in {"0", "1", "ambiguous"}:
                raise ValueError(f"Missing or invalid review label for {identifier}")
            if row["review_label"] != original["label"]:
                disagreements.append(identifier)
            reviewed.add(identifier)
    if len(reviewed) != len(expected):
        raise ValueError(f"Review covers {len(reviewed)} of {len(expected)} test rows")
    if disagreements:
        raise ValueError(f"{len(disagreements)} disagreements or ambiguous rows: {', '.join(disagreements)}")
    print(f"Review sheet matches the released labels on all {len(reviewed)} test rows.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input-dir", type=Path, default=DIRECTORY)
    review = parser.add_mutually_exclusive_group()
    review.add_argument("--export-test-review", type=Path)
    review.add_argument("--check-test-review", type=Path)
    args = parser.parse_args()
    try:
        reports, test_rows = validate(args.input_dir)
        for split, (labels, categories, groups, sources) in reports.items():
            print(f"{split}: {sum(labels.values())} rows, {labels['0']} no conflict, "
                  f"{labels['1']} conflict, {len(groups)} groups")
            print("  Categories: " + ", ".join(
                f"{category}={sum(categories[category].values())}" for category in CATEGORIES
            ))
            print("  Sources: " + ", ".join(f"{source}={count}" for source, count in sorted(sources.items())))
        if args.export_test_review:
            export_review(args.export_test_review, test_rows)
            print(f"Exported {len(test_rows)} blind review rows to {args.export_test_review}")
        if args.check_test_review:
            check_review(args.check_test_review, test_rows)
    except (OSError, ValueError, csv.Error) as error:
        parser.exit(1, f"Validation failed: {error}\n")


if __name__ == "__main__":
    main()


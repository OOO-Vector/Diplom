"""Verify the frozen corpus, provenance and release metrics without changing any input."""
import argparse
from collections import Counter
import csv
import hashlib
import io
import json
from pathlib import Path
import sys
import unicodedata
from zipfile import ZipFile

ML_ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ML_ROOT))
from import_frozen import verified_archive

DATASET_SHA = "fbdc027dbb10d77e3821f56cee43510025e2ebdb3e46192c1d819a870a3f0730"
SPLITS = ("train", "validation", "test", "challenge")


def require(ok, message):
    if not ok:
        raise ValueError(message)


def csv_rows(data):
    return list(csv.DictReader(io.StringIO(data.decode("utf-8-sig"), newline="")))


def normalize(value):
    return " ".join(unicodedata.normalize("NFC", value).casefold().split())


def audit_dataset(path, manifest_bytes):
    with path.open("rb") as stream:
        require(hashlib.file_digest(stream, "sha256").hexdigest() == DATASET_SHA, "Unexpected corpus ZIP")
    manifest = json.loads(manifest_bytes)
    by_split = {}
    count = {}
    ids = set()
    groups = set()
    pairs = {}
    annotation_keys = {}
    with ZipFile(path) as bundle:
        require(bundle.read("dataset_v3/manifest.json") == manifest_bytes, "Dataset manifest differs from release")
        for split in SPLITS:
            data = bundle.read(f"dataset_v3/{split}.csv")
            expected = manifest["splits"][split]
            require(hashlib.sha256(data).hexdigest() == expected["sha256"], f"{split} digest mismatch")
            rows = csv_rows(data)
            by_split[split] = {row["id"]: row for row in rows}
            local_groups = {row["group_id"] for row in rows}
            local_labels = Counter(row["label"] for row in rows)
            require(len(rows) == expected["rows"] and dict(local_labels) == expected["labels"]
                    and len(local_groups) == expected["groups"], f"{split} counts differ from the manifest")
            require(len(by_split[split]) == len(rows) and not ids.intersection(by_split[split]), "Duplicate ID")
            require(not groups.intersection(local_groups), "Cross-split scenario group")
            ids.update(by_split[split])
            groups.update(local_groups)
            for row in rows:
                a, b = sorted(normalize(row[key]) for key in ("decision_a", "decision_b"))
                context = normalize(row["project_context"])
                require(all((a, b, context, row["group_id"], row["source"])), "Missing source or input")
                key = (a, b, context)
                require(key not in annotation_keys or annotation_keys[key] == row["label"],
                        "Conflicting labels for equivalent inputs")
                require(key not in annotation_keys, "Duplicate or reversed pair with the same context")
                require((a, b) not in pairs or pairs[a, b] == split, "Cross-split normalized pair")
                pairs[a, b] = split
                annotation_keys[key] = row["label"]
            count[split] = {"rows": len(rows), "labels": dict(sorted(local_labels.items())), "groups": len(local_groups)}
        provenance_data = bundle.read("dataset_v3/provenance.csv")
        require(hashlib.sha256(provenance_data).hexdigest() == manifest["provenance_sha256"],
                "Unexpected provenance digest")
        provenance = csv_rows(provenance_data)
        require(len(provenance) == len(ids) and {row["id"] for row in provenance} == ids,
                "Provenance must cover each pair exactly once")
        for row in provenance:
            pair = by_split.get(row["split"], {}).get(row["id"])
            require(pair and pair["group_id"] == row["group_id"] and bool(row["origin"]) and bool(row["relation"]),
                    "Provenance split, family, origin or relation invalid")
    return by_split, count


def evaluation_scores(rows, frozen, corpus):
    threshold = frozen["threshold"]
    actual = [int(row["label"]) for row in rows]
    predictions = [int(float(row["model_score"]) >= threshold) for row in rows]
    require(len(rows) == frozen["samples"] == len(corpus) and {row["id"] for row in rows} == set(corpus),
            "Prediction export coverage differs from the corpus")
    for row, prediction in zip(rows, predictions, strict=True):
        require(all(row[key] == corpus[row["id"]][key] for key in
                    ("decision_a", "decision_b", "project_context", "label", "group_id")),
                "Evaluation example differs from the corpus")
        require(prediction == int(row["prediction"]), "Exported classification differs at the frozen threshold")
    cn = Counter(zip(actual, predictions, strict=True))
    tn, fp, fn, tp = [cn[case] for case in [(0, 0), (0, 1), (1, 0), (1, 1)]]
    scores = list(zip((float(row["model_score"]) for row in rows), actual, strict=True))
    positives = [score for score, label in scores if label]
    negatives = [score for score, label in scores if not label]
    wins = sum(1 if pos > neg else 0.5 if pos == neg else 0 for pos in positives for neg in negatives)
    metrics = {"accuracy": (tp + tn) / len(rows), "precision": tp / (tp + fp),
               "recall": tp / (tp + fn), "f1": 2 * tp / (2 * tp + fp + fn),
               "roc_auc": wins / (len(positives) * len(negatives))}
    require(all(abs(value - frozen[key]) < 1e-12 for key, value in metrics.items()),
            "Recomputed metrics differ from the frozen report")
    return {"tn": tn, "fp": fp, "fn": fn, "tp": tp, **metrics}


def verify(release_path, dataset_path):
    release, entries = verified_archive(release_path)
    with release:
        corpus, counts = audit_dataset(dataset_path, release.read("research/dataset_manifest.json"))
        evaluation = {
            split: evaluation_scores(csv_rows(release.read(f"evaluation/{split}_predictions.csv")),
                                     json.loads(release.read(f"evaluation/{split}_metrics.json")), corpus[split])
            for split in ("test", "challenge")
        }
        exp14_ids = {row["id"] for row in csv_rows(release.read("research/EXP-14/error_analysis.csv"))}
        return {
            "release_files_verified": len(entries),
            "dataset_archive_sha256": DATASET_SHA,
            "dataset_manifest_sha256": hashlib.sha256(release.read("research/dataset_manifest.json")).hexdigest(),
            "checks_passed_for_all_splits": [
                "split checksum, row count, label distribution and group count",
                "unique pair IDs and required input and source fields",
                "unique normalized unordered pairs with context and consistent labels",
                "disjoint scenario groups and normalized pairs across splits",
                "one provenance row per pair with matching split and group",
            ],
            "splits": counts,
            "recomputed_metrics_from_archived_scores": evaluation,
            "exp14_error_export_id_overlap": {split: len(exp14_ids & corpus[split].keys()) for split in SPLITS},
        }



if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("release", type=Path)
    parser.add_argument("dataset", type=Path)
    args = parser.parse_args()
    print(json.dumps(verify(args.release, args.dataset), indent=2))

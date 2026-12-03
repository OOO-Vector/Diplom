"""Run one archived evaluation pair through the production NLI and ONNX runtime."""
import argparse
import json
import math
from pathlib import Path
import sys

ML_ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ML_ROOT))

from model_identity import MODEL, NLI_REVISION, THRESHOLD
from runtime import production_predictor


def run(example):
    predictor = production_predictor(ML_ROOT)
    result = predictor.predict(example["decision_a"], example["decision_b"], example["project_context"],
                               example["vector_a"], example["vector_b"])
    score = float(result["conflict_score"])
    predicted = "conflict" if result["classification"] == "possible_conflict" else "no_conflict"
    if (result["model_version"] != MODEL["modelVersion"]
            or result["feature_schema_version"] != MODEL["featureSchemaVersion"]
            or result["threshold"] != THRESHOLD
            or predicted != example["archived_class"]
            or not math.isclose(score, example["archived_score"], rel_tol=0, abs_tol=1e-5)):
        raise ValueError("Archived score, classification or runtime identity differs from the release")
    return {
        "mode": "offline archived example with stored embeddings and live local NLI/ONNX execution",
        "split": example["split"], "pairId": example["id"], "predictedClass": predicted,
        "score": score, "threshold": THRESHOLD, "archivedScore": example["archived_score"],
        "model": MODEL, "nliRevision": NLI_REVISION,
        "releaseMetrics": {
            split: json.loads((ML_ROOT / "evaluation" / f"{split}_metrics.json").read_text(encoding="utf-8"))
            for split in ("test", "challenge")
        },
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("fixture", type=Path)
    args = parser.parse_args()
    try:
        fixture = json.loads(args.fixture.read_text(encoding="utf-8"))
        print(json.dumps(run(fixture), indent=2, allow_nan=False))
    except Exception as error:
        parser.exit(1, f"Offline demo failed ({type(error).__name__}). Check fixture, artifacts and pinned NLI cache.\n")

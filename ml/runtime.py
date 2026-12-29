"""Load only the integrity-verified release from the packaged module."""
import hashlib
import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory

from model_identity import MODEL, NLI_REPO, NLI_REVISION, NLI_CHECKSUMS, THRESHOLD


class StartupError(ValueError):
    """Fixed diagnostic code for startup without paths or dependency output."""


def file_digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def verify_artifacts(root):
    root = root.resolve()
    manifest = root / "artifact-manifest.json"
    if file_digest(manifest) != MODEL["bundleSha256"]:
        raise ValueError("Invalid runtime manifest identity")
    manifest = json.loads(manifest.read_text(encoding="utf-8"))
    if (manifest["nliRevision"] != NLI_REVISION
            or manifest["files"]["model/model.onnx"] != MODEL["artifactSha256"]):
        raise ValueError("Invalid runtime artifact identities")
    for path, digest in manifest["files"].items():
        target = (root / path).resolve()
        if not target.is_relative_to(root) or file_digest(target) != digest:
            raise ValueError("Runtime artifact does not match the manifest")


def open_predictor(root):
    verify_artifacts(root)
    from preprocessing.inference_pipeline import ConflictPredictor

    predictor = ConflictPredictor(root)
    contract = predictor.contract
    config = predictor.config
    if (config["checkpoint_token"] != MODEL["modelVersion"] or config["model_name"] != MODEL["modelName"]
            or predictor.threshold != THRESHOLD or contract["threshold"] != THRESHOLD
            or contract["feature_schema_version"] != MODEL["featureSchemaVersion"]
            or contract["base_feature_schema"] != "pair-6145-v1" or contract["embedding_dimensions"] != 1536
            or contract["input_dimensions"] != 301 or contract["nli_model"] != NLI_REPO
            or contract["nli_revision"] != NLI_REVISION or contract["nli_max_length"] != 512
            or contract["nli_class_order"] != ["contradiction", "entailment", "neutral"]
            or not contract["symmetric_inference"]):
        raise ValueError("Unexpected feature contract")
    if (len(predictor.scaler.mean_) < 6145 or len(predictor.scaler.scale_) < 6145
            or predictor.pca.components_.shape != (256, 6145)
            or predictor.clean_scaler.n_features_in_ != 6 or predictor.interaction_scaler.n_features_in_ != 33
            or [(item.name, item.shape[-1]) for item in predictor.session.get_inputs()]
            != [("features_ab", 301), ("features_ba", 301)]):
        raise ValueError("Unexpected fitted preprocessing dimensions")
    return predictor


def verify_nli_snapshot(snapshot):
    for filename, digest in NLI_CHECKSUMS.items():
        try:
            actual = file_digest(snapshot / filename)
        except OSError as exc:
            raise StartupError("NLI_CACHE_INCOMPLETE") from exc
        if actual != digest:
            raise StartupError("NLI_CACHE_INTEGRITY")


def production_predictor(root):
    # These settings are established before importing transformers or loading native weights.
    os.environ["HF_HUB_OFFLINE"] = "1"
    os.environ["TRANSFORMERS_OFFLINE"] = "1"
    os.environ.setdefault("OMP_NUM_THREADS", "1")
    os.environ.setdefault("MKL_NUM_THREADS", "1")
    from huggingface_hub import snapshot_download
    import torch

    from huggingface_hub.errors import LocalEntryNotFoundError

    try:
        snapshot = Path(snapshot_download(NLI_REPO, revision=NLI_REVISION,
                                          allow_patterns=list(NLI_CHECKSUMS), local_files_only=True))
    except LocalEntryNotFoundError as exc:
        raise StartupError("NLI_CACHE_MISSING") from exc
    verify_nli_snapshot(snapshot)
    torch.set_num_threads(1)
    torch.set_num_interop_threads(1)
    try:
        predictor = open_predictor(root)
    except (OSError, ValueError) as exc:
        raise StartupError("MODEL_BUNDLE_INVALID") from exc
    # The frozen loader accepts a local directory as its model lookup source.
    # Restore the verified contract immediately so inference keeps its original identity.
    try:
        # Transformers sees only the allowlisted files, even when reusing an older cache.
        with TemporaryDirectory(prefix="teamai-nli-") as directory:
            for filename in NLI_CHECKSUMS:
                (Path(directory) / filename).symlink_to((snapshot / filename).resolve(strict=True))
            predictor.contract["nli_model"] = directory
            predictor.load_nli(device="cpu")
    except Exception as exc:
        raise StartupError("NLI_INITIALIZATION_FAILED") from exc
    finally:
        predictor.contract["nli_model"] = NLI_REPO
    a = [1.0, *([0.0] * 1535)]
    b = [0.0, 1.0, *([0.0] * 1534)]
    smoke = predictor.predict("Use transactions to persist task changes.", "Store task changes in PostgreSQL.",
                              "Task management and persistence.", a, b)
    if smoke["model_version"] != MODEL["modelVersion"] or not 0 <= smoke["conflict_score"] <= 1:
        raise StartupError("STARTUP_INFERENCE_INVALID")
    return predictor

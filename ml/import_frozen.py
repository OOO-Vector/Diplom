"""Verify the reviewed archive before copying only the selected deployment files."""
import argparse
import hashlib
import json
import re
import shutil
import stat
from pathlib import Path
from zipfile import ZipFile

ARCHIVE_SHA256 = "f59c50d3cb415f9b4c95f64e5a1a47d8421edc444844e722c637a31a171d590c"
ONNX_SHA256 = "ccb67bb7ed841df77e7021059a349fbb8fe373fca2f1c70b3ae403eaee7be59d"
NLI_REVISION = "fa2804872c3b4bd748f38c0185cc85775361e735"
RUNTIME_FILES = (
    "model/model.onnx", "model/model_config.json", "preprocessing/__init__.py",
    "preprocessing/embedding_scaler.joblib", "preprocessing/embedding_pca.joblib",
    "preprocessing/clean_nli_scaler.joblib", "preprocessing/interaction_scaler.joblib",
    "preprocessing/feature_engineering.py", "preprocessing/embedding_contract.json",
    "preprocessing/embedding_reference.py", "preprocessing/feature_contract.json",
    "preprocessing/inference_pipeline.py",
)
EVIDENCE_FILES = (
    "model/training_checkpoint/model.pt", "model/training_checkpoint/result.json",
    "requirements-export.txt", "documentation/MODEL_CARD.md",
    "evaluation/test_metrics.json", "evaluation/challenge_metrics.json",
    "evaluation/final_comparison.csv", "evaluation/onnx_parity.json", "evaluation/standalone_parity.json",
    "evaluation/reproducibility.json", "research/dataset_manifest.json",
)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def validate_paths(infos):
    seen = set()
    for entry in infos:
        path = entry.filename.rstrip("/")
        # Windows aliases and links are excluded as well as traversal and absolute paths.
        pieces = path.split("/")
        if (not path or any(not re.fullmatch(r"[a-zA-Z0-9._+() -]+", x) or x in {".", ".."}
                            or x.endswith((".", " ")) or x.split(".")[0].upper() in
                            {"CON", "PRN", "AUX", "NUL", *(f"COM{i}" for i in range(1, 10)),
                             *(f"LPT{i}" for i in range(1, 10))} for x in pieces)
                or path.casefold() in seen or stat.S_ISLNK(entry.external_attr >> 16)):
            raise ValueError(f"Unexpected archive path: {entry.filename!r}")
        seen.add(path.casefold())


def verified_archive(archive):
    with archive.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != ARCHIVE_SHA256:
            raise ValueError("Archive SHA-256 does not match the reviewed release")
    bundle = ZipFile(archive)
    try:
        validate_paths(bundle.infolist())
        manifest = json.loads(bundle.read("sha256.json"))
        members = {e.filename for e in bundle.infolist() if not e.is_dir()}
        if set(manifest) != members - {"sha256.json"}:
            raise ValueError("Archive file list differs from the signed-off manifest")
        for path, digest in manifest.items():
            with bundle.open(path) as stream:
                if hashlib.file_digest(stream, "sha256").hexdigest() != digest:
                    raise ValueError(f"Release checksum mismatch: {path}")
        if manifest.get("model/model.onnx") != ONNX_SHA256:
            raise ValueError("Wrong ONNX artifact")
        return bundle, manifest
    except BaseException:
        bundle.close()
        raise


def install(archive, root):
    bundle, manifest = verified_archive(archive)
    with bundle:
        for path in (*RUNTIME_FILES, *EVIDENCE_FILES):
            target = root / path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(bundle.read(path))
        fields = {"archiveSha256": ARCHIVE_SHA256, "nliRevision": NLI_REVISION,
                  "files": {p: manifest[p] for p in RUNTIME_FILES}}
        payload = json.dumps(fields, indent=2, sort_keys=True) + "\n"
        (root / "artifact-manifest.json").write_bytes(payload.encode("utf-8"))
        local = root / "local"
        local.mkdir(exist_ok=True)
        copy = local / "TeamAI_ML_Production.zip"
        if archive.resolve() != copy.resolve():
            shutil.copyfile(archive, copy)
    print(f"Verified {len(manifest)} entries. ONNX SHA-256 {ONNX_SHA256}")
    print(f"Runtime manifest SHA-256 {sha(payload.encode('utf-8'))}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    install(parser.parse_args().archive, Path(__file__).resolve().parent)

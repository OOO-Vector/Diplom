
"""Standalone inference pipeline for the frozen EXP-15 model."""

import json
from pathlib import Path

import numpy as np
import joblib
import onnxruntime as ort

from . import feature_engineering as fe
from . import embedding_reference as er


class ConflictPredictor:

    def __init__(self, artifact_dir):

        self.root = Path(artifact_dir)

        model_dir = self.root / "model"
        prep_dir = self.root / "preprocessing"

        self.config = json.loads(
            (model_dir / "model_config.json")
            .read_text(encoding="utf-8")
        )

        self.contract = json.loads(
            (prep_dir / "feature_contract.json")
            .read_text(encoding="utf-8")
        )

        self.threshold = float(
            self.config["threshold"]
        )

        self.scaler = joblib.load(
            prep_dir / "embedding_scaler.joblib"
        )

        self.pca = joblib.load(
            prep_dir / "embedding_pca.joblib"
        )

        self.clean_scaler = joblib.load(
            prep_dir / "clean_nli_scaler.joblib"
        )

        self.interaction_scaler = joblib.load(
            prep_dir / "interaction_scaler.joblib"
        )

        options = ort.SessionOptions()
        options.intra_op_num_threads = 1
        options.inter_op_num_threads = 1

        self.session = ort.InferenceSession(
            str(model_dir / "model.onnx"),
            sess_options=options,
            providers=["CPUExecutionProvider"]
        )

        self.nli_model = None
        self.tokenizer = None

    def embedding_texts(self, a, b, context):

        return er.embedding_texts({
            "decision_a": a,
            "decision_b": b,
            "project_context": context
        })

    def load_nli(self, device="cpu"):

        import torch
        from transformers import (
            AutoTokenizer,
            AutoModelForSequenceClassification
        )

        name = self.contract["nli_model"]
        revision = self.contract["nli_revision"]

        self.device = torch.device(device)

        self.tokenizer = AutoTokenizer.from_pretrained(
            name,
            revision=revision,
            trust_remote_code=False
        )

        self.nli_model = (
            AutoModelForSequenceClassification
            .from_pretrained(
                name,
                revision=revision,
                trust_remote_code=False,
                use_safetensors=True
            )
            .to(self.device)
            .eval()
        )

        mapping = {
            str(v).lower(): int(k)
            for k, v in
            self.nli_model.config.id2label.items()
        }

        self.nli_order = [
            mapping[k]
            for k in self.contract["nli_class_order"]
        ]

    def calculate_nli(self, a, b):

        import torch

        if self.nli_model is None:
            raise RuntimeError("NLI model is not loaded")

        a = fe.clean_decision(a)
        b = fe.clean_decision(b)

        if not a or not b:
            raise ValueError("Empty cleaned decision")

        encoded = self.tokenizer(
            [a, b],
            [b, a],
            padding=True,
            truncation=True,
            max_length=self.contract["nli_max_length"],
            return_tensors="pt"
        ).to(self.device)

        with torch.inference_mode():

            probabilities = (
                self.nli_model(**encoded)
                .logits.float()
                .softmax(-1)
                .cpu()
                .numpy()[:, self.nli_order]
            )

        return probabilities.reshape(1, 6)

    def transform(self, raw, nli, scope):

        raw = np.asarray(raw, dtype=np.float32)
        nli = np.asarray(nli, dtype=np.float32)
        scope = np.asarray(scope, dtype=np.float32)

        if raw.ndim != 2 or raw.shape[1] != 6145:
            raise ValueError("Expected 6145 pair features")

        if nli.shape != (len(raw), 6):
            raise ValueError("Invalid NLI shape")

        if scope.shape != (len(raw), 6):
            raise ValueError("Invalid scope shape")

        if not all(
            np.isfinite(x).all()
            for x in [raw, nli, scope]
        ):
            raise ValueError("Nonfinite input features")

        scaled = (
            (raw - self.scaler.mean_[:6145])
            / self.scaler.scale_[:6145]
        ).astype(np.float32)

        reduced = self.pca.transform(
            scaled
        ).astype(np.float32)

        clean_nli = self.clean_scaler.transform(
            nli
        ).astype(np.float32)

        interactions = fe.interaction_features15(
            nli, scope
        )

        interactions = (
            self.interaction_scaler.transform(
                interactions
            ).astype(np.float32)
        )

        result = np.concatenate([
            reduced,
            clean_nli,
            scope,
            interactions
        ], axis=1).astype(np.float32)

        if result.shape != (len(raw), 301):
            raise ValueError("Unexpected feature shape")

        if not np.isfinite(result).all():
            raise ValueError("Nonfinite transformed features")

        return result

    def predict_precomputed(
        self, raw_ab, nli_ab, scope
    ):

        raw_ab = np.asarray(
            raw_ab, dtype=np.float32
        )

        nli_ab = np.asarray(
            nli_ab, dtype=np.float32
        )

        raw_ba = fe.reverse(raw_ab)

        nli_ba = np.concatenate([
            nli_ab[:, 3:],
            nli_ab[:, :3]
        ], axis=1)

        ab = self.transform(
            raw_ab, nli_ab, scope
        )

        ba = self.transform(
            raw_ba, nli_ba, scope
        )

        scores = self.session.run(
            ["conflict_score"],
            {
                "features_ab": ab,
                "features_ba": ba
            }
        )[0].reshape(-1)

        if (
            not np.isfinite(scores).all()
            or np.any(scores < 0)
            or np.any(scores > 1)
        ):
            raise RuntimeError("Invalid model output")

        return scores

    def predict(
        self,
        decision_a,
        decision_b,
        project_context,
        embedding_a,
        embedding_b
    ):

        # Validate canonical text inputs.
        self.embedding_texts(
            decision_a,
            decision_b,
            project_context
        )

        raw = np.asarray(
            er.features(
                np.asarray(embedding_a).tolist(),
                np.asarray(embedding_b).tolist()
            ),
            dtype=np.float32
        ).reshape(1, 6145)

        nli = self.calculate_nli(
            decision_a,
            decision_b
        )

        scope = np.asarray(
            fe.scope_features(
                decision_a,
                decision_b,
                project_context
            ),
            dtype=np.float32
        ).reshape(1, 6)

        score = float(
            self.predict_precomputed(
                raw, nli, scope
            )[0]
        )

        return {
            "model_version": (
                self.config["checkpoint_token"]
            ),
            "feature_schema_version": (
                self.contract["feature_schema_version"]
            ),
            "conflict_score": score,
            "score_calibrated": False,
            "threshold": self.threshold,
            "classification": (
                "possible_conflict"
                if score >= self.threshold
                else "no_conflict"
            )
        }

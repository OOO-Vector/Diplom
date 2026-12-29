import json
import logging
import os
from pathlib import Path
import shutil
import threading
import time
from concurrent.futures import ThreadPoolExecutor

import numpy as np
import pytest
import yaml
from fastapi.testclient import TestClient

from app import LOGGER, MAX_BYTES, create_app
from model_identity import MODEL, THRESHOLD
from runtime import open_predictor, verify_artifacts

ROOT = Path(__file__).resolve().parents[1]
A = [1.0, *([0.0] * 1535)]
B = [0.0, 1.0, *([0.0] * 1534)]
NLI = np.asarray([[0.7, 0.1, 0.2, 0.6, 0.1, 0.3]], dtype=np.float32)


@pytest.fixture(scope="module")
def predictor():
    instance = open_predictor(ROOT)
    instance.calculate_nli = lambda a, b: NLI if a=="Approved decision" else np.concatenate([NLI[:, 3:], NLI[:, :3]], axis=1)
    return instance


def pair():
    return {"model": dict(MODEL), "decisionA": "Approved decision", "decisionB": "Proposed decision",
            "projectContext": "Project database context", "vectorA": list(A), "vectorB": list(B)}


def wait_ready(client):
    for _ in range(100):
        if client.get("/ready").status_code == 200:
            return
        time.sleep(0.01)
    pytest.fail("Test service failed to become ready")


def test_integrity_rejects_modified_artifact_and_manifest(tmp_path):
    verify_artifacts(ROOT)
    for folder in ("model", "preprocessing"):
        shutil.copytree(ROOT / folder, tmp_path / folder)
    manifest = tmp_path / "artifact-manifest.json"
    shutil.copyfile(ROOT / "artifact-manifest.json", manifest)
    target=tmp_path / "model/model.onnx"
    target.write_bytes(b"Wrong model")
    with pytest.raises(ValueError,match="does not match"):
        verify_artifacts(tmp_path)
    manifest.write_text("{}")
    with pytest.raises(ValueError,match="Invalid runtime manifest"):
        verify_artifacts(tmp_path)


def test_frozen_canonical_pair_features_and_onnx_symmetry(predictor):
    from preprocessing import embedding_reference, feature_engineering
    for fixture in json.loads((ROOT / "contracts/canonical-pairs.json").read_text(encoding="utf-8")):
        actual = embedding_reference.embedding_texts({"project_context": fixture["context"],
                       "decision_a": fixture["decisionA"],"decision_b": fixture["decisionB"]})
        assert list(actual)==[fixture["expectedA"],fixture["expectedB"]]
    raw=np.array([embedding_reference.features(A,B)],dtype=np.float32)
    assert raw.shape==(1,6145)
    assert raw[0,0]==1 and raw[0,1537]==1 and raw[0,-1]==0
    scope=np.array([feature_engineering.scope_features("Approved decision","Proposed decision","Project database context")])
    final=predictor.transform(raw,NLI,scope)
    assert final.shape==(1,301) and np.isfinite(final).all()
    assert predictor.contract["nli_class_order"]==["contradiction","entailment","neutral"]
    first=predictor.predict("Approved decision","Proposed decision","Project database context",A,B)
    reverse=predictor.predict("Proposed decision","Approved decision","Project database context",B,A)
    assert first["conflict_score"]==pytest.approx(reverse["conflict_score"],abs=1e-7)
    assert first["threshold"]==THRESHOLD


def test_readiness_routes_and_actual_onnx_prediction(predictor):
    gate=threading.Event()
    def loader(_):
        assert gate.wait(5)
        return predictor
    with TestClient(create_app(loader)) as client:
        try:
            assert client.get("/health").json()=={"status":"live"}
            assert client.get("/ready").json()["code"]=="ML_NOT_READY"
            assert client.post("/predict",json=pair()).status_code==503
        finally:
            gate.set()
        wait_ready(client)
        assert client.get("/ready").json()==MODEL
        response=client.post("/predict",json=pair())
    assert response.status_code==200
    result=response.json()
    assert result["model"]==MODEL
    assert result["threshold"]==THRESHOLD
    assert result["predictedClass"]==("conflict" if result["score"]>=THRESHOLD else "no_conflict")


@pytest.mark.parametrize("overrides",[
    {"decisionA":" \u00a0 "},{"decisionB":"\0"},{"projectContext":"x"*4097},{"vectorA":[0.0]*1536},
    {"vectorB":[1.0]*1535},{"vectorB":[True]+B[1:]},{"vectorA":[1e100]+A[1:]},
])
def test_invalid_inputs(overrides,predictor):
    with TestClient(create_app(lambda _:predictor)) as client:
        bad=pair()|overrides
        response=client.post("/predict",json=bad)
    assert response.status_code==400 and response.json()["code"]=="ML_INVALID_INPUT"


def test_invalid_wire_requests_and_old_schema(predictor):
    with TestClient(create_app(lambda _:predictor)) as client:
        wait_ready(client)
        one=pair()
        one["model"]["featureSchemaVersion"]="pair-6145-v1"
        assert client.post("/predict",json=one).json()["code"]=="ML_MODEL_INCOMPATIBLE"
        assert client.post("/predict",content=b"{oops",headers={"content-type":"application/json"}).status_code==400
        assert client.post("/predict",content=b'{"decisionA":"one","decisionA":"two"}',
                           headers={"content-type":"application/json"}).status_code==400
        assert client.post("/predict",content=b'{"vectorA":[NaN]}',headers={"content-type":"application/json"}).status_code==400
        assert client.post("/predict",content=bytes(MAX_BYTES+1),headers={"content-type":"application/json"}).status_code==413
        assert client.post("/predict",content=b"wrong content type").status_code==415
        assert client.post("/predict",content=b"{}",headers={"content-type":"application/json","content-length":"-1"}).status_code==400
        assert client.post("/predict",content=iter([bytes(MAX_BYTES),b"x"]),headers={"content-type":"application/json"}).status_code==413


def test_overload_holds_native_slot_until_return_and_errors_are_safe(caplog):
    class Failing:
        def predict(self,*_args):
            entered.set()
            assert release.wait(5)
            raise RuntimeError("PRIVATE ADR TEXT OR PROVIDER TOKEN")
    entered=threading.Event()
    release=threading.Event()
    with TestClient(create_app(lambda _:Failing(),concurrency=1)) as client, ThreadPoolExecutor(max_workers=1) as pool:
        wait_ready(client)
        first=pool.submit(client.post,"/predict",json=pair())
        try:
            assert entered.wait(5)
            busy=client.post("/predict",json=pair())
            assert busy.status_code==429 and busy.headers["Retry-After"]=="1"
        finally:
            release.set()
        result=first.result(timeout=5)
        assert result.status_code==500
        assert "PRIVATE ADR" not in result.text and "PRIVATE ADR" not in caplog.text
        assert result.json()["correlationId"]
        entries = [json.loads(record.message) for record in caplog.records if record.name == LOGGER.name]
        assert [(entry["httpStatus"], entry["errorCode"]) for entry in entries] == [
            (429, "ML_BUSY"), (500, "ML_INFERENCE_FAILED"),
        ]
        assert entries[-1]["correlationId"] == result.json()["correlationId"]
        assert entries[-1]["runtimeStatus"] == "failed"
        assert entries[-1]["durationMs"] >= 0
        assert entries[-1]["vectorADimensions"] == 1536


def test_model_startup_failure_stays_unavailable(caplog):
    def loader(_):
        raise ValueError("untrusted path")
    with TestClient(create_app(loader)) as client:
        assert client.get("/health").status_code==200
        assert client.get("/ready").status_code==503
    assert "untrusted path" not in caplog.text

def test_private_openapi_matches_runtime_identity_request_and_response(predictor):
    path=os.getenv("ML_OPENAPI_PATH")
    if not path:
        path=ROOT.parent / "docs/api/ml-inference.openapi.yaml"
        if not path.is_file():
            pytest.skip("Mount the checked-in private contract to enable parity verification")
    document=yaml.safe_load(Path(path).read_text(encoding="utf-8"))
    schemas=document["components"]["schemas"]
    assert set(schemas["InferenceInput"]["required"])==set(pair())
    assert set(schemas["ModelIdentity"]["required"])==set(MODEL)
    assert schemas["ModelIdentity"]["properties"]["featureSchemaVersion"]["enum"]==[MODEL["featureSchemaVersion"]]
    assert schemas["EmbeddingVector"]["minItems"]==schemas["EmbeddingVector"]["maxItems"]==len(A)
    assert "256 KiB" in document["paths"]["/predict"]["post"]["description"]
    with TestClient(create_app(lambda _:predictor)) as client:
        wait_ready(client)
        response=client.post("/predict",json=pair())
    assert response.status_code==200
    assert set(response.json())==set(schemas["Prediction"]["required"])
    assert response.json()["predictedClass"] in schemas["Prediction"]["properties"]["predictedClass"]["enum"]


def test_success_and_validation_logs_exclude_request_values(predictor, caplog):
    caplog.set_level(logging.INFO, logger=LOGGER.name)
    input_pair = pair() | {"projectContext": "Private text", "decisionB": "Unique decision"}
    with TestClient(create_app(lambda _: predictor)) as client:
        wait_ready(client)
        result = client.post("/predict", json=input_pair, headers={"Authorization": "Bearer secret-token"})
        invalid = client.post("/predict", json=input_pair | {"vectorA": [1.0]})
    assert result.status_code == 200 and invalid.status_code == 400
    success, failure = (json.loads(record.message) for record in caplog.records if record.name == LOGGER.name)
    assert set(success) == {
        "event", "correlationId", "modelVersion", "featureSchemaVersion", "durationMs", "runtimeStatus",
        "decisionALength", "decisionBLength", "projectContextLength", "vectorADimensions",
        "vectorBDimensions", "httpStatus", "predictionClass", "score",
    }
    assert success["runtimeStatus"] == "completed" and success["httpStatus"] == 200
    assert success["modelVersion"] == MODEL["modelVersion"]
    assert success["featureSchemaVersion"] == MODEL["featureSchemaVersion"]
    assert success["score"] == result.json()["score"]
    assert success["predictionClass"] == result.json()["predictedClass"]
    assert success["projectContextLength"] == len(input_pair["projectContext"])
    assert failure["errorCode"] == "ML_INVALID_INPUT"
    assert failure["correlationId"] == invalid.json()["correlationId"]
    assert "vectorADimensions" not in failure
    for private_value in ("Private text", "Unique decision", "secret-token"):
        assert private_value not in caplog.text


def test_integrity_rejects_missing_model(tmp_path):
    shutil.copyfile(ROOT / "artifact-manifest.json", tmp_path / "artifact-manifest.json")
    with pytest.raises(FileNotFoundError):
        verify_artifacts(tmp_path)


@pytest.mark.parametrize(("invalid", "error"), [
    ([1.0], "wrong dimensions"), ([True] + A[1:], "numeric coordinates"),
    ([float("inf")] + A[1:], "nonfinite coordinates"), ([0.0] * len(A), "invalid vector norm"),
])
def test_frozen_feature_reference_rejects_bad_vectors(invalid, error):
    from preprocessing.embedding_reference import features

    with pytest.raises(ValueError, match=error):
        features(invalid, B)


def test_known_scope_features_are_symmetric_and_keep_nli_text_separate():
    from preprocessing.feature_engineering import clean_decision, scope_features

    north = "Use remote storage. Applicability: North deployment."
    south = "Use local storage. Applicability: South deployment."
    both = "Use local storage. Applicability: Both North and South deployments."
    context = "The policies govern independent deployments."
    assert scope_features(north, south, context) == scope_features(south, north, context) == [1, 0, 0, 1, 0, 0]
    assert scope_features(north, both, context) == [1, 0, 1, 0, 0.5, 1]
    assert scope_features(north, south, "No explicit applicability.") == [0] * 6
    assert clean_decision(north) == "Use remote storage."


def test_invalid_runtime_response_is_rejected(caplog):
    class IncompatiblePredictor:
        def predict(self, *_args):
            return {"conflict_score": float("nan")}

    with TestClient(create_app(lambda _: IncompatiblePredictor())) as client:
        wait_ready(client)
        response = client.post("/predict", json=pair())
    assert response.status_code == 500
    entry = json.loads(caplog.records[-1].message)
    assert entry["correlationId"] == response.json()["correlationId"]
    assert entry["errorCode"] == "ML_INFERENCE_FAILED"
    assert "score" not in entry


def test_private_metrics_report_real_rejections_without_request_values(predictor):
    with TestClient(create_app(lambda _: predictor)) as client:
        wait_ready(client)
        result = client.post("/predict", json=pair())
        invalid = client.post("/predict", json={"private_marker": "do_not_export"})
        scrape = client.get("/metrics")
    assert result.status_code == 200 and invalid.status_code == 400
    assert 'teamai_ml_runtime_ready 1.0' in scrape.text
    for status in ("200", "400"):
        assert f'teamai_ml_inference_duration_seconds_count{{status="{status}"}} 1.0' in scrape.text
    assert "private_marker" not in scrape.text and "do_not_export" not in scrape.text


def test_incomplete_pinned_cache_has_a_safe_reason(tmp_path):
    from runtime import StartupError, verify_nli_snapshot

    with pytest.raises(StartupError, match="^NLI_CACHE_INCOMPLETE$"):
        verify_nli_snapshot(tmp_path)

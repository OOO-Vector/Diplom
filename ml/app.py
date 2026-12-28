"""Private FastAPI service for frozen Semantic Interaction MLP inference."""
import asyncio
from concurrent.futures import ThreadPoolExecutor
from contextlib import asynccontextmanager, suppress
import json
import logging
from logging.handlers import RotatingFileHandler
import math
import os
from pathlib import Path
import threading
from time import perf_counter
from typing import Annotated
from uuid import uuid4

from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse, Response
from prometheus_client import CollectorRegistry, CONTENT_TYPE_LATEST, Gauge, Histogram, generate_latest
from pydantic import BaseModel, ConfigDict, Field, StrictFloat, StringConstraints, ValidationError, field_validator

from model_identity import MODEL, THRESHOLD
from runtime import StartupError, production_predictor

LOGGER = logging.getLogger("uvicorn.error.ml_inference")
if telemetry_file := os.getenv("ML_TELEMETRY_LOG_FILE"):
    telemetry_handler = RotatingFileHandler(telemetry_file, maxBytes=5 * 1024 * 1024, backupCount=2, encoding="utf-8")
    telemetry_handler.setLevel(logging.INFO)
    LOGGER.addHandler(telemetry_handler)
MAX_BYTES = 256 * 1024
ROOT = Path(__file__).resolve().parent
Vector = Annotated[list[StrictFloat], Field(min_length=1536, max_length=1536)]
Decision = Annotated[str, StringConstraints(min_length=1, max_length=12000)]
Context = Annotated[str, StringConstraints(min_length=1, max_length=4096)]


class Identity(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    modelName: str
    modelVersion: str
    algorithm: str
    artifactSha256: str
    bundleSha256: str
    featureSchemaVersion: str
    embeddingModel: str
    embeddingDimensions: int


class Pair(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)
    model: Identity
    decisionA: Decision
    decisionB: Decision
    projectContext: Context
    vectorA: Vector
    vectorB: Vector

    @field_validator("decisionA", "decisionB", "projectContext")
    @classmethod
    def text(cls, value):
        if not value.strip() or "\0" in value or any(0xD800 <= ord(c) <= 0xDFFF for c in value):
            raise ValueError("Invalid inference text")
        return value

    @field_validator("vectorA", "vectorB")
    @classmethod
    def vector(cls, value):
        # The frozen feature transform uses float32, including multiplying coordinates.
        if any(not math.isfinite(x) or abs(x) > 1e17 for x in value) or math.hypot(*value) == 0:
            raise ValueError("Invalid inference vector")
        return value


def unique_json(fields):
    result = {}
    for key, value in fields:
        if key in result:
            raise ValueError("Duplicate JSON key")
        result[key] = value
    return result


def reject_constant(_value):
    raise ValueError("Nonfinite JSON number")


def problem(status, code, title, correlation):
    return JSONResponse({"type": "about:blank", "title": title, "status": status, "code": code,
                         "correlationId": correlation}, status_code=status,
                        media_type="application/problem+json",
                        headers={"Retry-After": "1"} if status == 429 else None)


def create_app(loader=production_predictor, concurrency=None):
    if concurrency is None:
        concurrency = int(os.getenv("ML_MAX_CONCURRENCY", "1"))
    if not 1 <= concurrency <= 4:
        raise ValueError("ML_MAX_CONCURRENCY must be between 1 and 4")

    @asynccontextmanager
    async def lifespan(app):
        app.state.predictor = None
        app.state.executor = ThreadPoolExecutor(max_workers=concurrency, thread_name_prefix="ml-inference")
        app.state.permits = threading.BoundedSemaphore(concurrency)

        async def initialize():
            try:
                app.state.predictor = await asyncio.to_thread(loader, ROOT)
            except Exception as error:
                reason = str(error) if isinstance(error, StartupError) else None
                if reason not in {"NLI_CACHE_MISSING", "NLI_CACHE_INCOMPLETE", "NLI_CACHE_INTEGRITY",
                                  "MODEL_BUNDLE_INVALID", "NLI_INITIALIZATION_FAILED", "STARTUP_INFERENCE_INVALID"}:
                    reason = "RUNTIME_INITIALIZATION_FAILED"
                LOGGER.error(json.dumps({"event": "ml_startup_failed",
                                         "reason": reason, "runtimeStatus": "unavailable",
                                         "modelVersion": MODEL["modelVersion"],
                                         "featureSchemaVersion": MODEL["featureSchemaVersion"],
                                         "errorCode": "ML_NOT_READY"}))

        startup = asyncio.create_task(initialize())
        try:
            yield
        finally:
            startup.cancel()
            with suppress(asyncio.CancelledError):
                await startup
            app.state.executor.shutdown(wait=False)

    app = FastAPI(title="Private ML Inference", lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)

    registry = CollectorRegistry()
    duration = Histogram("teamai_ml_inference_duration_seconds", "Completed inference HTTP attempts",
                         ("status",), registry=registry)
    for status in ("200", "400", "409", "413", "415", "429", "500", "503"):
        duration.labels(status)
    ready_metric = Gauge("teamai_ml_runtime_ready", "Verified model readiness", registry=registry)
    ready_metric.set_function(lambda: int(getattr(app.state, "predictor", None) is not None))

    @app.get("/metrics")
    async def metrics():
        return Response(generate_latest(registry), headers={"Content-Type": CONTENT_TYPE_LATEST})

    @app.get("/health")
    async def health():
        return {"status": "live"}

    @app.get("/ready")
    async def ready():
        if app.state.predictor is None:
            return problem(503, "ML_NOT_READY", "Compatible model is unavailable", str(uuid4()))
        return MODEL

    @app.post("/predict")
    async def predict(request: Request):
        correlation = str(uuid4())
        started = perf_counter()
        input_metadata = {}

        def log_prediction(level, status, **outcome):
            elapsed = perf_counter() - started
            duration.labels(str(outcome["httpStatus"])).observe(elapsed)
            LOGGER.log(level, json.dumps({
                "event": "ml_prediction",
                "correlationId": correlation,
                "modelVersion": MODEL["modelVersion"],
                "featureSchemaVersion": MODEL["featureSchemaVersion"],
                "durationMs": round(elapsed * 1000, 3),
                "runtimeStatus": status,
                **input_metadata,
                **outcome,
            }, allow_nan=False))

        def failure(status, code, title):
            log_prediction(logging.WARNING, "failed" if status >= 500 else "rejected",
                           httpStatus=status, errorCode=code)
            return problem(status, code, title, correlation)

        if request.headers.get("content-type", "").split(";", 1)[0].strip().lower() != "application/json":
            return failure(415, "ML_UNSUPPORTED_MEDIA_TYPE", "Expected application/json")
        try:
            length = request.headers.get("content-length")
            if length is not None and (not length.isascii() or not length.isdecimal() or len(length) > 12):
                raise ValueError("Invalid length")
            if length is not None and int(length) > MAX_BYTES:
                return failure(413, "ML_PAYLOAD_TOO_LARGE", "Inference body exceeds its limit")
            raw = bytearray()
            async for chunk in request.stream():
                if len(raw) + len(chunk) > MAX_BYTES:
                    return failure(413, "ML_PAYLOAD_TOO_LARGE", "Inference body exceeds its limit")
                raw.extend(chunk)
            obj = json.loads(raw.decode("utf-8"), object_pairs_hook=unique_json, parse_constant=reject_constant)
            pair = Pair.model_validate(obj)
        except (ValueError, ValidationError, RecursionError):
            return failure(400, "ML_INVALID_INPUT", "Malformed inference request")

        input_metadata.update(
            decisionALength=len(pair.decisionA), decisionBLength=len(pair.decisionB),
            projectContextLength=len(pair.projectContext),
            vectorADimensions=len(pair.vectorA), vectorBDimensions=len(pair.vectorB),
        )
        predictor = app.state.predictor
        if predictor is None:
            return failure(503, "ML_NOT_READY", "Compatible model is unavailable")
        if pair.model.model_dump() != MODEL:
            return failure(409, "ML_MODEL_INCOMPATIBLE", "Model identity is incompatible")
        if not app.state.permits.acquire(blocking=False):
            return failure(429, "ML_BUSY", "Inference capacity is occupied")

        def infer():
            try:
                return predictor.predict(pair.decisionA, pair.decisionB, pair.projectContext, pair.vectorA, pair.vectorB)
            finally:
                # The native computation retains its slot even if the request is cancelled.
                app.state.permits.release()

        try:
            pending = app.state.executor.submit(infer)
        except RuntimeError:
            app.state.permits.release()
            return failure(503, "ML_NOT_READY", "Inference is stopping")

        try:
            # Await the execution without transferring request cancellation to the native computation.
            result = await asyncio.shield(asyncio.wrap_future(pending))
            score = result["conflict_score"]
            expected = "possible_conflict" if score >= THRESHOLD else "no_conflict"
            if (not math.isfinite(score) or not 0 <= score <= 1 or result["threshold"] != THRESHOLD
                    or result["model_version"] != MODEL["modelVersion"]
                    or result["feature_schema_version"] != MODEL["featureSchemaVersion"]
                    or result["classification"] != expected):
                raise ValueError("Incompatible model output")
            score = float(score)
        except Exception:
            return failure(500, "ML_INFERENCE_FAILED", "Inference could not be completed")
        predicted_class = "conflict" if expected == "possible_conflict" else "no_conflict"
        log_prediction(logging.INFO, "completed", httpStatus=200,
                       predictionClass=predicted_class, score=score)
        return {"model": MODEL, "predictedClass": predicted_class, "score": score, "threshold": THRESHOLD}

    return app


app = create_app()

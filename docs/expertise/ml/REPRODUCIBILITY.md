# Reproduction and reviewer demo

Run from the repository root with Git, PowerShell 7.4+, Docker Desktop with Linux containers (WSL2) and Docker Compose v2. Use Python 3.11+ on the host for the audit/import tools. The Dockerfile pins CPython 3.13 and installs the [base](../../../ml/requirements.lock), [test](../../../ml/requirements-test.lock) and [CPU runtime](../../../ml/requirements-torch.lock) dependencies. JDK 21 and Gradle wrapper are needed only for the Spring Boot/Compose smoke and Java benchmark. Initial builds and NLI prefetch need access to the configured public registries. A warm cache and the archived demo need no external API or credentials.

## External artifacts

The checkout contains the reviewed runtime, fitted transforms, metrics, sample and curated evidence. Obtain the following source files through authorized read-only sharing from the student. The verification used local copies. No external storage URL was verified.

| File | Expected SHA-256 | Used for |
| --- | --- | --- |
| `TeamAI_ML_Production.zip` | `f59c50d3cb415f9b4c95f64e5a1a47d8421edc444844e722c637a31a171d590c` | 208 digests, archived held-out projections, NLI, prediction rows, original checkpoint, evaluation and historical runs. Full release parity needs this archive. |
| `ML-01_Dataset_v3_candidate.zip` | `fbdc027dbb10d77e3821f56cee43510025e2ebdb3e46192c1d819a870a3f0730` | Four original split CSVs, generator, split/provenance manifests, source v2 and review forms. The corpus audit needs this archive. |
| `TeamAI_ML_Final (1).ipynb` | `464fb79c78be9552385a31e8063836d38cee56b5aea2830c0c21d5370a078c99` | Original EXP-09–15 experiment and release notebook, matched by checkpoint ID and training configuration. |
| `TeamAI_ML_Experiment_06.ipynb` | `7ede8be22a98fb655205c1c2d2e473819f707bd0cae35eb86dba0318ca2a69ba` | Older Logistic Regression and compact MLP procedure. A saved numeric head-to-head output was unavailable. |
| `cross-encoder/nli-deberta-v3-small` | Revision `fa2804872c3b4bd748f38c0185cc85775361e735` and seven exact file hashes in [model identity](../../../ml/model_identity.py) | The runtime uses a verified local copy of this pinned snapshot. Reviewers with an existing valid cache can work offline after image build. |

The student can share the dependency-ready Git checkout and authorized copies of the archives/notebooks with the expert. The notebook reads Colab/drive and feature caches. A complete copy of the training-time caches/environment and a clean, independent training run were not verified. To reproduce training, first obtain those inputs or explicitly regenerate them with authorized matching embedding/NLI providers, then pin the original training environment and compare the resulting export. This package reproduced frozen inference and evaluation. Training was inspected through the historical notebook and its artifacts.

## Verify the corpus and frozen evaluation

Put the supplied files in ignored `ml/local/` and verify digests. The release importer checks the archive SHA-256, all manifest paths and digests, and the ONNX SHA-256. The Git runtime can run directly. To reinstall reviewed assets, run the importer only in a clean disposable checkout.

~~~powershell
$repo = (Get-Location).Path
python --version
docker version
docker compose version
Get-FileHash ml/local/TeamAI_ML_Production.zip -Algorithm SHA256
Get-FileHash ml/local/ML-01_Dataset_v3_candidate.zip -Algorithm SHA256
Get-FileHash 'ml/local/TeamAI_ML_Final (1).ipynb' -Algorithm SHA256
Get-FileHash ml/model/model.onnx,ml/artifact-manifest.json -Algorithm SHA256
python -B ml/expertise/audit.py ml/local/TeamAI_ML_Production.zip ml/local/ML-01_Dataset_v3_candidate.zip
# Optional reinstall in a disposable checkout of this repository:
# python -B ml/import_frozen.py ml/local/TeamAI_ML_Production.zip
~~~

Compare the ONNX digest `ccb67bb7ed841df77e7021059a349fbb8fe373fca2f1c70b3ae403eaee7be59d` and the runtime manifest digest `94b0c1ae6b4d3105c496b8911156b5193ba39b367f3e20d85cd84059ce68a16a`. The [runtime manifest](../../../ml/artifact-manifest.json) ties these to fitted preprocessing and the model contract. The [extract manifest](evidence/archive-extracts.json) identifies the original ZIP members behind native figures, comparison tables and the TensorBoard file.

## Cache, reviewer demo and private service

~~~powershell
$repo = (Get-Location).Path
New-Item -ItemType Directory -Force ml/local/nli-cache | Out-Null
docker build --target base -t team-ai-ml-base:expertise ml
docker run --rm -e HF_HOME=/cache -e HF_HUB_DISABLE_XET=1 -v "${repo}/ml/local/nli-cache:/cache" team-ai-ml-base:expertise python prefetch_nli.py
docker build --target runtime -t team-ai-ml:expertise ml
$cache = "${repo}/ml/local/nli-cache:/cache/huggingface:ro"
$pair = "${repo}/docs/expertise/ml/evidence/archived-challenge-pair.json:/pair.json:ro"
docker run --rm --network none -v $cache -v $pair `
  -v "${repo}/ml/expertise:/app/expertise:ro" -v "${repo}/ml/evaluation:/app/evaluation:ro" `
  team-ai-ml:expertise python /app/expertise/demo.py /pair.json
~~~

Skip prefetch if the exact snapshot and all seven files are already cached and readable by container UID 10001. The [demo pair](evidence/archived-challenge-pair.json) is a synthetic marketplace escrow example from Challenge `03c226da675b6d09228cadf1`. Its vectors are the archived first two 1,536-coordinate slices of that pair's `evaluation/features/challenge_raw.npz` row joined by ID. The CLI loads the actual pinned NLI, computes the frozen features and executes ONNX. It prints class, score, threshold, model version, hashes and Test/Challenge metrics. Failure to initialize or reproduce the archived classification results in a nonzero exit. The recorded result was `conflict`, score `0.8503087759017944`, threshold `0.36858537793159485`, model `2cf3734af56d1ce76156`. The archived score is `0.8503087162971497`.

For private HTTP startup, launch with no bound host port and reach only loopback within the container. Stop only the named demonstration container in the cleanup step. [Private HTTP contract](../../api/ml-inference.openapi.yaml)

~~~powershell
docker run -d --rm --network none --name teamai-ml-expertise -v $cache -v $pair team-ai-ml:expertise
if ($LASTEXITCODE -ne 0) { throw 'The demo container could not start.' }
try {
    @'
import json
from pathlib import Path
from time import monotonic, sleep
from urllib.request import Request, urlopen
from model_identity import MODEL

deadline = monotonic() + 180
while monotonic() < deadline:
    try:
        with urlopen("http://127.0.0.1:8000/ready", timeout=2) as response:
            assert json.load(response) == MODEL
            break
    except OSError:
        sleep(1)
else:
    raise SystemExit("Readiness deadline exceeded")

row = json.loads(Path("/pair.json").read_text())
payload = {"model": MODEL, "decisionA": row["decision_a"], "decisionB": row["decision_b"],
           "projectContext": row["project_context"], "vectorA": row["vector_a"], "vectorB": row["vector_b"]}
request = Request("http://127.0.0.1:8000/predict", data=json.dumps(payload).encode(),
                  headers={"Content-Type": "application/json"})
with urlopen(request, timeout=10) as response:
    result = json.load(response)
    assert result["predictedClass"] == row["archived_class"]
    assert abs(result["score"] - row["archived_score"]) < 1e-5
    print(json.dumps(result, indent=2))
'@ | docker exec -i teamai-ml-expertise python -
    if ($LASTEXITCODE -ne 0) { throw 'Private HTTP demo failed.' }
    docker logs teamai-ml-expertise
} finally {
    docker stop teamai-ml-expertise
}
~~~

## Coverage, tests, parity and benchmarks

~~~powershell
New-Item -ItemType Directory -Force ml/local/expertise-coverage | Out-Null
docker build --target test -t team-ai-ml-test:expertise ml
docker run --rm --network none -e ML_OPENAPI_PATH=/contract/ml-inference.openapi.yaml `
  -v "${repo}/docs/api/ml-inference.openapi.yaml:/contract/ml-inference.openapi.yaml:ro" `
  -v "${repo}/ml/local/expertise-coverage:/reports" team-ai-ml-test:expertise python -m pytest `
  --cov=app --cov=runtime --cov=model_identity --cov=preprocessing `
  --cov-report=term-missing --cov-report=xml:/reports/coverage.xml --cov-report=html:/reports/html --cov-fail-under=70

docker run --rm --network none -v $cache `
  -v "${repo}/ml/verify_release.py:/app/verify_release.py:ro" `
  -v "${repo}/ml/local/TeamAI_ML_Production.zip:/release.zip:ro" `
  team-ai-ml:expertise python /app/verify_release.py /release.zip --with-nli
~~~

| Check | Executed result |
| --- | --- |
| Application unit/HTTP/contract suite, pinned test image | 22 passed, 0 failed, 0 skipped. The ONNX predictor runs with controlled NLI outputs in the coverage suite. |
| Coverage | 325 of 387 statements, 83.98% line coverage. Covers `app.py`, `runtime.py`, `model_identity.py` and all `preprocessing/*.py`. Import, verification and benchmark tools are outside the serving scope. |
| Coverage reports | Local output `ml/local/expertise-coverage/coverage.xml` and `ml/local/expertise-coverage/html/index.html`. GitHub Actions uploads those formats in `ml-coverage` and enforces the 70% gate. |
| Full ONNX Test parity | 1,490/1,490 classes agree, maximum score difference `2.83122e-7`, measured AB/BA score difference zero. |
| Full ONNX Challenge parity | 24/24 agree, maximum score difference `1.63913e-7`, measured AB/BA score difference zero. |
| Actual pinned NLI parity | Eight Challenge rows, maximum NLI coordinate difference `5.40912e-6` and score difference `8.64267e-7`, all eight classes agree. Test passed with read-only cache and networking disabled. |
| Frozen outputs and intermediate features | Verified base-pair regeneration, dimensions 6,145 → 301, identities and score parity. The archive has no separate reference matrix at each final-feature stage. |
| New benchmarks | ONNX prepared inputs, NLI alone and complete local inference appear in the [ML report](ML_REPORT.md#8-performance). The comparable PyTorch/ONNX timings come from the frozen archive. |

The [manual pinned-runtime workflow](../../../.github/workflows/ml-pinned-runtime.yml) and the executed local pinned run exercise production NLI, ONNX and the startup prediction. The [PR quality workflow](../../../.github/workflows/ml-quality.yml) runs the coverage suite. Download its `ml-coverage` artifact from [ML quality workflow runs](https://github.com/OOO-Vector/Diplom/actions/workflows/ml-quality.yml) using a GitHub account with access. Use [the archived checkpoint directory](evidence) to inspect raw training loss/AUC CSV or render the original event file with an installed TensorBoard, for example `tensorboard --logdir docs/expertise/ml/evidence --host 127.0.0.1`. TensorBoard is optional for inference, audit and coverage.

## Structured logging

Uvicorn's `uvicorn.error.ml_inference` logger emits a structured JSON message. Uvicorn may prepend its log-level prefix. Success uses INFO, request rejection and handled inference failure use WARNING, and startup failure uses ERROR. Durations measure elapsed request processing through validation and inference. Successful responses retain the existing payload and the documented Problem Details correlation ID matches its log on request failures. Lengths and dimensions are emitted only after the pair is validated. Runtime errors never serialize exception text, request body, raw headers, full vectors or user/project IDs. Uvicorn HTTP access logging remains disabled.

The executed private HTTP smoke returned HTTP 200, `conflict` and score `0.8503087759017944`. Its actual Uvicorn log message was:

~~~json
{"event":"ml_prediction","correlationId":"c1847246-0c6a-4186-a6d6-e2052195e07e","modelVersion":"2cf3734af56d1ce76156","featureSchemaVersion":"semantic-interaction-301-v1","durationMs":223.657,"runtimeStatus":"completed","decisionALength":71,"decisionBLength":75,"projectContextLength":74,"vectorADimensions":1536,"vectorBDimensions":1536,"httpStatus":200,"predictionClass":"conflict","score":0.8503087759017944}
~~~

An illustrative sanitized failure message with the production fields:

~~~json
{"event":"ml_prediction","correlationId":"00000000-0000-4000-8000-000000000001","modelVersion":"2cf3734af56d1ce76156","featureSchemaVersion":"semantic-interaction-301-v1","durationMs":1.8,"runtimeStatus":"rejected","httpStatus":400,"errorCode":"ML_INVALID_INPUT"}
~~~

The tests verify class and score metadata, request/error correlation, capacity, malformed output and exclusion of sensitive inputs.

## Optional new-text live demonstration

The previous [live ML report](../../../ml/evaluation/LIVE_E2E_REPORT.md) records real OpenAI embeddings, indexed knowledge, Owner approval, the frozen classification and exact persisted evidence. The [generative integration report](../../testing/GENERATIVE_LLM_LIVE_E2E_REPORT.md) records a second live conflict and the GPT-6 Luna explanation, with operation IDs, token usage, checksums and PostgreSQL evidence. These are previous runs. This package made no paid provider calls.

Follow the [Windows smoke procedure](../../../ml/README.md#windows-powershell-deployment-smoke) to reproduce on a disposable Compose stack. Obtain explicit authorization to use an OpenAI API key. The smoke command uses PowerShell masked input, runs `pwsh -NoProfile -File ml/smoke-compose.ps1 -UseCachedNli -RunLive` and removes the temporary process key afterwards. The [generative smoke instructions](../../architecture/Generative_LLM_Integration.md#smoke-verification) cover the optional explanation. Stop only the separate smoke project using its supplied Compose env file and profile. A live demonstration needs approved credentials and container images; the offline demo needs no database, OpenAI or public endpoint.

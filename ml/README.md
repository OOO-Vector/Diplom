# Frozen EXP-15 conflict inference

The reviewed release is Semantic Interaction MLP, EXP-15 checkpoint `2cf3734af56d1ce76156`. It uses `pair-6145-v1` as its base and `semantic-interaction-301-v1` for the final 301 → 32 → 16 → 1 model. The ONNX graph averages AB and BA scores. The threshold is `0.36858537793159485` and the score is uncalibrated. The pinned encoder is `cross-encoder/nli-deberta-v3-small@fa2804872c3b4bd748f38c0185cc85775361e735`, with 512-token inputs and contradiction, entailment, neutral output order.

## Install and verify

- Run `python ml/import_frozen.py "/path/to/TeamAI_ML_Production.zip"` from the repository root to verify the reviewed archive and restore selected files. The archive SHA-256 is `f59c50d3cb415f9b4c95f64e5a1a47d8421edc444844e722c637a31a171d590c`. The importer checks all 208 file hashes and keeps the original archive in ignored `ml/local/`. Only known files are copied into source directories.
- `artifactSha256` identifies the ONNX file, `ccb67bb7ed841df77e7021059a349fbb8fe373fca2f1c70b3ae403eaee7be59d`. `bundleSha256` identifies the byte-exact [runtime manifest](artifact-manifest.json), `94b0c1ae6b4d3105c496b8911156b5193ba39b367f3e20d85cd84059ce68a16a`. The manifest covers ONNX, fitted objects, contracts, frozen Python implementation and the NLI revision. The release identity in `model_identity.py` also pins the individual NLI snapshot file digests.
- The image contains the runtime files only. The original archive preserves the research runs, TensorBoard evidence, checkpoints, data manifests, intermediate feature caches, baseline comparisons, curves, confusion matrices and SHAP outputs. The selected [model card](documentation/MODEL_CARD.md) and [metrics](evaluation/final_comparison.csv) remain byte copies of the export.
- Python 3.13 Linux uses the checked-in dependency locks. ONNX Runtime 1.32.0, PyTorch 2.14.1+cpu, Transformers 5.23.0, NumPy 2.4.6 and scikit-learn 1.6.1 were installed and used on Linux. The archived export dependency list remains evidence of the original environment.

## Prepare and start Compose

From the repository root on Linux:

```bash
mkdir -p ml/local/nli-cache .keys
docker build --target base -t team-ai-ml-base:exp15 ml
docker run --rm --user "$(id -u):$(id -g)" -e HF_HOME=/cache -e HF_HUB_DISABLE_XET=1 \
  -v "$PWD/ml/local/nli-cache:/cache" team-ai-ml-base:exp15 python prefetch_nli.py
(cd backend && ./gradlew bootJar)
docker compose --profile ml up -d --build
python ml/register_model.py
```

On Windows use `gradlew.bat bootJar` and a PowerShell absolute bind path for the prefetch container. The NLI cache is persistent outside the image and mounted read-only. Prepare its permissions so the runtime user (UID 10001) can read it. Transformers runs offline and checks the pinned snapshot before service readiness. The prefetch command is the only step that contacts Hugging Face. The service runs on `ml-private` at port 8000, with no host port. Backend starts independently of model readiness. The ML container checks readiness after startup and reports process liveness on `/health`.

Configure PostgreSQL passwords and the application's RSA signing keys before startup. Place PKCS#8 private PEM and X.509 public PEM files at `APP_KEY_DIRECTORY/private.pem` and `APP_KEY_DIRECTORY/public.pem`, readable by the configured `BACKEND_RUN_AS` UID. `.keys/` is ignored. The Compose backend listens on a configurable localhost port (default 8080). Set `TEAMAI_EMBEDDING_ENABLED=true` and provide an explicitly authorized `OPENAI_API_KEY` to enable real embeddings; only Java receives that variable. `TEAMAI_ML_ENABLED`, `TEAMAI_ML_URL`, `ML_MAX_CONCURRENCY`, `ML_CPU_LIMIT`, `ML_MEMORY_LIMIT`, and `ML_NLI_CACHE` control activation and deployment. Java uses its JDK HTTP client under Spring Boot 4.0.9 to preserve wire index, token usage, and per-operation deadlines. The Spring AI candidate remains separate from this narrow embedding adapter.

Registration runs from the deployment operator account. It checks all fields at `/ready` from inside the service, then uses the existing database administration path to register the dataset and activate the exact model. It is idempotent and preserves historical rows. The dataset digest identifies the frozen dataset manifest, which stores the individual split hashes. The registered `trained_at` is the last recorded TensorBoard training event for EXP-15, `2026-12-03T17:06:45.096182Z`, rather than the packaging time. Registration refuses mismatched model or dataset metadata. The runtime application role retains read-only registry privileges.

## Request data and behavior

The [private OpenAPI](../docs/api/ml-inference.openapi.yaml) defines `POST /predict`. The input includes `model`, `decisionA`, `decisionB`, `projectContext`, `vectorA`, and `vectorB`. A is the immutable currently approved version and B the immutable proposal. Send their decision-body texts. Shared context is the normalized context field of A followed, if distinct, by the context field of B, separated by a blank line. Each context contribution is capped at 2,000 Unicode code points. A repeated context is included once. No title, taxonomy, labels, IDs or synthetic applicability tags are added.

Java normalizes line endings and uses the frozen Python whitespace rules. It sends both strings in an ordered OpenAI embedding batch using `Project context: {context}\nDecision: {body}`, then sends the same text fields and vectors to the private ML endpoint. Over-budget canonical inputs are rejected. The synthetic training context often contained authored scope clauses. Real ADR context can omit them, so the existing frozen scope extraction handles that case as exported. The private service receives bounded technical text and vectors with a 256 KiB body limit. It receives no user credentials, UUIDs, database credentials or OpenAI key. Access logging is disabled. Bearer credentials go only to the OpenAI API. ML HTTP requests use operation deadlines; native CPU work retains a slot until it exits even if a request is cancelled.

Check `/ready` inside the container with `docker compose --profile ml exec -T ml-inference python -c "from urllib.request import urlopen; print(urlopen('http://127.0.0.1:8000/ready').read().decode())"`. For an example request using controlled vectors and the real service, run the Java benchmark below. An unavailable or incompatible service fails the check. The application preserves finished classifications if an optional explanation fails. Existing approvals still enforce the model revision and approved-set generation.

## Verification and performance

Linux pytest uses the actual ONNX model and controlled NLI outputs. Run `docker build --target test -t team-ai-ml-test:exp15 ml`, then mount `docs/api/ml-inference.openapi.yaml` and set `ML_OPENAPI_PATH` as in the ML quality workflow. The separate pinned runtime workflow tests real NLI and ONNX startup with no network. Run `verify_release.py <archive> --with-nli` inside the runtime image, mounting the module, archive and local cache read-only. The archive contains raw pair and NLI fixtures, exact outcome scores and IDs. It has no separate feature-by-feature reference table of the intermediate PCA and final 301-float arrays. The verifier checks reconstructed base inputs, intermediate/final dimensions, score parity and symmetry. It leaves the export itself unchanged.

On Linux/WSL2, Python 3.13.18, Core i7-1165G7, one torch and ONNX thread, all 1,490 Test and 24 Challenge scores matched exported classes. Maximum score differences were `2.84e-7` and `1.64e-7`, with zero measured AB/BA score difference. Eight held-out pinned-NLI cases had a maximum NLI coordinate difference of `5.41e-6` and a maximum score difference of `8.65e-7`. The verifier declares numeric tolerances before evaluation.

| Local measurement | Warmup / samples | p50 ms | p95 ms | Mean ms |
| --- | ---: | ---: | ---: | ---: |
| ONNX with prepared features | 5 / 100 | 0.022 | 0.037 | 0.025 |
| Bidirectional pinned NLI | 3 / 20 | 208.028 | 336.425 | 227.023 |
| Full local inference with supplied vectors | 3 / 20 | 417.676 | 640.577 | 432.491 |
| Java HTTP to the private Compose service, including inference | 3 / 20 | 357.559 | 452.073 | 339.179 |

The Java benchmark uses `javac -d ml/local/java-bench ml/benchmarks/InferenceHttpBenchmark.java`. Run the class with a JRE container attached to the Compose project’s `ml-private` network and mount the class output read-only. See the Java source for its pair and setup. Separate runs use different input pairs and system load. External embedding latency and full live conflict operation latency require a configured OpenAI key and were unmeasured.

Frozen Test metrics for 1,490 examples are accuracy 0.7785234899, precision 0.7382319173, recall 0.8630872483, F1 0.7957920792 and ROC-AUC 0.8745696140. Only Recall meets its SRS target. The deployment is an advisory diploma MVP with human review. The corpus is predominantly synthetic and independent human label review remains pending. These results do not establish accuracy on real ADRs.

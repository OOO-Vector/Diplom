# Conflict classification for architectural decisions

Team AI Orchestrator · Academic ML report · Frozen release EXP-15

[Expertise matrix](../MACHINE_LEARNING.md) · [Reproduction and demo](REPRODUCIBILITY.md) · [Dataset card](DATASET_CARD.md) · [Experimental record](EXPERIMENT_COMPARISON.md) · [Explainability](EXPLAINABILITY.md)

## 1. Problem and decision boundary

A proposed architectural decision can contradict an approved decision when both govern the same operation or deployment. For instance, two requirements can discuss the same backup workflow while one requires retention and the other prohibits it. Parallel deployments may legitimately adopt opposite rules. Embedding similarity is useful for retrieving applicable decisions, but the sign of a relationship and the overlap in scope require additional evidence. The binary classifier estimates whether one retrieved pair contains a potential conflict. The Context Engine determines which approved versions enter that comparison and the application records the evidence for Owner review.

Evaluation metrics describe the binary decision for labelled pairs. Project-level conflict detection also depends on retrieval, indexing readiness, current ADR generations and representable context. The Owner sees the model signal and its evidence. An absent score or incomplete conflict evidence cannot authorize approval. A completed classification is advisory and does not guarantee discovery of every contradiction. [SRS, FR-ML and NFR-ML](../../requirements/SRS.md) · [Frozen model integration](../../../ml/README.md)

## 2. Dataset, normalization and split design

The candidate corpus `3.0.0-candidate` contains **10,040** examples across the development and Test splits, plus a separate 24-example Challenge set. The positive class represents semantic conflict. Each split is balanced and grouped by authored rule or scenario family. Variants reuse the technical rule under different applicability, including same-scope conflicts and counterfactuals, intersecting scopes and disjoint scopes. The seven categories are API, Architecture, Business Logic, Database, Infrastructure, Security and Technology. Historical LLM-synthetic pairs were supplemented with controlled variants from authored policy cards. The retained annotation labels are still candidate labels and independent human review remains pending. Class balance is an experimental control and real project prevalence is unknown.

| Split | Pairs | Class 0 | Class 1 | Scenario families |
| --- | ---: | ---: | ---: | ---: |
| Train | 7,060 | 3,530 | 3,530 | 166 |
| Validation | 1,490 | 745 | 745 | 36 |
| Test | 1,490 | 745 | 745 | 36 |
| Challenge | 24 | 12 | 12 | 12 |

![Row and class distribution](figures/dataset-distribution.svg)

The corpus ZIP and split digests were checked against the release. The reproducible audit verified IDs, families, normalized exact and reversed pairs, contradictions for equivalent inputs, and one provenance record per pair. Its equality checks leave paraphrases and shared templates outside the assurance boundary. Corpus SHA-256, member digests, the annotation protocol and known licensing questions are recorded in the [dataset card](DATASET_CARD.md).

## 3. Frozen feature pipeline

The input serializer trims the context and decision fields and converts CRLF and CR to LF. It encodes each decision independently with the same project context as `Project context: {context}\nDecision: {decision}`. Labels, pair/category IDs and provenance are excluded. Both strings use `text-embedding-3-small` with 1,536 dimensions and a fixed wire order. Validation checks size, shape, finite coordinates and nonzero norm before computing features.

~~~mermaid
flowchart LR
    Txt["Decision A, decision B and bounded project context"]
    Txt --> Canon["Canonical strings for A and B"]
    Canon --> Emb["Two 1,536-D embeddings"]
    Emb --> Raw["A, B, |A–B|, A×B, cosine · 6,145"]
    Raw --> PCA["Training-fitted standardizer and PCA · 256"]
    Txt --> Clean["Remove recognized scope suffixes from NLI inputs"]
    Clean --> NLI["Pinned NLI in both directions · 6"]
    Txt --> Scope["Applicability and scope overlap · 6"]
    NLI --> Stats["Symmetric NLI statistics · 15"]
    NLI --> Inter["Mean NLI × scope · 18"]
    Scope --> Inter
    PCA --> Final["301 features per direction"]
    NLI --> Final
    Scope --> Final
    Stats --> Final
    Inter --> Final
    Final --> MLP["Shared EXP-15 MLP for AB and BA"]
    MLP --> Mean["Mean of the two sigmoid scores and frozen threshold"]
~~~

The pair representation preserves both decisions and two coordinate-wise comparisons. Cosine measures similarity at pair level. Standardization and PCA compress the correlated 6,145 dimensions to 256 components. The final notebook fits the standardizer and randomized PCA (seed 42) on both orientations of the training input and transforms Validation and Test with fixed objects. It likewise fits the clean NLI scaler and 33-dimensional interaction scaler on training rows. Both orientation-specific arrays use the same transformations and weights.

The pinned DeBERTa NLI encoder classifies contradiction, entailment and neutrality in each direction using cleaned decisions and a 512-token limit. Its original scores feed the symmetric summaries (mean, min, max, absolute difference and product for each class). Scope features encode whether applicability is known, equal, intersecting, disjoint, or one set contains the other, together with Jaccard overlap. Mean NLI scores multiplied by each scope feature let the MLP learn that textual contradiction can be compatible under independent applicability. Unknown scope produces six zeros. The model averages the two sigmoid scores to preserve pair-order invariance. The original export includes raw and NLI fixtures, with no separately exported stage-by-stage PCA or final 301-vector reference matrix. [Feature contract](../../../ml/preprocessing/feature_contract.json) · [Embedding contract](../../../ml/preprocessing/embedding_contract.json) · [EXP-15 reproducibility](REPRODUCIBILITY.md)

## 4. Model and selection protocol

The SRS proposed a 6,145-input 128/64 ReLU MLP, dropout 0.2, Adam at 0.001 and batch 32 as a starting point. The released checkpoint instead uses a **301 → 32 → 16 → 1** PyTorch MLP with a ReLU and dropout at 0.30 after each hidden layer. The linear output is one logit. Training uses AdamW with learning rate 0.001, weight decay 0.01, unweighted `BCEWithLogitsLoss`, shuffled batches of 64 and seed 123. Checkpointing uses Validation ROC-AUC with improvement tolerance `1e-5`, maximum 40 epochs and patience of 5 epochs. The selected epoch was 4. The archived training/validation loss curves and validation AUC are from the selected run. The loss scales also reflect training-time dropout and augmentation, so their relative positions do not independently establish good generalization.

![Training and validation loss for the archived run](figures/learning-curves.svg)

The historical work began with Logistic Regression over the standardized pair features. Subsequent comparisons investigated compression, wider/deeper architectures, clean NLI and scope encoding, ensembles and learned interactions. The final notebook ranks candidates by whether all targets are met, the weakest metric-to-target ratio, F1 and ROC-AUC. It searches Validation scores and score midpoints for a threshold, ranking by the weakest ratio first and using F1, precision and threshold as tie-breakers. EXP-15 was selected at `0.36858537793159485`. The closest recorded ensemble slightly improved Validation AUC, while the selected single checkpoint improved Recall and the weakest metric-to-target ratio with one model to deploy.

A final identical-features Logistic Regression versus EXP-15 Test benchmark is still missing. Historical validation comparisons and the train-only out-of-fold Logistic Regression diagnostic are described separately. Validation was repeatedly reused during experimentation. The EXP-14 diagnostic file contains all 1,490 Validation IDs and zero Test or Challenge IDs. Archived notebooks and outputs do not independently establish when every historical Test artifact was first viewed. The present package leaves the frozen selection, threshold and evaluation set intact. [Experiments and training evidence](EXPERIMENT_COMPARISON.md) · [Historic EXP-14 validation threshold plot](figures/threshold_analysis.png)

## 5. Frozen evaluation

The new audit recomputed the Test and Challenge metrics from the class labels and archived scores. The current ONNX revision reproduced all 1,514 recorded classes with both input orders. Validation metrics below come from the selected checkpoint configuration and final summary. Accuracy counts all correct decisions, Precision measures the proportion of flagged pairs that are labelled conflicts, Recall measures the fraction of labelled conflicts retrieved, and F1 is the harmonic mean of Precision and Recall. ROC-AUC summarizes ranking independently of the threshold. Only Recall meets its SRS target on Test. The Test F1 of 0.7957920792 falls below 0.80.

| Metric | Validation | Test | Challenge | SRS Test target | Outcome |
| --- | ---: | ---: | ---: | ---: | --- |
| Accuracy | 0.8288590604 | 0.7785234899 | 0.7083333333 | ≥ 0.85 | Missed |
| Precision | 0.7803203661 | 0.7382319173 | 0.6666666667 | ≥ 0.80 | Missed |
| Recall | 0.9154362416 | 0.8630872483 | 0.8333333333 | ≥ 0.85 | Met |
| F1 | 0.8424953675 | 0.7957920792 | 0.7407407407 | ≥ 0.80 | Missed |
| ROC-AUC | 0.9018728886 | 0.8745696140 | 0.8680555556 | Descriptive | — |

The Test confusion matrix has 517 true negatives, 228 false positives, 102 false negatives and 643 true positives. Technology had 48 false positives out of 206 total pairs. Architecture and Database each had 23 false negatives over 164 and 254 pairs respectively. The intended advisory workflow gives people the exact evidence to assess warnings and catch missed contradictions on review. The strong but imperfect Recall is compatible with that role. The 24-pair Challenge sample yielded 7 true negatives, 5 false positives, 2 false negatives and 10 true positives. Its small size precludes strong generalization claims.

![Frozen Test confusion matrix](figures/test_confusion_matrix.png)

[Frozen Test ROC](figures/test_roc_curve.png) · [Frozen Test precision–recall](figures/test_pr_curve.png) · [Challenge confusion matrix](figures/challenge_confusion_matrix.png) · [Challenge ROC](figures/challenge_roc_curve.png) · [Challenge precision–recall](figures/challenge_pr_curve.png) · [Errors by category](evidence/errors-by-category.json) · [Frozen metrics and parity summary](../../../ml/evaluation/final_comparison.csv)

## 6. Explainability, bias and responsible deployment

Validation permutation analysis measured its largest drop when the 18 NLI–scope interaction features were shuffled jointly across orientations. The mean decreases were 0.2100 AUC and 0.1700 F1. The archived GradientExplainer run used a training background of 64 and a Validation sample of 128, ranking transformed input columns. Attribution is a model sensitivity finding under these data conditions. Correlated feature groups, derived features and the synthetic scope patterns limit causal interpretation. The GPT-6 Luna explanation provider translates the application evidence into a bounded narrative. Feature attribution and generative text have distinct inputs and failure modes. [Methods, figures and numeric evidence](EXPLAINABILITY.md)

English synthetic policy templates overrepresent certain scope phrasings and may produce characteristic errors. Real ADRs often use implicit applicability, different vocabulary, multi-step dependencies or omitted facts. The Java context representation has a size limit and NLI can truncate salient text. Pair classification does not detect interactions involving three or more decisions. The score is uncalibrated. A false positive consumes review effort, and a false negative may leave an unresolved inconsistency. The Owner should read cited ADR versions and scope conditions. Model inputs go through project-scoped retrieval and the private service. Real embeddings require the authorized external provider, so deployment must follow project data handling rules. Logs exclude decision content, context, full vectors and user identity.

## 7. Deployed system and control flow

~~~mermaid
flowchart LR
    UI["Authorized project client"] --> Java["Spring Boot modular monolith"]
    Java --> Context["Context Engine"]
    Context --> Postgres["PostgreSQL and pgvector"]
    Context --> Embedding["OpenAI embeddings"]
    Java --> ML["Private FastAPI"]
    ML --> NLI["Pinned DeBERTa NLI"]
    ML --> ONNX["Frozen EXP-15 ONNX"]
    Java --> Explain["Optional GPT-6 Luna explanation"]
    Java --> Postgres
    Java --> Owner["Owner reviews result and exact evidence"]
~~~

~~~mermaid
sequenceDiagram
    actor Owner
    participant App as Spring Boot
    participant Context as Context Engine
    participant Embed as OpenAI embeddings
    participant ML as Private FastAPI
    participant DB as PostgreSQL
    Owner->>App: Start a conflict check
    App->>DB: Snapshot model identity and approved decision generation
    App->>Context: Retrieve authorized evidence
    Context->>DB: Read current approved versions and indexed chunks
    App->>Embed: Embed canonical decision strings
    App->>ML: Compare pair using registered model and vectors
    ML-->>App: Class, score, threshold and model identity
    opt Explanation provider configured
        App->>App: Request bounded GPT-6 Luna narrative
    end
    App->>DB: Persist result, evidence, model identity and explanation status
    Owner->>App: Review cited versions and request approval
    App->>DB: Check freshness and authorization at approval
~~~

The database registry binds artifact, feature schema and runtime manifest identities. Java sends that identity with every prediction. Compatible readiness requires NLI file verification and a startup inference. PostgreSQL stores the classification and exact approved-version/source-version/chunk citations. The backend checks freshness at completion and when processing approval. GPT-6 Luna has no authority to alter the frozen classifier's output or approve ADRs. Both earlier live reports record the concrete PostgreSQL rows and Owner workflow. [Private API](../../api/ml-inference.openapi.yaml) · [Recorded live ML check](../../../ml/evaluation/LIVE_E2E_REPORT.md) · [Recorded live ML and explanation check](../../testing/GENERATIVE_LLM_LIVE_E2E_REPORT.md)

## 8. Performance

The archived comparable run uses the frozen symmetric model and the same prepared features, Linux CPU, one thread, batch 1, 30 warm-ups and 200 measured calls. PyTorch p50/p95/mean were **0.3296945/7.56384285/1.182063515 ms**. ONNX p50/p95/mean were **0.038409/0.07764525/0.146015215 ms**. The measured mean ratio was **8.095×** for this specific environment. Prepared-feature ONNX p95 satisfies the **200 ms CPU target**. ONNX Runtime uses one intra-op and one inter-op thread and CPU execution. [Archived benchmark table](evidence/inference_benchmark.csv) · [Environment](evidence/environment.json) · [Throughput figure](figures/inference_throughput.png)

| Stage | Evidence | p50 ms | p95 ms | Mean ms |
| --- | --- | ---: | ---: | ---: |
| Prepared features → ONNX | This verification, 5/100 warm-up/samples | 0.014 | 0.015 | 0.016 |
| Bidirectional pinned NLI | This verification, 3/20 | 185.722 | 199.187 | 183.900 |
| Complete local inference, supplied vectors | This verification, 3/20 | 185.539 | 219.208 | 189.598 |
| Java to Python, including service inference | Earlier Compose benchmark, 3/20 | 357.559 | 452.073 | 339.179 |
| External embedding latency | No isolated timing series recorded | — | — | — |
| Complete application conflict check | Earlier single live ML/LLM operation, 6,690 ms | — | — | — |

The new measurements used Docker Desktop/WSL2, Core i7-1165G7, Python 3.13.18 and one runtime thread. The Java and application measurements use different pairs, processes and conditions. Subtracting these independent measurements cannot isolate HTTP or provider latency. [Local verifier](../../../ml/verify_release.py) · [Java benchmark](../../../ml/benchmarks/InferenceHttpBenchmark.java) · [Live application evidence](../../testing/GENERATIVE_LLM_LIVE_E2E_REPORT.md)

## 9. Verification and reproducibility

The ML quality suite ran **22 tests** with **83.98% line coverage** across FastAPI, runtime, model identity and the entire frozen preprocessing package. It exercises shape, finiteness, missing files, artifact integrity, private contract, malformed output, logging, runtime availability, concurrency and real ONNX prediction with controlled NLI outputs. Separately, the offline pinned NLI run verified 8 stored held-out NLI examples and the full Test/Challenge ONNX scores. The offline demo ran the archived escrow conflict through actual NLI and ONNX and returned `conflict` with score `0.8503087759017944` at the frozen threshold. The paired OpenAI and GPT-6 Luna demo is covered by the earlier live evidence. [Commands and measured results](REPRODUCIBILITY.md)

Training was inspected through the original notebook, archived checkpoint and TensorBoard evidence, without executing training. An independent rerun needs the matching notebook, corpus and original input caches or authorized feature regeneration, plus the training environment. The two protected upstream files can be verified using their byte-exact checksums. [External artifact inventory](REPRODUCIBILITY.md#external-artifacts)

## 10. Conclusions and future work

The project delivers a measurable advisory conflict classifier with preserved model identity, an inference service, historical evidence and explicit human approval. The development process produced useful improvements in validation F1 and a compact deployment; the frozen Test results leave three of four target metrics unmet. A credible next evaluation would add independently reviewed ADRs from projects with authorized data access, a sealed group holdout resistant to template reuse, and Logistic Regression on the same features and split. Threshold/calibration studies should use a separate validation protocol. Real workflow benchmarking should measure retrieval coverage, failure rates, provider and HTTP latency, and reviewer usefulness separately. Training and model changes would require a new version and independent review.

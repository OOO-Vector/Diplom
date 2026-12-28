# Team AI Orchestrator decision-conflict dataset

Version **1.0.0** · English · UTF-8 CSV · 10,000 records

The task is to decide whether a proposed technical decision can coexist with an active decision under the given project constraints. A change that would require replacing a binding decision is a conflict. The dataset supports an initial comparison of an MLP and Logistic Regression using frozen text embeddings.

## Files and statistics

| File | Rows | No conflict (0) | Conflict (1) | Scenario families | Share |
| --- | ---: | ---: | ---: | ---: | ---: |
| `train.csv` | 7,000 | 3,500 | 3,500 | 28 | 70% |
| `validation.csv` | 1,500 | 750 | 750 | 7 | 15% |
| `test.csv` | 1,500 | 750 | 750 | 7 | 15% |
| Total | 10,000 | 5,000 | 5,000 | 42 | 100% |

| Category | Train | Validation | Test | Total |
| --- | ---: | ---: | ---: | ---: |
| Architecture | 1,000 | 200 | 200 | 1,400 |
| Technology | 1,000 | 200 | 200 | 1,400 |
| Database | 1,000 | 200 | 200 | 1,400 |
| Security | 1,000 | 200 | 200 | 1,400 |
| API | 1,000 | 200 | 200 | 1,400 |
| Business Logic | 1,000 | 200 | 200 | 1,400 |
| Infrastructure | 1,000 | 300 | 300 | 1,600 |

| Column | Type | Meaning |
| --- | --- | --- |
| `id` | string | Stable, unique 24-character hexadecimal identifier within this version |
| `decision_a` | string | Existing binding decision |
| `decision_b` | string | Proposed decision |
| `project_context` | string | Domain and assumptions that govern the application of both decisions |
| `label` | integer | 0 if both decisions can coexist, 1 if the proposal violates the active decision |
| `conflict_type` | string | Technical category of the scenario, populated for either label |
| `group_id` | string | Scenario family containing both active alternatives and all variations of the same policy |
| `source` | string | Provenance of the scenario; ADR adaptations include the document URL |

## Construction and split

The generator expands 42 authored scenario families, with six families per technical category. Each family defines two mutually exclusive policies and six proposals. For a given installation and environment, selected proposals are evaluated against both active policies. This yields examples where an identical proposal is compatible under one policy and conflicting under another. A second pattern gives 958 compatible examples (672 train, 143 validation, 143 test) in which the proposal appears to contradict the active decision but applies to an independent installation. The context specifies that these policies have independent scopes. Other cases require reasoning about transaction boundaries, client-visible responses, date calculations, or authorization scope.

Labels follow the active policy and its scope. A proposal conflicts when it violates an explicit binding requirement or has an operational consequence that makes the requirement impossible to satisfy. A compatible proposal may preserve the rule, complement it, or change a separate scope. The generator uses explicit alternatives and scope assumptions to reduce ambiguity. Automated validation checks shape and consistency. Semantic ambiguity remains a question for reviewers.

Complete families are assigned to one split before deterministic row shuffling with seed 47031. Rows within a family share repeated policy language and proposal variants, even when their deployment scope differs. The effective diversity is 42 scenario families, including seven holdout test families. Treat the benchmark as an estimate on synthetic scenarios with held-out policy families. Its class balance and language may differ from real ADR traffic.

## Sources

| Provenance | Records | Description |
| --- | ---: | --- |
| `llm_synthetic` | 9,247 | Technical scenarios authored by an LLM and expanded by deterministic rules |
| `github_adr_adaptation:<url>` | 749 | Synthetic contrasts built around three paraphrased decisions from actual GitHub ADRs |
| `manual_specification` | 4 | Adaptations of the four examples supplied by the dataset requester |

The ADR adaptations and specification examples are in training. Validation and test are synthetic. For ADR adaptations, the primary policy is based on the cited decision. The alternative policy, comparison proposals, labels, and deployment variations are constructed for this dataset.

- GOV.UK Infrastructure uses architecture decision records. [GOV.UK Infrastructure ADR 0001](https://github.com/alphagov/govuk-infrastructure/blob/main/docs/architecture/decisions/0001-record-architecture-decisions.md)
- ProjectPipeline uses PostgreSQL as the authoritative operational store. [ProjectPipeline ADR 0007](https://github.com/KevinSGarrett/ProjectPipeline/blob/main/adr/ADR-0007_use_postgresql_as_canonical_state_with_transactional_inbox_and_outbox_records.md)
- Global Capacity Orchestrator adds a dedicated inference streaming path while retaining its buffered control plane. [Global Capacity Orchestrator ADR 0003](https://github.com/aws-solutions-library-samples/global-capacity-orchestrator-on-aws/blob/main/docs/adr/0003-dedicated-inference-response-streaming-path.md)

SNLI and MultiNLI serve as methodological references for distinguishing contradiction from other relations. ANLI informs the inclusion of difficult contrast cases. This release imports zero NLI examples because its labels concern coexistence under a project policy. [SNLI paper](https://nlp.stanford.edu/pubs/snli_paper.pdf) · [MultiNLI paper](https://aclanthology.org/N18-1101/) · [ANLI dataset](https://github.com/facebookresearch/anli)

## Reproduce and validate

Run from the repository root with Python 3.9+ and its standard library. On Windows, use `py -3` in place of `python` if needed.

```sh
python ml/dataset/generate_dataset.py
python ml/dataset/validate_dataset.py
```

The generator accepts `--output-dir` for isolated runs. The validator accepts `--input-dir` and checks UTF-8 decoding, schema, IDs, class counts, category coverage, source values, group boundaries, and normalized decision-pair duplicates, including reversed pairs. The three checked-in files reproduce byte for byte with Python 3.11.

## Independent test annotation

Status for this release is **pending human review**. An independent reviewer can export all 1,500 test inputs with empty review columns.

```sh
python ml/dataset/validate_dataset.py --export-test-review test-review.csv
```

For each row, assign `0`, `1`, or `ambiguous` in `review_label`. Use `review_notes` to quote the constraint or explain what context is missing. Preserve the ID and input fields. Verify the returned sheet after completing every row.

```sh
python ml/dataset/validate_dataset.py --check-test-review test-review.csv
```

The check requires complete coverage and lists ID-level disagreements or ambiguities. Adjudicate those cases, revise or remove ambiguous examples in a new dataset version, and regenerate before using the test score as a human-verified result.

## Embeddings and model comparison

Create identical input text for both models from the three text columns. For example, format them as `Project context: ...\nExisting decision: ...\nProposed decision: ...` and embed that text with `text-embedding-3-small`. Cache vectors by the exact text and embedding model. Use the CSV label as the target. Keep `id`, `source`, `group_id`, and `conflict_type` outside the model input and use them for tracing, split checks, and analysis.

Fit any feature preprocessing and both classifiers on `train.csv`. Select hyperparameters and the decision threshold using `validation.csv`. Compare the two models on the same `test.csv` with precision, recall, and F1 for the conflict class, a confusion matrix, and per-category results. Keep the seven test families fixed when comparing models.


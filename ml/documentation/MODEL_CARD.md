# Semantic Interaction MLP — Model Card

## Model identification

- Project: Team AI Orchestrator
- Experiment: EXP-15
- Checkpoint: 2cf3734af56d1ce76156
- Architecture: 301 → 32 → 16 → 1
- Framework: PyTorch
- Deployment format: ONNX
- Random seed: 123
- Best checkpoint: epoch 4
- Dropout: 0.3
- Learning rate: 0.001
- Weight decay: 0.01
- Batch size: 64
- Classification threshold: 0.36858537793159485

## Intended use

Detection of potential semantic conflicts between
project and architectural decisions.

The model is an advisory component.
Final decisions remain under human authority.

## Dataset

Version: 3.0.0-candidate.

- Train: 7,060 records
- Validation: 1,490 records
- Test: 1,490 records
- Challenge: 24 records
- Total: 10,064 records

Scenario families are separated across splits.
The dataset is predominantly synthetic.
Independent human annotation review remains pending.

## Preprocessing

1. Canonical decision and context serialization.
2. OpenAI text-embedding-3-small, 1536 dimensions.
3. Pair-6145-v1 feature construction.
4. Train-fitted standardization.
5. PCA reduction to 256 components.
6. Clean bidirectional NLI features: 6.
7. Scope applicability features: 6.
8. Symmetric NLI statistics: 15.
9. NLI-scope interaction features: 18.

Total MLP inputs: 301.

Final scores are averaged across AB and BA orderings.

## Evaluation

| Metric | Validation | Test | Challenge |
|---|---:|---:|---:|
| Accuracy | 0.828859 | 0.778523 | 0.708333 |
| Precision | 0.780320 | 0.738232 | 0.666667 |
| Recall | 0.915436 | 0.863087 | 0.833333 |
| F1 | 0.842495 | 0.795792 | 0.740741 |
| ROC-AUC | 0.901873 | 0.874570 | 0.868056 |

The threshold and checkpoint were frozen before
held-out evaluation.

The project performance targets were not fully met.
Validation metrics must not replace Test metrics.

## Explainability

Grouped permutation feature importance and SHAP
GradientExplainer were applied.

The most influential feature group was the
interaction between NLI scores and scope features.

SHAP explains transformed model inputs rather
than individual natural-language tokens.

Correlated and derived features limit causal
interpretation of importance values.

## Inference optimization

Measured mean latency for one preprocessed pair:

- PyTorch: 1.182064 ms
- ONNX Runtime: 0.146015 ms
- Speedup: approximately 8.10x

CPU, one thread, 30 warmup iterations and
200 measured iterations.

These measurements exclude embedding generation,
NLI inference, preprocessing and network latency.

## Bias and limitations

- Predominantly synthetic training data.
- Independent human label review is pending.
- Scope extraction is sensitive to dataset templates.
- Performance on natural real-world ADRs is unverified.
- Validation was repeatedly used for model selection.
- Challenge contains only 24 examples.
- Model scores are not calibrated probabilities.
- False positives may create unnecessary warnings.
- False negatives may leave conflicts undetected.
- Language and domain generalization are unverified.

## Ethical use

The model must not automatically approve,
reject or modify architectural decisions.

A no-conflict classification is not proof of
global project consistency.

Users should be informed about uncertainty,
evaluated evidence and model limitations.

Protect sensitive project content, credentials
and embedding data.

Do not log raw project content by default.

## Reproducibility

The frozen preprocessing objects, model checkpoint,
feature contract and ONNX model are included.

ONNX and PyTorch produced identical classifications
on Validation, Test and Challenge.

## Integration status

The proposed feature schema is
semantic-interaction-301-v1.

The internal backend inference API must be reviewed
and updated before production activation.

Real service integration, API security, automated
deployment and application test coverage are separate
engineering acceptance requirements.
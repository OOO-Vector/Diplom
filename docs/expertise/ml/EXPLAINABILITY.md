# Explainability, errors and ethical use

## Grouped permutation importance

For the selected PyTorch pair model, the final notebook permuted one group of features over Validation pairs, applying the same row permutation to both orientations. It ran ten repetitions per group using seed 42 and computed the difference from unpermuted ROC-AUC and thresholded F1. The archived results report the means and standard deviations. The interaction block shows the strongest dependence, followed by symmetric NLI statistics and PCA.

| Feature group | Mean ROC-AUC drop | Mean F1 drop |
| --- | ---: | ---: |
| NLI × scope interactions | 0.21000 | 0.17004 |
| NLI symmetric statistics | 0.06593 | 0.06357 |
| PCA embeddings | 0.03513 | 0.04234 |
| Scope | 0.00931 | 0.01192 |

The [full permutation table](evidence/grouped_feature_importance.csv) includes clean NLI and variability. Shuffling correlated or derived features can create implausible combinations and does not establish causal importance or imply that deleting a group and retraining would produce the same effect.

![Archived Validation permutation-importance chart](figures/feature_importance.png)

## SHAP

The original notebook used SHAP GradientExplainer on a wrapper that combines both orientations. It sampled 64 training pairs for the background and 128 Validation pairs for explanation, using seed 42 and 100 gradient samples. The archived export records 602 attributions per pair, one set of 301 for each orientation. The [mean absolute ranking](evidence/shap_importance.csv) places AB and BA interaction columns among its top four entries. Their absolute contributions are in the model's output space. The labels index engineered features, not tokens or project concepts. The saved plot and table are historical training evidence and were checked against the archive. Attribution calculations were not rerun.

![Archived GradientExplainer summary](figures/shap_summary.png)

## Interpretation in an ADR workflow

Classifier scores are uncalibrated. A high score signals a possible contradiction under the represented context. A low score does not establish project-wide consistency. Test yields 228 false positives and 102 false negatives, while Challenge yields five and two respectively. Domain and category error patterns may inform further review and cannot establish fairness or generalization. [Category error audit](evidence/errors-by-category.json) · [Dataset card and annotation protocol](DATASET_CARD.md)

The training corpus emphasizes English synthetic scope clauses. Production ADR descriptions may omit a scope qualifier, use organization-specific language, or exceed the context or NLI token limits. The pinned encoder may misread negation, conditional language or an unfamiliar technology. Retrieval can also omit applicable evidence. The system therefore retains current approved ADR versions and scope context for human review, distinguishes incomplete evidence, and requires authorized Owner approval. GPT-6 Luna can describe the persisted comparison with citations; its narrative is separate from the classifier and failure to generate it leaves the completed structured comparison available where safe.

Sensitive ADR content and embeddings are kept out of inference logs. Operator logs contain request-local correlation, lengths/dimensions, result/error metadata and model identity. Access to provider calls, evidence, and logs should follow the project's data handling rules. [Logging contract and smoke evidence](REPRODUCIBILITY.md#structured-logging)

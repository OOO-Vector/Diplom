# Experimental comparison and selection evidence

The 301-input model is the deployed EXP-15 checkpoint. Earlier runs explored alternative dimensions, compression, NLI, scope and ensembles. Values below identify representative archived rows and are tagged by evaluation split. The same row defines the metrics and threshold. EXP-09–11 reports seed means; other Validation rows represent individual configurations or ensemble members as indicated. Missing historical metrics are left unreported.

| Experiment / variant | Features and configuration | Evaluation | Accuracy | Precision | Recall | F1 | ROC-AUC |
| --- | --- | --- | ---: | ---: | ---: | ---: | ---: |
| EXP-05/06 Logistic Regression | Standardized pair-6145 features, C=1, max iterations 2,000. EXP-06 notebooks compare it with compact 32/16 MLP on Validation | Numeric comparison export unavailable | — | — | — | — | — |
| EXP-09–11 Logistic Regression audit | C=0.1, max iterations 1,000, train-only grouped out-of-fold predictions | Training diagnostic | — | — | — | — | 0.6260 |
| EXP-09–11 PCA | One 16-unit hidden layer, dropout 0.20, lr 0.001, wd 0.01, batch 64 | Validation, seed mean | — | — | — | 0.7302 | 0.7657 |
| EXP-09–11 hybrid | 32/16, dropout 0.40, lr 0.0003, wd 0.01, batch 64 | Validation, seed mean | — | — | — | 0.7180 | 0.7508 |
| EXP-12A scope PCA | 268 inputs, 32/16, dropout 0.20, lr 0.001, wd 0.01, batch 64, seed 42 | Validation | 0.7785 | 0.7329 | 0.8765 | 0.7983 | 0.8661 |
| EXP-12B clean hybrid | 268 inputs, 64/32, clean NLI and scope, dropout 0.30, lr 0.001, wd 0.01, batch 64, seed 42 | Validation | 0.8268 | 0.7902 | 0.8899 | 0.8371 | 0.8969 |
| EXP-13 clean hybrid ensemble | Three 64/32 clean-hybrid seeds | Validation | 0.8282 | 0.7846 | 0.9047 | 0.8404 | 0.9050 |
| EXP-14 threshold exploration | EXP-13 configuration, selected threshold 0.37817437450091046 | Validation | 0.8282 | 0.7846 | 0.9047 | 0.8404 | — |
| EXP-15 interaction ensemble | Three 32/16 models with PCA, clean NLI, scope and interactions | Validation | 0.8275 | 0.7729 | 0.9275 | 0.8432 | 0.9027 |
| EXP-15 selected checkpoint | 301 inputs, 32/16, dropout 0.30, lr 0.001, wd 0.01, batch 64, seed 123 | Validation | 0.8289 | 0.7803 | 0.9154 | 0.8425 | 0.9019 |
| EXP-15 frozen release | Same checkpoint and Validation threshold | Test | 0.7785 | 0.7382 | 0.8631 | **0.7957920792** | 0.8746 |
| EXP-15 frozen release | Same checkpoint and Validation threshold | Challenge | 0.7083 | 0.6667 | 0.8333 | 0.7407 | 0.8681 |

![Selected validation configurations from saved result files](figures/experiment-comparison.svg)

The notebook uses explicit configuration sweeps, including seeded manual sampling of configurations in EXP-09–11 and seed comparisons later. The EXP-15 result register supports choosing a single model with the best worst-target ratio in the saved candidates (0.9751), while the EXP-13 ensemble has higher AUC. The selected EXP-15 checkpoint uses AdamW with unweighted BCEWithLogitsLoss, ReLU, shuffled batches, max 40 epochs and early stopping after 5 epochs without ROC-AUC improvement greater than `1e-5`. It restored the best AUC checkpoint (epoch 4) and selected the threshold on the averaged AB/BA Validation scores. The earliest SRS hyperparameters and the final fitted configuration are distinct. [Model configuration](../../../ml/model/model_config.json) · [Checkpoint history](evidence/history.csv) · [Learning curves](figures/learning-curves.svg)

The retained evidence includes [EXP-09–11 architecture](evidence/architecture_comparison.csv) and [sweep](evidence/hyperparameter_search.csv), [EXP-12A](evidence/exp-12a-results.csv), [EXP-12B](evidence/exp-12b-results.csv), [EXP-13](evidence/exp-13-ensemble-results.csv), the [EXP-14 threshold](evidence/exp-14-threshold.json) and [curve](figures/threshold_analysis.png), and [EXP-15 individual runs](evidence/exp-15-individual-models.csv) and [model selection](evidence/exp-15-results.csv). The [archived release comparison](../../../ml/evaluation/final_comparison.csv) reports Validation, Test and Challenge for the selected checkpoint. The final notebook records TensorBoard training loss, validation loss and validation AUC. A [selected event file](evidence/events.out.tfevents.1796317595.10b65a8dd1f7.5866.37) is retained byte-for-byte; the release contains 39 distinct run files plus a duplicate of the selected run in the checkpoint directory. The event file can be inspected with TensorBoard using the reproduction commands.

A fresh, identical-split and identical-feature Test comparison with the classical baseline remains an academic gap under NFR-ML-004. The train-only Logistic Regression AUC in the table has a different protocol and purpose. Validation was repeatedly reused, and the archive lacks a custody record for all original notebooks and Test access. A check of all 1,490 EXP-14 error IDs identified Validation as that artifact's split. The historical threshold figure visualizes EXP-14 only. The final threshold is recorded in the EXP-15 selection table and applied unchanged in each frozen evaluation. [Audit procedure](REPRODUCIBILITY.md#verify-the-corpus-and-frozen-evaluation)

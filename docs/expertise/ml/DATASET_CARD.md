# Dataset card — ADR conflict pairs

## Identity and provenance

The frozen dataset is `3.0.0-candidate`. The verified [release dataset manifest](../../../ml/research/dataset_manifest.json) has SHA-256 `536a531548b82130709cbfde38497b771cf8d158aeeacfe5fbaa5f56c9ab4e64`. The earlier v2 synthetic rows retain source field values. The candidate generator expanded 112 existing policy-card families and introduced 84 authored families, with 40 scope variants per eligible card and generator seed 47033. The groups are policy/scenario families. Train, Validation and Test include authored patterns and earlier LLM-synthetic records. Challenge has 12 distinct families of earlier LLM-synthetic examples and is reported as a separate stress set. No source was verified as an independently annotated real-world ADR corpus.

| Split | Rows | Compatible / conflict | Groups | CSV SHA-256 |
| --- | ---: | ---: | ---: | --- |
| Train | 7,060 | 3,530 / 3,530 | 166 | `412e4813aaeb43f2e539f1a590c3d70be495cf8ce4c49a85c37dda6c19798bf8` |
| Validation | 1,490 | 745 / 745 | 36 | `099188b4b5288d0280dfbca3ffb0316a98987418315913eab1264703e79989ab` |
| Test | 1,490 | 745 / 745 | 36 | `d4baaaef01e4140a576f371fea78802bcd8b7f4f04ff4f0532e971528a92486d` |
| Challenge | 24 | 12 / 12 | 12 | `397e02daa4e8d3bb744600cc27fc99d645ff8413d732d609a15952abb5c8de8a` |

The three main splits total 10,040 examples. Including Challenge yields 10,064. Train covers 70.32% of the main split by rows, with 14.84% each for Validation and Test. Records contain pair ID, decision A, decision B, project context, binary label, category, family and source. The categories are API, Architecture, Business Logic, Database, Infrastructure, Security and Technology. Same-scope decisions may conflict, intersecting applicability may create a conflict over part of the scope, and disjoint independent applicability may permit both. Some same-scope counterfactuals are compatible. The frozen representation and its input normalization are documented in the [ML report](ML_REPORT.md#3-frozen-feature-pipeline).

## Checks executed

The [audit script](../../../ml/expertise/audit.py) verified the corpus archive and per-split checksums, class/family counts, ID uniqueness, family isolation, identical and reversed normalized pair/context keys, label consistency on the same input key, cross-split normalized pair overlap, row-to-provenance mapping and alignment of Test/Challenge predictions with the corpus. Normalization uses NFC, case folding and collapsed whitespace for audit comparisons. The [complete audit output](evidence/full-dataset-audit.json) records the successful checks and measured counts for Train, Validation, Test and Challenge. The supplied corpus validation report separately records preserved v2 rows, same- and reverse-order uniqueness, no cross-split identical normalized statements and aligned blind-review files. These string-level checks leave potential paraphrase or semantic leakage, template correlation and label accuracy unresolved.

The historical EXP-09–11 [Train and Validation diagnostic](evidence/dataset_audit.json) covers those two splits and recorded zero cross-split matching IDs, groups, pair-plus-context keys or pair-only keys. It flagged 2,875 possible issues with Cleanlab-style diagnostics (out-of-fold AUC 0.6260) and removed zero examples automatically. Nearest-neighbor flags and diagnostic confidence are prompts for annotation review. Training was fitted using the original group split and the final EXP-15 threshold was chosen using Validation. The [comparison notes](EXPERIMENT_COMPARISON.md) describe what the archived records can establish about historical Test use.

## Independent annotation review

The candidate labels are pending independent human review. The [12-pair review starter](evidence/annotation-sample.csv) selects the first entry for each of 12 distinct groups in the archived EXP-09–11 blind queue. Labels and notes are blank. This small, nonrandom diagnostic sample helps train reviewers and is unsuitable for estimating overall agreement. The source corpus provides full blind forms for each split.

1. Recruit two independent reviewers familiar with ADRs and give them only the two decisions and context. Keep expected labels, model scores and split performance hidden.
2. Ask each reviewer to assign compatible, conflict or insufficient evidence, and record the affected applicability and reason. Include disjoint and overlapping scope, paraphrases, ordinary contradictions and under-specified context.
3. For an agreement study, draw a separate stratified sample across families, categories and source types. Record the sampling seed, sample size, inclusion probabilities, raw agreement and Cohen’s kappa with the disposition of ambiguous examples.
4. Adjudicate disagreements using a third reviewer and record the final rubric and rationale in a separately versioned review artifact. Preserve the frozen dataset, scores and threshold during this process.

Balanced synthetic English uses language and scope patterns that may be rare in natural ADRs. Source licensing and consent for broader redistribution of inherited content have not been independently established. The student should supply read-only, authorized access to the full corpus for examination and should request explicit clearance before public redistribution. [Artifact access and checksums](REPRODUCIBILITY.md#external-artifacts)

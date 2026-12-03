# Submission checklist

| Item | Evidence or action |
| --- | --- |
| Repository | [OOO-Vector/Diplom](https://github.com/OOO-Vector/Diplom), branch `feat/ml-expertise-package`. |
| Exact reviewed revision | Open the [PR #75 checks](https://github.com/OOO-Vector/Diplom/pull/75/checks) and download the latest successful `ml-coverage` artifact for the PR head. Its `SUBMISSION_CHECKLIST.md` records the immutable source SHA and CI checkout SHA alongside the matching reports. |
| Entry point and report | [Expertise matrix](../MACHINE_LEARNING.md), [ML report](ML_REPORT.md) and [README](../../../README.md). |
| Model artifact | The [ONNX model](../../../ml/model/model.onnx), [runtime manifest](../../../ml/artifact-manifest.json) and [preprocessing](../../../ml/preprocessing) are available in Git. Acquire the checksum-pinned NLI snapshot before offline execution. |
| Dataset and release | Supply the exact original `ML-01_Dataset_v3_candidate.zip` and `TeamAI_ML_Production.zip` via authorized read-only sharing. See the [SHA-256 inventory](REPRODUCIBILITY.md#external-artifacts) and [full Train, Validation, Test and Challenge audit](evidence/full-dataset-audit.json). |
| Training notebook | Supply the inspected `TeamAI_ML_Final (1).ipynb` and `TeamAI_ML_Experiment_06.ipynb` if the expert needs to examine training or the historical baseline. The original complete training-time caches and a clean rerun remain unverified. |
| Tests, coverage and CI | [Verification results and commands](REPRODUCIBILITY.md#coverage-tests-parity-and-benchmarks) and [ML quality runs](https://github.com/OOO-Vector/Diplom/actions/workflows/ml-quality.yml). The matching `ml-coverage` artifact contains `coverage.xml`, `html/index.html` and the revision-specific checklist. |
| Demonstration | [Isolated offline CLI and private HTTP](REPRODUCIBILITY.md#cache-reviewer-demo-and-private-service). Earlier [live ML](../../../ml/evaluation/LIVE_E2E_REPORT.md) and [live ML with generation](../../testing/GENERATIVE_LLM_LIVE_E2E_REPORT.md) reports give model, provider, PostgreSQL, exact citations and Owner review evidence. |
| Access or deployment | Provide expert read access to repository and Actions artifacts. Verify that Docker image/base and NLI cache inputs are available in the review environment. Optional new-text live demo requires explicitly authorized credentials and an isolated Compose deployment. No persistent external deployment URL was verified. |
| Limitations | Independent review of synthetic labels, final matched Logistic Regression benchmark, full training replay and production CD remain open. Test reached only the SRS Recall target. |

## Student actions before submission

- [ ] Use the source SHA and CI links from the revision-specific checklist in `ml-coverage` when submitting.
- [ ] Test reviewer permissions for the repository, evidence files and Actions reports with an authorized account.
- [ ] Share approved read-only copies of the release, corpus and original notebooks. Check the checksums and verify that the reviewer can open the archive. Keep credentials and unrelated notebook content outside the submission.
- [ ] Choose the key-free offline demo or arrange explicit authorization for a fresh live provider call if the expert requests it.

The dossier, frozen runtime and offline demo are technically ready for review. Final submission readiness depends on granting access and providing the external source files above. Independent annotation and matched-baseline evaluation should be disclosed as open.

## Suggested submission message

> Dear [Expert name],
>
> Please find the Machine Learning expertise package for Team AI Orchestrator at [repository or PR link], revision [reviewed SHA]. Start with the Machine Learning expertise matrix for the academic report, experimental evidence, coverage and offline demonstration. The original release, dataset and training notebook are available at [authorized read-only links]. The frozen model is advisory; the report records the achieved Recall target and the remaining evaluation limitations.
>
> Best regards,
>
> [Student name]

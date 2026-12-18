# Final application release acceptance

Baseline reviewed on 2026-12-18: PR [#109](https://github.com/OOO-Vector/Diplom/pull/109), exact source `2338b7e256d0a38fae1906b2b758d7fc2cce2abe`. The branch is `verify/release-acceptance`. The PR ref was verified against GitHub and fetched locally. Qualification was still running when the baseline was selected. Repeat identity and CI checks on the final candidate before execution.

## Operator package

| File | Purpose |
|---|---|
| [Environment](environment.md) and [template](demo.env.example) | Four-image isolated Linux environment, credentials, spend controls and startup checks |
| [Scenario](scenario.md) | Ordered, reproducible live acceptance with expected outcomes and evidence |
| [Specification v1](fixtures/smartcampus-v1.txt), [v2](fixtures/smartcampus-v2.txt), [knowledge](fixtures/operations-note.txt), [demo data](fixtures/demo-data.md) | Synthetic inputs and explicit expected facts |
| [Video script](video-script.md) | Academic defense recording and requirement coverage |
| [Recovery review](recovery-review.md) | Runbook findings and disposable recovery rehearsal |
| [Evidence sheet](evidence.md) | Per-case results and release decision |
| [Retained PostgreSQL defect](postgres-retain-defect.md) | Exact lines, root cause, minimal proposed change and executed shell-only verification |
| [teamai-video-demo checklist](teamai-video-demo-checklist.md) | Host prerequisites, exact candidate deployment inputs and operator actions |
| [Academic evidence index](academic-evidence-index.md) | Mandatory checks, essential video excerpts, additional evidence and paid operation envelope |

## Readiness decision

Application release remains NO-GO pending exact-image qualification, provenance and live provider acceptance, approved scope and operator sign-off. Full-stack remains NO-GO; the readiness report records 27 High findings in optional observability. The candidate application contains PostgreSQL with pgvector, Backend, Caddy/Edge and Wolfi ML. Project analytics via PostgreSQL and SSE are included. Operational telemetry has its own academic evidence and release gate.

Reviewed [application readiness](../../security/public-release/APPLICATION_RELEASE_READINESS.md), [GCP runbook](../../security/public-release/APPLICATION_RELEASE_GCP_RUNBOOK.md), [SRS](../../requirements/SRS.md), [OpenAPI](../../api/openapi.yaml), [ML API](../../api/ml-inference.openapi.yaml), [controlled decomposition](../SMARTCAMPUS_DECOMPOSITION_ACCEPTANCE.md), [GitHub live acceptance](../GITHUB_LIVE_ACCEPTANCE_2026-12-05.md), [analytics pilot](../REAL_TIME_ANALYTICS_E2E_REPORT.md), [assistant live acceptance](../../expertise/assistant/evidence/LIVE_ACCEPTANCE_2026-12-04.md) and the [memory](../../architecture/Memory_ADR_MVP.md)/[conflict](../../architecture/Conflict_Assistant_MVP.md) contracts.

The same PR ref was verified again before the documentation commit. Qualified source tree is `bc772f9ea97568d1da5dce14b1a0bdfca1b68074`. GitHub Actions subsequently reported:

| Workflow | Result |
|---|---|
| [Application-only release qualification](https://github.com/OOO-Vector/Diplom/actions/runs/50375692968) | SUCCESS. [Evidence artifact](https://github.com/OOO-Vector/Diplom/actions/runs/50375692968/artifacts/17263506817), exact head, archive SHA-256 `43c58f777799bdb322eeec20249f77b302ffdfc0e49f6f0ed9e4642e865fbbc3` as reported by GitHub; downloaded contents not independently verified here. |
| [Backend quality](https://github.com/OOO-Vector/Diplom/actions/runs/50375693094) | SUCCESS |
| [Frontend quality](https://github.com/OOO-Vector/Diplom/actions/runs/50375692584) | SUCCESS |
| [Release secret scan](https://github.com/OOO-Vector/Diplom/actions/runs/50375697235) | SUCCESS |
| [Release dependency scan](https://github.com/OOO-Vector/Diplom/actions/runs/50375692380) | SUCCESS |
| [Final release qualification](https://github.com/OOO-Vector/Diplom/actions/runs/50375692710) | FAILURE. Grafana and Tempo raw security gate steps failed; Prometheus job succeeded, stack qualification skipped. |
| [Production container verification](https://github.com/OOO-Vector/Diplom/actions/runs/50375692589) | In progress at last observation |
| [Observability configuration](https://github.com/OOO-Vector/Diplom/actions/runs/50375692825) | In progress at last observation |

This confirms technical application qualification on the baseline, separate from provenance, provider acceptance and release authorization. The earlier failed application qualification used evaluator variables across the backend test JVM; the current successful application run is on the isolated-settings revision.

The prior live records are historical evidence on different revisions. Local machine has no Docker command available. No candidate containers, provider requests, GitHub writes, recovery or production actions were executed during preparation. The operator must supply an isolated Linux/amd64 host and the exact qualified images. See evidence sheet for remaining blockers.

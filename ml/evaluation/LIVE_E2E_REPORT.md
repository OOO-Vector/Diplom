# EXP-15 live end-to-end smoke report

The live smoke passed on 3 December 2026 (Europe/Vilnius) at commit `ac469755e23aa459dd0dcfb5c9b7dbeb11ee8dde`. The real OpenAI embedding provider indexed project knowledge and supplied vectors for the frozen EXP-15 classifier. The conflict operation completed and its evidence was verified in PostgreSQL.

## Execution environment

- Windows with PowerShell 7.6.10, Docker Engine 28.1.1 and Docker Compose 2.36.0-desktop.1. The isolated `teamai-ml-smoke-live` project ran Linux containers.
- Java 21 (Eclipse Temurin), PostgreSQL 16 with pgvector, and the private CPU FastAPI service with ONNX Runtime. The model loaded from the read-only, cached NLI snapshot and passed a separate startup prediction with Docker networking disabled.
- The smoke used disposable text and the real `text-embedding-3-small` endpoint. PostgreSQL showed two active index generations of 1,536 dimensions and one chunk each, for the manual source and the approved ADR.

From the repository root, run the following with an authorized key already present in the PowerShell process and the pinned snapshot cached. See the [deployment instructions](../README.md#windows-powershell-deployment-smoke) for first-time setup.

```powershell
pwsh -NoProfile -File ml/smoke-compose.ps1 -Project teamai-ml-smoke-live -BackendPort 18083 -PostgresPort 15435 -UseCachedNli -RunLive
```

## Model identity

| Field | Verified value |
| --- | --- |
| Name and experiment | Semantic Interaction MLP, EXP-15 |
| Version and algorithm | `2cf3734af56d1ce76156`, `mlp` |
| Feature schema | `semantic-interaction-301-v1` |
| Embedding model and dimensions | `text-embedding-3-small`, 1,536 |
| NLI snapshot | `cross-encoder/nli-deberta-v3-small@fa2804872c3b4bd748f38c0185cc85775361e735` |
| ONNX artifact SHA-256 | `ccb67bb7ed841df77e7021059a349fbb8fe373fca2f1c70b3ae403eaee7be59d` |
| Runtime manifest SHA-256 | `94b0c1ae6b4d3105c496b8911156b5193ba39b367f3e20d85cd84059ce68a16a` |
| Configuration revision | `1` |
| Frozen threshold | `0.36858537793159485` |

The Compose `/ready` identity matched the expected bundle before registration. A second registration kept revision `1`. PostgreSQL stored the exact identity and revision on the conflict check.

## Operations and PostgreSQL evidence

| Operation | Operation ID | Result | Input tokens |
| --- | --- | --- | ---: |
| Index manual document | `54206503-34e9-44e9-9539-f1c6ebd13653` | Active index generation | 16 |
| Check first ADR | `6315dae1-cccb-472c-81c1-f1d9bd2f4470` | `insufficient_context` with an empty approved set | `null` |
| Index approved ADR | `44bd2ca4-5304-4cb8-a078-fe51e273c269` | Active index generation | 35 |
| Check second ADR | `fe5fae74-140b-400e-b00b-04ace25fdf75` | `possible_conflict` | 80 |

All four operations had status `completed` and exactly one attempt. OpenAI reported **131 input tokens** in total. Output tokens remained SQL `NULL` for all operations. The first check had no indexed approved ADR to compare, so its token fields remained SQL `NULL`.

- The first check `840db478-3fca-4f28-85ca-187be915e679` preceded Owner approval. Review `34b68dba-547d-449d-8103-503dbbcd06a8` recorded `approve` with explicit acknowledgment of insufficient context. ADR version `8b2f39e1-86a7-4d70-bdf0-40ada7046268` became the current approved version.
- The second check `67dd3771-35ad-454c-89d8-6207a0e4e3d2` was current when verified. The persisted pair prediction was `conflict`, with score **`0.7575911283493042`** and threshold **`0.36858537793159485`**.
- Evidence row `557a956e-7c40-47ac-99c0-c70b1ea2be64` linked the check to that exact approved ADR version, source version `6c743433-1c16-491e-9ea4-b9559d431a0b` and chunk `27128a9e-f7f6-495e-9b19-fdfb12b553f9`. A read-only transaction joined the operations, reviews, active knowledge generations, conflict checks, evidence and predictions to verify these records.

## Remaining limitations

The optional explanation recorded `failed` with `PROVIDER_UNAVAILABLE`. Classification, evidence and reported token usage were persisted. The smoke verifies one live conflict comparison with disposable ADRs. It does not measure production accuracy, load capacity or explanation quality. The frozen evaluation results and pending independent review of the predominantly synthetic dataset are covered in the [ML evaluation notes](../README.md#verification-and-performance). The disposable stack was stopped after verification.

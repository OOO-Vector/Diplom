# Testing, contracts and coverage

## Final submission verification correction

The newer recovered [run 47337821948](https://github.com/OOO-Vector/Diplom/actions/runs/47337821948) tested synthetic PR merge `d51e3e6ff6e770570bedce635c37d06b3dffba62` for head `c530b01ffd15b743508ca8c65deccc9e0d5dae96`. Its XML confirms 217 main tests (137 PostgreSQL integration, 80 other JVM checks), 51 schema checks and 7 security spike checks: **275**, zero failures/errors/skips. Business LINE is **3,776/4,120 = 91.65%**, whole backend 4,043/4,404 = 91.80%. These are historical mixed-main-suite measurements, not unit-only coverage. The backend/API trees for that historical run match deployed baseline `9fd7a02`. The current isolated measurement is recorded separately below. See [exact provenance and retained counters](submission/evidence/VERIFICATION.md).

## Reproduction and scope

Run the complete backend verification from `backend/` with Java 21, Node.js 24 and Docker Linux containers.

~~~powershell
.\gradlew.bat clean check bootJar
python tools/coverage_summary.py build/reports/jacoco/test/jacocoTestReport.xml
~~~

Unit tests cover graph validation, in-process admission, Core services and execution slots. Provider envelopes are exercised by component tests with loopback HTTP fixtures. Integration tests exercise authenticated HTTP and PostgreSQL 16 plus pgvector for permission, version, settlement, retry, rollback and concurrency behavior. `schemaTest` separately covers real migrations and SQL grants. `securitySpike` verifies selected Java security libraries and protocol assumptions. The `openApiValidate` task lints the public API and private ML contract.

The original isolated audit passed 60 cases with 12.01% seven-module line coverage. The first remediation passed 98 cases and measured 23.94% in the business-logic inventory. At `a97538d89f2db4b1fa9756909cdd7a3e12a720e4`, 339 isolated cases passed and business-logic line coverage reached 75.82% (2,879/3,797), with branch coverage of 58.80% (1,513/2,573). The unchanged seven-module scope reached 70.87% (2,920/4,120 lines). The mandatory 70% line threshold and 75% remediation target are met. [Current measurement and reproduction](submission/evidence/BUSINESS_LOGIC_REMEDIATION.md), [original audit](submission/evidence/UNIT_TEST_COVERAGE.md).

## Coverage definitions

- **Whole backend** is the complete JaCoCo Java main-source report.
- **Business scope** includes every class in `core`, `operations`, `planning`, `github`, `memory`, `ai` and `analytics`, including transport/persistence classes and difficult worker paths. It excludes only the generic bootstrap and `infrastructure` package from this aggregate. Infrastructure security and telemetry are reported separately.
- **Core** keeps its existing separate **70%** minimum. The new business gate is **80%**. The unchanged ML test line gate is separate.
- Context Engine, Conflict/ADR and Assistant subtotals are explicit source-file subsets that can overlap other categories. Use the script's output to see executed lines and denominators in each scope.

[CI workflow and evidence](CI_CD.md) · [Verification status and blockers](SUBMISSION_CHECKLIST.md)

## Earlier historical run on 4 December 2026

GitHub Actions ran the PR for head `75d1adf1348aa7d5a25961bbee23fb2ef7d9a81d` against `develop` (the head is not necessarily the synthetic merge checkout) using Ubuntu 24.04, Temurin 21, Node.js 24 and Docker/Testcontainers. `clean check bootJar` passed. The previous runner attempt received HTTP 429 from Maven Central while resolving Gradle plugins. Retrying on GitHub Actions completed the suite. The Windows attempt encountered a native memory allocation failure and did not provide verification evidence. [Workflow and checkout revision](https://github.com/OOO-Vector/Diplom/actions/runs/47220715142) · [JUnit, OpenAPI and JaCoCo XML/HTML](https://github.com/OOO-Vector/Diplom/actions/runs/47220715142/artifacts/15780978251)

| Suite | Passed |
| --- | ---: |
| `test`, PostgreSQL-backed integration | 133 |
| `test`, other JVM checks including isolated application logic and contract cases | 76 |
| `schemaTest` | 51 |
| `securitySpike` | 7 |
| Total JVM cases | 267 |

Zero failures, errors or skips. Both public and private OpenAPI lint checks and both Java JaCoCo gates passed. The separate [ML quality workflow](https://github.com/OOO-Vector/Diplom/actions/runs/47220714969) passed 23 tests and reported 83.91% line coverage. That workflow uses controlled NLI test fixtures and runs the actual frozen ONNX model. The [Compose smoke](https://github.com/OOO-Vector/Diplom/actions/runs/47220715007) exercises the pinned NLI snapshot and actual ONNX model together.

| Executable lines | Covered | Total | Coverage |
| --- | ---: | ---: | ---: |
| Whole backend | 4,015 | 4,376 | 91.75% |
| Business modules | 3,750 | 4,094 | 91.60% |
| AI adapters | 371 | 418 | 88.76% |
| Analytics | 185 | 207 | 89.37% |
| Core | 333 | 344 | 96.80% |
| GitHub integration | 761 | 862 | 88.28% |
| Memory | 950 | 1,019 | 93.23% |
| Operations | 523 | 599 | 87.31% |
| Planning | 627 | 645 | 97.21% |
| Infrastructure security | 248 | 263 | 94.30% |
| Context Engine | 88 | 92 | 95.65% |
| Conflict detection and ADR freshness | 278 | 300 | 92.67% |
| Assistant | 348 | 360 | 96.67% |
| New Java telemetry and scrape security | 59 | 60 | 98.33% |

### Decomposition reliability candidate

PR #86 was synchronized with `develop` at `997eb8b0f89d7baee23f1fd902e9a2bdfc38bc2f`. The tested source revision is `8ec9bc02d30d7f48658fcd330a10f5f2727c30b0`. The original PR #88 metrics above remain tied to their own revision. The source inclusion inventory and the Gradle gates are identical to the synchronized base; the decomposition production changes add executable lines to the same source scope.

| Isolated scope | Lines | Branches | Methods | Instructions |
| --- | ---: | ---: | ---: | ---: |
| Business responsibilities | 2,955/3,867 (76.42%) | 1,573/2,641 (59.56%) | 821/1,106 (74.23%) | 22,361/30,241 (73.94%) |
| Seven business modules | 2,996/4,198 (71.37%) | 1,585/2,761 (57.41%) | 847/1,233 (68.69%) | 22,810/32,527 (70.13%) |
| Whole backend | 3,023/4,482 (67.45%) | 1,600/2,909 (55.00%) | 858/1,352 (63.46%) | 23,024/34,369 (66.99%) |

The isolated suite passed 347 cases, with zero failures, errors or skips. The in-memory SmartCampus response check verifies all nine source requirements, 12 nodes, eight dependencies and one usage observation. Other cases verify the original evidence strings, deferred persistence, rejected fabricated evidence, correlated settlement and explicit retry admission. API lint, the seven security spike cases and the backend JAR passed locally. The frontend passed 59 cases, lint and production build. Local Docker did not expose its Linux Engine socket, which blocked PostgreSQL test execution. [PR #86 checks and revision-specific JUnit/JaCoCo artifacts](https://github.com/OOO-Vector/Diplom/pull/86/checks) provide the complete CI verification. The [controlled live SmartCampus procedure](../../testing/SMARTCAMPUS_DECOMPOSITION_ACCEPTANCE.md) remains pending separate authorization and a matching deployed revision.

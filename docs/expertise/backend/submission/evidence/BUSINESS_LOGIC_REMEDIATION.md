# Business logic unit coverage remediation

The mandatory university criterion says: “Cover the business logic of your application with unit tests. The minimum required code coverage is 70%. Use code coverage analysis tools to confirm this number.” The remediation target is 75%. The historical combined 80% CI gate and the separate Core gate continue to check their original suites.

## Scope and reproducibility

[The class inclusion and exclusion inventory](../../../../../backend/tools/business_logic_scope.tsv) assigns every production source file a decision and responsibility. Domain invariants, application use cases, authorization and admission rules, task and publication state transitions, scheduling decisions, analytics calculations and provider-acceptance policies enter the business-responsibility denominator. The analysis uses JaCoCo source-file counters so nested records or multiple class files on the same line cannot double-count that line. Declarative interfaces can have no executable lines.

When infrastructure and a business rule share a file, every executable line in the file enters the denominator. This keeps `OperationStore` and `BacklogStore` (retry and freeze semantics), `ContextEngine` (evidence policy), `AnalyticsReadModel` (membership and measurement semantics), `GitHubClient` (bound repository and remote-effect matching), and `OpenAiResponses` (response acceptance and usage accounting). Controllers that enforce business input or workflow rules also enter. Excluded files handle standalone protocol plumbing, representation, framework configuration, telemetry or credential primitives. For example, `ProviderHttp` supplies generic HTTP deadlines and a body cap while `OpenAiResponses` decides whether a provider result can be accepted. `ActiveUserFilter` and the admission limiters are included even though they are under infrastructure. The legacy seven-module denominator is still reported independently.

From `backend/` with Java 21 and Python:

```powershell
.\gradlew.bat jacocoUnitTestReport --rerun-tasks --console=plain
python tools/coverage_summary.py --unit-audit build/reports/jacoco/unitTest/jacocoUnitTestReport.xml
python tools/business_logic_coverage.py build/reports/jacoco/unitTest/jacocoUnitTestReport.xml
.\gradlew.bat check bootJar --console=plain
```

The original [unit audit](UNIT_TEST_COVERAGE.md) records the classification of the inherited suites. The added unit classes listed below invoke concrete classes directly with Mockito collaborators, in-memory JSON or row fixtures, and controlled clocks/execution. No added test starts a Spring context, real socket, database, container or provider. The row-fixture cases verify policy and mapping in Java. PostgreSQL integration tests remain responsible for SQL, locking and transactional behavior.

| Added unit class | Cases | Behavior |
| --- | ---: | --- |
| `ProjectAccessTests` | 3 | Active actor lookup, concealed membership and project-lock ordering |
| `OperationsPolicyTests` | 11 | Replay and digest, archived/active operations, capacity, retry authorization, lease fencing, revoked access, terminal vs transient failures and usage |
| `BacklogWorkflowTests` | 4 | Allowed transition only after prerequisites finish, skipped review rejection and empty graph validation |
| `ConflictDecisionTests` | 4 | Empty and partial evidence, generation changes, invalid classification and deferred settlement |
| `GitHubScopeTests` | 7 | Archive permission, concealment, exact revisions and idempotency key validation |
| `GitHubPublicationPolicyTests` | 2 | Canonical selection digest, replay before mutable state, duplicate selection rejection |
| `AnalyticsReadModelTests` | 3 | Project scope, missing vs measured zero and terminal denominators |
| `GenerativePayloadTests` | 4 | Schema, integer and Unicode bounds, supplied citations and intent arbitration |

## Historical verification

Downloaded the original [PR #84 JUnit and JaCoCo artifact](https://github.com/OOO-Vector/Diplom/actions/runs/47337821948/artifacts/15843560270) and recounted 217 main, 51 schema and 7 security cases (275 total). The [artifact provenance](VERIFICATION.md) identifies the actual checkout as `d51e3e6ff6e770570bedce635c37d06b3dffba62`. The original PR #88 unit-only baseline was 60 passing cases at `a38e26240065bf24a04c20c6b50786428baa9f86`. Running the business-responsibility definition on its independent JaCoCo XML gives 497/3,797 lines (13.09%) and 321/2,573 branches (12.48%).

| Historical coverage | Lines | Branches |
| --- | ---: | ---: |
| Whole backend combined | 4,043/4,404 (91.80%) | 2,013/2,837 (70.96%) |
| Seven business modules combined | 3,776/4,120 (91.65%) | 1,894/2,689 (70.44%) |
| Seven business modules unit-only baseline | 495/4,120 (12.01%) | 312/2,689 (11.60%) |
| Business-responsibility unit-only baseline | 497/3,797 (13.09%) | 321/2,573 (12.48%) |

The [failed scan on PR #88](https://github.com/OOO-Vector/Diplom/actions/runs/47379768398/job/145204396185) stopped in “Inventory actual runtime dependencies.” Maven Central returned HTTP 429 for Gradle plugin dependencies, including Spring Boot tooling, Commons Compress and Spring Core. The scanner step was never reached. Neither this work nor the earlier measurement changes runtime dependencies. The failed run supplies no new vulnerability finding or clean scan.

## First remediation baseline

Tested code revision: `f3113fb01bfdd61b4f254308af11809ebabd3472` (integrated into initial PR head `b162fd8bc668d6cfb2fe2ee4262547f45f0e0498`). Windows with Java 21.0.12.1 and Gradle wrapper 9.8.2. The independent `unitTest` execution passed **98 cases** (38 added, zero failures, errors or skips); `securitySpike` passed **7** cases. `jacocoUnitTestReport`, `openApiValidate` and `bootJar` completed successfully at the same revision.

| Independent unit scope | Lines | Branches | Methods | Instructions |
| --- | ---: | ---: | ---: | ---: |
| Business responsibilities | 909/3,797 (23.94%) | 539/2,573 (20.95%) | 307/1,093 (28.09%) | 6,281/29,729 (21.13%) |
| Seven business modules | 918/4,120 (22.28%) | 530/2,689 (19.71%) | 326/1,219 (26.74%) | 6,528/31,974 (20.42%) |
| Whole backend | 944/4,404 (21.44%) | 545/2,837 (19.21%) | 336/1,338 (25.11%) | 6,738/33,816 (19.93%) |

The module breakdown below uses the unchanged seven-module definition.

| Module | Lines | Branches |
| --- | ---: | ---: |
| Core | 235/345 (68.12%) | 104/152 (68.42%) |
| Operations | 261/624 (41.83%) | 143/462 (30.95%) |
| Planning | 171/645 (26.51%) | 135/443 (30.47%) |
| GitHub | 35/862 (4.06%) | 21/646 (3.25%) |
| Memory | 96/1,019 (9.42%) | 56/519 (10.79%) |
| AI | 64/418 (15.31%) | 54/369 (14.63%) |
| Analytics | 56/207 (27.05%) | 17/98 (17.35%) |

The local full pipeline attempt reached `:test` and was interrupted after Testcontainers stalled waiting for the Docker API. An independent Docker server version probe also timed out. The current schema, PostgreSQL integration and combined coverage gate results remain unverified locally. Historical artifacts retain their own attribution above. Branch verification and the dependency scan are available from the [PR checks](https://github.com/OOO-Vector/Diplom/pull/88/checks).

## Gap at the first remediation baseline

The mandatory 70% line requirement was unmet at that baseline. On the fixed 3,797-line scope, **1,749** additional lines are needed to meet 70% and **1,939** to meet 75%, assuming no changes to the denominator. The next highest-value work is GitHub remote-effect reconciliation and freeze decisions, memory retrieval completeness and ADR lifecycle, operation lease and retry decisions, and transactional backlog workflow policy. Follow with provider response acceptance and analytics eligibility/rollups. Keep PostgreSQL tests for SQL consistency, concurrency and transaction invariants. Complete the full pipeline on a responsive Docker host before relying on current combined gates; the initial remediation documented progress toward the university coverage criterion.


## Final remediation: independent unit measurement

Tested backend revision: `a97538d89f2db4b1fa9756909cdd7a3e12a720e4`. The verification used Java 21.0.12.1, Gradle 9.8.2, and Windows. The source inventory, module denominator, production classes, integrations and combined coverage gates stayed fixed.

| Isolated scope | First remediation lines | Final lines | First remediation branches | Final branches |
| --- | ---: | ---: | ---: | ---: |
| Business responsibilities | 909/3,797 (23.94%) | 2,879/3,797 (75.82%) | 539/2,573 (20.95%) | 1,513/2,573 (58.80%) |
| Seven business modules | 918/4,120 (22.28%) | 2,920/4,120 (70.87%) | 530/2,689 (19.71%) | 1,525/2,689 (56.71%) |
| Whole backend | 944/4,404 (21.44%) | 2,947/4,404 (66.92%) | 545/2,837 (19.21%) | 1,540/2,837 (54.28%) |

The university's 70% isolated business-logic line criterion and the 75% remediation target are met. The final business-logic scope has **804/1,093 methods (73.56%)** and **21,776/29,729 instructions (73.25%)** covered. The separate historical combined figure of 91.65% retains its original attribution above.

| Module with unchanged denominator | Lines | Branches | Methods | Instructions |
| --- | ---: | ---: | ---: | ---: |
| Core | 257/345 (74.49%) | 108/152 (71.05%) | 116/158 (73.42%) | 1,872/2,409 (77.71%) |
| Operations | 410/624 (65.71%) | 229/462 (49.57%) | 120/174 (68.97%) | 3,068/4,874 (62.95%) |
| Planning | 454/645 (70.39%) | 252/443 (56.88%) | 121/191 (63.35%) | 3,264/5,004 (65.23%) |
| GitHub | 595/862 (69.03%) | 327/646 (50.62%) | 171/253 (67.59%) | 4,816/7,045 (68.36%) |
| Memory | 774/1,019 (75.96%) | 335/519 (64.55%) | 187/278 (67.27%) | 5,922/8,182 (72.38%) |
| AI | 328/418 (78.47%) | 242/369 (65.58%) | 79/108 (73.15%) | 2,464/3,060 (80.52%) |
| Analytics | 102/207 (49.28%) | 32/98 (32.65%) | 36/57 (63.16%) | 819/1,400 (58.50%) |

### Added isolated scenarios

The 29 new test classes add 241 JUnit cases over the 98-case baseline. They use mocked collaborators, mapped JDBC row fixtures, in-memory HTTP responses, and controlled clocks or latches. SQL validity, transaction boundaries, authentication wiring and live provider behavior are verified separately.

| Module | Examples |
| --- | --- |
| Memory | Scoped retrieval with partial indexes, bounded embedding batches, exact chat citations, stale ADR reviews, historical model/evidence and durable indexing admission |
| GitHub | OAuth repository binding, remote-effect reconciliation, release snapshots, lease fences, guarded Issue creation, monotonic webhook deliveries and request validation |
| Planning | Owner reviews, approval invalidation, idempotency, version preconditions, specification upload, and deferred installation of a valid generated graph |
| Operations | Active leases, retry exhaustion, ordered fenced settlement, nullable provider usage and durable outbox inputs |
| AI | Provider response status/schema, model identity, out-of-order embeddings, frozen prediction acceptance and exact grounding |
| Analytics | Cursor ownership and freshness, auth expiry and per-user/global stream quotas |
| Core | Digest-only refresh persistence, rotation linkage, family expiry and stale generation protection |

### Verification artifacts

`jacocoUnitTestReport securitySpike openApiValidate bootJar --continue --console=plain` succeeded locally. Unit suite: **339 passing, zero failures, errors or skips**. Security spike: **7 passing**. The local Docker API did not respond to its version probe, so the complete PostgreSQL suite and combined coverage gates run through [Backend quality](https://github.com/OOO-Vector/Diplom/actions/workflows/backend-quality.yml) for [PR #88](https://github.com/OOO-Vector/Diplom/pull/88/checks). This workflow uploads a revision-specific `backend-quality-<checkout SHA>` artifact containing JUnit XML and JaCoCo HTML/XML. On pull requests GitHub uses its synthetic merge revision for the checkout.

The local archive `backend-unit-evidence-a97538d89f2db4b1fa9756909cdd7a3e12a720e4.zip` preserves the JUnit results, JaCoCo HTML/XML, OpenAPI validation output and Gradle log outside the tracked submission. SHA-256 `f6ca8747e03f8163d52a5795cde0b6915022d283da28c871964f5a25ec7d2f7b`.

The [code revision's Backend quality run](https://github.com/OOO-Vector/Diplom/actions/runs/47394542990) tests the new suite remotely. The [dependency scan for the same PR revision](https://github.com/OOO-Vector/Diplom/actions/runs/47394542882/job/145256453556) stopped before scanning because Maven Central returned HTTP 429 while Gradle resolved its plugin classpath. This run supplied no new vulnerability result.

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

## Current local measurements

Tested code revision: `f3113fb01bfdd61b4f254308af11809ebabd3472` (includes the latest synchronized `develop` at `f31c6af`). Windows with Java 21.0.12.1 and Gradle wrapper 9.8.2. The independent `unitTest` execution passed **98 cases** (38 added, zero failures, errors or skips); `securitySpike` passed **7** cases. `jacocoUnitTestReport`, `openApiValidate` and `bootJar` completed successfully at the same revision.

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

## Remaining requirement

The mandatory 70% line requirement is unmet. On the fixed 3,797-line scope, **1,749** additional lines are needed to meet 70% and **1,939** to meet 75%, assuming no changes to the denominator. The next highest-value work is GitHub remote-effect reconciliation and freeze decisions, memory retrieval completeness and ADR lifecycle, operation lease and retry decisions, and transactional backlog workflow policy. Follow with provider response acceptance and analytics eligibility/rollups. Keep PostgreSQL tests for SQL consistency, concurrency and transaction invariants. Complete the full pipeline on a responsive Docker host before relying on current combined gates; this remediation documents progress while the university coverage criterion remains open.

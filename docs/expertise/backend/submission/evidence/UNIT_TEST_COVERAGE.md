# Backend unit-test coverage audit

**Historical audit baseline.** The current result and university criterion are recorded in [the final remediation evidence](BUSINESS_LOGIC_REMEDIATION.md). The isolated suite passed 60 cases and covered **495 of 4,120 business-module lines (12.01%)**.

## Revision and measurement

- Measured source and test selection at `a38e26240065bf24a04c20c6b50786428baa9f86`, based on `origin/develop` at `9fd7a0208a1e48b89d443b4636c8176e53f48733`. The follow-up evidence commit changes documentation only.
- Local environment used Windows, Temurin 21.0.12.1, Gradle Wrapper 9.8.2 and JaCoCo 0.8.14. JUnit XML recorded 60 passed, zero failures, errors or skips. Parameterized invocations count separately. Assertions and iterations inside a case do not.
- The historical 275-case verification (137 PostgreSQL integration, 80 other JVM, 51 schema and 7 security cases) and historical 91.65% business / 91.80% whole-backend line coverage describe a combined suite from a different measurement. This audit reran only the unit selection.

## Classification

A pure unit case directly calls an application class or function in-process, with external collaborators replaced by mocks, fixed clocks or in-memory inputs. An executor, synchronization primitive or deterministic in-process library does not itself cross a service boundary. A real Spring context, DB, HTTP listener, servlet path or deliberately composed adapter stack places a test outside the unit selection. Classification includes fixtures invoked by setup and inherited setup.

| Category | Existing inventory and execution boundary |
| --- | --- |
| Pure unit | The 15 class entries in the unit inventory below. `SpecificationExtractorTests` is split by method. |
| Component | `OpenAiResponsesTests` and `FrozenAdaptersTests` start a loopback HTTP server in setup. The first also checks bean wiring with `ApplicationContextRunner`. The second reads the cross-runtime canonical fixture even for serialization parity. `ApiProblemLoggingTests` exercises the real logging pipeline and JSON encoder. The other two `SpecificationExtractorTests` cases exercise real PDFBox decoding and extraction together. |
| Integration | `AnalyticsIntegrationTests`, `ConflictAssistantTests`, `ConflictAssistantUnavailableTests`, `EvaluatorAdmissionIntegrationTests`, `GitHubIntegrationTests`, `GitHubUnavailableTests`, `LoginTests`, `MembershipTests`, `MemoryIntegrationTests`, `MemoryUnavailableTests`, `OperationIntegrationTests`, `OrchestratorApplicationTests`, `PlanningIntegrationTests`, `PlanningNoProviderTests`, `ProjectConcurrencyTests`, `ProjectTests`, `RefreshSessionTests`, `RegistrationTests`, `SpecificationTests` and `TelemetryIntegrationTests` start the Spring application with PostgreSQL/Testcontainers, often through inherited support. MockMvc, loopback provider fixtures and mocked collaborators do not remove that database boundary. |
| HTTP/API contract | `CoreContractTests` validates OpenAPI responses through MockMvc and inherits Spring/PostgreSQL setup even for the validator self-check. `SpecificationMultipartHttpTests` uses real HTTP, the servlet multipart parser and PostgreSQL. Both are database-backed. |
| Database schema | `AnalyticsSchemaTests`, `BacklogSchemaTests`, `ConflictChatSchemaTests`, `DurableJobSchemaTests`, `GitHubIntegrationSchemaTests`, `MemorySchemaTests`, `RefreshSessionSchemaTests` and `SqlIntegrityTests` run migrations, constraints or grants against disposable PostgreSQL. |
| Security verification | `JwtTests` composes real RSA, Nimbus and Spring JWT verification in-process. `SecurityReviewTests` exercises the real filter chains with Spring/PostgreSQL. `CryptoSpikeTests` and `BrowserSecuritySpikeTests` verify third-party cryptography and Spring Web security assumptions in the separate spike source set. Authentication service and in-memory limiter unit tests are listed separately below. |

`AuthApiTestSupport`, `ProjectApiTestSupport` and `PostgresTestSupport` are fixture bases. `GitHubHttpFixture` is a loopback test helper. They do not contribute independent cases.

### Executed unit inventory

| Class | Cases | Boundary |
| --- | ---: | --- |
| `LoginServiceTests` | 7 | Mocked user/session repositories, password verifier, signer and transaction manager |
| `MembershipServiceTests` | 9 | Mocked project access and repositories |
| `ProjectServiceTests` | 9 | Mocked access and persistence with a fixed clock |
| `RefreshSessionServiceTests` | 10 | Mocked session persistence, limiter, signer and transactions |
| `UserServiceTests` | 5 | Mocked persistence, password encoder and transactions |
| `ProjectValidationTests` | 1 | Direct Unicode and storage-bound validation |
| `AuthRateLimiterTests` | 1 | In-memory admission under contention and a controlled clock |
| `RefreshRateLimiterTests` | 2 | In-memory family quota and window expiry |
| `AssistantRateLimitTests` | 3 | In-process user, project and global quota rules |
| `EvaluatorAdmissionTests` | 3 | Direct policy and configuration validation with supplied usage count |
| `OperationExecutionTests` | 2 | Executor admission, deadline and cancellation with in-process handlers |
| `BacklogGraphTests` | 3 | Direct graph, dependency and embedding/budget input validation |
| `SpecificationExtractorTests` | 1 | `extractionCapacityIsBoundedAndReleasedAfterCompletionOrFailure` uses synthetic streams and latches without invoking PDFBox |
| `KnowledgeTokensTests` | 2 | Direct deterministic tokenization and chunk shaping using the in-process tokenizer |
| `AnalyticsContractTests` | 2 | Direct UTC window and cursor parsing without HTTP |
| **Total** | **60** | |

## Reproduce

From `backend/` with Java 21 and Python installed:

```powershell
.\gradlew.bat jacocoUnitTestReport --dry-run --console=plain
.\gradlew.bat jacocoUnitTestReport --rerun-tasks --console=plain
python tools/coverage_summary.py --unit-audit build/reports/jacoco/unitTest/jacocoUnitTestReport.xml
```

On Linux use `./gradlew` in the same directory. The allowlist resides in `backend/build.gradle`. The task graph compiles production and test sources, then executes only `unitTest` and `jacocoUnitTestReport`. The local run verified that the separate `build/jacoco/test.exec` checksum remained identical. The unit report reads only `build/jacoco/unitTest.exec`.

| Output | Location relative to `backend/` |
| --- | --- |
| JUnit count and results | `build/test-results/unitTest/` |
| JaCoCo XML | `build/reports/jacoco/unitTest/jacocoUnitTestReport.xml` |
| JaCoCo HTML | `build/reports/jacoco/unitTest/html/index.html` |

The Backend quality workflow generates and uploads the isolated reports separately from the combined reports. The existing combined Core 70% and business-module 80% line gates remain in force. The new isolated audit reports the gap without introducing a failing gate.

## Results

The business denominator is the existing combined gate's complete production class set in the seven named modules. It includes controllers, persistence and provider adapters, and compiled production methods JaCoCo considers executable. The unit report also includes the whole backend. A narrower hand-selected business-logic metric would require an agreed architectural boundary because domain rules currently share classes with JDBC, HTTP or orchestration code. No narrower percentage is used for compliance.

| Scope | Lines | Branches | Methods | Instructions |
| --- | ---: | ---: | ---: | ---: |
| **Business modules** | **495/4,120 (12.01%)** | **312/2,689 (11.60%)** | **174/1,219 (14.27%)** | **3,304/31,974 (10.33%)** |
| Whole backend | 521/4,404 (11.83%) | 327/2,837 (11.53%) | 184/1,338 (13.75%) | 3,514/33,816 (10.39%) |
| Core | 224/345 (64.93%) | 100/152 (65.79%) | 105/158 (66.46%) | 1,590/2,409 (66.00%) |
| Operations | 86/624 (13.78%) | 54/462 (11.69%) | 27/174 (15.52%) | 480/4,874 (9.85%) |
| Planning | 116/645 (17.98%) | 115/443 (25.96%) | 22/191 (11.52%) | 798/5,004 (15.95%) |
| GitHub | 0/862 (0.00%) | 0/646 (0.00%) | 0/253 (0.00%) | 0/7,045 (0.00%) |
| Memory | 31/1,019 (3.04%) | 16/519 (3.08%) | 5/278 (1.80%) | 157/8,182 (1.92%) |
| AI | 21/418 (5.02%) | 14/369 (3.79%) | 9/108 (8.33%) | 176/3,060 (5.75%) |
| Analytics | 17/207 (8.21%) | 13/98 (13.27%) | 6/57 (10.53%) | 103/1,400 (7.36%) |

## Remaining gaps and priorities

Missed lines below come from the isolated XML. The integration suites remain the evidence for database, servlet and provider I/O behavior.

| Priority | Largest gaps and invariants | Proposed unit boundary |
| --- | --- | --- |
| 1. Authorization and durable operations | `Operations` (197 missed), `OperationStore` (184). Cover actor/project concealment, archived writes, replay identity, retry exhaustion, discarded stale results and failed accounting. Add `ProjectAccess` lock ordering and missing membership decisions. | Mock `ProjectAccess`, repositories, `OperationStore`, handler results and the transaction manager. Exercise result/error mapping through typed rows or mocked JDBC callbacks. Keep SQL locks, rollback and outbox fencing under PostgreSQL. |
| 2. Planning and review rules | `Backlogs` (175), `BacklogStore` (93), `BacklogController` (88). Cover transition legality, stale revisions, review eligibility, publication freeze, duplicate or invalid graph commands and safe parsing errors. | Use synthetic graphs and mocked store/project access. Unit-test parsing and response mapping directly with mocked application services. |
| 3. GitHub effects and boundaries | `GitHubClient` (185), `GitHubEffects` (157), `GitHubPublications` (128), `GitHubConnections` (120). Cover unknown remote outcome, no blind duplicate creation, exact revision and repository binding, revocation and release eligibility. | Mock client/store inputs for state decisions and request/response mapping. Keep real webhook transport and publication ledger consistency in existing integration tests. |
| 4. Memory and conflict decisions | `KnowledgeStore` (70), `IndexKnowledge` (69), `ContextEngine` (66), `Decisions` (64), plus `ConflictCheckHandler` and `AdrReviews`. Cover incomplete evidence, exact citation and generation checks, stale model identity, insufficient context and override reasons. | Use synthetic snapshots, mocked JDBC readers and existing embedding, inference and explanation interfaces. Keep transactional activation and pgvector ranking covered by PostgreSQL. |
| 5. AI and analytics error handling | `OpenAiResponses` (76), `AnalyticsSubscriptions` (69), plus `AnalyticsReadModel`. Cover incomplete/refused or malformed provider responses, missing usage, zero-denominator and precision rules, expiry and subscription caps. | Exercise pure validators and snapshot/usage mapping directly. Introduce narrow transport seams only where needed in a separately reviewed change. Preserve HTTP, SSE and provider component evidence. |

### Effort to reach the thresholds

The targets below are cumulative estimates for one engineer on today's 4,120-line denominator. The ranges assume incremental policy-focused tests, fixture reuse and limited production seams where I/O and policy are currently coupled. Validate the estimate with a short pilot. Changes to the denominator require recalculating the targets.

| Target | Minimum covered lines | Additional covered lines | Estimated effort |
| --- | ---: | ---: | --- |
| 70% | 2,884 | 2,389 | 25–40 engineer-days |
| 75% | 3,090 | 2,595 | 30–48 engineer-days |
| 80% | 3,296 | 2,801 | 35–55 engineer-days |

No new test cases or production changes were made in this audit.

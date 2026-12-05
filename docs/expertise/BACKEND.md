# Backend — University Expertise

**Final submission:** [Examiner entry point](backend/submission/EXPERT_README.md) · [Consolidated report](backend/submission/BACKEND_EXPERTISE_REPORT.md) · [PDF](backend/submission/BACKEND_EXPERTISE_REPORT.pdf) · [Evidence index](backend/submission/EVIDENCE_INDEX.md). The consolidated report is the current assessment; the specialist pages retain labelled historical evidence.

**5 December 2026 addendum:** GitHub App connection, publication of 28 Issues, manual reconciliation, signed webhook synchronization, and rejection of an account outside the installation were verified live. [GitHub acceptance and release evidence](../testing/GITHUB_LIVE_ACCEPTANCE_2026-12-05.md)

Google Cloud deployment at `9fd7a0208a1e48b89d443b4636c8176e53f48733` is operator-confirmed with private IAP access. Public HTTPS remains pending. Historical 275-case verification yielded 91.65% combined business line coverage. The separate 339-case unit suite covers 75.82% of the reviewed business-logic scope (2,879/3,797 lines).

[Academic report](backend/BACKEND_REPORT.md) · [Test and coverage evidence](backend/TESTING_AND_COVERAGE.md) · [Security](backend/SECURITY_AUDIT.md) · [Observability](backend/OBSERVABILITY.md) · [API](backend/API_DOCUMENTATION.md) · [Deployment](backend/DEPLOYMENT_GUIDE.md) · [Submission checklist](backend/SUBMISSION_CHECKLIST.md)

## Mandatory criteria

| Claimed criterion | Where implemented | How to verify |
| --- | --- | --- |
| Modern backend framework — verified | [Java 21/Spring Boot build](../../backend/build.gradle) | Run the compiled Spring Boot jar and verification pipeline. |
| Relational database — verified | [PostgreSQL and pgvector](../../compose.yaml), [Liquibase](../../backend/src/main/resources/db/changelog/db.changelog-master.yaml) | Run the isolated schema and integration suites. |
| ORM or persistence abstraction — verified | [Core JPA repositories](../../backend/src/main/java/com/teamai/orchestrator/core/persistence), [JDBC operation store](../../backend/src/main/java/com/teamai/orchestrator/operations/OperationStore.java) | Review mapping validation, transactional fences and SQL parameters. |
| Layering — verified | [Architecture](backend/BACKEND_REPORT.md#architecture-and-purpose) | Trace HTTP → application → domain/persistence and the private inference boundary. |
| SOLID — verified for named source examples | [Source examples](backend/BACKEND_REPORT.md#responsibility-and-dependency-boundaries) | Inspect narrow provider interfaces, handler registration and substitutable fixtures. |
| Documented HTTP API — verified | [Public/private contracts](backend/API_DOCUMENTATION.md) | Run OpenAPI lint and parity tests. Render the public contract locally. |
| Centralized errors — verified | [Problem Details](../../backend/src/main/java/com/teamai/orchestrator/infrastructure/security/ApiProblems.java), [HTTP guide](backend/API_DOCUMENTATION.md) | Check generic 500, access denial and correlation with security and contract tests. |
| Structured logging — implemented, integration status recorded | [Request filter](../../backend/src/main/java/com/teamai/orchestrator/infrastructure/telemetry/RequestTelemetry.java), [observability](backend/OBSERVABILITY.md) | Verify fixed events, generated IDs and sensitive-data exclusion. |
| Production deployment — private IAP verified; public access pending | [Deployment guide](backend/DEPLOYMENT_GUIDE.md) | Requires an approved HTTPS host and independently accessible reviewer account. |
| Business logic unit coverage ≥70% — below threshold | [Isolated scope and evidence](backend/submission/evidence/BUSINESS_LOGIC_REMEDIATION.md) | Run `jacocoUnitTestReport` and report the audited business-responsibility scope separately. |
| Dependency vulnerability assessment — see executed scanner scope | [Security assessment](backend/SECURITY_AUDIT.md) | Review the redacted triage and scan coverage by artifact. |
| Environment-based secrets — verified in config/tests | [Deployment](backend/DEPLOYMENT_GUIDE.md), [Compose](../../compose.yaml) | Check ignored credentials, scopes, ephemeral test keys and safe response handling. |
| Meaningful history — verified | [Repository](https://github.com/OOO-Vector/Diplom) | Inspect the ordered implementation history and PR review evidence. |
| Automated build and deployment procedure — partially satisfied | [CI/CD](backend/CI_CD.md) | CI build and local Compose are reproducible. Remote rollout is manual; operator-confirmed Google Cloud deployment is recorded in the final report. |
| Working production functionality — verified for recorded flows | [Manual tests](../testing/manual-testing/execution-report.md), [live ML](../../ml/evaluation/LIVE_E2E_REPORT.md), [project Analytics](REAL_TIME_ANALYTICS.md) | Distinguish real provider evidence, feature flags, controlled tests and unverified external integrations. |

## Advanced criteria

| Claimed criterion | Where implemented | How to verify |
| --- | --- | --- |
| ≥80% business logic and automated quality gates | [Coverage report](backend/TESTING_AND_COVERAGE.md), [Gradle gate](../../backend/build.gradle) | Check aggregate line counters and the unchanged independent Core and ML gates. |
| CI/CD, registry and reproducible deployment — partially satisfied | [CI/CD](backend/CI_CD.md), [deployment procedure](backend/DEPLOYMENT_GUIDE.md) | Read hosted workflow results and optional GHCR procedure. Four GHCR images are operator-confirmed published; public access remains pending. |
| Independent ML inference runtime — verified | [FastAPI app](../../ml/app.py), [ML dossier](MACHINE_LEARNING.md) | Verify private Compose topology, readiness and exact frozen model. |
| Monitoring and dashboards — see runtime evidence | [Monitoring](backend/OBSERVABILITY.md) | Verify protected Prometheus scrapes and the provisioned panels in the optional profile. |
| Centralized logs, tracing and alerts — see runtime evidence | [Monitoring](backend/OBSERVABILITY.md) | Inspect correlated JSON events, traces and Prometheus/Alertmanager rules; review cross-service propagation limits. |
| Security scanning — partially satisfied pending unresolved items | [Scan report](backend/SECURITY_AUDIT.md) | Check separate Git history and dependency/image targets. |
| Performance — partially satisfied | [Performance report](backend/PERFORMANCE_REPORT.md) | Review executed real PostgreSQL pilot profiles and limits on external/load claims. |

The examiner determines the grade. Public accessibility remains an unresolved evidence item. The isolated business-logic measurement meets the 70% unit criterion. See the final submission matrix for scoped advanced claims.

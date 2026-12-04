# Backend — University Expertise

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
| External production deployment — pending | [Deployment guide](backend/DEPLOYMENT_GUIDE.md) | Requires an approved HTTPS host and independently accessible reviewer account. |
| Automated testing and ≥70% unit-only business logic — open | [Isolated unit coverage audit](backend/submission/evidence/UNIT_TEST_COVERAGE.md) | Run `jacocoUnitTestReport`. The isolated suite covers 12.01% of business lines. |
| Dependency vulnerability assessment — see executed scanner scope | [Security assessment](backend/SECURITY_AUDIT.md) | Review the redacted triage and scan coverage by artifact. |
| Environment-based secrets — verified in config/tests | [Deployment](backend/DEPLOYMENT_GUIDE.md), [Compose](../../compose.yaml) | Check ignored credentials, scopes, ephemeral test keys and safe response handling. |
| Meaningful history — verified | [Repository](https://github.com/OOO-Vector/Diplom) | Inspect the ordered implementation history and PR review evidence. |
| Automated build and deployment procedure — partially satisfied | [CI/CD](backend/CI_CD.md) | CI build and local Compose are reproducible. Remote rollout awaits approval and evidence. |
| Working production functionality — verified for recorded flows | [Manual tests](../testing/manual-testing/execution-report.md), [live ML](../../ml/evaluation/LIVE_E2E_REPORT.md), [project Analytics](REAL_TIME_ANALYTICS.md) | Distinguish real provider evidence, feature flags, controlled tests and unverified external integrations. |

## Advanced criteria

| Claimed criterion | Where implemented | How to verify |
| --- | --- | --- |
| Combined business-module 80% CI gate | [Coverage report](backend/TESTING_AND_COVERAGE.md), [Gradle gate](../../backend/build.gradle) | Check combined line counters and the separate Core and ML gates. The academic unit-only criterion has its own measurement. |
| CI/CD, registry and reproducible deployment — partially satisfied | [CI/CD](backend/CI_CD.md), [deployment procedure](backend/DEPLOYMENT_GUIDE.md) | Read hosted workflow results and optional GHCR procedure. Publication and external rollout are separate verification steps. |
| Independent ML inference runtime — verified | [FastAPI app](../../ml/app.py), [ML dossier](MACHINE_LEARNING.md) | Verify private Compose topology, readiness and exact frozen model. |
| Monitoring and dashboards — see runtime evidence | [Monitoring](backend/OBSERVABILITY.md) | Verify protected Prometheus scrapes and the provisioned panels in the optional profile. |
| Centralized logs, tracing and alerts — see runtime evidence | [Monitoring](backend/OBSERVABILITY.md) | Inspect correlated JSON events, traces and Prometheus/Alertmanager rules; review cross-service propagation limits. |
| Security scanning — partially satisfied pending unresolved items | [Scan report](backend/SECURITY_AUDIT.md) | Check separate Git history and dependency/image targets. |
| Performance — partially satisfied | [Performance report](backend/PERFORMANCE_REPORT.md) | Review executed real PostgreSQL pilot profiles and limits on external/load claims. |

The examiner determines the grade. External accessibility and the unit-only coverage threshold remain open.

# Backend Expertise: Final University Submission

**Team AI Orchestrator | Academic evidence report | 4 December 2026 (Europe/Vilnius)**

Reviewed application revision: `9fd7a0208a1e48b89d443b4636c8176e53f48733`.
Local documentation branch: `docs/backend-expertise-submission`; remote PR branch: `docs-backend-expertise-submission`; target: `develop`. The remote already has a `docs` branch, so Git rejects the requested slash-prefixed branch name. The existing branch was preserved.

This report evaluates implemented backend engineering using source inspection, historical CI artifacts and explicitly attributed operator evidence. It supports assessment toward the requested 7/10 target; it does not predict or certify a grade. Public accessibility remains unverified. The measured unit-only business-logic coverage of 23.94% is below the mandatory 70% threshold. Start with [EXPERT_README](EXPERT_README.md), consult the [evidence index](EVIDENCE_INDEX.md), and use the [submission checklist](SUBMISSION_CHECKLIST.md) before examination.

## 1. Project overview

Team AI Orchestrator is a human-supervised software-team prototype. It imports versioned specifications, generates draft task graphs, supports review and approval, retains architectural knowledge, detects potential decision conflicts, and provides authorized GitHub publication and project analytics. The backend coordinates state and authorization; generated content requires human review. The [SRS](../../../requirements/SRS.md) describes intended behaviour, while the [implementation register](../../../api/API_Implementation_Register.md) distinguishes delivered and deferred API capabilities. A specification is a requirement, not evidence that every workflow succeeded in production.

The submission is documentation and evidence collection only. No application logic, models, production configuration or deployment was changed. The ongoing `fix/decomposition-reliability` checkout was left untouched. Production facts supplied by the operator are recorded separately from repeatable CI measurements in [production evidence](evidence/PRODUCTION_AND_INCIDENT.md).

## 2. Technology stack

| Component | Implemented technology and purpose | Evidence |
| --- | --- | --- |
| Application | Java 21, Spring Boot 4.0.9, Spring MVC, Security, Actuator | [Gradle](../../../../backend/build.gradle) |
| Persistence | PostgreSQL 16, Spring Data JPA/Hibernate for Core, parameterized JDBC for specialised workflows | [Core persistence](../../../../backend/src/main/java/com/teamai/orchestrator/core/persistence), [operation store](../../../../backend/src/main/java/com/teamai/orchestrator/operations/OperationStore.java) |
| Schema and vectors | Liquibase versioned migrations; pgvector, operator-verified production version 0.8.7 | [changelog](../../../../backend/src/main/resources/db/changelog/db.changelog-master.yaml) |
| Private inference | Python/FastAPI, frozen EXP-15 ONNX classifier and pinned NLI runtime | [ML application](../../../../ml/app.py), [ML dossier](../../ml/ML_REPORT.md) |
| Delivery | Gradle wrapper, JUnit/Testcontainers, JaCoCo 0.8.14, GitHub Actions, Docker Compose, GHCR | [build](../../../../backend/build.gradle), [workflows](../../../../.github/workflows) |
| Operations | Prometheus, Grafana, Loki/Alloy, OpenTelemetry/Tempo, Alertmanager | [observability overlay](../../../../compose.observability.yaml) |

The Java service is a modular monolith with a separate private inference service. PostgreSQL also provides the durable queue; Redis, Kafka and RabbitMQ are not used or required by this design.

## 3. Backend architecture diagram

```mermaid
flowchart TD
    Reviewer[Authorized reviewer through private IAP tunnel] --> Edge[Frontend and Caddy ingress]
    Edge --> HTTP[Spring MVC REST and authenticated SSE]
    HTTP --> Access[Core identity and project authorization]
    HTTP --> Services[Planning / Memory / GitHub / Analytics services]
    Access --> PG[(PostgreSQL 16 + pgvector)]
    Services --> PG
    Services --> Queue[Durable operations and outbox]
    Queue --> PG
    Queue --> Worker[Fenced worker and registered handlers]
    Worker --> PG
    Worker --> AI[Outbound OpenAI providers]
    Worker --> ML[Private FastAPI inference]
    Worker --> GH[GitHub App API: live integration unverified]
    HTTP -. metrics / logs / traces .-> Obs[Prometheus / Grafana / Loki / Tempo]
    ML -. metrics / logs .-> Obs
    Obs --> Alerts[Local Alertmanager]
```

This is the logical topology, not a claim that every optional service was rechecked on the Google Cloud host. Ingress is currently private through IAP. The [operations design](../../../architecture/OPS-01_Operations.md) documents admission, leases, retries, recovery and settlement. Database fencing rejects stale worker results; this provides durable processing without claiming exactly-once remote effects. GitHub uncertain effects require reconciliation.

## 4. Module responsibilities

All module paths below are under `backend/src/main/java/com/teamai/orchestrator`.

| Module | Responsibility | Representative implementation |
| --- | --- | --- |
| `core` | Users, sessions, projects, roles and membership | [ProjectService](../../../../backend/src/main/java/com/teamai/orchestrator/core/application/ProjectService.java) |
| `planning` | Specification extraction, graph validation, backlog versions and approval | [BacklogGraph](../../../../backend/src/main/java/com/teamai/orchestrator/planning/backlog/BacklogGraph.java) |
| `operations` | Durable admission, dispatch, retry, lease recovery and fenced completion | [Operations](../../../../backend/src/main/java/com/teamai/orchestrator/operations/Operations.java) |
| `memory` | Versioned knowledge, retrieval, private chats, decisions and conflict review | [ContextEngine](../../../../backend/src/main/java/com/teamai/orchestrator/memory/ContextEngine.java) |
| `github` | App authorization, webhooks, publication and reconciliation | [design](../../../architecture/GitHub_Integration_MVP.md) |
| `ai` | Narrow provider contracts, response validation, budgets and adapters | [AiProviders](../../../../backend/src/main/java/com/teamai/orchestrator/ai/AiProviders.java) |
| `analytics` | Committed event projections, scoped snapshots and SSE | [analytics evidence](../../REAL_TIME_ANALYTICS.md) |
| `infrastructure` | Security configuration, common errors and telemetry | [ApiExceptionHandler](../../../../backend/src/main/java/com/teamai/orchestrator/infrastructure/security/ApiExceptionHandler.java) |

## 5. Layered architecture and SOLID

The Core request path is `ProjectController -> ProjectService -> ProjectRepository -> PostgreSQL`, with `Project` as the mapped domain entity. Controllers parse the HTTP contract; services enforce actor and state rules within transactions; repositories implement persistence. `ProjectService.create` saves the project, follows project-first lock ordering and creates owner membership in the transaction. `ProjectRepository.lock` declares a pessimistic write lock. Other modules use JDBC where fencing, immutable version storage or vector queries need explicit SQL. This is pragmatic layering: services sometimes use API DTOs and framework annotations, so the project does not claim complete framework-independent domain isolation.

| SOLID principle | Concrete source example | Evaluation |
| --- | --- | --- |
| Single responsibility | [ChatController](../../../../backend/src/main/java/com/teamai/orchestrator/memory/ChatController.java), [PrivateChats](../../../../backend/src/main/java/com/teamai/orchestrator/memory/PrivateChats.java), [ChatRecords](../../../../backend/src/main/java/com/teamai/orchestrator/memory/ChatRecords.java) | Transport, authorized workflow and storage have distinct roles. |
| Open/closed | [OperationHandler](../../../../backend/src/main/java/com/teamai/orchestrator/operations/OperationHandler.java) | Domain handlers extend the shared execution mechanism; adding a kind still requires explicit enum/input and persistence wiring. |
| Liskov substitution | [AiProviders.BatchEmbeddingProvider](../../../../backend/src/main/java/com/teamai/orchestrator/ai/AiProviders.java) | The default single-input `embed` delegates to `embedBatch` and validates a single non-null result, preserving the base port's result contract. This is a concrete design example, not a formal proof for all providers. |
| Interface segregation | [AiProviders](../../../../backend/src/main/java/com/teamai/orchestrator/ai/AiProviders.java) | Embedding, decomposition, assistant, conflict inference and explanation are separate ports. |
| Dependency inversion | [ContextEngine](../../../../backend/src/main/java/com/teamai/orchestrator/memory/ContextEngine.java) | Retrieval consumes an embedding abstraction supplied through wiring instead of constructing a provider HTTP client. |

## 6. Database and ORM

Core entities use Jakarta persistence and Spring Data repositories. [ProjectRepository](../../../../backend/src/main/java/com/teamai/orchestrator/core/persistence/ProjectRepository.java) extends `JpaRepository<Project, UUID>` and expresses visibility and locking queries. [Application configuration](../../../../backend/src/main/resources/application.properties) sets `spring.jpa.hibernate.ddl-auto=validate` and disables open-in-view. Liquibase, rather than Hibernate auto-generation, owns schema evolution. Separate migration and application credentials support scoped runtime grants.

PostgreSQL holds relational project data, operation records, immutable knowledge and vector references. JDBC is complementary to ORM, not a replacement for the documented JPA implementation. The 51 historical schema tests cover clean installation, upgrades, constraints and privileges against real PostgreSQL. The operator's manual backup/restore snapshot matched **2 users, 3 projects, 25 Liquibase changesets and pgvector 0.8.7**. These are aggregate historical snapshot counts, not a claim about today's live database or a proof of all application invariants. [Recovery procedure](../../containerization/BACKUP_RESTORE.md).

## 7. REST API

The checked-in [public OpenAPI 3.0.3 contract](../../../api/openapi.yaml) documents `/api/v1` resources, request/response schemas, security and error variants. The [private inference contract](../../../api/ml-inference.openapi.yaml) covers the internal FastAPI boundary. Redocly lint is wired into Gradle `check`; contract tests also exercise runtime parity. The [API guide](../API_DOCUMENTATION.md) explains CSRF acquisition, bearer authorization, multipart specifications, idempotency, operation polling, conditional mutations and SSE.

Long-running commands accept an operation and return a polling location. Acceptance is not successful completion: consumers must inspect the terminal outcome. Revision preconditions prevent stale mutation. REST/SSE transport does not bypass project authorization. Private ML endpoints and management endpoints are not intended for public ingress. No publicly hosted Swagger/Redoc endpoint is claimed; local rendering instructions are provided in section 16.

## 8. Security and authorization

Implemented controls include Argon2id password hashing, RS256 access tokens, active-user validation, digest-based refresh sessions and rotation, exact Origin/CSRF checks for browser authentication, project membership/Owner rules, request bounds and rate limits. SSE and operation settlement recheck relevant access/state boundaries. Secrets are injected through protected environment configuration or read-only key mounts. [Security design](../../../architecture/Security_Design.md), [backend review](../SECURITY_AUDIT.md).

Security remains **partial at release level**. At the historical `c530b01` candidate scan, backend Critical/High counts were 0/0, frontend/Caddy 0/2, ML 0/47 and PostgreSQL 1/65. These are artifact-specific package/advisory matches, not a fresh scan of revision `9fd7a02` or a claim that zero High findings means no vulnerabilities. The PostgreSQL libxml2 finding **CVE-2026-6653** remains the documented public-release blocker. Caddy retains **CVE-2026-78661** and **CVE-2026-116587**. The production frontend dependency audit separately reported two High findings (React Router and Zod), one Moderate and zero Critical. Inventory scopes must not be added together as unique CVEs. [Candidate scan and disposition](../../containerization/SECURITY.md), [individual findings](../../containerization/RELEASE_FINDINGS.md), [raw candidate scan](https://github.com/OOO-Vector/Diplom/actions/runs/47337822067/artifacts/15844295613).

Historical operator image counts differ from the candidate scan; neither supersedes a new digest-matched review. Optional monitoring images are outside the earlier observed scan table. Public release remains pending security approval. Private IAP access reduces exposure but does not remediate vulnerabilities. GitHub redirect/key and signed fixture webhook tests do not establish live OAuth exchange, installation, publication or delivery.

## 9. Error handling and structured logging

[ApiExceptionHandler](../../../../backend/src/main/java/com/teamai/orchestrator/infrastructure/security/ApiExceptionHandler.java) centralizes application and framework errors. [ApiProblems](../../../../backend/src/main/java/com/teamai/orchestrator/infrastructure/security/ApiProblems.java) creates safe Problem Details with a code and correlation identifier; security handlers use the same response convention. Unexpected failures return generic content rather than internal exception details.

[RequestTelemetry](../../../../backend/src/main/java/com/teamai/orchestrator/infrastructure/telemetry/RequestTelemetry.java) generates a server UUID, writes `X-Correlation-ID`, manages MDC and emits fixed fields: event, status, outcome and duration. It does not log request headers, query strings or content. Structured JSON configuration and the encoder regression cover duplicate correlation fields. [Observability evidence](../OBSERVABILITY.md) records a request event found in Loki and its exact matching Tempo trace. This is stronger evidence than merely having logging dependencies installed, but not a claim that every dependency's log output has been exhaustively audited.

## 10. Testing methodology and measured coverage

The recovered [Backend quality run 47337821948](https://github.com/OOO-Vector/Diplom/actions/runs/47337821948) succeeded for PR #84 head `c530b01ffd15b743508ca8c65deccc9e0d5dae96`. Checkout actually tested GitHub's synthetic merge commit **`d51e3e6ff6e770570bedce635c37d06b3dffba62`**, merging that head into `dbdd4028b792e5f408c7e289ec43c5da07334552`. The [artifact](https://github.com/OOO-Vector/Diplom/actions/runs/47337821948/artifacts/15843560270) was available during this review; its metadata lists expiry 18 January 2027, subject to deletion/retention changes.

Downloaded JUnit XML was recounted and JaCoCo XML was independently summarized. The checked-in [sanitized summary](evidence/verification-summary.json) includes per-class counts and input hashes, without logs or test payloads. [Provenance](evidence/VERIFICATION.md) records the source comparison and reproduction script.

| Test category | Cases | What the number establishes |
| --- | ---: | --- |
| Main `test`: PostgreSQL integration fixtures | 137 | Real database and application/HTTP workflows, including authorization and concurrency |
| Main `test`: other JVM checks | 80 | Isolated service/domain logic, provider adapters, validation, logging and contract/library checks; not uniformly pure unit tests |
| `schemaTest` | 51 | Migration, integrity and privilege checks, separately executed |
| `securitySpike` | 7 | Isolated security-library/protocol experiments |
| Total | 275 | Zero failures, errors or skips; not 275 unit tests |

| JaCoCo line scope | Covered / executable | Result |
| --- | ---: | ---: |
| Whole backend | 4,043 / 4,404 | 91.80% |
| Business modules | 3,776 / 4,120 | 91.65% |
| Core | 334 / 345 | 96.81% |

Business scope is all production classes in `core`, `operations`, `planning`, `github`, `memory`, `ai` and `analytics`, including their transport/persistence code. Generic bootstrap and `infrastructure` are outside that aggregate. The business minimum is 80%; Core has an independent 70% gate. Coverage comes from **the combined main `test` task**, not a unit-only run; schema/security suites are not included in `test.exec`. This historical run evidences the advanced combined business coverage criterion. At tested code revision `f3113fb01bfdd61b4f254308af11809ebabd3472`, the independent unit suite passed 98 cases. It covered **909/3,797 lines (23.94%)** and **539/2,573 branches (20.95%)** under the reviewed business-responsibility inventory. In the unchanged seven-module scope it covered **918/4,120 lines (22.28%)**. The mandatory unit criterion is unmet. See the [scope, per-module results, and remaining gap](evidence/BUSINESS_LOGIC_REMEDIATION.md).

The `backend/` tree and `docs/api/` tree at `c530b01` equal those at reviewed/deployed `9fd7a02`; hashes are preserved in the provenance record. This supports relevance of the historical tests to unchanged source. It does not turn a previous CI run into a new deployment or end-to-end live-provider test. Current local JaCoCo unit reporting, the seven security spike cases, OpenAPI validation and the executable JAR succeeded. The full local check stalled in Testcontainers while waiting for Docker, so current PostgreSQL tests and combined coverage gates remain unverified locally. Existing historical 267-test/91.60% figures describe an earlier run and are retained only with that revision context.

## 11. CI/CD and container registry

[Backend quality](../../../../.github/workflows/backend-quality.yml) installs Java 21 and Node 24, runs `clean check bootJar`, enforces Core/business gates, validates OpenAPI and uploads JUnit/JaCoCo/contract/schema reports. Other workflows verify ML, frontend, observability, production-container presets and release scans. A successful scanner job means its scan completed; it does not imply zero vulnerabilities.

[Release images](../../../../.github/workflows/release-images.yml) is manually dispatched on `develop` or `main`; after backend verification it builds backend, frontend/Caddy, PostgreSQL and private ML images. Publication requires its `publish` input. It applies full source-SHA tags and OCI source/revision labels and records registry digests. The operator confirms all four component images were published to GHCR. This submission did not publish images or independently retrieve a production digest inventory.

CI and gated image publication are implemented. Google Cloud rollout is an operator procedure; **fully automated remote deployment is not implemented/verified**. Registry publication, local production-preset verification and actual remote rollout are separate evidence categories.

## 12. Google Cloud deployment

The operator confirms deployment of `9fd7a0208a1e48b89d443b4636c8176e53f48733` to Google Cloud on Debian Linux with **4 vCPU, 8 GB RAM and 80 GB storage**, using Docker Compose, PostgreSQL 16 and pgvector 0.8.7. Backend, frontend, PostgreSQL and private ML images come from GHCR. Access currently requires an **authorized private IAP tunnel**. No unrestricted public URL or public HTTPS acceptance is claimed.

[Production Compose](../../../../compose.production.yaml) removes published database/backend ports and configures the edge service; actual host firewall/bind settings remain operator-controlled. [Deployment instructions](../DEPLOYMENT_GUIDE.md) and [container deployment guide](../../containerization/DEPLOYMENT_GUIDE.md) describe approved configuration, recovery and evaluator admission. Do not execute deployment instructions merely to reproduce the academic evidence.

The manual backup/restore was verified by the operator with the snapshot counts in section 6. Hosted CI separately tested disposable backup/restore and service restarts. These are distinct from a new production recovery exercise. Sanitized VM, image-digest and recovery records should accompany the final examiner bundle if available. The mandatory deployment-and-external-access criterion is **partial**: a deployed application exists, but public HTTPS/security approval and independently usable examiner access remain pending.

## 13. Observability

The optional profile provisions Prometheus scrapes, five Grafana dashboards, Alloy shipping to Loki, OpenTelemetry export to Tempo and local Alertmanager. [Configuration and limits](../OBSERVABILITY.md) document private endpoints, credentials, retention and resource limits. The historical [observability run](https://github.com/OOO-Vector/Diplom/actions/runs/47337822047) has [sanitized runtime evidence](https://github.com/OOO-Vector/Diplom/actions/runs/47337822047/artifacts/15843060727): two scrape targets, provisioned dashboards, correlated Loki event/Tempo trace and an outage alert. Earlier [controlled outage evidence](https://github.com/OOO-Vector/Diplom/actions/runs/47235439659/artifacts/15787863358) confirms `BackendUnavailable` reached Alertmanager.

Boundaries remain: external alert notification receivers are not configured; private Python inference and JDK external clients do not export linked spans; submission and asynchronous worker observations are joined by durable operation ID rather than a claimed continuous distributed trace. Analytics backlog-age/journal-lag gauges remain pending. A monitored CI preset is not proof of continuous production uptime. Short five-client loopback and SSE pilots in the [performance report](../PERFORMANCE_REPORT.md) do not establish production-scale throughput or provider-inclusive latency.

## 14. University requirements compliance matrix

**Complete** means the named implementation/evidence scope is demonstrated; **partial** means a material part or requested proof is missing; **unimplemented** means the stated capability is absent. Historical evidence is explicitly labelled. See the [evidence index](EVIDENCE_INDEX.md) for precise paths and procedures.

| Mandatory criterion | Status | Assessment |
| --- | --- | --- |
| Modern server-side framework | Complete | Java 21 / Spring Boot 4.0.9 source and successful historical build |
| Database and ORM | Complete | PostgreSQL, mapped Core entities, Spring Data JPA and real schema/integration checks |
| Layered architecture | Complete | Controller/application/domain/persistence responsibilities demonstrated |
| SOLID examples | Complete, scoped | Five concrete examples with design limits in section 5 |
| REST documentation | Complete | Public/private OpenAPI plus lint and contract checks |
| Centralized error handling | Complete | Advice, shared Problem Details and security handlers |
| Structured logging | Complete, scoped | Fixed JSON events, correlation regression and historical Loki evidence |
| Production and external accessibility | Partial | Google Cloud/IAP operator-verified; public HTTPS and examiner access pending |
| Business logic unit-test coverage >=70% | Unmet | 23.94% isolated business-logic line coverage (909/3,797) |

| Advanced criterion | Status | Assessment |
| --- | --- | --- |
| GitHub Actions CI/CD | Partial | Automated CI and gated release builds; manual remote rollout |
| Docker images and GHCR | Complete with operator attribution | Four images published per operator; production digest inventory still to attach |
| Separate FastAPI inference | Complete | Implemented private service and historical pinned-model smoke |
| Durable asynchronous processing | Complete implementation; reliability limitation | PostgreSQL queue, leases and fenced settlement; decomposition incident not declared resolved |
| Prometheus and Grafana | Complete in recorded CI scope | Two scrape targets and five provisioned dashboards |
| Loki logging | Complete in recorded CI scope | Correlated request event retrieved |
| OpenTelemetry and Tempo | Partial | Java request/worker observations; no complete Python/outbound linked spans |
| Alertmanager | Partial | Local alert delivered; external notification absent |
| Automated quality gates | Complete | Gradle coverage, schema/security/contract checks and workflow checks |
| Business coverage above 80% | Complete for historical combined scope | 91.65%; not a unit-only measurement |

## 15. Known limitations

Public access is pending security approval and residual-vulnerability disposition. Live GitHub OAuth/installation/publication remains unverified. Unit-only business-logic coverage is 23.94%, which leaves 1,749 additional covered lines to reach 70% on the measured scope. CI artifacts expire and private repository/package permissions must be arranged. No new production measurement, complete distributed tracing or external alert delivery is claimed.

The operator identifies an ongoing decomposition reliability incident; the local fix branch contains uncommitted changes. This submission does not treat those changes as tested, merged, deployed or resolved. Available committed evidence includes an earlier successful small live-provider example and a separate historical failed manual error/recovery scenario; neither proves resolution of the current incident. Exact production symptoms/root cause and a post-fix acceptance record are not established in the supplied materials. [Incident register](evidence/PRODUCTION_AND_INCIDENT.md) preserves these evidence limits. The examiner should avoid relying on a successful live decomposition demonstration until a separately reviewed fix has revision-matched regression and authorized acceptance evidence.

## 16. Reproduction and verification instructions

1. Obtain repository/artifact access. Review the submitted documentation commit and application baseline `9fd7a02`. Use an isolated checkout; leave the reliability branch untouched. Use Java 21, Node.js 24 and Docker Linux containers for backend tests. Keep paid providers disabled and use disposable databases.
2. From `backend/`, run the existing verification pipeline (Linux):

```bash
bash ./gradlew clean check bootJar --console=plain
python3 tools/coverage_summary.py build/reports/jacoco/test/jacocoTestReport.xml
```

On Windows use `./gradlew.bat clean check bootJar`. Inspect `build/test-results/{test,schemaTest,securitySpike}` separately. A failure is not a new successful measurement. Use the [separate unit measurement procedure](evidence/BUSINESS_LOGIC_REMEDIATION.md) for the university unit threshold.

3. To reproduce the historical summary, download artifact `15843560270` from run `47337821948`, extract it outside the repository and run from repository root:

```bash
python docs/expertise/backend/submission/tools/summarize_evidence.py /path/to/extracted-artifact /path/to/summary.json
```

Compare it with the retained summary and source hashes. The tool reads XML counters, does not execute application tests, and excludes captured logs/payloads.
4. Validate/render the public API from repository root:

```bash
npx --yes @redocly/cli@2.82.0 build-docs docs/api/openapi.yaml -o public-api.html
```

Keep private contract rendering operator-only. Gradle `openApiValidate` lints both contracts.
5. Review the existing observability workflow/artifacts first. For an optional new local smoke, follow [the monitoring guide](../OBSERVABILITY.md) with a uniquely named disposable Compose project. It includes a controlled outage of its own backend. Do not target production or share its volumes.
6. Production/IAP verification, credential provisioning, scan remediation and any live provider/GitHub checks require the established operator process. This report authorizes no deployment or exposure. Record UTC timestamps, exact source SHA and immutable image digests for new evidence; redact all credentials and user content.
7. The PDF is generated from this Markdown by [the renderer](tools/render_report.py), using ReportLab and PyMuPDF for generation and visual QA. Markdown and linked repository evidence remain authoritative for navigation and machine-readable reproduction.

## 17. Evidence links

The downloaded monitoring and image-scan artifacts were also inspected during submission: [retained monitoring fields](evidence/observability-summary.json), [recounted image severity totals](evidence/security-summary.json). Their input hashes and artifact metadata are retained in the provenance record.

The [evidence index](EVIDENCE_INDEX.md) maps every criterion to implementation, procedure and evidence. The [verification provenance](evidence/VERIFICATION.md), [sanitized counters](evidence/verification-summary.json) and [operator/incident register](evidence/PRODUCTION_AND_INCIDENT.md) preserve attribution. Original historical sources remain in [Backend testing](../TESTING_AND_COVERAGE.md), [security](../../containerization/SECURITY.md), [observability](../OBSERVABILITY.md), [deployment](../DEPLOYMENT_GUIDE.md) and the [submission checklist](SUBMISSION_CHECKLIST.md). Artifact access and retention must be checked before handover; links alone are not a permanent archive.

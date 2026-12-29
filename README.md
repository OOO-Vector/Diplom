# Team AI Orchestrator

## Live Application

**Application URL: [https://teamai-orchestrator.duckdns.org](https://teamai-orchestrator.duckdns.org)**

- Public email/password self-registration is available.
- Use a unique password for the application.
- Desktop Google Chrome is recommended for evaluation.
- The application is deployed for academic evaluation.

Project analytics serves committed AI-operation and final-review metrics over REST and authenticated SSE. See the [expertise evidence](docs/expertise/REAL_TIME_ANALYTICS.md), [backend verification](docs/testing/REAL_TIME_ANALYTICS_E2E_REPORT.md) and [frontend handoff](docs/frontend/REAL_TIME_ANALYTICS_HANDOFF.md).

**Team AI Orchestrator** is a diploma project for coordinating AI-assisted software development in a shared project context. The intended workflow starts with a project specification, produces a structured task backlog, and supports subsequent synchronization with GitHub Issues.

The project is being developed incrementally. **The PostgreSQL database foundation is implemented and tested; the application-level orchestration and user-facing functionality are still under development.** Features described below as planned should not be interpreted as implemented.

**[Machine Learning — University Expertise](docs/expertise/MACHINE_LEARNING.md)**

**[AI Assistant — University Expertise](docs/expertise/AI_ASSISTANT.md)**

**[Backend — University Expertise](docs/expertise/BACKEND.md)**

**[Containerization — University Expertise](docs/expertise/CONTAINERIZATION.md)**

**[Frontend — University Expertise](docs/expertise/FRONTEND.md)**

## Project Goals

- Turn project requirements into a reviewable, dependency-aware task backlog.
- Keep architectural decisions, API contracts, and other project knowledge in a shared context.
- Detect potentially conflicting decisions and surface supporting evidence.
- Integrate approved work items with GitHub Issues.
- Provide AI assistance and operational analytics for a development team.
- Develop and evaluate a trainable ML component as part of the diploma requirements.

## Current Implementation Status

| Area | Status |
| --- | --- |
| PostgreSQL schema (44 application tables after 024) | Implemented through migration 024 |
| Liquibase schema migrations (24 changesets) | 001–012 baseline, 013 refresh persistence, 014 durable operations, 015 backlog revisions, 016 Planning history and 017–018 GitHub remote effects and snapshot recovery, 019–020 ADR and Memory versions, 021–022 conflict freshness and private chat, 023 model configuration revisions |
| Database roles, permissions, constraints, and indexes | Implemented |
| SQL integrity tests, audits, and query benchmarks | Executed and documented |
| Clean Docker-volume database initialization | Verified |
| Spring Boot application bootstrap and database connection | Verified |
| Registration, login, JWT, current user, refresh rotation/replay and logout | CORE-02–04 merged |
| Project CRUD, scoped membership and ownership transfer | Implemented on the existing schema |
| Backlog graph, approval and task workflow | Implemented with durable history and revision preconditions |
| AI decomposition | Optional GPT-6 Luna provider generates validated drafts. Owner review remains separate |
| GitHub App connection, publication, reconciliation and webhooks | Backend implemented and HTTP-fixture verified. Live installation verification pending |
| Project-memory services | Planned |
| Specification import and immutable version history | Implemented for UTF-8 TXT and text-layer PDF |
| Trainable ML component | Frozen EXP-15 integrated and verified in a local live deployment |
| End-user interface | Initial Core and Specification flows, see frontend documentation |

The backend implements Core authentication, project and membership endpoints, and Specification import and history. The [API review guide](docs/api/API_Review.md) links to the operation register, current public contract, and proposed internal ML contract.

## Technology Stack

| Component | Technology |
| --- | --- |
| Backend | Java 21, Spring Boot 4.0.9, Spring Data JPA |
| Build system | Gradle 9.8.2 (wrapper included) |
| Database | PostgreSQL 16 with pgvector |
| Database migrations | Liquibase |
| Local infrastructure | Docker Compose |
| Architecture | Modular monolith (planned application structure) |
| Generative OpenAI and frozen EXP-15 inference | Available through explicitly enabled providers |

## Repository Structure

```text
.
├── backend/
│   ├── src/main/java/                        # Spring Boot entry point
│   ├── src/main/resources/
│   │   ├── application.properties            # Local application configuration
│   │   └── db/changelog/                     # Liquibase master file and SQL migrations
│   ├── src/test/                             # Java tests
│   ├── build.gradle
│   └── gradlew.bat / gradlew
├── database/
│   ├── audit/                                # Schema and privilege audits
│   ├── docs/                                 # Data Dictionary, ER diagrams, test report
│   ├── documentation/                        # Metadata exports and export queries
│   ├── performance/                          # Benchmark scripts and recorded results
│   ├── security/                             # PostgreSQL role initialization
│   ├── tests/                                # SQL integrity and concurrency tests
│   └── README.md                             # Detailed database documentation
├── compose.yaml                              # Local PostgreSQL (port 5433)
├── compose.repro.yaml                        # Isolated reproducibility instance (port 5434)
├── .env.example                              # Environment-variable template
└── .gitignore
```

Additional frontend and ML directories will be introduced as those components are developed.

## Local Setup

### Prerequisites

- Java Development Kit **21**
- Docker with Docker Compose
- Git

The project includes a Gradle wrapper; a separate Gradle installation is not required.

### 1. Configure Environment Variables

From the **repository root**, create a local environment file:

**Windows CMD**

```cmd
copy .env.example .env
```

**Linux / macOS**

```bash
cp .env.example .env
```

Edit `.env` and set strong, different passwords:

```dotenv
POSTGRES_PASSWORD=replace_with_admin_password
DB_APP_PASSWORD=replace_with_app_password
```

The Docker Compose configuration reads these values from the root `.env` file. **Do not commit `.env` or real credentials.**

### 2. Start PostgreSQL

From the repository root:

```bash
docker compose up -d
```

The local PostgreSQL instance is available on **`127.0.0.1:5433`**; its database is named `team_ai_db`.

On the first startup with an empty Docker volume, `database/security/002-init-roles.sh` creates the `app_read`, `app_write`, and `team_ai_app` roles. These initialization scripts do **not** rerun automatically against an existing data volume.

### 3. Start the Backend

The backend requires database and authentication configuration in its process environment:

- `DB_PASSWORD`: the same administrative password as `POSTGRES_PASSWORD` in `.env`, used by Liquibase.
- `DB_APP_PASSWORD`: the application database password from `.env`, used by Spring DataSource.
- `APP_ALLOWED_ORIGINS`: comma-separated exact HTTPS origins without trailing slashes or paths.
- `JWT_ISSUER`, `JWT_AUDIENCE`, `JWT_KEY_ID`: deployment-specific identifiers; no defaults.
- `JWT_PRIVATE_KEY`, `JWT_PUBLIC_KEY`: Spring resource locations (`file:/...`) for an externally mounted PKCS#8 private PEM and X.509 public PEM, matching RSA keys of at least 2048 bits. Keep key files outside Git.

**Important:** Spring Boot does not automatically load the root `.env` file in this setup. Set all variables in the terminal or your IDE run configuration before starting the backend. The commands below show the database portion; authentication configuration above is also required. Use a same-origin HTTPS proxy for browser cookies.

**Windows CMD** (from `backend/`):

```cmd
set "DB_PASSWORD=your_admin_password"
set "DB_APP_PASSWORD=your_app_password"
gradlew.bat bootRun
```

**Linux / macOS** (from `backend/`):

```bash
export DB_PASSWORD='your_admin_password'
export DB_APP_PASSWORD='your_app_password'
./gradlew bootRun
```

The backend connects to PostgreSQL on port **5433**. On startup, Liquibase applies outstanding database migrations; Hibernate is configured with `ddl-auto=validate` rather than generating tables automatically.

The application uses separate accounts for schema migration (`team_ai_admin`) and regular database access (`team_ai_app`).

### 4. Verify the Database

Run from any directory with access to Docker:

```cmd
docker exec team-ai-postgres psql -U team_ai_admin -d team_ai_db -c "SELECT count(*) FROM pg_tables WHERE schemaname = 'public' AND tablename NOT IN ('databasechangelog', 'databasechangeloglock');"
```

The expected result after Liquibase has run through 024 is **44** application tables (27 in the historical 001–012 baseline).

To inspect the migration history:

```cmd
docker exec team-ai-postgres psql -U team_ai_admin -d team_ai_db -c "SELECT id, exectype FROM databasechangelog ORDER BY orderexecuted;"
```

The expected current history contains **24** executed changesets (`001`–`024`).

> **Data safety:** Do not use `docker compose down -v` on the development stack unless you intentionally want to delete its persisted PostgreSQL data.

[Durable jobs, outbox leases and grants](database/docs/DB-OPS_Durable_Jobs.md) are documented for DB-OPS (#32).

The [Planning guide](docs/architecture/Planning_MVP.md) explains the HTTP workflow and provider availability. The [DB-ANL guide](database/docs/DB-ANL_Planning_History.md) covers review and status history. The [DB-PLAN guide](database/docs/DB-PLAN_Backlog_Revisions.md) covers revision and graph storage. The [OPS-01 guide](docs/architecture/OPS-01_Operations.md) covers runtime dispatch, polling and retry. The worker defaults to a 90-second execution deadline and a 120-second lease. When overriding either setting, keep at least 500 ms between them.

For optional GitHub App settings and local launch, see the [GitHub integration guide](docs/architecture/GitHub_Integration_MVP.md).

## Database Design

The current schema is organized into seven logical modules:

| Module | Tables |
| --- | ---: |
| Core & Access | 5 |
| Planning | 5 |
| Shared Project Memory | 9 |
| GitHub Integration | 7 |
| AI & Chat | 4 |
| Conflict Detection & ML | 7 |
| Analytics & Events | 7 |
| **Total** | **44** |

Database safeguards include foreign keys, unique and check constraints, project-ownership enforcement, cycle prevention for task dependencies, explicit application privileges, and indexes for frequently accessed queries.

For detailed design and evidence, see:

- [Database README](database/README.md)
- [Data Dictionary](database/docs/Team_AI_Orchestrator_Data_Dictionary.docx)
- [Full ER diagram (PNG)](database/docs/erd/full-schema.png) and [DBML source](database/docs/erd/full-schema.dbml)
- [Modular ER diagrams](database/docs/erd/modules/)
- [Database test report](database/docs/Database_Test_Report.md)
- [CORE-01 refresh schema, locking and verification](database/docs/CORE-01_Refresh_Sessions.md)

## Testing and Reproducibility

The [manual testing runbook](docs/testing/manual-testing/README.md) covers the local frontend demo. It links the diploma test design, manual cases, exploratory sessions and execution report template.

Specification import is implemented under `planning/` on the existing `specifications` table (migration 004; grants 011).
POST `/api/v1/projects/{projectId}/specifications` accepts `multipart/form-data` with one required `file` (UTF-8 TXT or
text-layer PDF) and one required UTF-8 `title` field. The original filename comes from the file part; query parameters and
duplicate/unknown parts are rejected. It returns 201 metadata and Location after commit. GET the collection for paginated version history,
GET `/{specificationId}` for metadata, or GET `/{specificationId}/text` for UTF-8 text. See the OpenAPI for limits/errors.
Owner and Member can upload to active projects; archived projects remain readable. Versions are allocated serially under
the existing project row lock and never overwritten by the application. No new migrations or role grants are needed.
The existing role can still UPDATE/DELETE specifications through direct SQL; immutability here is an application guarantee.
No decomposition, AI calls or backlog changes are performed. Upload retries create another version after a successful commit.
`SpecificationTests` exercises real PostgreSQL persistence, history, rollback, access, PDF/TXT validation and lock contention;
small PDFs are generated entirely from committed synthetic test code. No user documents or generated uploads are committed.
The Core coverage threshold remains scoped to Core; the full JaCoCo report also includes the new Planning module.
Spring multipart limits are 10 MiB/file and 11 MiB/request including overhead; file-size-threshold is 0 (bounded disk staging,
cleaned by the servlet/Spring resolver after each request). Part headers are capped at 4 KiB to support Unicode filenames.
Title is limited to 800 UTF-8 bytes and 200 code points after trimming.
Size failures return 413 Problem Details. Tomcat drains at most 12 MiB of rejected request data; arbitrarily larger uploads may
have their connection closed. Deployment must bound concurrent requests and provision/limit the servlet temporary directory.
`SpecificationMultipartHttpTests` uses actual embedded Tomcat HTTP plus PostgreSQL to verify multipart parsing, declared and
chunked oversize errors, duplicate/missing parts, authorization and temporary-file cleanup; MockMvc alone does not prove servlet limits.

From `backend/`, with JDK 21, Docker and Node.js 24 (for the pinned contract validator), run:

```powershell
.\gradlew.bat clean test securitySpike schemaTest openApiValidate jacocoTestReport jacocoTestCoverageVerification bootJar --rerun-tasks --console=plain
```

On Linux use `./gradlew` with the same arguments. `./gradlew check bootJar` also runs all quality gates.
`test` uses disposable PostgreSQL 16/pgvector through Testcontainers and the real migrations, with separate app/admin roles;
it generates temporary RSA keys and credentials, independent of the local `.env` and development database.
`securitySpike` is the isolated SET-01 library suite; `schemaTest` verifies clean install, 001–012 upgrade and 013 constraints/grants.
Docker must be running. Reports remain local under `backend/build/reports/tests/` and are ignored by Git.
The `schemaTest` suite also runs all 78 SQL integrity checks from `database/tests/` against a separate, freshly migrated
PostgreSQL container. Each script must exit successfully and emit its expected number of PASS notices.
Run only this suite from `backend/` with `./gradlew schemaTest --tests '*SqlIntegrityTests'`
(use `gradlew.bat` on Windows). Raw per-script logs are written to `backend/build/reports/sql-integrity/`
and uploaded by CI. The concurrent project and refresh-session scenarios run in `test`, and the refresh family
row-lock scenario runs in `schemaTest`. The manual ownership and outbox scenarios in the Database report are
separate from the 78 checks. SQL script 009 only prepares fixtures for manual concurrency checks.

Tests run sequentially in one worker; race tests create their own concurrent requests and synchronize through PostgreSQL
lock observations, not arbitrary sleeps. Committed Core fixtures are deleted after each integration test using only the
disposable container's admin connection, in a transaction with deferred constraints. No production grants are expanded.
Testcontainers/Ryuk removes disposable containers; temporary signing-key files are removed when the test JVM exits.
Run from `backend/` so `../database/security/002-init-roles.sh` resolves correctly. Git attributes enforce LF for shell scripts.

**Coverage:** JaCoCo 0.8.14 generates `backend/build/reports/jacoco/test/html/index.html` and `jacocoTestReport.xml`.
The report includes all main classes. The mandatory 70% LINE/COVEREDRATIO gate aggregates every compiled class under
`com/teamai/orchestrator/core/**`: services, domain, controllers, persistence and DTOs, without exclusions inside Core.
Bootstrap and `infrastructure/**` remain visible in the full report but do not enter the Core threshold. Only `test`
execution data enters this gate; spike and schema tests do not inflate production coverage. Calculate Core percentage
by summing the package-level LINE covered/missed counters for `com/teamai/orchestrator/core/*`, not the report root
(which also includes infrastructure), then `covered / (covered + missed) * 100`.

**Contracts:** `openApiValidate` executes Redocly CLI **2.82.0** against the public and internal ML specifications with the `spec` ruleset and explicit operation ID and example checks.
It fails the build on YAML/duplicate-key, reference and OpenAPI structural/schema errors; output is stored under
`backend/build/reports/contracts/openapi.txt`, including failed validation. npm downloads the pinned tool on first use.
Separately, `CoreContractTests` uses test-only Atlassian validator **2.46.1** against actual MockMvc responses with the
real security chain, services and PostgreSQL. It checks representative responses across all Core routes, schemas,
media types and status codes, including negative assertions against malformed responses. It is not exhaustive runtime
parity for every documented error nor a deployed-network/proxy test. CORS preflight is tested separately from API operations.
Run only these tests with `gradlew.bat test --tests '*CoreContractTests'`; rerun the complete suite before reporting coverage.

**CI:** `.github/workflows/backend-quality.yml` runs on PRs targeting `develop` and manual `workflow_dispatch`, using
Ubuntu 24.04, Java 21, Node 24, the committed Gradle wrapper and Gradle dependency caching. It requires no repository
secrets, uses read-only contents permission and uploads JUnit, HTML, coverage and contract reports even on failure.
Any unsuccessful Gradle task fails the job; artifact upload does not mask failure. To verify failure detection locally,
temporarily duplicate the root `openapi` key, run `openApiValidate`, confirm a nonzero exit, and restore the exact original
file before running the successful gate. Never commit the broken specification. A remote green run requires actual
GitHub execution; local success is not remote CI evidence. A new workflow may need to reach the default branch before
GitHub exposes manual dispatch; do not create a PR or merge solely to claim a green run.

Database development has included **78 SQL integrity checks**, schema and role audits, concurrency scenarios, and performance experiments. These tests are stored separately from the Java test suite in `database/tests/`.

A clean PostgreSQL instance, initialized on a separate Docker volume, was used to verify automatic role setup, execution of all 12 migrations, creation of 27 tables, pgvector availability, application permissions, and successful Spring Boot startup.

That historical result covers 001–012. For migration 013, run `gradlew.bat schemaTest` from `backend/`
(JDK 21 and Docker required). It applies real Liquibase migrations on isolated PostgreSQL 16/pgvector Testcontainers,
checks clean installation and a populated 001–012 upgrade, constraints, grants and family locking.
It never starts the Spring application or connects to the configured development database. DB-014 tracks acceptance evidence separately.

For an **isolated** database-initialization check, the repository includes `compose.repro.yaml`, which binds PostgreSQL to port **5434** and uses a separate Docker volume. It is not the normal development environment. The database test report documents the recorded verification evidence and limitations.

## Development Notes

- Work under the existing Git branching workflow; active development is carried out on `develop`.
- Add new database changes through **new Liquibase changesets** rather than editing migrations already applied to shared environments.
- Keep credentials out of source control, terminal screenshots, and test logs.
- Update the Data Dictionary and ER diagrams when the schema changes.
- Distinguish implemented capabilities from planned functionality in documentation and demonstrations.

## Project Status

**Active diploma development — not production-ready.** The database and deployment foundation is in place. REST APIs, application services, GitHub integration workflows, AI-assisted features, the trainable ML component, and the frontend remain areas of ongoing development.
See [Shared Project Memory and ADRs](docs/architecture/Memory_ADR_MVP.md) for source snapshots, proposal versioning, indexing and retrieval. The default runtime saves knowledge as pending until an embedding provider is configured.

See [Conflict checks, ADR review and private assistant](docs/architecture/Conflict_Assistant_MVP.md) for operation semantics and [generative OpenAI configuration](docs/architecture/Generative_LLM_Integration.md) for decomposition, chat and optional conflict explanations.

The optional EXP-15 Compose profile serves frozen conflict inference on the private network. See the [ML deployment and verification guide](ml/README.md).

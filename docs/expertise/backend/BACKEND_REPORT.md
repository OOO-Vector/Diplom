# Team AI Orchestrator backend

For the final academic submission, use the [consolidated report](submission/BACKEND_EXPERTISE_REPORT.md). This page remains a focused architecture reference.

[University matrix](../BACKEND.md) · [Testing](TESTING_AND_COVERAGE.md) · [Security](SECURITY_AUDIT.md) · [Operations monitoring](OBSERVABILITY.md) · [API](API_DOCUMENTATION.md)

## Architecture and purpose

The system helps software teams turn specifications into reviewed task graphs, retain architectural decisions, and publish authorized work. The backend is a Spring Boot 4 modular monolith on Java 21. PostgreSQL 16 plus pgvector stores transactional aggregates, immutable knowledge versions and the durable job queue. A separate private Python/FastAPI CPU runtime loads frozen EXP-15 for pairwise conflict classification. OpenAI and GitHub App integrations are outbound capabilities with separate authorization and timeout boundaries. [SRS](../../requirements/SRS.md) · [API implementation register](../../api/API_Implementation_Register.md)

~~~mermaid
flowchart LR
    Client["Authorized browser or API client"] --> HTTP["REST / SSE / Problem Details"]
    HTTP --> Core["Core access and projects"]
    HTTP --> Modules["Planning, Memory, ADR, Analytics and GitHub"]
    Core --> PG["PostgreSQL 16 + pgvector"]
    Modules --> PG
    Modules --> Jobs["Durable operations and outbox"]
    Jobs --> PG
    Jobs --> LLM["OpenAI embeddings and Responses"]
    Jobs --> GitHub["GitHub App API"]
    Jobs --> ML["Private FastAPI / EXP-15"]
    HTTP -. metrics and traces .-> Obs["Internal observability profile"]
    ML -. metrics and logs .-> Obs
~~~

Transport controllers handle wire validation, authorization entry points and response shape. Application services enforce workflow and project state. The domain represents users, memberships and planning invariants. Persistence adapters combine JPA repositories for Core aggregates with JDBC for fenced settlement, row locking, immutable versions, and pgvector ranking. Liquibase migrations own schema changes and the runtime role has scoped permissions. On startup Hibernate validates mappings. [Core module](../../architecture/modules/Core_Module_Design.md) · [Database foundation](../../../database/README.md)

## Responsibility and dependency boundaries

| Principle | Source-level example | Consequence |
| --- | --- | --- |
| Single responsibility | [ChatController](../../../backend/src/main/java/com/teamai/orchestrator/memory/ChatController.java), [PrivateChats](../../../backend/src/main/java/com/teamai/orchestrator/memory/PrivateChats.java) and [ChatRecords](../../../backend/src/main/java/com/teamai/orchestrator/memory/ChatRecords.java) | HTTP input parsing, workflow authorization and exact storage are distinct responsibilities. |
| Open/closed | [OperationHandler](../../../backend/src/main/java/com/teamai/orchestrator/operations/OperationHandler.java) | Registered handlers separate domain execution from the shared worker; new kinds still need an explicit type and persistence wiring. |
| Substitution | [AiProviders](../../../backend/src/main/java/com/teamai/orchestrator/ai/AiProviders.java) and [provider adapter tests](../../../backend/src/test/java/com/teamai/orchestrator/ai/OpenAiResponsesTests.java) | Providers can satisfy the same deadline, result and usage contract. Integration tests assert behavior at the interface boundary. |
| Interface segregation | [AiProviders](../../../backend/src/main/java/com/teamai/orchestrator/ai/AiProviders.java) | Embeddings, assistant, decomposition, explanation and conflict inference are narrow interfaces. Callers need only the capabilities they use. |
| Dependency inversion | [ContextEngine](../../../backend/src/main/java/com/teamai/orchestrator/memory/ContextEngine.java) | Retrieval depends on the embedding port, with production and test wiring supplied externally. |

## Correctness, security and operations

Project association is checked before mutation and again when operation results settle. Index generations and exact citations preserve history while current retrieval prioritizes authorized approved decisions. GitHub publication stores uncertain remote effects and restricts retries. The Owner approves decisions and backlogs explicitly. Product analytics project committed terminal operations and effective review events into queryable facts and SSE snapshots. [Operation design](../../architecture/OPS-01_Operations.md) · [Real-time Analytics](../REAL_TIME_ANALYTICS.md) · [Frozen classifier](../MACHINE_LEARNING.md)

REST exposes RFC 9457 Problem Details with a safe code and correlation ID. RS256 bearer authentication, active-user checks, strict Origin/CSRF on browser auth, Argon2id and refresh rotation protect the main boundary. Operational telemetry has a separate credential and network policy. The monitoring overlay provisions Prometheus, Grafana, Loki, Alloy, Tempo and Alertmanager for isolated use; the [observability report](OBSERVABILITY.md) distinguishes running evidence from configuration. [Security assessment](SECURITY_AUDIT.md)

The delivery pipeline builds and verifies the backend on PostgreSQL, validates both OpenAPI contracts and produces JaCoCo evidence for full Java and business modules. Google Cloud deployment and a manual backup/restore snapshot are operator-confirmed; public HTTPS and examiner access remain pending. The deployment guide distinguishes production statements from disposable CI checks. [Delivery](CI_CD.md) · [Deployment](DEPLOYMENT_GUIDE.md) · [Performance](PERFORMANCE_REPORT.md)

# Planning MVP

Planning is part of the Spring Boot modular monolith under `com.teamai.orchestrator.planning`. Public routes, permissions and DTOs are defined in the [OpenAPI contract](../api/openapi.yaml) and [implementation register](../api/API_Implementation_Register.md). The design follows SRS FR-DEC-004–016, FR-AGT-001–007 and DEC-07.

## Decomposition and provider boundary

POST the decomposition command for the exact specification ID with an `Idempotency-Key`. Upload remains independent. Operations reuses its project and global admission limits, durable outbox, lease fencing, execution deadline and retries. The response is 202, with a `Location` to poll. A completed operation links to the new backlog. Each successful submission allocates a separate backlog version for the selected immutable specification.

`AiProviders` defines typed ports for decomposition, embeddings, assistant responses and conflict explanations. A future adapter receives domain data and a remaining-time budget. It should cap connection and read deadlines to that budget and map provider errors to the safe failure enum. Result metadata carries optional provider/model identities and token counts. The approved embedding model is `text-embedding-3-small` with 1,536 finite coordinates. Only decomposition is wired to an operation handler in this release.

The decomposition result contains up to 300 nodes and 1,000 edges. Nodes have a provider-local ID, type, optional parent ID, title, description, acceptance criteria, priority, order and requirement references. Edges name the blocking node first and the blocked node second. The validator resolves IDs to server-assigned UUIDs, checks hierarchy and both graphs, and enforces field limits. Executable tasks require nonblank descriptions and acceptance criteria. The provider call and validation run before settlement. The fenced result writer stores the graph and its immutable baseline in the same transaction as the completed operation. No production provider bean ships with the backend, so new submissions return 503 `SERVICE_UNAVAILABLE`. Test fixtures exist only in the test source set.

## Edits, review and workflow

The project lock precedes the backlog lock for mutations. One strong numeric `If-Match` ETag identifies the aggregate revision. Missing, malformed and stale values produce 428, 400 and 412. A structural edit validates the whole graph, increments both revisions and clears current approval, returning ready tasks to draft. Workflow changes increment only the aggregate revision. Failed validation rolls back the whole command. Archives permit reads. Members can edit, and only the Owner can approve or reject. Published and publication-frozen structure is read-only. Exact task creation/review replay returns the original response snapshot after current project authorization.

An Owner approves the exact valid nonempty structure or rejects it with a reason. Rejection is terminal. Exact reapproval is a no-op. Status transitions follow the SRS, with unfinished blocking tasks preventing the dependent task from starting. A blocker satisfies the dependency once it reaches `done`. The [migration 016 guide](../../database/docs/DB-ANL_Planning_History.md) documents history and correction counting.

Migration 015 preserves pre-existing backlogs with no known origin or baseline. These rows remain readable with `originOperationId: null`. OpenAPI represents the nullable historical value explicitly. The Planning write paths require a managed backlog with recorded origin. Only `approve` and `reject` are defined review commands. The frontend demo currently parses specifications and edits a backlog in browser storage. Its architecture draft describes a /decompose command, /backlogs/current and per-edge mutations. The approved OpenAPI uses /decompositions, a backlog list and detail by ID, and a complete dependency replacement. Frontend integration should use those server routes and ETags.

## Local verification

From `backend/` run `./gradlew test --tests '*Planning*'` or on Windows `gradlew.bat test --tests '*Planning*'`. For full verification run `./gradlew clean check bootJar` with Docker and Node available. The integration workflow exercises HTTP authentication, specification upload, operation submission/polling and PostgreSQL persistence with a test-source provider. Live provider integration and empirical output quality evaluation belong to the remaining LLM-01 scope.

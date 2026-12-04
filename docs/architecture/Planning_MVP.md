# Planning MVP

Planning is part of the Spring Boot modular monolith under `com.teamai.orchestrator.planning`. Public routes, permissions and DTOs are defined in the [OpenAPI contract](../api/openapi.yaml) and [implementation register](../api/API_Implementation_Register.md). The design follows SRS FR-DEC-004–016, FR-AGT-001–007 and DEC-07.

## Decomposition and provider boundary

POST the decomposition command for the exact specification ID with an `Idempotency-Key`. Upload remains independent. Operations reuses its project and global admission limits, durable outbox, lease fencing, execution deadline and retries. The response is 202, with a `Location` to poll. A completed operation links to the new backlog. Each successful submission allocates a separate backlog version for the selected immutable specification.

The [OpenAI decomposition adapter](Generative_LLM_Integration.md) receives typed immutable input and the remaining operation deadline. Its versioned prompt and native JSON Schema require each executable task to include exact specification references. The worker preserves available provider usage before graph validation.

The decomposition result contains up to 300 nodes and 1,000 edges. Nodes have a provider-local ID, type, optional parent ID, title, description, acceptance criteria, priority, order and requirement references. Edges name the blocking node first and the blocked node second. The validator resolves IDs to server-assigned UUIDs, checks hierarchy and both graphs, and enforces field limits. Executable tasks require nonblank descriptions and acceptance criteria. The provider call and validation run before settlement. The fenced result writer stores the graph and its immutable baseline in the same transaction as the completed operation. New submissions return 503 `SERVICE_UNAVAILABLE` while the production provider is disabled or lacks credentials. The provider sends the complete specification within its configured budget and refuses an over-budget result or request without creating a partial draft.

### Decomposition diagnostics and recovery

The SmartCampus operation `82fabe11-546f-4fc4-99c7-9f1200937301` on revision `9fd7a0208a1e48b89d443b4636c8176e53f48733` recorded OpenAI, `gpt-6-luna`, 1,025 input and 11,579 output tokens, 66,376 ms and terminal `INVALID_PROVIDER_RESPONSE`. The exact response rejection reason was not recorded. On that revision, a top-level provider `incomplete` or refusal took the `PROVIDER_REJECTED` path. The operation's output token count cannot establish its active output cap or how many tokens were visible structured content. Successful specification indexing only verifies the separate indexing path.

| Boundary | Previously shared failure paths | Diagnostic reasons |
| --- | --- | --- |
| HTTP transport and envelope | HTTP 409, oversized response body, malformed or non-object outer JSON, unexpected assistant items, unsupported or multiple text parts | `RESPONSE_TOO_LARGE`, `INVALID_RESPONSE_ENVELOPE` |
| Provider completion | Unknown failed status/code, non-completed status, mismatched model identity, incomplete message, empty structured output. Incomplete top-level responses and refusals retained `PROVIDER_REJECTED`. | `INVALID_RESPONSE_STATUS`, `INVALID_MODEL_IDENTITY`, `INCOMPLETE_RESPONSE`, `OUTPUT_TOKEN_LIMIT`, `CONTENT_FILTERED`, `PROVIDER_REFUSAL`, `MISSING_STRUCTURED_OUTPUT`. A preflight request size rejection is `INPUT_LIMIT`. |
| Structured content and grounding | Malformed JSON, duplicate keys, trailing tokens, schema shape or value violations, missing criteria, missing or nonliteral source references | `INVALID_JSON`, `SCHEMA_MISMATCH`, `MISSING_ACCEPTANCE_CRITERIA`, `INVALID_SOURCE_REFERENCE` |
| Graph | Duplicate local IDs, unknown parents, invalid or cyclic hierarchy, invalid edges and dependency cycles | `DUPLICATE_TASK_ID`, `UNKNOWN_PARENT_ID`, `INVALID_HIERARCHY`, `INVALID_DEPENDENCY`, `DEPENDENCY_CYCLE` |

The worker logs the bounded `diagnosticReason`, operation ID, attempt and error correlation ID after successful fenced settlement. The terminal error correlation ID is also exposed in the existing authenticated operation view. Logs never carry provider messages, generated task IDs, prompt text, specification text or raw provider output. Usage is observed before content validation and persisted once per attempt. An absent provider measurement remains null. Database settlement errors retain their own operation failure path.

The strict output schema now encodes identifier patterns, item limits and integer bounds supported by Structured Outputs. The application still verifies requirements that the schema cannot express, including per-type criteria, exact source references, cross-node references and acyclicity. The prompt asks for short independently testable deliverables and avoids redundant nodes without limiting requirements coverage. Defaults remain 830,000 input bytes, 20,000 output tokens including reasoning, 80 s per provider request, 90 s for execution and a 120 s lease.

Eligible malformed or invalid generated output can be retried once by the original actor via the existing `/retries` endpoint. Admission consumes that option atomically under the project lock. Idempotent replay returns the same admission. This is a new bounded operation and counts toward the evaluator admission budget. The provider adapter makes one request per worker attempt. There is no inline repair call or automatic validation retry. Refusal, an explicit output cap, envelope errors and model identity errors do not enable this recovery path. Existing transient retry policy and configured attempts still apply. The evaluator operation limit counts admissions and does not measure currency spend.

Use the [controlled SmartCampus acceptance procedure](../testing/SMARTCAMPUS_DECOMPOSITION_ACCEPTANCE.md) after separate authorization and verification of the deployed candidate revision. The procedure bounds the run to one provider request and keeps the original incident attribution separate.

## Edits, review and workflow

The project lock precedes the backlog lock for mutations. One strong numeric `If-Match` ETag identifies the aggregate revision. Missing, malformed and stale values produce 428, 400 and 412. A structural edit validates the whole graph, increments both revisions and clears current approval, returning ready tasks to draft. Workflow changes increment only the aggregate revision. Failed validation rolls back the whole command. Archives permit reads. Members can edit, and only the Owner can approve or reject. Published and publication-frozen structure is read-only. Exact task creation/review replay returns the original response snapshot after current project authorization.

An Owner approves the exact valid nonempty structure or rejects it with a reason. Rejection is terminal. Exact reapproval is a no-op. Status transitions follow the SRS, with unfinished blocking tasks preventing the dependent task from starting. A blocker satisfies the dependency once it reaches `done`. The [migration 016 guide](../../database/docs/DB-ANL_Planning_History.md) documents history and correction counting.

Migration 015 preserves pre-existing backlogs with no known origin or baseline. These rows remain readable with `originOperationId: null`. OpenAPI represents the nullable historical value explicitly. The Planning write paths require a managed backlog with recorded origin. Only `approve` and `reject` are defined review commands. The frontend demo currently parses specifications and edits a backlog in browser storage. Its architecture draft describes a /decompose command, /backlogs/current and per-edge mutations. The approved OpenAPI uses /decompositions, a backlog list and detail by ID, and a complete dependency replacement. Frontend integration should use those server routes and ETags.

## Local verification

From `backend/` run `./gradlew test --tests '*Planning*'` or on Windows `gradlew.bat test --tests '*Planning*'`. For full verification run `./gradlew clean check bootJar` with Docker and Node available. The integration workflow exercises HTTP authentication, specification upload, operation submission/polling and PostgreSQL persistence with a test-source provider. Live provider integration and empirical output quality evaluation belong to the remaining LLM-01 scope.

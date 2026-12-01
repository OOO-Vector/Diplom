# OPS-01 (#38): Durable operation runtime

Operations exposes authenticated project-scoped polling and AI retry. Cross-project IDs, missing membership and another user's chat operation are concealed. Chat uses the same-project question and session owner, including original author, even when the caller is a project Owner. Polling is read-only on archived projects. Retry requires the original active actor, an unarchived project, a retryable failure and an Idempotency-Key. GitHub polling reads its own job store, and GitHub retries still belong to reconciliation.

The submission port accepts typed, exact references and the domain's normalized SHA-256 request digest. It joins the domain transaction under the project lock. The scoped reservation, job and outbox insert commit together. Matching key replays the original queued snapshot and Location. A mismatched digest returns conflict. Capacity is checked under a shared advisory transaction lock after the project lock. Domain writers that also participate in the capacity budget must follow that lock order.

A bounded in-process scheduler claims work with FOR UPDATE SKIP LOCKED. It checks actor, membership, archive state and chat scope before work and again before committing any result. Provider work happens outside a transaction. The settlement transaction first fences on event ID, worker, generation and lease. The domain result writer joins the same transaction. A stale claim cannot run the writer. Retry delay grows exponentially to 32 seconds. Expired claims are recovered and terminalized at exhaustion. Stored errors use fixed codes and correlation identifiers. Technical completion has no approval authority.

Domain handlers are registered by operation kind. No default domain implementation is registered. PLAN-01, MEM-01, CON-01 and CHAT-01 will supply handlers and their submission/result APIs. A retry or submission with an unavailable handler returns 503. Workers skip types with no installed handler. A handler validates exact domain inputs at submission, rechecks applicable domain invariants before committing, applies finite provider deadlines, and returns a local result writer that must neither call a provider nor start an independent transaction. Existing leases are hard deadlines, so timeouts must fit within the configured lease. The architecture does not promise exactly-once remote effects.

| Configuration | Default |
|---|---:|
| teamai.operations.worker-enabled | true |
| teamai.operations.workers | 2 |
| teamai.operations.poll-ms | 1000 |
| teamai.operations.project-limit | 8 |
| teamai.operations.global-limit | 100 |
| teamai.operations.max-attempts | 3 |
| teamai.operations.lease-seconds | 120 |

The count limits bound queued plus running operations, including retriable jobs in backoff. The scheduler has no external queue or separate service. Attempts, lifecycle timings and available input/output token metrics are persisted. Provider adapter work belongs to LLM-01. Operational dashboards and wider telemetry belong to OBS-01.

## Verification

From backend, `.\gradlew.bat clean check bootJar --continue --rerun-tasks --console=plain` exited 0 (15 tasks). All 122 backend tests, including five OPS integration tests, passed. The two HTTP success responses passed OpenAPI parity. The OPS fixtures exercised shared idempotency, capacity, exhaustion, reclaim, fencing, and member revocation. Both specs validated. Core line coverage was 97.67% and backend report coverage was 92.56%.

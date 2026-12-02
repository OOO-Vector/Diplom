# OPS-01 (#38): Durable operation runtime

Operations exposes authenticated project-scoped polling and AI retry. Cross-project IDs, missing membership and another user's chat operation are concealed. Chat uses the same-project question and session owner, including original author, even when the caller is a project Owner. Polling is read-only on archived projects. Retry requires the original active actor, an unarchived project, a retryable failure and an Idempotency-Key. GitHub polling reads its own job store, and GitHub retries still belong to reconciliation.

The submission port accepts typed, exact references and the domain's normalized SHA-256 request digest. It joins the domain transaction under the project lock. The scoped reservation, job and outbox insert commit together. Matching key replays the original queued snapshot and Location. A mismatched digest returns conflict. Capacity is checked under a shared advisory transaction lock after the project lock. Domain writers that also participate in the capacity budget must follow that lock order.

A bounded supervisor pool claims work with FOR UPDATE SKIP LOCKED only after reserving a slot in the bounded handler pool. The monotonic execution budget starts before claim and ends at least 500 ms before the configured lease length. Execution happens outside a transaction. The supervisor waits only until the deadline, requests interruption on timeout, and discards late results. Timeout records OPERATION_TIMEOUT in the attempt history, uses the existing capped exponential retry delay, and yields RETRY_EXHAUSTED when there is no attempt left. Access revocation prevents retry and result persistence.

The supervisor checks active actor, project membership, archive state and chat scope before work and again in settlement. Settlement first fences on event ID, worker, generation and valid lease. The result writer joins the same transaction. The result, available provider/model identifiers and token counts, attempt completion, and outbox transition commit together. Failed settlement rolls back the domain write and its metadata. Null provider/model/usage means the actual execution did not report it. Executors and local logs do not expose provider payloads or credentials.

The scheduler separately reaps bounded batches of expired claims, including when there are no available execution slots. It closes the abandoned attempt and schedules backoff or marks exhaustion. On controlled shutdown the supervisor pool stops and interrupts waiting coordinators. The handler pool cancels pending work, interrupts running work and limits shutdown waiting. An interrupted or terminated supervisor may leave a lease. A live or restarted instance recovers it after expiration.

Java interruption is cooperative. A handler that ignores it continues to occupy its physical slot until it exits. No extra replacement thread or unbounded queue is allocated. If all slots stay stuck, this instance can still reap leases but cannot run new handlers until a slot returns or the instance is restarted. Other instances with available slots can execute eligible work. Local fencing prevents stale database writes but cannot undo a remote call.

Domain handlers are registered by operation kind. No default domain implementation is registered. PLAN-01, MEM-01, CON-01 and CHAT-01 will supply handlers and their submission/result APIs. A retry or submission with an unavailable handler returns 503. Workers skip types with no installed handler. Handler validation must be local and finite. For LLM-01 and other future external adapters, use the monotonic Work.deadline remaining budget to cap connection establishment, response/read time and the full request, including bounded retries. Use finite client-native timeouts and cancel I/O on interruption where supported. Refuse an external call when the budget is zero. Adapter tests must cover stalled connection and stalled response. Domain writes belong only to the local result writer, which must neither call a provider nor start an independent transaction. Technical completion has no approval authority.

| Configuration | Default |
|---|---:|
| teamai.operations.worker-enabled | true |
| teamai.operations.workers | 2 |
| teamai.operations.poll-ms | 1000 |
| teamai.operations.project-limit | 8 |
| teamai.operations.global-limit | 100 |
| teamai.operations.max-attempts | 3 |
| teamai.operations.lease-seconds | 120 |
| teamai.operations.execution-deadline-ms | 90000 |

The count limits bound queued plus running operations, including retriable jobs in backoff. The scheduler has no external queue or separate service. Attempts, lifecycle timings, provider/model and available input/output token metrics are persisted. Provider adapter work belongs to LLM-01. Operational dashboards and wider telemetry belong to OBS-01.

## Review verification

On 2026-12-02, from backend, `.\gradlew.bat clean check bootJar --continue --rerun-tasks --console=plain` exited 0 with 15 executed tasks. The run passed 132 backend tests, including 13 real PostgreSQL OPS integration cases and two execution pool tests, plus 36 schema tests and seven security spike tests. The nine SQL scripts recorded 78 PASS assertions. OpenAPI lint, Core coverage verification and bootJar passed.

Operations package line coverage was 319/379 (84.17%) and branch coverage was 154/248 (62.10%). Core line coverage was 97.67% and backend line coverage was 91.99%. No coverage exclusions or gates changed.

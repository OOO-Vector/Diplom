# DB-OPS (#32): Durable operations and outbox persistence

Liquibase 014 adds three tables and extends two existing tables. Migration 001–013 remains unchanged. The migration keeps old ai_operations and outbox_events rows, including unleased historical processing rows. Those rows are not eligible for the new dispatcher. Do not treat them as unfinished durable jobs or delete them during upgrade.

| Table | Added columns or table definition |
|---|---|
| ai_operations | Six exact input references: specification_id, question_message_id, decision_id, decision_version_id, source_id and source_version_id. stage identifies a durable execution, retry_of links a same-project/actor/type execution, result_id identifies a type-specific result, and error_code, error_retryable and error_correlation_id carry safe failure metadata. |
| github_jobs | Separate job ID, project, actor, type, scoped connection, optional backlog and structure revision, optional publication job for reconciliation, stage/status, created/started/finished timestamps, result and safe error fields. Verification of a GitHub App connection is synchronous. |
| outbox_events | ai_operation_id or github_job_id binds a typed job to one dispatch event. claim_owner, lease_until, claim_generation, max_attempts and failure_code store dispatcher state. For durable rows retry_count counts all started claims, including the first; legacy semantics are unchanged. Existing next_attempt_at provides retry availability. |
| job_attempts | One row per outbox ID and claim generation, including worker ID, start/end timestamps, outcome and safe failure code. Only one unfinished attempt is allowed per event. |
| job_idempotency | Keyed by project, actor, operation type, target type, exact target ID and case-sensitive key. Stores a 32-byte normalized digest, 2xx status, relative Location, result/operation reference, and creation/expiry times. A 202 requires one scoped operation link. |

## Constraints and indexes

- Existing AI lifecycle and metric checks apply to all AI records. The new input check selects exactly one variant. Specifications, questions, decisions and sources have same-project composite FKs. Decision versions belong to the same decision. Results and source version IDs that refer to future tables remain typed by operation and must be validated by the owning module until scoped FKs can be added. Completed jobs have a result. Only failed jobs carry failure fields. Durable AI writes use the safe code as the compatibility value for the existing error_message column.
- GitHub publication records an exact backlog and approved structure revision, while reconciliation records the connection and, optionally, the earlier publication job. Composite FKs bind the connection, backlog and parent job to the same project and connection where applicable. DB-GIT will add immutable repository history and the item/relationship ledger. Consumers must verify that a reconciliation parent is a publication and validate its exact external effect identity.
- One active AI execution per project/type/exact input is enforced by ux_ai_job_active_input. GitHub has a separate active publication index by project/connection/backlog and active reconciliation index by project/connection/optional publication job. These survive expiry of idempotency rows. Session-level chat or permanent external effect uniqueness belongs to DB-CHAT or DB-GIT. Job attempts have a unique running row and positive generation.
- The outbox link is unique for each job and composite FKs prevent cross-project links. The binding check requires the aggregate identity to match and checks the lease pair, attempt budget and terminal metadata. Partial due-time and lease-expiry indexes apply only to durable rows. Additional indexes support input and lineage FKs, and expiry/actor/operation lookups for idempotency.
- The idempotency guard rejects DELETE before expiry or while the linked job is active. The key, digest and accepted response fields have no UPDATE privilege. Retention uses at least 24 elapsed hours and extends through active execution regardless of the stored deadline. The typed links check actor, project and operation type. Polymorphic target ownership and eligibility are application checks.

## Application role

Migration runs as the schema owner (team_ai_admin). app_write, inherited by team_ai_app, gets SELECT and INSERT on the new tables, only lifecycle-column UPDATE on github_jobs and job_attempts and guarded DELETE on job_idempotency. No general admin grants, TRUNCATE, DDL or Liquibase history access were added. app_read alone receives no privileges on new tables. Earlier AI/outbox privileges remain intact for compatible existing reads and writes. The shared database login has no inherent per-user project isolation. Store references and sanitized codes only, not auth credentials or provider payloads. Docker initialization already provides the role hierarchy, so no Compose change is needed.

## Submission and replay

1. Under the existing project/authorization lock, compute a digest of normalized method, path, body and preconditions. Generate job and outbox IDs. Insert job_idempotency with INSERT ... ON CONFLICT DO NOTHING before writing job and work rows. The deferred typed FK allows reserving first. On conflict read the committed row after the statement, authorize again, and compare the digest before interpreting stale request preconditions. Return the original acceptance metadata for a matching replay or reject changed input. Do not build a second operation.
2. On accepted insert, persist the typed job and its linked event in the same transaction. Commit exactly once after any associated input rows are available. Rollback removes the reservation and all staged rows. The FK prevents an accepted async replay record from pointing to a missing job. The outbox FK prevents events with nonexistent or foreign jobs. A job-to-event requirement is a submission-transaction convention and the unique link makes duplicate events fail.
3. Return only after commit. Replay 202 using the stored Location and operation reference. Consult the current job by polling later. Store safe response references for synchronous commands. An implementation requiring exact replay of a mutable serialized response must retain a versioned immutable snapshot at its owning boundary. Never derive an original response from newly changed mutable values and claim it is exact.
4. Cleanup only expired keys with no active job after checking terminal state under lock. A retry of failed AI work creates a new job linked by retry_of and must preserve exact inputs. The immutable input, result binding, retry authorization and ancestry checks are OPS-01/domain responsibilities. A prior operation remains terminal. Avoid running cleanup and settlement with reversed lock order.

## Claim, settle and recover

Use READ COMMITTED and short transactions. Obtain candidates in bounded sets ordered by due time and ID. Pending candidates are due when next_attempt_at is reached. Processing candidates are reclaimable when lease_until is reached. Skip rows held by another transaction using FOR UPDATE SKIP LOCKED. Filter max_attempts IS NOT NULL and retry_count < max_attempts. In that transaction set processing, set a new UUID worker owner and finite lease, increment claim_generation and retry_count once, close a prior running attempt as lease_expired if needed, insert the new attempt and move the job to running. Commit before calling any provider.

All settlement and renewal must be conditional on the same event, owner and generation and a still-live lease. Use the database clock. For completion, the write predicate is:

```sql
UPDATE outbox_events
SET status = 'processed', processed_at = clock_timestamp(),
    claim_owner = NULL, lease_until = NULL
WHERE id = :event_id AND status = 'processing'
  AND claim_owner = :worker_id AND claim_generation = :generation
  AND lease_until > clock_timestamp()
RETURNING id;
```

Zero rows means loss of authority. Abort the transaction and perform no job, audit, attempt or result writes. With one matching row, update the exact attempt and write result data and completed job metadata in the same transaction. For a transient failure update next_attempt_at with bounded backoff and close the attempt as retryable_failure. The job remains running during backoff. At budget exhaustion close the outbox and job as terminal failed with RETRY_EXHAUSTED. For a final expired lease, the reaper conditionally verifies the generation, expired lease and exhausted budget, closes the attempt as lease_expired and marks the job failed with the same terminal error in one transaction. Invalidated workers cannot overwrite or extend later claims. The attempt history records whether execution failed versus a lease being abandoned.

The completed state signifies execution completion, not human approval. OPS-01 owns the scheduler, worker policy, timeouts/renewal, status transition commands, authorization and external retries. The DB checks row shapes, foreign keys and uniqueness. It does not interpret arbitrary historical UPDATE grants as fenced commands. Calling the conditional SQL and making related writes atomically is required. External effects need idempotent handlers or reconciliation; database fencing cannot undo an already-sent provider call.

## Verification

Run the complete Gradle pipeline from backend, or run `gradlew schemaTest --tests "*DurableJobSchemaTests"` (use gradlew.bat on Windows). The suite upgrades a populated 013 database, checks old checksums, runs competing transactions with independent connections, tests rollback and privilege restrictions and simulates worker restart by reconnecting and reclaiming. The existing clean-install suite and nine SQL scripts verify all migrations and the 78 historical integrity assertions. This is separate from completion of DB-014 (#11).

## Recorded validation

On 2026-12-01, from backend, `.\gradlew.bat clean check bootJar --continue --rerun-tasks --console=plain` exited 0 with 15 tasks executed. PostgreSQL 16.16 and pgvector 0.8.7 ran in disposable Testcontainers. Both clean install and populated upgrade reached 14 changesets and 32 domain tables. The upgrade preserved recorded checksums for 001–013, legacy AI and outbox rows and a refresh session. The suite applied the master again to confirm a no-op.

The final run passed 117 backend tests, 29 schema tests (12 new DB-OPS cases) and seven security spike tests. Nine psql scripts produced 78 expected PASS assertions and exited zero. Redocly validated both specifications; Core coverage was 336/344 lines (97.67%) and backend coverage was 703/732 (96.04%). Boot jar and git diff checks passed. Initial test runs failed during fixture setup before exercising the new protocol. Required legacy fixture values and the baseline-safe snapshot query were corrected before the final run.

Concurrent submissions and dispatch were tested through independent connections. Restart recovery was simulated by replacing the worker connection and reclaiming a deterministic expired lease. Development volumes and a live database were outside this verification; outstanding DB-014 checks remain separate.

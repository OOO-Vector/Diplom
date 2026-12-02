# DB-PLAN (#37): Backlog revisions and graph

Migration 015 implements the storage portion of API-G02. Existing backlogs keep their status, timestamp and graph. An old approved row can have an unknown reviewer and no baseline. A managed backlog is identified by its immutable origin AI operation. The composite FK binds it to the same project and exact specification. Only decomposition has that specification input in the durable model. A generated operation points to at most one backlog.

| Relation | Change |
|---|---|
| backlogs | Aggregate revision, structure revision, reviewer and exact approved revision. Terminal rejection. Publication reservation and first confirmed effect timestamps. Immutable origin and a deferred same-project reference to the generated baseline. |
| backlog_generated_baselines | Immutable original task and blocking-edge arrays with stable IDs. The writer copies the validated initial graph and inserts the snapshot in the same transaction. The database bounds array sizes and requires a snapshot for every managed backlog by commit. |
| tasks | Bounded requirement-reference array. Same-backlog parent FK remains. Deferred validation checks parent types, acyclicity, task text and graph size for managed backlogs. |
| task_dependencies | Existing migration 010 remains in force. Managed writes are also serialized through the backlog row lock and respect the freeze. |

The migration grants only SELECT and INSERT on the new baseline table to the existing application role. UPDATE and DELETE are additionally rejected by a trigger. No base grants or historical migrations are rewritten.

Use project lock, then backlog row, then graph writes in a READ COMMITTED transaction. Structure edits acquire the row by an UPDATE with the expected aggregate revision. Bump aggregate and structure revisions once. When editing an approved but unfrozen backlog, set draft and clear the approval columns before writing structure. Update any associated effective review in the same transaction once DB-ANL exists. State-only updates bump aggregate revision but leave the structure revision alone. The triggers reject an approval at a different structure revision, edits to approved/frozen graphs and changes to a confirmed freeze. PLAN-02 must apply the compare-and-set predicate and verify current Owner permission before accepting a review. A failed validation or stale write must roll back the entire command.

The deferred check validates the final hierarchy and retains existing dependency-cycle enforcement. Only epic can parent a story. A task may be a root or a child of epic, story or task. Epics are roots. Executable tasks require nonblank description and acceptance criteria. Approval requires a nonempty graph. The original arrays are created by PLAN-01 from the same validated graph written to the live tables. The migration does not generate baseline data from an unverified external payload.

Publication reserves the current approved structure before calling GitHub. A pending freeze can be cleared only when the future publication ledger proves no confirmed or uncertain effects. One confirmed issue makes the freeze permanent. Only complete verified publication sets the published status. DB-GIT and the GitHub workflow own that evidence. Runtime backlog routes, workflow status transitions, and Owner review analytics are outside this migration.

## PLAN-02 acceptance boundary

DB-PLAN already verifies that independent writers using the revision predicate cannot both apply the same edit, and that stale approval, published/frozen writes and invalid final graphs fail. SQL can still edit an unfrozen draft outside the application protocol. PLAN-02 must apply the project lock and backlog lock before all write commands, atomically compare the expected aggregate revision and advance it once, advance the structure revision for structural changes only, and invalidate approval in that same transaction. Integration acceptance must include competing edits through the PLAN-02 service or API, no partial write after stale revision, approval invalidation, state-only updates without a structure bump and a frozen/published modification rejection.

## Verification

Migration 015 was verified with PostgreSQL 16.16 and pgvector 0.8.7 in disposable Testcontainers. Seven new schema cases passed, including upgrade from populated 014 with unchanged checksums, concurrent revision checks, approval rollback, graph validation and protected baseline. The full schema task passed 36 tests and all 78 checked SQL assertions.

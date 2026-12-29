# Real-time analytics expertise

**Final university package:** [examiner README](analytics/submission/README.md) · [academic report](analytics/submission/REAL_TIME_ANALYTICS_REPORT.md) · [PDF](analytics/submission/REAL_TIME_ANALYTICS_REPORT.pdf) · [criterion evidence index](analytics/submission/EVIDENCE_INDEX.md). The matrix and report supersede outdated implementation-status statements below.

Project owners and members can see operational success, duration and usage alongside effective human review outcomes for the selected period. Keeping the review and operation metrics together lets users inspect generated-work quality without attributing mixed token usage to a single model or estimating time that was never measured.

| Claimed criterion | Where implemented | How to verify |
| --- | --- | --- |
| Real events from application actions | Migration 025 triggers on terminal AI operations and backlog review history inserts | Submit and settle a decomposition, approve its backlog and then edit its structure |
| Durable processing and filtering | PostgreSQL journal, one event per projection transaction, nullable typed facts | Stop the processor, commit a review, restart it and query the historical window |
| Aggregation and current state API | AnalyticsReadModel and GET project analytics | Compare terminal counts, ratios, duration and token samples with the measured test fixtures |
| Live backend delivery | Authenticated SSE snapshots and updates | Use the real HTTP subscriptions in AnalyticsIntegrationTests |
| Recovery and authorization | Full-snapshot reset, bearer JWT, per-user/global limits and repeated membership check | Reconnect with the old cursor, remove a member and retry the connection |
| Browser charts and deployment | [React analytics page](../../frontend/src/pages/ProjectAnalyticsPage.tsx), [authenticated SSE client](../../frontend/src/features/projects/model/projectAnalytics.ts) | Fixture replacement/loss tests and production Caddy connection passed; live provider-driven browser update and public access remain pending |

## Component view

```mermaid
flowchart LR
  A[AI worker and backlog Owner review] --> B[PostgreSQL transactional triggers]
  B --> C[Durable typed event journal]
  C --> D[Bounded projectors]
  C -. commit notification .-> D
  D --> E[Typed facts and project revision]
  E --> F[Repeatable-read analytics API]
  E -. revision notification .-> G[SSE subscription]
  F --> G
  G --> H[Authenticated client]
  H --> I[React analytics cards and UTC daily chart]
```

```mermaid
sequenceDiagram
    participant App
    participant PG as PostgreSQL
    participant Worker as Analytics projector
    participant Client as SSE client
    Client->>PG: Authorized snapshot via REST
    Client->>Worker: Subscribe with selected window
    App->>PG: Commit terminal status or review plus journal entry
    PG-->>Worker: Wake-up notification
    Worker->>PG: Claim pending event and update facts/revision atomically
    PG-->>Worker: Projection commit notification
    Worker-->>Client: Full aggregate snapshot for the selected window
    Client->>Worker: Reconnect with last project revision
    Worker-->>Client: Full reset snapshot
```

## Ingestion, integrity and measurements

Migration 025 captures `operation_completed`, `operation_failed`, `review_recorded` and `review_invalidated`. Version 1 has a UUID event ID, a project, type, aggregate ID/revision, occurrence instant, and only the typed operation or review facts. Operation facts contain the AI kind, status, duration and reported tokens. Review facts contain outcome, correction count and nullable measured active time. The journal stores no chat IDs, actor information, prompts, technical text, provider secrets or model-level attribution. REST/SSE expose aggregates and never expose journal records. Only terminal AI states count, including failures from exhausted retries and expired leases once the existing lifecycle marks them terminal.

Database triggers write journal entries in the producer's transaction. The migration backfills real terminal operations and latest review history in its DDL transaction, using recorded occurrence time, with an explicit invalidation tombstone where necessary. Stable keys remove duplicate entries. The PostgreSQL worker locks pending rows with `FOR UPDATE SKIP LOCKED`. Each database transaction applies one contribution and advances its checkpoint. Per-project revision is updated in the same commit, and late review events cannot resurrect older outcomes. Allocation order never acts as a high-water cursor. Failed application is retried up to five times with increasing delay. Unsupported schema versions are quarantined. An operator must inspect or repair quarantined events before replay.

LISTEN/NOTIFY wakes the processor and subscriptions, while the journal is the source of durability. The processor reconnects using one dedicated JDBC connection outside the request pool. Startup, timeout and reconnect scans drain any missed events. The SSE subscriber checks its project revision and authorization on a short bounded interval as a recovery path. It gets fresh snapshots on committed updates and coalesces intermediate revisions through a one-slot signal buffer. A slow socket has a separate writer and consumes at most one bounded subscription slot until its writer exits or servlet timeout disconnects it. The Compose backend accepts `TEAMAI_ANALYTICS_STREAM_GLOBAL_LIMIT` and `TEAMAI_ANALYTICS_STREAM_USER_LIMIT` (defaults 100 and 5). Run `TEAMAI_ANALYTICS_PROCESSOR_ENABLED=true` on at least one backend replica for the journal to advance. The server times out streams after two minutes. Configure a non-buffering proxy with bounded socket write and idle timeouts. Reconnect returns a full reset based on committed projection state. This is at-least-once processing with idempotent contributions, not exactly-once transport or replay of every delivered payload.

## Semantics and scope

Operation rows use finish time and effective review rows use review time in `[from,to)`. The operation success denominator is all terminal AI operations. Reviews have one current final outcome per backlog. Invalidation removes it even from a past window and later review is attributed to its own time. Correction counts come from the existing Planning baseline diff, including changed dependency endpoints. An undefined ratio or unmeasured duration remains null. Token sums omit absent samples and mean/median duration use measured samples only. Charts use bounded nonempty UTC day counts, with zero-filled count days on the client. The range is limited to 366 days.

PostgreSQL provides local ACID capture, durable checkpoints, pgvector coexistence and low-latency signaling without a second data store. Project/time indexes bound the aggregation range. Replica instances can run independent listeners and claim pending events safely. For larger traffic, measure query cost and journal retention, then consider project-based partitioning, coalesced shared snapshots or an external broker with the journal as its durable publication boundary. Current revision rows serialize updates per project, not globally. A very large project or expensive ranges can need tuning.

NFR-PER-005 keeps a five-second freshness target. Delivery timing is bounded under the observed pilot rather than guaranteed across arbitrary networks, loads or outages. See the [actual verification and measurement report](../testing/REAL_TIME_ANALYTICS_E2E_REPORT.md) for environments and sample sizes, and the [frontend handoff](../frontend/REAL_TIME_ANALYTICS_HANDOFF.md) for the transfer contract. The frontend now implements the authenticated stream, snapshot replacement, watchdog, reconnect/reset, scoped UTC range persistence and dashboard. [Frontend fixture/production transport evidence](frontend/MVP_ACCEPTANCE_REPORT.md) is separate from pending live two-browser update acceptance.

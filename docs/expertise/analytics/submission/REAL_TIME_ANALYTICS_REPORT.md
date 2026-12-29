# Real-time Analytics — Final University Report

**Team AI Orchestrator · 4 December 2026 · Reviewed application revision `9fd7a0208a1e48b89d443b4636c8176e53f48733`**

This report evaluates implemented analytics against the university criteria. The [examiner README](README.md) and [criterion index](EVIDENCE_INDEX.md) provide direct source links, verification steps and existing evidence. The target grade is at least 7/10; the university determines the result.

## Purpose and technology

Owners and members see AI operation outcomes, measured duration and token usage beside effective final backlog reviews. The system uses PostgreSQL 16 transactional triggers and a durable journal, a separate Spring Boot analytics processor/read model, authenticated REST and SSE, and a React/TypeScript dashboard. PostgreSQL was already the transactional system of record. Capturing events in the producer transaction avoids a second broker for the evaluated workload. SSE transfers full JSON snapshots over HTTP, fitting a server-to-browser update path without requiring client commands over the stream. The [implementation entry](https://github.com/OOO-Vector/Diplom/blob/9fd7a0208a1e48b89d443b4636c8176e53f48733/docs/expertise/REAL_TIME_ANALYTICS.md) describes the design. No Kafka, RabbitMQ or Redis is part of this submission.

## Architecture

```mermaid
flowchart LR
  A[AI operation settles / Owner reviews backlog] --> B[PostgreSQL trigger in producer transaction]
  B --> C[Durable typed analytics_events journal]
  C --> D[Separate bounded AnalyticsProcessor]
  D --> E[Operation/review facts + project revision]
  E --> F[AnalyticsReadModel]
  F --> G[Authorized REST snapshot / SSE full update]
  G --> H[React analytics client and dashboard]
  C -. notification plus recovery scans .-> D
  E -. revision notification .-> G
```

```mermaid
sequenceDiagram
  participant P as Producer
  participant DB as PostgreSQL
  participant W as Analytics processor
  participant S as SSE server
  participant UI as Authorized browser
  UI->>S: GET snapshot and authenticated SSE, UTC window
  P->>DB: Commit terminal operation or review
  DB->>DB: Trigger inserts typed journal event atomically
  DB-->>W: NOTIFY wakeup; journal remains durable
  W->>DB: Claim pending event, write fact/checkpoint/revision
  DB-->>S: Projection revision notification
  S-->>UI: Full ProjectAnalytics update JSON
  UI->>UI: Replace cards and UTC day table, no reload
  UI->>S: Reconnect with Last-Event-ID after loss
  S-->>UI: Full reset snapshot at current revision
```

## Event path and format

[migration](https://github.com/OOO-Vector/Diplom/blob/9fd7a0208a1e48b89d443b4636c8176e53f48733/backend/src/main/resources/db/changelog/changes/025-analytics-journal.sql) defines `operation_completed`, `operation_failed`, `review_recorded` and `review_invalidated`. An event contains a UUID, project, type, aggregate ID/revision, occurrence instant and typed operation/review facts. Operation fields include kind, terminal status, duration and reported tokens. Review fields include effective outcome, correction count and nullable measured active time. The schema excludes prompts, chat IDs, actor identity and provider secrets. The unique `(stream, aggregate_id, aggregate_revision)` key prevents duplicate journal entries. Triggers insert in the producer transaction, so the journal cannot record a rolled-back operation.

[processor](https://github.com/OOO-Vector/Diplom/blob/9fd7a0208a1e48b89d443b4636c8176e53f48733/backend/src/main/java/com/teamai/orchestrator/analytics/AnalyticsProcessor.java) claims pending events with `FOR UPDATE SKIP LOCKED`, applies one contribution and advances its checkpoint/project revision in one transaction. Notifications reduce wait time; startup, timeout and reconnect scans recover missed signals. Unsupported schema versions are quarantined. Failed application is retried up to five times with increasing delay; repair/replay after quarantine remains an operator task. This is at-least-once processing with idempotent contributions, not a guarantee of exactly-once SSE delivery.

The [contract](https://github.com/OOO-Vector/Diplom/blob/9fd7a0208a1e48b89d443b4636c8176e53f48733/docs/api/openapi.yaml) documents `GET /api/v1/projects/{projectId}/analytics` and `/analytics/events`. REST returns a full `ProjectAnalytics` JSON snapshot. SSE frames `snapshot`, `update` and `reset` carry the same complete shape, with ID `projectId:revision`; idle connections receive heartbeat comments. A reconnect with a valid old cursor receives a **full reset**, so invalidated historical reviews disappear correctly. There is no raw event feed to the browser. The [frontend handoff](https://github.com/OOO-Vector/Diplom/blob/9fd7a0208a1e48b89d443b4636c8176e53f48733/docs/frontend/REAL_TIME_ANALYTICS_HANDOFF.md) contains a sanitized sample frame and field-level contract; its initial implementation-status sentence is superseded by this report.

## Aggregation and current state

[read](https://github.com/OOO-Vector/Diplom/blob/9fd7a0208a1e48b89d443b4636c8176e53f48733/backend/src/main/java/com/teamai/orchestrator/analytics/AnalyticsReadModel.java) filters by authorized project and half-open UTC `[from,to)` window (at most 366 days). Operation facts use finish time; effective review facts use review time. Success rate divides completed operations by all terminal AI operations. The final review denominator counts one effective final outcome per backlog. Invalidation removes the old outcome even from a past window; a later review is attributed to its own time. Per-type breakdowns and UTC daily counts derive from typed facts. Missing duration/token samples do not become zero: `value:null`, measuredCount and missingCount preserve measurement quality. Means/medians use measured samples only. Undefined ratios remain null. The [page](https://github.com/OOO-Vector/Diplom/blob/9fd7a0208a1e48b89d443b4636c8176e53f48733/frontend/src/pages/ProjectAnalyticsPage.tsx) renders null as N/A and shows measured/missing counts, while the daily table displays completed/failed and accepted/modified/rejected counts.

## Frontend integration and transport

[client](https://github.com/OOO-Vector/Diplom/blob/9fd7a0208a1e48b89d443b4636c8176e53f48733/frontend/src/features/projects/model/projectAnalytics.ts) requests the initial authenticated REST snapshot, opens authenticated fetch-based SSE through [auth](https://github.com/OOO-Vector/Diplom/blob/9fd7a0208a1e48b89d443b4636c8176e53f48733/frontend/src/features/account/authSession.ts), validates incoming JSON and replaces the whole view on `snapshot`, `update` or `reset`. It rejects foreign project IDs and older non-reset revisions. A six-second no-bytes watchdog aborts a stalled connection; the page shows a visible connection-lost/stale-snapshot message. Reconnection uses bounded exponential backoff and `Last-Event-ID`; HTTP 400 with a stale cursor clears it and fetches a fresh snapshot. Auth or project failures clear the view and show unavailability. Changing project/range aborts the prior stream.

[range](https://github.com/OOO-Vector/Diplom/blob/9fd7a0208a1e48b89d443b4636c8176e53f48733/frontend/src/features/projects/model/useAnalyticsRange.ts) persists the selected date range under a user-and-project-scoped browser key, with the URL as fallback. [range rules](https://github.com/OOO-Vector/Diplom/blob/9fd7a0208a1e48b89d443b4636c8176e53f48733/frontend/src/features/projects/model/analyticsRange.ts) validates UTC days and a maximum 366-day selection. The dashboard renders operation totals, success rate, duration and token measurements, a per-operation-type breakdown, final review outcomes/corrections/active review time, and a UTC daily activity table with accessible meter values. The client fills missing day-count rows for display and never invents missing measurements.

[frontend test](https://github.com/OOO-Vector/Diplom/blob/9fd7a0208a1e48b89d443b4636c8176e53f48733/frontend/tests/router.test.tsx) uses fixture SSE to verify view replacement and visible lost-connection state; [range test](https://github.com/OOO-Vector/Diplom/blob/9fd7a0208a1e48b89d443b4636c8176e53f48733/frontend/src/features/projects/model/analyticsRange.test.ts) covers selection rules. The recorded production Caddy Playwright run showed an authenticated SSE connection in a second tab, reconnection after reload and sign-out propagation after logout. [Screenshot and container artifact](https://github.com/OOO-Vector/Diplom/actions/runs/47337822067/artifacts/15844295613); [frontend acceptance](https://github.com/OOO-Vector/Diplom/blob/9fd7a0208a1e48b89d443b4636c8176e53f48733/docs/expertise/frontend/MVP_ACCEPTANCE_REPORT.md). These are transport/browser observations. A live production operation updating two browser dashboards without reload, reset after a real disconnect and cross-project isolation in the browser remain pending acceptance.

## Measured latency and evidence quality

The [3 December 2026 backend pilot](https://github.com/OOO-Vector/Diplom/blob/9fd7a0208a1e48b89d443b4636c8176e53f48733/docs/testing/REAL_TIME_ANALYTICS_E2E_REPORT.md) ran Spring Boot/Tomcat on a random HTTP port and disposable PostgreSQL 16 plus pgvector. It had **20 authenticated simultaneous SSE clients**, ten per each of two projects, and **two distinct terminal operation events**. The decomposition provider was controlled, including one successful result and one rejected result. The application used real authenticated routes, committed records, the durable processor and real HTTP SSE sockets. It did not use paid AI or measure production model latency.

| Interval | Samples | p95 | Maximum |
| --- | ---: | ---: | ---: |
| Domain commit to projection commit | 2 independent events | 14 ms | 14 ms |
| Projection commit to client receipt | 20 fanout observations | 63 ms | 71 ms |
| Domain commit to client receipt | 20 fanout observations | 77 ms | 85 ms |
| REST snapshot response | 12 | 23 ms | 23 ms |
| Reconnect and full reset | 4 | 39 ms | 39 ms |

Percentiles use nearest rank. Commit times came from PostgreSQL; the HTTP consumer timestamped receipt. Twenty receipt samples do **not** represent twenty independent source events. An earlier contended pilot recorded 284 ms p95 domain-to-client, still below the five-second freshness target. The table uses the isolated-worker repeat. The result supports acceptable delay for this tested workload, not production-scale load, network guarantees or browser rendering latency. The backend pilot also stopped/restarted the processor, recovered a committed review, invalidated a historical review, observed modified re-review, and denied a foreign cursor and revoked member.

## Security and integrity

[controller](https://github.com/OOO-Vector/Diplom/blob/9fd7a0208a1e48b89d443b4636c8176e53f48733/backend/src/main/java/com/teamai/orchestrator/analytics/AnalyticsController.java) and [subscriptions](https://github.com/OOO-Vector/Diplom/blob/9fd7a0208a1e48b89d443b4636c8176e53f48733/backend/src/main/java/com/teamai/orchestrator/analytics/AnalyticsSubscriptions.java) require bearer authentication and project membership. A foreign/missing project is concealed. A malformed, cross-project or future cursor is rejected. Membership is checked again during streaming, including revocation. User/global stream limits default to 5/100, with a two-minute stream lifetime. The journal stores typed operational facts; REST/SSE expose aggregates only. This supports exclusion of personal content from the analytics schema and serving contract, while other application stores remain governed by their own security design.

## Scaling and limitations

The processor is a separate module but shares the backend deployment and PostgreSQL. Multiple instances can claim pending rows safely with `SKIP LOCKED`; project revisions serialize per project. Project/time indexes support bounded range queries. Notifications are advisory, while durable journal scans provide recovery. Large projects, expensive windows and high concurrent stream counts need load measurements and likely query/retention tuning. The current evidence is a 20-client pilot, not sustained production-scale performance. A future broker is a design option only if measured traffic justifies it; it is not implemented.

The application is currently accessed through authorized private IAP; unrestricted external access is pending security approval. The production Caddy test verifies SSE transport, not live provider-driven dashboard updates. Browser rendering latency and live two-browser update acceptance remain unmeasured. CI artifact retention and examiner permissions must be arranged. No new application code, infrastructure or model training was performed for this dossier.

## Verification

For backend reproduction use Java 21 and Docker with disposable PostgreSQL, then run from `backend/`:

```powershell
.\gradlew.bat test --tests '*AnalyticsIntegrationTests' --tests '*AnalyticsContractTests' --console=plain
.\gradlew.bat schemaTest --tests '*AnalyticsSchemaTests' --console=plain
```

For frontend fixture verification run the repository's existing frontend test/build commands, including `router.test.tsx` and `analyticsRange.test.ts`, and review the [frontend quality run](https://github.com/OOO-Vector/Diplom/actions/runs/47337821813). Do not reinterpret a fixture test as a live production operation. See [EVIDENCE_INDEX.md](EVIDENCE_INDEX.md) for all 19 criteria and [SUBMISSION_CHECKLIST.md](SUBMISSION_CHECKLIST.md) for remaining attachments and acceptance steps.

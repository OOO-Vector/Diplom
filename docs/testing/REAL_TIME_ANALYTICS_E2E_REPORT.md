# Real-time analytics backend verification

On 3 December 2026 the backend SSE pilot ran on Windows via PowerShell and Java 21, using random-port Spring Boot/Tomcat and disposable PostgreSQL 16 + pgvector in Docker. A controlled decomposition provider generated a valid draft and an intentional provider rejection for a second project. The operations used authenticated application endpoints, the durable worker, committed PostgreSQL changes and actual HTTP SSE sockets. The provider was a fixture, so the pilot used no OpenAI credits and did not measure production model latency.

## Measured pilot

Twenty authenticated clients subscribed concurrently, ten per project. One client selected an earlier window and received the current project revision with zero in-window operations. The two terminal operations both advanced their own project to revision 1. Subscribers observed only results for their own project.

| Operation | ID | Committed terminal status | Observed project revision |
| --- | --- | --- | ---: |
| Generated decomposition | `e89143a9-7bab-4ffe-b53f-7dcfc9f5591a` | `completed` | 1 |
| Rejected provider result | `96a6acfc-e0ae-45d3-b256-bb3fb58ed878` | `failed` | 1 |

| Interval | Samples | p50, ms | p95, ms | Max, ms |
| --- | ---: | ---: | ---: | ---: |
| Domain commit to projection commit | 2 | 9 | 14 | 14 |
| Projection commit to client receipt | 20 | 58 | 63 | 71 |
| Domain commit to client receipt | 20 | 69 | 77 | 85 |
| Before the first command to client receipt | 20 | 167 | 266 | 266 |
| REST request to full snapshot response | 12 | 18 | 23 | 23 |
| Reconnect and full SSE reset | 4 | 34 | 39 | 39 |

Domain and projection times came from PostgreSQL commit timestamps for the terminal operation row and the journal checkpoint row. Receipt was timestamped by the HTTP stream consumer on the Windows host. Percentiles use nearest rank. The two commit samples are distinct events; the twenty receipt samples are fanout observations, not twenty independent jobs. The first pilot run with background test contention had commit-to-receipt p95 284 ms and max 292 ms. The table shows the isolated-worker repeat. Both met the five-second freshness target for this workload.

Sanitized subset of the captured revision-3 SSE update, received at `2026-12-03T20:30:36.499577500Z`:

```json
{"from":"2026-12-03T20:30:23.560228200Z","to":"2026-12-03T20:30:36.138532Z",
 "asOf":"2026-12-03T20:30:36.426180Z","revision":3,
 "operationTotals":{"denominator":1,"completed":1,"failed":0,"successRate":1.0,
 "inputTokens":{"value":21,"measuredCount":1,"missingCount":0},
 "outputTokens":{"value":8,"measuredCount":1,"missingCount":0}},
 "finalReviews":{"denominator":0,"accepted":{"count":0,"ratio":null}}}
```

The backend pilot stopped the processor around backlog approval and recovered a review committed while the processor was unavailable. The historical window counted one effective accepted review at revision 2. A structural edit removed it at revision 3. Revision 4 counted the modified re-review with one correction in the new window. Repeating approval did not advance the revision. Reconnecting with an old cursor produced a full reset that matched the REST snapshot. A foreign cursor and revoked member were denied. The application returned only aggregate snapshots.

## Reproduction

Run from `backend/` with Docker and Java 21. PowerShell example:

```powershell
.\gradlew.bat test --tests '*AnalyticsIntegrationTests' --tests '*AnalyticsContractTests' --console=plain
.\gradlew.bat schemaTest --tests '*AnalyticsSchemaTests' --console=plain
```

Testcontainers creates the disposable database, enables `track_commit_timestamp` for the pilot and removes its environment after execution. The tests use random application ports and real HTTP bearer authentication. JUnit output contains the operation IDs, latency samples grouped by interval and a sanitized historical update payload. Test application jobs are dispatched under fixture control. The production analytics listener receives committed notifications and can recover missed notifications from journal state.

This evidence covers backend delivery and persistence. Browser visualization, buffering behavior through an external reverse proxy, and longer-running or higher-volume production load require separate deployment verification. No normal application volume was used.

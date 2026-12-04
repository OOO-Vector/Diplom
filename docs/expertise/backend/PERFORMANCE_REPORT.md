# Performance evidence and limits

## Executed backend HTTP pilot

The isolated Compose run on `34867cd764ef95228c90d7939083a60004fbea4d` registered five independent users using the real CSRF and authentication API. Each user created a private project in PostgreSQL 16 plus pgvector. Five concurrent clients then requested their account, project list and analytics snapshot for 30 rounds. Login and project setup took place before the measured interval. The test recorded 450 HTTP requests in 2.08 seconds at 216.11 requests/second, with zero HTTP or client errors. This was a short loopback read workload without paid providers. [Runner and configuration](https://github.com/OOO-Vector/Diplom/actions/runs/47235439659) · [Measured JSON and pool samples](https://github.com/OOO-Vector/Diplom/actions/runs/47235439659/artifacts/15787863358)

| HTTP route | Samples | p50 ms | p95 ms | Max ms |
| --- | ---: | ---: | ---: | ---: |
| `GET /api/v1/users/me` | 150 | 15.47 | 27.08 | 40.96 |
| `GET /api/v1/projects` | 150 | 22.80 | 44.03 | 70.20 |
| `GET /api/v1/projects/{id}/analytics` | 150 | 25.51 | 49.40 | 68.86 |

The 10-second Prometheus scrape recorded maxima of 0 active, 10 idle and 0 pending Hikari connections in the two-minute window. The 2.08-second burst can fall between scrapes, so these samples do not establish peak connection usage. The script runs after Compose readiness and monitoring checks. Use only a newly initialized disposable project because the auth API permits five registrations per IP per window. [Reproduction](../../../observability/smoke.ps1) · [Workload](../../../observability/performance.py)

## Existing SSE and worker measurements

The accepted [Analytics pilot](../../testing/REAL_TIME_ANALYTICS_E2E_REPORT.md) exercised the real Spring Boot HTTP/SSE API, PostgreSQL and controlled operation handlers. Its isolated-worker repeat recorded 20 fanout observations from two domain events, 12 REST snapshots and four reconnects. Identity checks and revocation were exercised independently.

| Measured interval | Samples | p50 ms | p95 ms | Max ms |
| --- | ---: | ---: | ---: | ---: |
| Domain commit to SSE receipt | 20 | 69 | 77 | 85 |
| REST snapshot | 12 | 18 | 23 | 23 |
| SSE reconnect and reset | 4 | 34 | 39 | 39 |

The [Assistant controlled concurrency evidence](../assistant/PERFORMANCE_REPORT.md) observed ten authorized users and ten separate completed replies with no failed/limited requests. That test used fixture LLM outputs and real PostgreSQL. [Frozen ML performance](../ml/ML_REPORT.md#8-performance) measures local prepared-feature inference and separately reports NLI and earlier provider-connected workflows.

These results demonstrate specific correctness, latency and fanout profiles. The 20 SSE receipts are not 20 independently authenticated active users. A mixed 20-user production-style trial, sustained throughput, full provider-inclusive latency distribution and database pool usage under that load remain unmeasured. Use the same quality profile for regression and capture concurrency, errors, request and operation durations and pool pressure from the optional instrumentation when conducting the larger trial.

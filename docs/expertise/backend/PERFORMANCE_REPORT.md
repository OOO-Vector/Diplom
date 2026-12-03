# Performance evidence and limits

The accepted [Analytics pilot](../../testing/REAL_TIME_ANALYTICS_E2E_REPORT.md) exercised the real Spring Boot HTTP/SSE API, PostgreSQL and controlled operation handlers. Its isolated-worker repeat recorded 20 fanout observations from two domain events, 12 REST snapshots and four reconnects. Identity checks and revocation were exercised independently.

| Measured interval | Samples | p50 ms | p95 ms | Max ms |
| --- | ---: | ---: | ---: | ---: |
| Domain commit to SSE receipt | 20 | 69 | 77 | 85 |
| REST snapshot | 12 | 18 | 23 | 23 |
| SSE reconnect and reset | 4 | 34 | 39 | 39 |

The [Assistant controlled concurrency evidence](../assistant/PERFORMANCE_REPORT.md) observed ten authorized users and ten separate completed replies with no failed/limited requests. That test used fixture LLM outputs and real PostgreSQL. [Frozen ML performance](../ml/ML_REPORT.md#8-performance) measures local prepared-feature inference and separately reports NLI and earlier provider-connected workflows.

These results demonstrate specific correctness, latency and fanout profiles. The 20 SSE receipts are not 20 independently authenticated active users. A mixed 20-user production-style trial, sustained throughput, full provider-inclusive latency distribution and database pool usage under that load remain unmeasured. Use the same quality profile for regression and capture concurrency, errors, request and operation durations and pool pressure from the optional instrumentation when conducting the larger trial.

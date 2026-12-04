# Observability profile

[Compose overlay](../../../compose.observability.yaml) · [Rules and test](../../../observability/prometheus/alerts.yml) · [Dashboards](../../../observability/grafana/dashboards) · [Runtime smoke](../../../observability/smoke.ps1)

The default deployment needs no monitoring service. The overlay activates a dedicated backend management port and scrape credential. Only the exact Prometheus endpoint is authorized. The optional profile contains Prometheus, Grafana, Loki, Alloy, Tempo and Alertmanager. Grafana listens on loopback with authentication. Internal collectors and backends have no host port. Alloy tails only mounted application log files and has no Docker socket. Use a uniquely named writable telemetry directory owned by the backend/ML runtime user. Pass scrape and Grafana credentials from a protected environment and a private scrape credential file. The Compose overlay must be selected explicitly.

| Signal | Actual instrumentation and boundary |
| --- | --- |
| Java requests | Boot/Micrometer HTTP duration and count, JVM/process metrics and Hikari pool gauges. Console logs have Logstash JSON with generated correlation IDs, no headers, URLs or content. API Problem Details share the server correlation ID. |
| Operations | Submission is counted after commit. Fenced handler settlement reports per-type duration, outcomes and available token subtotals. A queue gauge counts unfinished records. These measures exclude lost leases and separate recovery-only paths. Operation IDs are log/trace fields, not metric labels. |
| Analytics | Bounded projection outcome timing and active SSE gauge. Backlog age and journal lag gauges are pending least-privilege aggregate access. Product analytics remains distinct. |
| Private ML | Prometheus histogram for completed HTTP attempts with fixed status labels and actual model readiness. An HTTP response time includes its validation and inference scope. Access logs remain disabled. |
| Central logs | Java and ML optional rotated files feed Alloy and Loki, with fixed service routing. Use LogQL `{service="backend"} |= "operation_settled"` and `{service="ml"} |= "ml_prediction"`. Use a generated correlation ID to find related Java request and Problem Details events. |
| Tracing | Spring Boot OpenTelemetry exports HTTP and separate asynchronous operation observations to Tempo when enabled. Join a submission and worker observation by durable operation ID. The private Python model and JDK external client do not currently export linked spans. |
| Alerts | Six bounded rules detect unavailable targets, sustained error/failure rates, pool pressure and unavailable analytics storage. Alertmanager is local-only without external notification endpoints. |

Prometheus storage is bounded by seven days/512 MB, Loki and Tempo by 72 hours and Alertmanager by 24 hours. Backend and ML log files rotate locally. The trace sampling default is 10% and the disposable smoke uses 100%. The overlay sets memory limits for monitoring services; allocate at least 5 GiB to Docker for the full backend, database, pinned ML and monitoring setup and measure actual headroom before changing limits.

## Reproduction

Build the Java jar and the reviewed ML runtime `docker build --target runtime -t team-ai-ml:exp15 ml`. Prepare the pinned NLI cache. Run `pwsh -NoProfile -File observability/smoke.ps1 -Project backend-expertise-observe`. The script starts its own Compose project and stops its services after verification while preserving volumes. It performs real backend, Prometheus, Grafana, Loki, Tempo and archived-pair ML checks with paid providers disabled. [Observed results](SUBMISSION_CHECKLIST.md)

Configuration references [Spring Boot Actuator metrics](https://docs.spring.io/spring-boot/reference/actuator/metrics.html), [Spring Boot tracing](https://docs.spring.io/spring-boot/reference/actuator/tracing.html), [Grafana provisioning](https://grafana.com/docs/grafana/latest/administration/provisioning/) and [Loki container deployment](https://grafana.com/docs/loki/latest/setup/install/docker/).

## Executed Compose smoke

The Ubuntu 24.04 disposable Compose run on `75d1adf1348aa7d5a25961bbee23fb2ef7d9a81d` confirmed two healthy Prometheus targets, five provisioned Grafana dashboards, and actual pinned NLI plus frozen ONNX inference. The archived challenge pair returned HTTP 200 and classification `conflict`, and the ML histogram recorded the prediction. Loki contained the prediction and the Java HTTP 401 request event. The request correlation ID `71a29f73-a816-4211-8a59-81195f12562f` located the backend event, which contained trace ID `89129ce42ff636a97ca7cab88344874c`. Tempo returned that exact trace. The configuration job passed Compose validation, `promtool` rule validation and firing-window tests, `amtool` syntax validation and Alloy validation. [Actions run](https://github.com/OOO-Vector/Diplom/actions/runs/47220715007) · [Sanitized smoke result](https://github.com/OOO-Vector/Diplom/actions/runs/47220715007/artifacts/15780773216)

The expanded Compose run on `34867cd764ef95228c90d7939083a60004fbea4d` repeated those checks. The Java and ML targets became healthy in 57.93 seconds from the start of Compose (including image/container startup on the runner). The smoke then stopped only its own disposable backend. Prometheus raised `BackendUnavailable` and the script confirmed that Alertmanager exposed it as active. No external notification receiver was configured. [Actions run](https://github.com/OOO-Vector/Diplom/actions/runs/47235439659) · [Sanitized results](https://github.com/OOO-Vector/Diplom/actions/runs/47235439659/artifacts/15787863358)

## Final acceptance correction

At c530b01ffd15b743508ca8c65deccc9e0d5dae96, the structured Logstash encoder regression proved the correlation field appears once for both console and file encoders, including when the request ID is already in MDC. Isolated Observability finished in 5m 09s and verified a correlated request event in Loki, its matching trace in Tempo, both scrape targets, five dashboards and the controlled outage alert.

The production container workflow finished in 9m 13s. It verified Tempo configuration (1 GiB RAM, 1 GiB combined memory and swap, unless-stopped), restarted Tempo and recovered readiness. The monitored startup snapshot used about 1,560 MiB across all services. Tempo used 25.12 MiB and Grafana used 296.6 MiB against its 512 MiB limit. The core-only snapshot used about 1,057 MiB. These are isolated samples, not peak memory or evidence against future OOM under production traffic. [Loki and Tempo smoke evidence](https://github.com/OOO-Vector/Diplom/actions/runs/47337822047/artifacts/15843060727) · [Restart, resource and container evidence](https://github.com/OOO-Vector/Diplom/actions/runs/47337822067/artifacts/15844295613)

# Grafana slim distribution proposal

**Proposal for explicit approval.** The current image continues to include every vendor plugin. This document does not approve any omission or public release.

The operator approved a separate, isolated CI experiment. The [qualification report](GRAFANA_SLIM_QUALIFICATION.md) records its scope and implementation. The full vendor version below remains the comparison baseline.

## Measured inventory

The [next exact-image scan](FINAL_125_HIGH_FINDINGS.md) confirmed that the server rebuild cleared all eight server High. The same 122 plugin High remain, with the per-plugin counts below unchanged.

Checked all 13 hashes in [artifact 17229950420](https://github.com/OOO-Vector/Diplom/actions/runs/50302719137/artifacts/17229950420). The exact Grafana image config is `sha256:1eda08ef635e86edf9c345e5092e07ff7648f790db8921881e99e32872fd6ce4`. Its scan finds **0 Critical and 130 High**. Of these, 122 are in 15 vendor backend plugin executables, eight are in the server, and none of the High remain in the patched Alpine package set. The matched CycloneDX SBOM reports 2,000 components. The checked-in machine inventory contains the executable SHA-256, source revision, exact embedded Go dependencies, CGO setting, plugin ID, version, Grafana compatibility range and vendor signature-manifest SHA-256 for each executable. Plugin metadata and manifests were read from the SHA-256-verified OCI layer and cross-checked against the candidate rootfs evidence. [Machine inventory](evidence/grafana-backend-plugins-50302719137.json)

| Plugin ID | Purpose and runtime dependency | Critical / High | Project references and disposition |
| --- | --- | ---: | --- |
| `cloudwatch` | AWS CloudWatch API and applicable AWS credentials | 0 / 8 | No configured datasource, dashboard or rule uses it. Eligible only under an approved slim package selection. |
| `elasticsearch` | Elasticsearch HTTP endpoint | 0 / 8 | No configured reference. Eligible under the same condition. |
| `grafana-azure-monitor-datasource` | Azure Monitor APIs and applicable Azure credentials | 0 / 8 | No configured reference. Eligible under the same condition. |
| `grafana-postgresql-datasource` | PostgreSQL SQL/TLS connection | 0 / 8 | No Grafana datasource refers to PostgreSQL. The application's PostgreSQL database and datasource permissions stay in place. Eligible under the same condition. |
| `grafana-pyroscope-datasource` | Pyroscope profiling endpoint | 0 / 8 | No configured reference. Eligible under the same condition. |
| `influxdb` | InfluxDB query endpoint | 0 / 8 | No configured reference. Eligible under the same condition. |
| `jaeger` | Jaeger query API | 0 / 8 | No configured reference. Trace queries use Tempo. Eligible under the same condition. |
| `loki` | Loki HTTP API at `loki:3100` | 0 / 8 | Required by `teamai-loki` and the correlated log query and recovery smoke test. Keep. |
| `mssql` | SQL Server connection | 0 / 8 | No configured reference. Eligible under the same condition. |
| `mysql` | MySQL connection | 0 / 8 | No configured reference. Eligible under the same condition. |
| `opentsdb` | OpenTSDB HTTP API | 0 / 8 | No configured reference. Eligible under the same condition. |
| `prometheus` | Prometheus query API at `prometheus:9090` | 0 / 8 | Required by `teamai-prometheus` and all five dashboards. The Prometheus service separately evaluates checked-in rules and sends alerts to Alertmanager. Keep both. |
| `stackdriver` | Google Cloud Monitoring APIs and applicable GCP credentials | 0 / 8 | No Grafana datasource uses it. VM hosting on GCP does not require the plugin. Eligible under the same condition. |
| `tempo` | Tempo query API at `tempo:3200` and the embedded Tempo Go module | 0 / 10 | Required by `teamai-tempo`, trace correlation and recovery. Keep. |
| `zipkin` | Zipkin trace-query API | 0 / 8 | No configured reference. Eligible under the same condition. |

The provisioned `teamai-alertmanager` datasource is required and has no separate Go executable in this inventory. Keep its registration, Alertmanager API access and alert delivery. Canvas is a separately bundled frontend panel with no Go executable in scope. All 15 observed backend executables report CGO disabled. Runtime contracts include the Grafana plugin protocol, the provider endpoints above and the exact embedded modules in the machine inventory. [Provisioned datasources](../../../observability/grafana/provisioning/datasources/datasources.yml) · [Dashboards](../../../observability/grafana/dashboards) · [Alert rules](../../../observability/prometheus/alerts.yml)

## Proposal and approval boundary

- **Approach A preserves all capabilities.** The qualification-only server rebuild uses signed Grafana 13.4.0 source, Go 1.27.5, x/net v0.64.0 and Grafana's Go build target. It keeps existing assets, UID and byte-identical vendor plugin packages. Verify the actual server dependencies and runtime before accepting it. The checked vendor packages for Prometheus, Loki and Tempo still contain affected Go versions. Obtain compatible Grafana-signed security builds for every retained plugin. Recompiling and replacing someone else's signed executable in place invalidates its matching manifest.
- **Approach B is a separate, optional release scope.** The upstream Dockerfile supports a slim variant. Its official `13.4.0-slim` Linux/amd64 digest is `sha256:9003ef9a2adfe01f4a126ab9ab798610484d60f5714d567a6fd913bdff824add`. If approved, qualify a slim image with intact, pinned and vendor-signed Prometheus, Loki and Tempo packages and verify Alertmanager's frontend registration. Audit the exact automatically installed plugin set and enforce startup without network downloads or automatic updates in the isolated acceptance environment. Investigate vendored frontend assets such as Canvas separately before changing any UI capabilities. `disable_plugins` alone leaves binaries in the image and does not resolve image findings. [Upstream Dockerfile](https://github.com/grafana/grafana/blob/v13.4.0/Dockerfile) · [Plugin signatures](https://grafana.com/docs/grafana/latest/administration/plugin-management/plugin-sign/) · [Grafana configuration](https://grafana.com/docs/grafana/latest/setup-grafana/configure-grafana/)
- A smaller inventory would remove the code for 12 unreferenced datasource plugins from the approved product scope. It would also remove the ability to configure those datasources. The 96 High records attached to those packages would cease to apply to that different image only after the new inventory and full scan confirm their absence. The 26 High in the three required plugin binaries would remain until patched. Preserve the scanner gate and verify all dashboards, every datasource, alerting, telemetry, offline startup, signature enforcement and recovery before any decision.

Approval covers the isolated pilot only. Any change to production distribution requires a separate release decision.

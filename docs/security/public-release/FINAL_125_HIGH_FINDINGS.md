# Final 125 High findings

**Public Release Gate remains NO-GO. `deployment_authorized=false`.**

## Verified component results

Verified all 45 SHA-256 entries across the three artifacts from run [50305185665](https://github.com/OOO-Vector/Diplom/actions/runs/50305185665). Independently revalidated each raw Trivy report and CycloneDX SBOM against the CI image identity and layer DiffIDs. [Exact image IDs, packages, fixed versions and target-level matrix](evidence/observability-50305185665.json)

| Candidate | Critical / High | Evidence |
| --- | ---: | --- |
| Tempo `4ab5234bd628…` | 0 / 1 | Trace ingestion, query and recovery after container recreation passed. The one High is CVE-2026-28377 in `tempo`, package `github.com/grafana/tempo`, pseudo-version `v0.0.0-20261210095244-81b03def2c89+dirty`, scanner fixed version `2.10.3`. [Artifact 17230618954](https://github.com/OOO-Vector/Diplom/actions/runs/50305185665/artifacts/17230618954) |
| Prometheus `50ddd34ef417…` | 0 / 2 | Upstream oversized-decoded-input rejection regression passed. The two High are CVE-2026-42154 in `bin/prometheus` and `bin/promtool`, package `github.com/prometheus/prometheus`, pseudo-version `v0.0.0-20261209142515-8d4afb1da024+dirty`, scanner fixed versions `0.311.3` and `0.305.2`. [Artifact 17230703300](https://github.com/OOO-Vector/Diplom/actions/runs/50305185665/artifacts/17230703300) |
| Grafana `f3b85062ba81…` | 0 / 122 | The rebuilt server, admin authentication, datasource registration and plugin integrity checks passed. All eight server High and all ten OS High have cleared. Every remaining High belongs to one of the 15 vendor plugin binaries. [Artifact 17231581219](https://github.com/OOO-Vector/Diplom/actions/runs/50305185665/artifacts/17231581219) |

## Tempo and Prometheus attribution

Tempo's exact pinned release source contains the signed 2.10 branch backport `4aeafc237b8d9a8d62e45735131e8a89eb741a00`. It marks the S3 SSE-C key as a secret. The Go module remains `github.com/grafana/tempo` with a root `go.mod`. Go's module major-version rules prevent using the repository's `v2.10.11` product tag as a canonical v2 Go module version for that path. The Go module proxy rejects both `v2.10.11` and `v2.10.11+incompatible` for it. Fetch the authentic product tag and let Go report its native metadata. Retain the proven dependency graph byte-for-byte using the verified `go.mod` and `go.sum` SHA-256 values. Add the signed upstream redaction test `TestSSEConfigEncryptionKeyRedacted` to the independent preflight. There is no additional application patch to apply for this CVE to the pinned source. A source-aware scanner mapping or a supported vendor release with compatible module identity is required if the raw row persists. [Upstream backport](https://github.com/grafana/tempo/commit/4aeafc237b8d9a8d62e45735131e8a89eb741a00) · [Tempo advisory](https://grafana.com/security/security-advisories/cve-2026-28377) · [Go major version rules](https://go.dev/ref/mod#major-version-suffixes)

Prometheus publishes a real Go module tag `v0.313.7` for the already-pinned and patched source commit. The previous shallow checkout fetched only the commit and gave Go no tag for native attribution. Fetch the original signed annotated tag object `6b702f6ca0ac44be28d168ead449b78bc6f0b9ef`, check it peels to the same pinned revision, then leave ordinary VCS stamping on. The binaries must report the native `v0.313.7+dirty` version and matching commit. The suffix reflects the real dependency and UI build changes. Preserve scans even on a failed metadata or test check. Both raw rows remain blocking until a fresh scan proves their absence. If Trivy still flags a supported native version, the exact captured binaries, module tag, regression and raw records identify the external scanner-data blocker. [Signed Go module tag](https://api.github.com/repos/prometheus/prometheus/git/tags/6b702f6ca0ac44be28d168ead449b78bc6f0b9ef) · [Prometheus advisory](https://github.com/advisories/GHSA-8rm2-7qqf-34qm)

## Grafana plugin decision

| Required by Team AI | High per plugin |
| --- | ---: |
| `loki` | 8 |
| `prometheus` | 8 |
| `tempo` | 10 |
| **Required subtotal** | **26** |

| No reference in current datasource provisioning, dashboards or alert rules | High per plugin |
| --- | ---: |
| `cloudwatch` | 8 |
| `elasticsearch` | 8 |
| `grafana-azure-monitor-datasource` | 8 |
| `grafana-postgresql-datasource` | 8 |
| `grafana-pyroscope-datasource` | 8 |
| `influxdb` | 8 |
| `jaeger` | 8 |
| `mssql` | 8 |
| `mysql` | 8 |
| `opentsdb` | 8 |
| `stackdriver` | 8 |
| `zipkin` | 8 |
| **Unreferenced subtotal** | **96** |

There are zero Critical for every plugin. The required Alertmanager datasource has no separate backend executable in this inventory. Keep its registration, rules and alert delivery. An approved and freshly scanned official slim-based distribution with supported signed packages could omit the 12 unreferenced plugins and eliminate the associated 96 rows. The 26 High in the required binaries would remain. The three required plugin executables require a vendor-supported Go 1.27.5 or later build and x/net v0.64.0 or later. Tempo's datasource additionally needs vendor-supported resolution for CVE-2026-21728 and CVE-2026-28377 in its embedded Tempo module. Upstream's currently available signed plugin releases examined for these three retain affected versions. The supported path is authenticated, intact Grafana-signed security builds with matching version and Grafana compatibility ranges, followed by binary inventory, signature, datasource, dashboard, alerting and recovery verification. No package is omitted, patched in place or re-signed in this change. [Slim proposal and exact plugin inventory](GRAFANA_SLIM_PROPOSAL.md) · [Grafana signature verification](https://grafana.com/docs/grafana/latest/administration/plugin-management/plugin-sign/)

The workflow continues to require independent successful component gates before starting the complete ten-image qualification. Registry digest verification remains pending separate authorization to publish candidates.

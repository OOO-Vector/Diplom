# Grafana 13.4.0 security remediation plan

**Release remains NO-GO. `deployment_authorized=false`.** This plan retains the full Grafana image and plugin inventory.

The [first remediation candidate](TEMPO_COMPATIBILITY_AND_GRAFANA_QUALIFICATION.md) upgrades the affected Alpine packages and independently verifies that the Grafana server, all bundled plugin binaries and signature manifests are byte-identical to the vendor base. The server and plugin Go findings remain in scope.

The [verified 15-plugin inventory and slim proposal](GRAFANA_SLIM_PROPOSAL.md) distinguish supported materialization of signed packages from disabling installed code. No plugin omission has been adopted. The next independent candidate rebuilds only the Grafana server with patched Go and x/net, while comparing every bundled file and manifest against the vendor image.

## Verified baseline

The [qualification artifact](https://github.com/OOO-Vector/Diplom/actions/runs/50172010559/artifacts/17172460974) contains the raw Trivy 0.74.0 scan, CycloneDX SBOM and binary build metadata for Grafana configuration ID `sha256:3b3c2137b369800528bd8085ff938dc16c7f7e1966c005bdc67e6cfa09a1ba2f`. The [remaining advisory matrix](evidence/observability-remaining-cves.json) contains every package/target record.

| Location | High | Breakdown |
| --- | ---: | --- |
| Grafana server | 8 | 6 Go stdlib, 2 x/net |
| 15 embedded datasource plugin executables | 122 | 90 Go stdlib, 30 x/net, 2 Tempo-module advisories in the Tempo datasource |
| Alpine packages | 10 | Six BusyBox-family records and four OpenSSL-family records |
| Frontend dependency targets | 0 | No High attributed to a frontend package in this scan. Verify the frontend dependency inventory separately before drawing a wider coverage conclusion. |

Four datasources are provisioned: Prometheus (`teamai-prometheus`), Loki (`teamai-loki`), Tempo (`teamai-tempo`) and Alertmanager (`teamai-alertmanager`). The five dashboards use Prometheus panels. The integration checks also use Loki and Tempo. Prometheus and Loki have eight High each in the plugin binaries and Tempo has ten. Alertmanager has no separate affected executable in the recorded findings; provisioned alerting remains a required capability. The other bundled plugins remain in scope and are retained, even where current dashboards have no reference to them. [Datasource provisioning](../../../observability/grafana/provisioning/datasources/datasources.yml) · [Dashboards](../../../observability/grafana/dashboards)

## Upstream candidates

Grafana OSS 13.4.0 is the latest verified stable server release and the scanned version. Its server uses Go 1.27.4 and x/net v0.63.0. The official Ubuntu variant can change OS exposure but cannot establish that the embedded binaries are fixed. The following independent Grafana plugin releases provide authenticated source pins. Their published source module constraints still select affected `x/net`; the Tempo plugin likewise still selects the flagged Tempo pseudo-version.

| Datasource | Latest verified release | Signed source revision | Source module evidence |
| --- | --- | --- | --- |
| Prometheus | [13.4.0](https://github.com/grafana/grafana-prometheus-datasource/releases/tag/v13.4.0) | `eb7c60464b6c77ab4080f2546509fa3ba756c4ea` | x/net v0.63.0 |
| Loki | [13.2.6](https://github.com/grafana/grafana-loki-datasource/releases/tag/v13.2.6) | `1f717058817bc8f1e959135d08980ed31540fc77` | x/net v0.63.0 |
| Tempo | [13.5.1](https://github.com/grafana/grafana-tempo-datasource/releases/tag/v13.5.1) | `e6c84c7cedd6428655ff365598e7f118255aa443` | x/net v0.62.0, Tempo `v1.5.1-0.20260910130453-bcfe9f230c1d` |

## Implementation order

1. Prefer a vendor release with a verified Go 1.27.5 or later binary and x/net v0.64.0 or later across the server and every bundled plugin, plus compatible Tempo module fixes for CVE-2026-21728 and CVE-2026-28377. Verify the exact downloaded plugin asset digest and Go build info. A newer plugin tag or a newer server tag alone does not close these findings.
2. Patch the Alpine BusyBox and OpenSSL packages in a digest-pinned image with the same supported Alpine branch, verifying installed versions and keeping raw scanner records. This addresses only the ten OS rows.
3. If vendor binaries remain affected, use the signed server commit and its upstream workspace/build pipeline with patched Go and modules. For independent plugins, use their signed source commits and the official frontend build, retaining their IDs, assets, capabilities and compatibility ranges. Preserve plugin-manifest integrity and Grafana's signature enforcement. Use an official vendor rebuild or a supported signing and distribution path. Replacing signed plugin binaries in place invalidates their integrity metadata and is not acceptable. If authorized signing is unavailable, the plugin rebuild path remains blocked.
4. For Tempo's two module findings, verify upstream fix commits against the pseudo-version selected by the datasource and qualify the smallest compatible upstream dependency change. Check trace exploration and correlations before adopting it. A Tempo server image update does not patch the datasource's embedded Go module.
5. Scan the entire resulting image, preserve SBOMs and exact binary checksums, and rerun provisioning, login, dashboards, Prometheus/Loki/Tempo queries, Alertmanager read and delivery, persistence, CSP and the existing full-stack recovery checks. Continue reporting every enabled and bundled plugin in the image. Keep the release blocked until all Critical and High findings and provenance gaps are closed.

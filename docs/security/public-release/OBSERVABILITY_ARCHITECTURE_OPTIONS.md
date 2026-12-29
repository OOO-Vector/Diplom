# Observability remediation options

Review against PR #109 head `6e43c8097d34baa6fcb61d4eba3e1639e9ae91ec`, December 18, 2026. **Public Release Gate remains NO-GO. `deployment_authorized=false`.**

## Required Grafana plugins

| Backend | Shipped version | Latest vendor release examined | Embedded Go / x/net in examined vendor binary | High in shipped image |
| --- | --- | --- | --- | ---: |
| Loki | 13.2.6 | [13.2.6](https://github.com/grafana/grafana-loki-datasource/releases/tag/v13.2.6) | 1.27.3 / v0.63.0 | 8 |
| Prometheus | 13.3.2 | [13.4.0](https://github.com/grafana/grafana-prometheus-datasource/releases/tag/v13.4.0) | 1.27.3 / v0.63.0 | 8 |
| Tempo | 13.5.1 | [13.5.1](https://github.com/grafana/grafana-tempo-datasource/releases/tag/v13.5.1) | 1.27.3 / v0.62.0 | 10 |

No examined compatible release provides Go 1.27.5 or later and x/net v0.64.0 or later. A Tempo plugin candidate also needs verified remediation for CVE-2026-21728 and CVE-2026-28377 in its embedded Tempo module. Keep these records in the gate independently of the standalone Tempo regression. The shipped signed packages passed Grafana runtime signature validation. [Exact image and scan evidence](GRAFANA_SLIM_QUALIFICATION.md)

The official Linux/amd64 release asset identities, as reported by the GitHub Releases API, are:

| Backend | SHA-256 of standalone archive |
| --- | --- |
| Loki 13.2.6 | `16d89034f3635b971ededb78c25e3eeefceccd8421353883dad122e4444f852b` |
| Prometheus 13.4.0 | `c12ac42ee8690f1f268cc810aaf497f90e0646d9a958c7c453d3b0c939324cf9` |
| Tempo 13.5.1 | `ff756a9be1371f1afae5d19b788a96cb7284685677c549f2db4c277995178759` |

Signs of remediation in a future asset must be confirmed by inspecting `go version -m` on its exact executable and by verifying its package signature under Grafana's runtime trust configuration. The runtime signature evidence in this review is for the shipped packages.

Grafana provides signing for plugins owned by a Grafana Cloud organization. The official signing flow requires a `plugins:write` token, a plugin ID owned by that organization, and approved `rootUrls` for private signatures. Public distribution has separate catalog and review requirements. A reproducible fork could be separately named and signed under the project's own namespace after licensing and signing eligibility are confirmed. That would require provisioning and dashboard datasource references to migrate, a pinned build and toolchain, offline signature validation on the target URLs, and ongoing security maintenance for three forks. The vendor packages and their signatures are preserved in the current candidate. No compatible signed replacement was verified. [Grafana signing guide](https://grafana.com/developers/plugin-tools/publish-a-plugin/sign-a-plugin) · [Grafana plugin policy](https://grafana.com/legal/plugins/)

## Architecture comparison

Estimates cover focused engineering and acceptance preparation. Vendor wait time and final registry qualification are additional.

| Option | Security evidence and exposure | Complexity and maintenance | Dashboard and telemetry compatibility | Deployment and recovery |
| --- | --- | --- | --- | --- |
| **A. Keep Grafana Slim** | 26 raw High in Grafana and one in standalone Tempo. The signed plugin path preserves current trust and requires vendor builds or signed project-owned forks with explicit approval. | Lowest ongoing cost with vendor releases. Estimate 0.5–1 person-day for integration and isolated checks once compatible vendor packages exist. Project-owned forks carry recurring build and security work. | Uses the five tested dashboards, four datasources, alerting rules and Grafana admin flow as they are today. No change to product analytics. | Retain provisioning and Grafana volume. Verify packages before enabling downloads, run offline acceptance, and keep the previous candidate for rollback. |
| **B. Build a minimal operator interface** | Replacing Grafana could remove the 26 Grafana records from a future image inventory. Standalone Tempo retains one High. New interface and dependencies require a fresh scan and authorization review. | About 5–10 person-days plus acceptance. The team would maintain chart rendering, query contracts, authentication and recovery. | Recreate five dashboards and their queries. Read Prometheus metrics, Loki logs, Tempo traces and Alertmanager state through a bounded private server-side client. Preserve log/trace correlation, persistence and existing alert delivery. | Operator viewer and administrator roles, private ingress, fixed datasource destinations, query limits and audited, CSRF-protected admin mutations where required. Preserve the existing telemetry stores and Grafana rollback volume. |
| **C. Qualify an upstream visualization tool** | Perses v0.55.2 is a feasibility candidate. No image, SBOM, raw scan or recovery evidence exists yet. Standalone Tempo retains one High. | About 3–6 person-days plus acceptance for Perses. Pin the runtime and every plugin, and track their upstream updates. | Perses advertises Prometheus, Loki and Tempo support and an Alertmanager plugin. The migration guide covers selected Grafana versions and dashboard conversion. Treat Grafana 13 dashboards, alerts, correlations, datasource references and persistence as acceptance work. Keep existing collector ingestion and alert delivery. | Require authentication, read-only operator RBAC by default and server proxy destinations restricted to the existing internal services. Persist provisioning and credentials separately, test recovery and retain the prior Grafana release and data. |

[Perses release](https://github.com/perses/perses/releases/tag/v0.55.2) · [Perses datasource and panel plugins](https://perses.dev/docs/plugins/) · [Grafana migration guide](https://perses.dev/docs/perses/latest/migration/) · [Perses security](https://perses.dev/docs/perses/latest/security/)

Broader tools such as SigNoz and OpenObserve introduce their own telemetry storage or ingestion. Their rollout would add retention, persistence and rollback work across the existing stack. They are lower-priority feasibility options for this release. [SigNoz storage](https://signoz.io/docs/manage/administrator-guide/configuration/relational-database/) · [OpenObserve streams](https://openobserve.ai/docs/user-guide/streams/)

The SRS FR-ANL-001–009 applies to project-scoped application analytics and SSE. All options preserve that application path. For backend academic evidence, B and C would have to demonstrate equivalent operator access, five dashboards, protected telemetry, correlation, alert delivery, persistence and recovery before updating the evidence index. Historical submitted evidence retains its original revision attribution. [SRS](../../requirements/SRS.md) · [Backend observability evidence](../../expertise/backend/OBSERVABILITY.md)

## Qualification sequence

Keep option A as the current tested runtime. Pursue the [standalone Tempo attribution correction](TEMPO_TRIVY_ATTRIBUTION_UPSTREAM_REPORT.md) and vendor-signed patched Grafana plugin packages. Option C is the smallest supported replacement experiment if the vendor path stays blocked and the owner approves an isolated evaluation. Option B requires approval and an owner for ongoing maintenance.

Before any switch, verify exact signed package or image identities, zero raw Critical and High findings, five equivalent dashboards, four datasources, operator authentication and denied unauthenticated access, alert delivery, offline operation, persistence and recovery. Then run the unchanged ten-image qualification, including Playwright and backend-to-ML checks. The [registry procedure](REGISTRY_PROVENANCE_PREPARATION.md) is prepared. Mapping local image configuration IDs to immutable platform manifests and verifying post-pull identity requires separately approved publication.

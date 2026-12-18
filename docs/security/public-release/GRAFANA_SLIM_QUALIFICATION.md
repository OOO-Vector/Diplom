# Grafana slim qualification

**Public Release Gate remains NO-GO. `deployment_authorized=false`.** Approved scope is isolated CI. The normal production Compose configuration and application PostgreSQL remain unchanged.

## Verified baseline

Verified all **46 SHA-256 entries** from run [50317228953](https://github.com/OOO-Vector/Diplom/actions/runs/50317228953) and revalidated every raw Trivy pass and CycloneDX SBOM against the exact runtime image IDs and ordered DiffIDs.

| Component | Config ID | Critical / High | Evidence |
| --- | --- | ---: | --- |
| Prometheus | `sha256:3992592047c5865f6238056055aca345437f5ae2b5e144ac432ac4863b84ba83` | 0 / 0 | Native signed-tag attribution and upstream regression passed. All reported severities are zero. [Artifact 17237165094](https://github.com/OOO-Vector/Diplom/actions/runs/50317228953/artifacts/17237165094) |
| Tempo | `sha256:6bf161795d1f913103a4ce68c2a73418002e46653cbdf3ae8b34ceb8551d0838` | 0 / 1 | Upstream SSE-C redaction test, trace ingestion and query, and query after recreation with the same volume passed. Trivy retains CVE-2026-28377 against the main Go pseudo-version despite the fix in source. No scanner exception. [Artifact 17237140090](https://github.com/OOO-Vector/Diplom/actions/runs/50317228953/artifacts/17237140090) |
| Grafana full | `sha256:cdc19774911e4ecb8a44d134892cb610661493fe446c73674ffc191b1a29a190` | 0 / 122 | **1,987,076,501 bytes** as reported by Docker. All 122 High remain in the signed vendor datasource executables. [Artifact 17236054144](https://github.com/OOO-Vector/Diplom/actions/runs/50317228953/artifacts/17236054144) |

The working Tempo and Prometheus recipes, pins and tests carry forward unchanged.

## Approved slim candidate

Build against the official Grafana 13.4.0-slim Linux/amd64 manifest `sha256:9003ef9a2adfe01f4a126ab9ab798610484d60f5714d567a6fd913bdff824add`. Retain the already-patched server build and Alpine package policy. Copy the complete signed **Canvas, Loki, Prometheus and Tempo** packages from the exact digest-pinned official full image, including plugin JSON, assets, executables and signature manifests. Keep Grafana's built-in Alertmanager datasource and all five dashboards. The [approved exclusion list and per-plugin counts](GRAFANA_SLIM_PROPOSAL.md) identify the exact 12 vendor packages outside this qualification image.

The rootfs audit verifies that every retained package file, mode and signature manifest matches vendor bytes. It scans every ELF file and rejects a matching omitted executable checksum anywhere in the shipped filesystem. It also checks the exact set of bundled packages, full embedded Go metadata, unchanged runtime UID and OS inventory. Trivy receives the complete candidate image, and its result is retained whether it passes or fails. Candidate bytes and the official full vendor size are recorded separately. The measured before/after comparison uses the previous patched full candidate above. [Official slim variant](https://grafana.com/docs/grafana/latest/setup-grafana/configure-docker/) · [Grafana signature enforcement](https://grafana.com/docs/grafana/latest/administration/plugin-management/plugin-sign/)

The independent probe starts the exact Grafana candidate on an internal Docker network with no published ports. Plugin preinstall and automatic updates are disabled. Grafana uses its built-in signature trust key instead of retrieving keys over the network. The probe checks trusted signature status, plugin registration, authenticated administration, the five original dashboards and panels, and all four original provisioned datasources. It queries metrics, pushes a synthetic correlated Loki log and Tempo trace, confirms alert delivery through the configured Prometheus-to-Alertmanager path, verifies a stored Grafana preference after container recreation and queries the saved trace after restarting Tempo. Telemetry peer images are pinned vendor protocol fixtures. The result qualifies only this Grafana runtime, upstream protocols and isolated data recovery. Full release-stack checks remain separate.

## Required plugin release blockers

| Required plugin | Current official signed package | High to resolve | Vendor action needed |
| --- | --- | ---: | --- |
| Loki | 13.2.6 | 8 | Compatible Grafana-signed build with Go 1.27.5 or later and x/net v0.64.0 or later. [Release](https://github.com/grafana/grafana-loki-datasource/releases/tag/v13.2.6) |
| Prometheus | 13.4.0 latest release checked. The exact full image ships 13.3.2 and this candidate preserves its signed bytes. | 8 | Same toolchain and x/net fixes. Do not treat the newer non-remediated release as proof. [Release](https://github.com/grafana/grafana-prometheus-datasource/releases/tag/v13.4.0) |
| Tempo | 13.5.1 | 10 | Same Go fixes and embedded Tempo module remediation for CVE-2026-21728 and CVE-2026-28377. [Release](https://github.com/grafana/grafana-tempo-datasource/releases/tag/v13.5.1) |

The latest available signed release binaries already checked for these plugins use Go 1.27.3 and x/net v0.62.0 or v0.63.0. Tempo still embeds `v1.5.1-0.20260910130453-bcfe9f230c1d`. A reproducible unsigned local replacement is outside the trusted plugin requirements. No signed plugin binary is changed. The 96-row reduction is a hypothesis until the final raw scan verifies the shipped slim image. There is no reason to continuously rebuild unchanged vendor plugin packages without a verified new patch source.

The independent component jobs precede full ten-image qualification. The existing security gates are preserved. [Registry provenance preparation](REGISTRY_PROVENANCE_PREPARATION.md) remains available; actual registry manifest digest verification requires a separately approved candidate publication.

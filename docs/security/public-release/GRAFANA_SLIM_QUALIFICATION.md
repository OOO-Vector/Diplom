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

The vendor release binaries checked through December 18, 2026 use Go 1.27.3 and x/net v0.62.0 or v0.63.0. Tempo still embeds `v1.5.1-0.20260910130453-bcfe9f230c1d`. The shipped vendor inventory identifies Loki 13.2.6, Prometheus 13.3.2 and Tempo 13.5.1. The isolated runtime reported a valid signature for each retained package. The newer standalone Prometheus 13.4.0 package still has the affected dependency versions. The [observability options review](OBSERVABILITY_ARCHITECTURE_OPTIONS.md) covers vendor signing and alternatives.

## Measured result on December 18, 2026

PR head `6e43c8097d34baa6fcb61d4eba3e1639e9ae91ec` was evaluated at CI merge revision `c3747c41f11f5cf858a61f2a89947e6771cffcae`. All 47 SHA-256 ledger entries from the three current archives passed. The raw scans and SBOMs were matched to the runtime image configuration IDs and ordered rootfs DiffIDs. [Run 50341072892](https://github.com/OOO-Vector/Diplom/actions/runs/50341072892)

| Component | Linux/amd64 image configuration ID | Critical / High / Medium / Low / Unknown | SHA-256 entries / SBOM components | Evidence |
| --- | --- | --- | --- | --- |
| Prometheus | `sha256:c6ae2cba47a080334f55a59f798e83dc0aab57ad80d91b4fe23c55155a01b012` | 0 / 0 / 0 / 0 / 0 | 13 / 453 | [17247446308](https://github.com/OOO-Vector/Diplom/actions/runs/50341072892/artifacts/17247446308) |
| Tempo | `sha256:508dc584eddfdad2006d6d137b040b46274ea96ee9aa8e270f71c90f6f18bce8` | 0 / 1 / 1 / 0 / 3 | 20 / 400 | [17247132850](https://github.com/OOO-Vector/Diplom/actions/runs/50341072892/artifacts/17247132850) |
| Grafana Slim | `sha256:5c6a8d3b90bbfdfafc75ae99448e9b920ad46e5ce6b9dade628b6086ac68929a` | 0 / 26 / 4 / 0 / 0 | 14 / 929 | [17245884759](https://github.com/OOO-Vector/Diplom/actions/runs/50341072892/artifacts/17245884759) |

Grafana Slim measures **1,505,851,128 bytes**, down **481,225,373 bytes (24.217758%)** from the previous patched full candidate. The archived full scan passed all 13 SHA-256 checks. Comparing raw High records as a multiset keyed by CVE, target, package, installed version and fixed version gave 122 before, 26 after, 96 removed, and zero newly added. The 96 records map to eight records for each of the 12 approved omissions. None of their executable hashes appears in the shipped ELF inventory. [Full baseline artifact](https://github.com/OOO-Vector/Diplom/actions/runs/50317228953/artifacts/17236054144)

The remaining 26 High records are confined to the three required vendor backends. Each has six Go standard library records (CVE-2026-97044, CVE-2026-97047, CVE-2026-97048, CVE-2026-97049, CVE-2026-97050 and CVE-2026-97053), plus two x/net records (CVE-2026-97044 and CVE-2026-97047). The Tempo plugin adds CVE-2026-21728 and CVE-2026-28377 under its own embedded Tempo module identity.

The Grafana functional probe passed all five dashboards, four datasources, administrator login, signature checks, query and correlation checks, alert delivery, offline startup and recovery. The Tempo probe passed trace ingestion, query and recovery. CI marked both jobs failed on the raw High security gate. Prometheus passed its component job, including the upstream regression, and CI skipped full-stack qualification. [Tempo attribution review](TEMPO_TRIVY_ATTRIBUTION_UPSTREAM_REPORT.md)

The independent component jobs precede full ten-image qualification. The existing security gates are preserved. [Registry provenance preparation](REGISTRY_PROVENANCE_PREPARATION.md) remains available; actual registry manifest digest verification requires a separately approved candidate publication.

# Observability remediation candidates

**Public Release Gate remains NO-GO. `deployment_authorized=false`.** The candidates are isolated to the qualification workflow overlay. The standard Compose references and the Backend, Edge, PostgreSQL and Wolfi ML build recipes are unchanged.

## Latest verified qualification and remaining work

Run [50172010559](https://github.com/OOO-Vector/Diplom/actions/runs/50172010559) passed full-stack verification, backup/restore, observability inventory, Loki log and Alertmanager silence recovery, and 16 browser tests. The PostgreSQL probe verified 26 migrations, pgvector and restored data. All 159 entries in the [artifact](https://github.com/OOO-Vector/Diplom/actions/runs/50172010559/artifacts/17172460974) verified. Backend, Edge, PostgreSQL, Wolfi ML and Loki had zero Critical and High. No OS inventory blocker remained. See the [188-record matrix](evidence/observability-remaining-cves.json) and [Grafana plan](GRAFANA_REMEDIATION_PLAN.md).

The next candidates rebuild the same authenticated upstream sources for Alloy, Tempo, Prometheus and Alertmanager with Go 1.27.5 and x/net v0.64.0. Alloy upgrades `login` and `passwd` from the Ubuntu Noble security pocket. Tempo additionally pins Collector `confighttp` and `configgrpc` to v1.71.0. Prometheus pins `swag/yamlutils` to v0.27.1. The Prometheus and Alertmanager build stages embed their checksum-verified official release UIs and keep `promtool` and `amtool`. The isolated verifier checks the compiled binaries, the APK inventory and delivery of the actual `BackendUnavailable` alert to Alertmanager before allowing the full stack checks to finish. The next Trivy and SBOM artifacts will determine the measured counts. [Go security fixes](https://go.dev/doc/devel/release) · [Collector advisory](https://github.com/open-telemetry/opentelemetry-collector/security/advisories/GHSA-vf52-ppm4-c35w) · [Ubuntu security notice](https://ubuntu.com/security/notices/USN-9867-1)

## Before the observability changes

Run [50158028741](https://github.com/OOO-Vector/Diplom/actions/runs/50158028741) scanned the exact ten images with Trivy 0.74.0, DB updated at `2026-12-17T19:10:02.228823826Z`. The core images had zero Critical and High. Loki had zero Critical. The merged root filesystems of Prometheus and Alertmanager lacked a scanner-detectable OS inventory. The [verified run artifact](https://github.com/OOO-Vector/Diplom/actions/runs/50158028741/artifacts/17165881863) and [baseline counts](evidence/observability-baseline.json) are separate from the [original 430-High triage](FINAL_RELEASE_VULNERABILITY_TRIAGE.md). The UID and integration correction runs separately in [50169308937](https://github.com/OOO-Vector/Diplom/actions/runs/50169308937).

Run 50169308937 started all ten containers, passed the backend UID and PostgreSQL ownership checks and produced `running-images.json`. The subsequent Java-to-Wolfi probe stopped before inference because the test class inherited the restrictive fixture umask and was copied with owner-only permissions. The follow-up makes the class readable by the runtime user. The run did not reach later recovery checks. All 137 checksum entries in its [artifact](https://github.com/OOO-Vector/Diplom/actions/runs/50169308937/artifacts/17169947217) verified.

| Service | Baseline High | Go stdlib | Other Go modules | OS packages | Embedded Grafana plugins |
| --- | ---: | ---: | ---: | ---: | ---: |
| Loki | 7 | 5 | 2 | 0 | 0 |
| Prometheus | 88 | 40 | 48 | OS inventory missing | 0 |
| Alertmanager | 18 | 12 | 6 | OS inventory missing | 0 |
| Grafana | 191 | 6 | 4 | 10 | 171 |
| Tempo | 35 | 17 | 18 | 0 | 0 |
| Alloy | 14 | 6 | 4 | 4 | 0 |
| **Total** | **353** | **86** | **82** | **14** | **171** |

The plugin-group findings also include stdlib and module advisories. The table counts those records once, by affected plugin. Missing inventory cannot substantiate a zero-OS-finding result.

## Candidate choices and remaining questions

| Service | Candidate and verified inputs | What remains to prove |
| --- | --- | --- |
| Loki | Rebuild the exact signed v3.7.11 source commit `56f8c86a518e652c21f4d13db10e193b729115d8` with Go 1.26.12 and checksum-verified x/net v0.64.0. Preserve the upstream final filesystem, user, startup arguments and grpc-go v1.85.0. | The available stable vendor image actually contains Go 1.26.10 and x/net v0.62.0. Verify the replacement binary, all seven High, ingestion, Grafana retrieval and recovery. [Upstream source](https://github.com/grafana/loki/tree/v3.7.11) · [Go security release](https://groups.google.com/g/golang-announce/c/m-SiZ8ZdQyI/m/aUSQXs10AQAJ) |
| Prometheus | Use the official 3.13.7 LTS binaries and embedded UI, with a pinned supported Alpine base and APK inventory. Both Prometheus and promtool are copied from the exact upstream amd64 digest. | The LTS source still pins x/net v0.62.0. The newest stable 3.17.0 pins v0.63.0. Assess exact actual findings. A distro rebase restores OS coverage and does not change compiled Go dependencies. If a patched supported release is unavailable, the next custom build must reproduce official UI assets as well as both Go binaries. [LTS release](https://github.com/prometheus/prometheus/releases/tag/v3.13.7) |
| Alertmanager | Rebase official v0.35.1 binaries on the same APK-inventoried runtime while retaining the embedded UIs and both binaries. | The latest verified vendor release is the same v0.35.1 previously found vulnerable. Expect its Go findings to remain across the base change. A source build needs the upstream Elm and Mantine assets and both binaries, or a maintained vendor fix. [Source and release](https://github.com/prometheus/alertmanager/tree/v0.35.1) |
| Grafana | Official 13.4.0 Alpine digest. The official Ubuntu variant is available if a distro advisory warrants it. | Inspect every bundled plugin separately. The official source pins x/net v0.63.0 and switching distros cannot update bundled Go binaries. Confirm dashboards, data sources and login. [Upstream image variants](https://grafana.com/docs/grafana/latest/setup-grafana/configure-docker/) |
| Tempo | Official 2.10.11 digest. Stay on 2.x and retain the existing single-binary filesystem trace deployment. | Confirm config and block/storage compatibility across 2.9 to 2.10, and verify exact Go and module findings. Upstream source still specifies x/net v0.62.0. No Tempo 3.x storage or architecture migration is part of this qualification. [Upstream release](https://github.com/grafana/tempo/releases/tag/v2.10.11) |
| Alloy | Official v1.23.0 standard digest. The source requires Go 1.27.5. | Confirm the binary's embedded modules, OS findings and existing log position, metrics and OTLP behavior. The source still pins x/net v0.63.0. [Upstream release](https://github.com/grafana/alloy/releases/tag/v1.23.0) |

Exact image inputs are in the [qualification overlay](../../../deployment/final-release/observability-candidates.json) and [Dockerfile](../../../deployment/final-release/observability.Dockerfile). The selected upstream Go fixes for the Loki x/net findings are documented by [GO-2026-7051](https://pkg.go.dev/vuln/GO-2026-7051) and [GO-2026-7052](https://pkg.go.dev/vuln/GO-2026-7052). A version declared in upstream source is a candidate-selection input. CI must inspect actual compiled binaries.

Independently verified the OCI manifest, configuration and compressed layer SHA-256 values for the five selected vendor images. The [vendor binary inventory](evidence/observability-vendor-binaries.json) records 22 ELF build-information entries, including Grafana plugins, Prometheus/promtool and Alertmanager/amtool. Main binary observations were Prometheus Go 1.26.11/x/net 0.62.0, Alertmanager 1.27.4/0.61.0, Grafana 1.27.4/0.63.0, Tempo 1.27.3/0.62.0 and Alloy 1.27.5/0.63.0. All five vendor images retain at least one of the source versions affected by the common Go advisories. These are provenance and version checks. The exact qualification scan determines the current finding counts.

## Evidence and gate

The workflow resolves each official image by digest and compares the build, scan and running configuration IDs. It inspects actual ELF and Go build information from the merged root filesystems, including the Grafana plugin binaries. Prometheus and Alertmanager require both APK database presence and a valid Trivy OS package inventory. It records raw Trivy, CycloneDX SBOM, build metadata, before/after counts and remaining findings. Recovery checks cover Loki log retrieval after flush and restart, Prometheus alert rules, Alertmanager silence persistence, and existing full-stack database, HTTPS, browser and Wolfi tests.

Run the existing [Final release qualification workflow](../../../.github/workflows/final-release-qualification.yml) on this branch. Download the matching artifact and verify `SHA256SUMS`. Read `observability-binaries/*.json`, `scans/*/trivy.json`, `core-loki-before-after.json` and `stack/telemetry.json` together with the recorded image IDs. Locally built candidates have image configuration IDs and build provenance. Registry manifest digests for those candidates remain unavailable while publication is prohibited.

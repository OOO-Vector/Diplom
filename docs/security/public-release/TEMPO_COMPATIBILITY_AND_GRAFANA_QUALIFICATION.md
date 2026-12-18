# Tempo compatibility and Grafana qualification

**Public Release Gate remains NO-GO. `deployment_authorized=false`.**

## Partial qualification evidence

Verified all 138 checksums from [artifact 17178277856](https://github.com/OOO-Vector/Diplom/actions/runs/50183275688/artifacts/17178277856), tested merge revision `aa1722b3f01f128b7e78a5c0e4d6e82af7a3bd17`. The [evidence index](evidence/observability-50183275688.json) records exact image config IDs, SBOM component counts, scanner DB timestamp and remaining Critical/High entries.

| Service | Critical / High | Evidence and consequence |
| --- | ---: | --- |
| Alloy | 0 / 0 | Scanner and SBOM match the locally rebuilt image. Recipe retained. |
| Alertmanager | 0 / 0 | Scanner and SBOM match the locally rebuilt image. Recipe retained. |
| Prometheus | 0 / 2 | Both Go binaries carry one Trivy finding for CVE-2026-42154. The recipe is retained and both rows remain in the release gate. |
| Tempo | unavailable | Compilation failed and the inventory contained no Tempo image. |
| Grafana | 0 / 140 | Scanned official 13.4.0 baseline. |

The full-stack step was skipped because Tempo did not build. The prior successful full-stack run applies to its own images. [Failed qualification job](https://github.com/OOO-Vector/Diplom/actions/runs/50183275688/job/154761477137) · [Previous full-stack evidence](https://github.com/OOO-Vector/Diplom/actions/runs/50172010559/artifacts/17172460974)

Prometheus reports the main module as `v0.0.0-20261209142515-8d4afb1da024+dirty`. Upstream fixes the advisory in 3.11.3. Upstream's fixed tag commit `eb173f5256d4022afba1e9bc3d19740a76859fae` is an ancestor of the pinned 3.13.7 commit, which checks the decoded Snappy length against the limit before decompression. This is strong evidence for an attribution mismatch involving the generated main module version. Keep both raw rows visible. A vendor/scanner correction or a verified release build with accurately recognized provenance is needed to satisfy the zero-findings criterion. [Upstream advisory](https://github.com/prometheus/prometheus/security/advisories/GHSA-8rm2-7qqf-34qm) · [Upstream commit ancestry](https://github.com/prometheus/prometheus/compare/v3.11.3...8d4afb1da02452495817b84b30206c3ef13415e2) · [Pinned decoder](https://github.com/prometheus/prometheus/blob/8d4afb1da02452495817b84b30206c3ef13415e2/storage/remote/codec.go)

## Tempo Collector cohort

The maintained 2.10 line and released 3.1.2 still ship older Collector cohorts. The individually proposed 2.10 renovation branches move the config modules independently and leave old contrib and receivers. The failed build selected core and pdata v1.71.0 and pprofile v0.165.0 while keeping contrib OTTL and otlpreceiver at v0.150.0. Old OTTL expects a single return from `FromAttributeIndices`, and the old receiver accesses a removed `IdleTimeout` field.

Keep the authenticated Tempo 2.10.11 source and exact runtime base. Adopt the targeted cohort taken from Tempo's signed upstream update `f3bfd4e9527139fe4bba7fb36059c4e056acef98`:

- Collector configgrpc, confighttp and pdata v1.71.0.
- Collector pprofile and otlpreceiver v0.165.0.
- Contrib OTTL v1.3.1, Jaeger and Zipkin receivers v0.164.1 and Kafka receiver v0.161.0.
- Receiver field adjustments taken from signed Tempo commit `dfe21cec83d249c8e3244446e1a5678df9eecfc2`. These preserve forwarding of Zipkin and Jaeger HTTP metadata.

Go SumDB and `go mod verify` validate source modules. The build log records the selected Collector module inventory and lockfile hashes. The independent job checks embedded Go metadata, sends a fixture span to OTLP HTTP, queries it, shuts Tempo down, recreates the container with the same disposable storage volume and queries the saved span again. It runs Trivy and SBOM checks for that exact image configuration ID. This is an upstream-derived backport candidate and still needs compilation, runtime and scan results. [Signed Collector update](https://github.com/grafana/tempo/commit/f3bfd4e9527139fe4bba7fb36059c4e056acef98) · [Signed receiver compatibility commit](https://github.com/grafana/tempo/commit/dfe21cec83d249c8e3244446e1a5678df9eecfc2) · [Collector advisory](https://github.com/open-telemetry/opentelemetry-collector/security/advisories/GHSA-vf52-ppm4-c35w)

The first independent build still selected contrib `internal/filter v0.150.0`, whose old OTTL profile package has been removed. The [81-module pin list](../../../deployment/final-release/tempo-collector-modules.txt) now aligns every Collector and Contrib module already used in Tempo 2.10.11 plus the two split OTTL modules with the signed upstream graph. This includes `internal/filter v0.164.1`. Other module groups remain outside the pin list. [Independent Tempo build log artifact](https://github.com/OOO-Vector/Diplom/actions/runs/50302187829/artifacts/17228124490)

The next dependency check reached `otelconf/x`, where five AWS, Azure and propagator module sums were still missing. The versions agree between signed Tempo's module list and `otelconf v0.27.0`'s published requirements. The [expanded pin list](../../../deployment/final-release/tempo-collector-modules.txt) has 86 entries and adds these five modules. A distinct preflight downloads locked dependencies, resolves the production import graph once under Go SumDB, verifies the module cache, records `go.mod` and `go.sum`, and then performs dependency listing and compilation with `-mod=readonly`. The final image build follows that preflight. It retains the graph, build-info and checksum ledger. [Tempo job 155160538292](https://github.com/OOO-Vector/Diplom/actions/runs/50302719137/job/155160538292) · [Verified failure artifact 17228743764](https://github.com/OOO-Vector/Diplom/actions/runs/50302719137/artifacts/17228743764)

## Grafana first remediation step

The new qualification-only Grafana recipe upgrades the BusyBox and OpenSSL packages in the exact official Alpine image. It checks the installed fixed-version minima, restores UID 472 and preserves the vendor server and plugin binaries. The independent job compares every bundled plugin file, mode and symlink with the official image, checks Go build metadata and authenticates against the local Grafana instance. It verifies registration of the four configured datasources. The scan records the actual result even when residual High findings keep the job red. [Grafana plan and upstream signing requirements](GRAFANA_REMEDIATION_PLAN.md)

The independent candidate `sha256:e038d2daa7dce5b5d437aa558cdabb386db0d9cfc67ad2cf0536f969d8c57bf2` passed startup, admin authentication, datasource registration, binary inventory and plugin integrity. The fresh Trivy and CycloneDX reports are verified against that ID. **0 Critical / 130 High** remain after all ten Alpine High records cleared. The remaining records are the eight Grafana server and 122 bundled plugin findings. The [vendor binary inventory](evidence/observability-vendor-binaries.json) provides the exact executable hashes and VCS revisions for all 15 embedded Go datasource executables. [Grafana scan, SBOM, build and runtime evidence](https://github.com/OOO-Vector/Diplom/actions/runs/50302187829/artifacts/17228908989)

The independent Tempo and Grafana jobs run before the expensive full-stack job. Candidate security, runtime or evidence failures keep the full job skipped. Neither workflow publishes images or authorizes deployment.

## Follow-up qualification

The next dependency check reached `otelconf/x`, where five AWS, Azure and propagator module sums were still missing. The versions agree between signed Tempo's module list and `otelconf v0.27.0`'s published requirements. The [expanded pin list](../../../deployment/final-release/tempo-collector-modules.txt) has 86 entries and adds these five modules. A distinct preflight downloads locked dependencies, resolves the production import graph once under Go SumDB, verifies the module cache, records `go.mod` and `go.sum`, and then performs dependency listing and compilation with `-mod=readonly`. The final image build follows that preflight. It retains the graph, build-info and checksum ledger. [Tempo job 155160538292](https://github.com/OOO-Vector/Diplom/actions/runs/50302719137/job/155160538292) · [Verified failure artifact 17228743764](https://github.com/OOO-Vector/Diplom/actions/runs/50302719137/artifacts/17228743764)

Run [50304017715](https://github.com/OOO-Vector/Diplom/actions/runs/50304017715) passed dependency resolution and reached readonly compilation. It then exposed the OTLP receiver field move from `HTTP` to `Protocols.HTTP`. The follow-up backports both field accesses directly from the signed Tempo compatibility source. The patch applies to the exact 2.10.11 source. No runtime image, scan or trace result was produced for the failed preflight. [Verified preflight artifact 17230057150](https://github.com/OOO-Vector/Diplom/actions/runs/50304017715/artifacts/17230057150)

Prometheus `TestDecodeReadRequestTooLarge` passed in CI. The Go proxy maps the real upstream module tag `v0.313.7` to commit `8d4afb1da02452495817b84b30206c3ef13415e2`. The patched workspace build uses a generated main-module pseudo-version. The tag-to-commit evidence does not justify changing embedded versions or discarding scanner records. The fresh scan of both binaries still has **0 Critical / 2 High**, both CVE-2026-42154. [Go proxy tag metadata](https://proxy.golang.org/github.com/prometheus/prometheus/@v/v0.313.7.info) · [Verified regression, SBOM and raw scan artifact 17229332972](https://github.com/OOO-Vector/Diplom/actions/runs/50304017715/artifacts/17229332972)

The [registry provenance procedure](REGISTRY_PROVENANCE_PREPARATION.md) prepares exact mapping and post-pull verification for a future separately authorized publication.

The newer independent gate additionally runs Prometheus `TestDecodeReadRequestTooLarge` from its pinned upstream source and preserves the test transcript. The Go proxy maps the real upstream module tag `v0.313.7` to commit `8d4afb1da02452495817b84b30206c3ef13415e2`. The patched workspace build uses a generated main-module pseudo-version. The tag-to-commit evidence does not justify changing embedded versions or discarding scanner records. Both reported instances of CVE-2026-42154 remain blocking while upstream/scanner handling is unresolved. [Go proxy tag metadata](https://proxy.golang.org/github.com/prometheus/prometheus/@v/v0.313.7.info) · [Upstream regression source](https://github.com/prometheus/prometheus/blob/8d4afb1da02452495817b84b30206c3ef13415e2/storage/remote/codec_test.go)

The [registry provenance procedure](REGISTRY_PROVENANCE_PREPARATION.md) prepares exact mapping and post-pull verification for a future separately authorized publication.

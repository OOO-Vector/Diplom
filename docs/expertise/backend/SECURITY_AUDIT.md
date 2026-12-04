# Release security review

## Final submission status

Use the [consolidated security assessment](submission/BACKEND_EXPERTISE_REPORT.md#8-security-and-authorization) and [latest recorded candidate disposition](../containerization/SECURITY.md#candidate-scan-after-openssl-updates) for the current submission. Tables below retain earlier historical scan stages and must not be presented as a fresh scan of deployed `9fd7a02`. The `c530b01` candidate retained Critical/High counts backend 0/0, frontend 0/2, ML 0/47 and PostgreSQL 1/65. PostgreSQL CVE-2026-6653 remains a public-release blocker; Caddy and frontend dependency findings also remain. IAP-only access is operator-confirmed; public HTTPS awaits approval. The later 275-case/91.65% combined test result is documented in [verification provenance](submission/evidence/VERIFICATION.md), not a unit-only or live security guarantee.

This review examines implemented authorization, storage and operational perimeters together with existing automated checks and new telemetry tests. It is a scoped release review.

| Boundary | Implementation and evidence |
| --- | --- |
| Authentication, password storage and sessions | [Security Design](../../architecture/Security_Design.md) describes Argon2id, RS256, strict token validation, digest-only refresh families, consumed/revoked rotation and CSRF. Core/Spike tests and PostgreSQL schema tests cover these boundaries. |
| Roles, project isolation, archived and private resources | [Core module](../../architecture/modules/Core_Module_Design.md), [Memory/assistant design](../../architecture/Conflict_Assistant_MVP.md) and [contract tests](TESTING_AND_COVERAGE.md) cover concealed resources and invalid state. |
| SSE authorization and revocation | [Analytics evidence](../REAL_TIME_ANALYTICS.md) includes replay/reset, revoked membership and foreign cursors. |
| GitHub delivery and external effect authorization | [GitHub integration](../../architecture/GitHub_Integration_MVP.md) documents signature validation, delivery identity, repository checks and uncertain effects. Live installation verification remains a separate requirement. |
| Injection, request bounds and errors | Parameterized JDBC, strict size and JSON parsers and limited provider payloads. Captured request telemetry asserts that header values and query strings stay out of request logs. |
| Runtime secrets and exposure | Environment credentials, read-only key mounts, non-root backend and ML, no published ML or telemetry service ports, dedicated scoped scrape token. |

## Secret scan

Gitleaks `8.30.0` scanned tracked history reachable from base `83eb95c` with full redaction. Seven `generic-api-key` matches were reported. Four are pinned NLI snapshot SHA-256 digests and two are historical checklist lines containing known Git commit IDs. The seventh matched ordinary threat-model prose in the historical SET-01 security design. All seven base matches were triaged as false positives. Credential contents were never printed. No automatic suppression was applied. The branch removes committed Git merge markers from `.gitignore` while retaining ignored environment files, private keys, build and model caches. The [CI scan](../../../.github/workflows/release-secret-scan.yml) retains redacted findings for review.

## Dependency and image scanning

Trivy `0.74.0` scanned the resolved Java inventory, declared Python runtime including the CPU Torch version, and the OS packages of three pinned or resolved image inputs on 4 December 2026 (Europe/Vilnius). See the [CI run](https://github.com/OOO-Vector/Diplom/actions/runs/47218581019) and [complete reports](https://github.com/OOO-Vector/Diplom/actions/runs/47218581019/artifacts/15780890665).

| Target | Packages seen | Critical | High | Medium |
| --- | ---: | ---: | ---: | ---: |
| Java resolved runtime | 152 | 0 | 0 | 3 |
| Python runtime inventory | 55 | 0 | 0 | 0 |
| Eclipse Temurin pinned OS layer | 140 | 0 | 0 | 102 |
| Pinned Debian Python base OS layer | 97 | 2 | 36 | 129 |
| pgvector PostgreSQL 16 image OS | 155 | 3 | 107 | 227 |
| Python OS after scoped package updates | 97 | 2 | 30 | 124 |
| PostgreSQL OS after scoped package updates | 155 | 3 | 100 | 222 |

The [follow-up CI scan](https://github.com/OOO-Vector/Diplom/actions/runs/47219483175) and [OS rescan reports](https://github.com/OOO-Vector/Diplom/actions/runs/47219483175/artifacts/15780398422) account for the two patched rows. Neither patched OS retained a High finding with a fixed version listed by the advisory feed at scan time. Counts are package/advisory matches, so one CVE can affect multiple packages. Java's medium findings were in transitive OpenTelemetry libraries. Trivy reports no fixed Bookworm versions for critical CVE-2025-7458, CVE-2023-45853 or PostgreSQL-image CVE-2026-6653. These remain release blockers pending a supported patched base or a reviewed applicability analysis. The ML derived image and an explicit [PostgreSQL release image](../../../database/Dockerfile.release) apply scoped, version-checked updates for the fixable high findings in PAM, zstd and zlib. Default development Compose still uses the established PostgreSQL image. A rescan of the actual release image digests is required before external deployment. Scan outputs are release triage evidence rather than a blanket clean result.

The initial local Java filesystem scan detected zero targets. The successful CI Gradle inventory scan supersedes that inconclusive result. The inventory excludes development-only dependencies. Base OS reports cannot establish downstream package reachability or external security posture. Optional monitoring images remain outside the observed vulnerability table.

Reproduce the tracked-history scan using the CI command with read-only repository access. Do not copy raw diagnostic material into the dossier. Check ignore policy with `git check-ignore` and enumerate tracked paths only when checking credential locations.

The Trixie trial removed the original SQLite and zlib Critical findings from both release images. The scanner reported no Critical for ML and two for PostgreSQL (libxml2 and the Go version embedded in gosu). High counts increased to 59 and 155 respectively before targeted OS updates. The updated Dockerfiles install available Kerberos, zlib and zstd package updates without changing the model or the dependency lock. These changes do not clear unrelated Go, Python or Alpine findings. [Trixie trial inventory](https://github.com/OOO-Vector/Diplom/actions/runs/47242123483/artifacts/15792556000)

## Optional evaluator hardening

Evaluator mode is opt-in. It authorizes AI admission by exact authenticated actor UUID and checks the durable operation count under the PostgreSQL admission lock. It requires one automatic execution attempt per admission and counts manual retry as a new operation. Worker admission also checks the configured actor. Authentication, signed GitHub webhooks, OAuth and SSE retain their existing mechanisms. [Provisioning and provider-side controls](../containerization/DEPLOYMENT_GUIDE.md#opt-in-evaluator-admission)

The production hardening run verified that evaluator admission returns 403 to an unenrolled authenticated user over real HTTPS while login, SSE, a signed fixture webhook and GitHub redirect wiring remain functional. Final Gradle verification passed 212 main tests, 51 schema tests and 7 security spike tests, with 91.60% business line coverage. This evidence uses disposable PostgreSQL and disabled paid providers. The fresh image scan removes CVE-2025-68121 and retains CVE-2026-6653. [Runtime and final scan](https://github.com/OOO-Vector/Diplom/actions/runs/47269851632/artifacts/15810458017) · [Gradle reports](https://github.com/OOO-Vector/Diplom/actions/runs/47269851614/artifacts/15810637205) · [Release findings](../containerization/RELEASE_FINDINGS.md)

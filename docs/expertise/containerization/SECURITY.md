# Release security

Use reviewed immutable images, exact HTTPS Origin, protected JWT files and the PostgreSQL application role. Caddy proxies only the documented API prefix and blocks Actuator. PostgreSQL and inference have no host port. Use protected files for private keys and never pass provider secrets to the frontend build. Rotate JWT, provider and database credentials in a coordinated maintenance window, updating both service configuration and database roles before resuming traffic.

[Backend audit](../backend/SECURITY_AUDIT.md) records unresolved OS findings. The production workflow scans the newly built images. Review the attached reports and obtain a release security decision before external exposure. No hosting or GHCR authorization is inferred from this package.

## Built-image scan results

Trivy 0.74.0 scanned image archives from revision `b01aca4ea5fea38a2218735672e4de612d9f2c86`. Counts are scanner matches across package and binary targets.

| Image | Critical | High |
| --- | ---: | ---: |
| Backend | 0 | 0 |
| Frontend and Caddy | 0 | 9 |
| PostgreSQL | 4 | 125 |
| ML | 2 | 35 |

Critical IDs in PostgreSQL are CVE-2023-45853, CVE-2025-68121, CVE-2025-7458 and CVE-2026-6653. The ML scan reports CVE-2023-45853 and CVE-2025-7458. Full-image counts differ from the earlier base-layer scans because the release scans include additional targets. Resolve these findings using compatible patched images or obtain a documented applicability and release decision. [Full reports](https://github.com/OOO-Vector/Diplom/actions/runs/47240348305/artifacts/15790278404)

## Advisory disposition and compatible update

The PostgreSQL 16 plus pgvector 0.8.7 release base and Python 3.13 ML release base are pinned to Debian Trixie images. Trixie has the SQLite fix for CVE-2025-7458 and the zlib package fix for CVE-2023-45853. Debian also states that the flagged Bookworm zlib source does not build the affected MiniZip component and ships a separately corrected MiniZip package. No scan exceptions were added. [SQLite tracker](https://security-tracker.debian.org/tracker/CVE-2025-7458) · [MiniZip tracker](https://security-tracker.debian.org/tracker/CVE-2023-45853)

CVE-2026-6653 remains a libxml2 issue in both Bookworm and Trixie. PostgreSQL XML parsing is relevant where a database client can supply XML input. Restrict database access to scoped roles and review XML usage. The underlying package finding remains open. Use a logical backup and independent restore for a Bookworm-to-Trixie database migration, and validate collation-dependent indexes before production cutover. [libxml2 tracker](https://security-tracker.debian.org/tracker/CVE-2026-6653)

CVE-2025-68121 affects Go crypto/tls session resumption. The previous scan reported it against the Go standard library version embedded in gosu. The official gosu 1.20 release still uses Go 1.24.6. Its privilege-switching entry point does not initiate TLS sessions, which limits applicability to that binary. Retain the finding and require release sign-off or a supported rebuild with a fixed Go version. [Go advisory](https://pkg.go.dev/vuln/GO-2026-4337) · [gosu release](https://github.com/tianon/gosu/releases/tag/1.20)

The Trixie trial removed the original SQLite and zlib Critical findings from both release images. The scanner reported no Critical for ML and two for PostgreSQL (libxml2 and the Go version embedded in gosu). High counts increased to 59 and 155 respectively before targeted OS updates. The updated Dockerfiles install available Kerberos, zlib and zstd package updates without changing the model or the dependency lock. These changes do not clear unrelated Go, Python or Alpine findings. [Trixie trial inventory](https://github.com/OOO-Vector/Diplom/actions/runs/47242123483/artifacts/15792556000)

## Production hardening review

- CVE-2026-6653 affects the PostgreSQL release image's libxml2 parser. Debian Trixie still lists the installed package as affected. A stable-suite fixed version is unavailable. The upstream fix is in a newer libxml2 line. Keep PostgreSQL private, restrict SQL access to the application and migration roles, prevent untrusted SQL/XML invocation, and require a release decision. [Debian tracker](https://security-tracker.debian.org/tracker/CVE-2026-6653)
- CVE-2025-68121 was reported for the Go stdlib linked into /usr/local/bin/gosu. gosu switches user/group and execs PostgreSQL and has no TLS client/server function in this startup path. The release image rebuilds the exact upstream gosu source revision using the pinned Go 1.26.11 toolchain, above the versions affected by this advisory. The build checks privilege switching. The release scan verifies the resulting binary. [Go advisory](https://pkg.go.dev/vuln/GO-2026-4337)
- Caddy is updated to a digest-pinned 2.11.9 and receives scoped Alpine updates for BusyBox, ssl_client, libcrypto3 and libssl3. The backend image recipe retains its prior pinned Java base. ML leaves model and dependency lockfiles intact while its runtime behavior is verified offline. Unresolved target/package/CVE rows are preserved in the unfiltered Trivy artifacts. Public ingress, the private ML network, scoped DB roles and non-root Java/ML are separate controls and do not clear scanner findings.

## Verified hardening scan

Trivy 0.74.0 scanned these four built image archives on source revision 1434e144360e55845fd080f3e3b873c22e24c1b6 on 4 December 2026.

| Image | Critical | High | Medium | Low | Unknown |
| --- | ---: | ---: | ---: | ---: | ---: |
| Backend | 0 | 0 | 106 | 12 | 0 |
| Frontend and Caddy | 0 | 2 | 8 | 0 | 1 |
| ML | 0 | 53 | 80 | 89 | 12 |
| PostgreSQL | 1 | 71 | 179 | 177 | 22 |

The Go 1.26.11 gosu rebuild removed CVE-2025-68121. CVE-2026-6653 remains a release blocker. Removing the unused Python installer and bundled wheels removed the five fixable Python High matches from the trial. Caddy retains CVE-2026-78661 in x/net/html and CVE-2026-116587 in Go JOSE v3. Caddy currently serves static files and proxies streams without parsing untrusted HTML or accepting user-supplied JWKs. Keep that configuration. The x/net module fix is available upstream, but the reviewed official Caddy binary still contains the earlier module. Go JOSE v3 has no patched version in the advisory. Review an upstream Caddy rebuild before release.

[Individual findings and controls](RELEASE_FINDINGS.md) · [Unfiltered scan reports](https://github.com/OOO-Vector/Diplom/actions/runs/47269851632/artifacts/15810458017) · [x/net advisory](https://pkg.go.dev/vuln/GO-2026-6860) · [Go JOSE advisory](https://github.com/advisories/GHSA-mgcc-cww5-fp2q)

## Release disposition for CVE-2026-6653

**NO-GO for public release of the scanned PostgreSQL image.** Its installed Debian Trixie libxml2 remains affected. No supported Trixie package fix is established. Do not waive or suppress the Critical finding in Trivy. Keep the candidate confined to isolated verification.

The release owner must review a supported patched replacement, confirm PostgreSQL 16 and pgvector compatibility, repeat the clean install, logical backup/restore and regression tests, then rescan the actual candidate image. If no compatible fix is available, a separately documented risk decision by the release owner is required before any public exposure. Private database networking, scoped roles and absence of public SQL/XML tooling reduce exposure. They do not replace the patch or release decision. [Debian security tracker](https://security-tracker.debian.org/tracker/CVE-2026-6653)

## Final acceptance advisory review

The operator's live Trivy 0.77.0 scan reported Critical/High of 0/0 for backend, 0/2 for frontend/Caddy, 0/53 for ML and 1/71 for PostgreSQL. These are historical figures for the deployed images. Fresh candidate counts belong to the CI revision and its raw reports.

- CVE-2026-107494 and CVE-2026-124709 affect OpenSSL QUIC handling. Debian published Trixie fix 3.5.10-1~deb13u1. PostgreSQL and ML release builds install the supported OpenSSL packages and enforce the fixed libssl version floor. No OpenSSL QUIC listener is configured in these services. [Debian CVE-2026-107494](https://security-tracker.debian.org/tracker/CVE-2026-107494) · [Debian CVE-2026-124709](https://security-tracker.debian.org/tracker/CVE-2026-124709)
- The reviewed official Caddy binary still needs disposition for CVE-2026-78661 and CVE-2026-116587. The former has an upstream x/net fix, and the latter has no patch in the linked JOSE v3 line. A candidate replacement must rebuild or update the binary, then verify HTTPS, static routing, streaming, OAuth callback and signed webhooks. The current ingress does not configure arbitrary HTML or user-provided JWK parsing. [Go x/net advisory](https://pkg.go.dev/vuln/GO-2026-6860) · [Go JOSE advisory](https://github.com/go-jose/go-jose/security/advisories/GHSA-mgcc-cww5-fp2q)
- CVE-2026-6653 remains a release blocker. The supported Debian Trixie package remains affected. A reproducible remediation candidate would pin a compatible vendor-patched PostgreSQL 16/pgvector image or rebuild a signed, checksummed Trixie source package with the upstream fix backported and regression-tested. It must preserve the stable package ABI, pass migrations and clean logical restore, and receive a fresh scan. No validated candidate or approved risk exception is established here. [Debian libxml2 tracker and upstream fix](https://security-tracker.debian.org/tracker/CVE-2026-6653)

Public access remains NO-GO. The approved IAP-only workflow is separate. Current controls include private database and inference ports, project-scoped authorization, Origin/CSRF checks, auth rate limits, bounded request bodies and evaluator admission on paid operations. Public registration still needs a reviewed abuse policy. The evaluator operation cap limits admitted jobs. Bound charges separately with provider-side controls and monitored credentials.

### Candidate scan after OpenSSL updates

Trivy 0.74.0 scanned the locally built image archives in hosted CI at c530b01ffd15b743508ca8c65deccc9e0d5dae96. No findings were suppressed. The two requested OpenSSL findings disappeared from PostgreSQL and ML. The backend's Ubuntu OpenSSL still reports both at Medium. The two Caddy High findings and PostgreSQL's libxml2 Critical remain.

| Image | Critical | High | Medium | Low | Unknown |
| --- | ---: | ---: | ---: | ---: | ---: |
| Backend | 0 | 0 | 106 | 12 | 0 |
| Frontend and Caddy | 0 | 2 | 8 | 0 | 1 |
| ML | 0 | 47 | 62 | 74 | 12 |
| PostgreSQL | 1 | 65 | 161 | 162 | 22 |

The separate frontend npm audit, which does not measure OS image packages, reported two High findings (React Router and Zod), one Moderate and zero Critical in the production dependency tree. The registry recommended major upgrades of React Router DOM and Zod. They require a separate compatibility review. [Fresh unfiltered Trivy reports](https://github.com/OOO-Vector/Diplom/actions/runs/47337822067/artifacts/15844295613)

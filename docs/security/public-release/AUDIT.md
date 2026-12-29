# Public release security audit — 5 December 2026

**Disposition: NO-GO for unrestricted public deployment.** Compatible fixes reduce exposure, but PostgreSQL still contains a Critical libxml2 finding and the candidate set retains High findings. No risk exception, live deployment, firewall change, production-secret change, or Google review submission was performed.

Scope: `fix/public-release-security`, based on upstream `develop` at `d5f9266`. The parallel GitHub acceptance branch and backend expertise evidence indexes/reports are untouched. This review follows SRS FR-AUTH-001–007, FR-UI-001/003 and DEC-13-R1. Email/password self-registration remains open; evaluator mode remains disabled by default. No invitations, guest accounts, lifetime AI quota, CAPTCHA, mandatory email verification or external identity provider was introduced.

**PR #96 follow-up:** candidate artifact publication is now separate from public deployment approval. Complete scans with known findings may be published under an explicit candidate namespace/status for controlled private acceptance. Failed or incomplete scanning still prevents publication. Public deployment remains NO-GO for the default images. See [release process](RELEASE_PROCESS.md), [alternative-base investigation](ALTERNATIVES.md), and [follow-up evidence](REVISION2_RESULTS.md). The initial audit measurements below are preserved, not replaced by unvalidated alternative images.

## Prioritized findings and changes

| Severity | Finding | Disposition |
| --- | --- | --- |
| Critical (scanner) | PostgreSQL libxml2 CVE-2026-6653 remains installed. | Unresolved release blocker. Debian Trixie has no established supported fix. Do not mix unstable distribution libraries into the database image or suppress the finding. |
| High | Release publishing previously built and pushed images without scanning those exact images. A separate assessment workflow could not prevent publication. | Fixed: scan all four exact archives, validate config/layer identity and complete evidence before candidate publication. Critical/High findings remain explicit public-deployment blockers, not candidate-publication blockers. No severity changes or ignore rules. |
| High, availability | Per-IP/account authentication limits do not bound simultaneous Argon2 allocations across many attacker IPs/accounts. | Fixed: shared nonblocking capacity of four hash operations across registration and login, including unknown-account dummy checks. Saturation returns the existing 429 response with Retry-After. Permits are released on failure. Hash algorithm, parameters, hashes and session semantics are unchanged. |
| High (scanner) | Caddy's x/net v0.60.0 contains CVE-2026-78661. | Fixed: standard Caddy v2.11.9 rebuilt with pinned Go 1.26.11 and x/net v0.62.0. All 136 standard modules remain. Fresh scan removes this finding. |
| High (scanner) | PostgreSQL retained unused GPG utilities with CVE-2026-24882. | Fixed by removing seven unneeded runtime packages, without autoremove or removal of PostgreSQL libraries, entrypoint, gosu or pgvector. Seven High package matches removed. |
| Medium, build hygiene | Direct frontend Docker builds could copy local node_modules, dotenv files and test output into the builder. | Added `.dockerignore`. Production mode remains explicitly forced. Clean CI archive builds were already less exposed; no credential leak was observed. |
| High (scanner), residual | Caddy JOSE v3, PostgreSQL and ML OS libraries remain affected. | Full inventory retained; applicability below. These findings block public deployment; fully scanned candidates remain eligible for controlled private testing. |

The frontend chat fixture timed out while loading its lazy Markdown chunk. Preloading that chunk before UI assertions fixes the reproducible test timing failure without removing assertions. Disposable PostgreSQL test fixtures now accept `TEAMAI_TEST_POSTGRES_IMAGE` and use tmpfs; this permits testing the actual candidate and avoids host fsync stalls. Production data volumes and Compose persistence are unchanged. The new security class is included in the business coverage inventory and isolated unit suite.

## Independently measured images

Trivy 0.74.0, vulnerability DB updated **2026-12-05 19:07:50 UTC**, downloaded during this audit; Java DB updated 2026-12-05. Scans include all severities and packages. Counts represent package/target matches, not unique CVEs. No `--ignore-unfixed`, severity override or ignore file was used.

| Image | Before Critical / High | Rebuilt Critical / High | Rebuilt Medium / Low / Unknown |
| --- | ---: | ---: | ---: |
| Backend | 0 / 0 | 0 / 0 | 124 / 12 / 0 |
| Frontend / Caddy | 0 / 2 | 0 / 1 | 6 / 0 / 1 |
| PostgreSQL / pgvector | 1 / 65 | 1 / 58 | 154 / 141 / 22 |
| ML inference | 0 / 47 | 0 / 47 | 62 / 74 / 12 |

Before images are the locally available `teamai/backend:public-mvp-local`, `teamai/edge:public-mvp-local`, `teamai/postgres:verify`, and `team-ai-ml:exp15`, scanned afresh. They are **not claimed to be a live VM inventory**. All four candidates were rebuilt locally. The model/preprocessing and Python dependency locks were not changed.

[Scan summary](evidence/scan-summary.json) records image IDs, scan timestamps and SHA-256 of each original report. Eight `*.json.gz` files preserve complete before/after Trivy JSON; decompress with `python -m gzip -d FILE.json.gz`. [All remaining findings](evidence/remaining-findings.csv) lists every severity, target, package, installed/fixed version, title and primary advisory URL. [Scanner metadata](evidence/trivy-version.json) records database freshness. Local IDs are evidence identifiers, not registry pull references.

## Remaining CVEs and runtime applicability

Every remaining Critical/High row has an empty fixed-version field in these scans. That means no fix was supplied for the installed package line by this database, not that upstream fixes cannot exist. The table groups duplicate source-package matches; exact rows remain in the CSV and raw reports.

| Advisory / family | Runtime assessment and mitigation |
| --- | --- |
| CVE-2026-6653, libxml2 | XML parsing use-after-free; PostgreSQL links libxml2 and supports SQL/XML, so this is not dismissed as a build-only dependency. Reviewed application queries are parameterized and expose no arbitrary SQL/XML interface. Private DB networking and scoped application grants reduce reachability but do not patch it. Requires a supported patched PG16/pgvector candidate or a separately reviewed ABI-compatible backport and complete retest. |
| CVE-2026-116587, go-jose/v3 | Crafted RSA JWK parsing can cause DoS. Current Caddy configuration serves files and reverse-proxies; it exposes no user JWK upload/authentication service. ACME/TLS management still uses bundled libraries, so configuration review is not proof of total unreachability. Upstream explicitly lists no patched v3 version. Keep the finding and upgrade via a compatible upstream Caddy dependency migration. |
| CVE-2026-74860, -86138, -86140, -86142, -86143, -86144, libxml2 | Python bindings, parser/XPointer, buffer handling and flag propagation issues. No application XML upload path or arbitrary SQL endpoint was found. PostgreSQL's native XML functionality remains present; limit DB access and do not claim these library findings are fixed. |
| CVE-2026-119373, -119374, -119379, SQLite | Malformed FTS5 indexes/session changesets. Application persistence uses PostgreSQL; no public SQLite import endpoint was found. Python/OS libraries retain SQLite, and untrusted model/cache/database artifacts must never be mounted. No trained-model replacement is proposed. |
| CVE-2026-76642, -78408, -78409, -78410, util-linux | Mount/nsenter/cgroup and privileged helper paths. No public mount or shell interface; ML is non-root, drops capabilities and has no-new-privileges. PostgreSQL's root startup and default capabilities mean its local attack surface is not equivalent to ML's. Do not use privileged containers or add host mounts. |
| CVE-2026-16742, systemd | Local systemd-homed privilege escalation. These containers start PostgreSQL/Python, not a homed service. Retained libraries/package matches still remain in evidence. |
| CVE-2026-54369, ACL | Local symlink traversal in ACL operations. No application ACL-management interface; exploitability generally requires a suitable local filesystem operation. Restrict writable mounts and host access. |
| CVE-2025-69720, ncurses | Terminal-data parsing buffer overflow. No public terminal service. Interactive administrative sessions and tools remain a possible local path. |
| CVE-2026-9538, Perl Archive::Tar | Malformed archive size DoS. No tar/Perl upload processing is used by the app. Do not process attacker archives using administrative utilities in these images. |

These are source/configuration-based reachability assessments, not exploit proofs or waivers. Medium/Low findings also remain, including backend OS packages; see the full CSV. Removing core OS packages or switching Debian major versions merely to reduce counts would introduce unvalidated compatibility risk.

Primary revalidation: [Debian libxml2 tracker](https://security-tracker.debian.org/tracker/CVE-2026-6653), [Go x/net advisory](https://pkg.go.dev/vuln/GO-2026-6860), [JOSE advisory](https://github.com/go-jose/go-jose/security/advisories/GHSA-mgcc-cww5-fp2q). Debian still marks Trixie vulnerable; x/net's fixed version is v0.62.0; JOSE v3 has no listed patch.

## Application security review

| Area | Actual implementation and remaining limits |
| --- | --- |
| Registration/passwords | `RegisterRequest` bounds email/name and requires 12–128 password code points, at most 512 UTF-8 bytes. `UserService` hashes before persistence; database enforces case-insensitive email uniqueness. Duplicate-email responses permit account enumeration; a documented product tradeoff, not an authentication bypass. |
| Argon2id | Spring Argon2 encoder: 16-byte salt, 32-byte output, parallelism 1, 19 MiB, 2 iterations. New shared capacity protects allocations; login uses a dummy hash for unknown accounts. |
| JWT | RSA >=2048, matching key pair checked; RS256 only; issuer, audience, key ID, UUID subject/JTI and strict maximum 900-second lifetime checked. Active-user filter rechecks account status. No remote JWK URL from token headers. |
| Refresh/revocation | Random 32-byte refresh credentials stored as SHA-256 digests, HttpOnly/Secure/SameSite=Lax cookie scoped to auth. Family locks serialize rotation; reuse commits revocation. Seven-day expiry. Logout revokes refresh family; already-issued access token lasts at most 15 minutes, as explicitly required by SRS FR-AUTH-003. |
| CSRF/CORS | Separate auth chain requires exact configured HTTPS Origin, CSRF token, bounded body and narrow credentialed CORS. Resource API uses explicit bearer tokens and no cookie authentication. Browser auth transport rejects redirects and non-HTTPS submission. |
| Tenant/object authorization | `ProjectAccess`, memory/planning/GitHub scopes verify actor membership, owner role and nested project identity. Mutations lock project state. Queued work rechecks authorization. Cross-project negative tests remain in the suite. |
| Rate limits/IP | Registration: 5/IP/minute and 30 global/minute. Login: 20/IP/minute and 5/account/minute. Bounded limiter maps fail closed at capacity. Caddy overwrites X-TeamAI-Client-IP from socket peer; production backend has no host port. Trust is valid only while no untrusted service can call the backend directly. Adding another ingress requires explicit trust-boundary review. Limits are single-instance and reset on process restart; do not horizontally scale without shared admission. |
| AI spending/concurrency | `AiSpendGuard` reserves conservative input-byte and maximum-output cost before each paid call using REQUIRES_NEW and atomic UTC daily UPSERT. Concurrent requests cannot oversubscribe the ledger; rollback/unknown provider outcome retains reservations; storage errors fail closed. Production requires the guard and zero budget disables paid requests. Rates must cover the selected model and be kept current. Conservative reservations are not a provider invoice or an exact billing-day guarantee. Existing operation/user admission and bounded workers remain. No lifetime per-user AI cap. |
| Uploads | 10 MiB file, 11 MiB multipart request, bounded extraction; text/PDF validation and extraction capacity remain. Caddy caps API bodies at 12 MiB, auth at 16 KiB, other routes use narrower streaming bounds. No uploaded filename is executed. |
| Prompt injection | Retrieved text/specifications are untrusted data; system templates, strict output schemas and validation constrain responses. Provider tools are empty; model output is not executed. Project-scoped retrieval and explicit backlog review precede publication. Markdown does not render attacker HTML/images/links as active content. Semantic manipulation remains possible: human review is still required. |
| GitHub | State is actor/project-bound and expiring; verifier protected at rest; S256 PKCE; exact HTTPS callback; no provider redirects; installation/repository authorization validated. HMAC-SHA256 webhook checks raw bounded bytes with constant-time comparison before parsing, plus delivery deduplication. No live GitHub write was performed by this audit. |
| Secrets/logs | Server-only provider/GitHub settings, read-only key mounts, credential DTO redaction, sanitized exception logging. Frontend contains no production API secrets. Protect operator env/key files and backups; Docker administrators can inspect environment settings. Actual production secrets were not opened. |
| HTTPS/CSP | Caddy HTTPS, HSTS, nosniff, DENY framing, referrer policy; CSP restricts scripts, connections, forms, base, frames and objects. GitHub API connection is explicitly allowed for the established callback flow. Local fonts; no external login-form submission. Search Console route and read-only mount retained. |
| Network/observability | Production overlay removes postgres/backend host ports; ML uses internal network and no host port. Caddy rejects Actuator/unknown API paths. Prometheus token protection and loopback-only Grafana remain; other telemetry services have no public host port. |
| Abuse/resource limits | Auth hash concurrency fixed; ML CPU/memory and inference concurrency, upload/body bounds, AI budgets and bounded streams remain. Bot-created accounts, persistent storage/log growth, distributed HTTP flooding and project creation can still consume finite VM resources. Monitor disk/CPU/429s and establish retention/operational response before public exposure. No CAPTCHA or artificial lifetime quota was added. |

## Verification

See [TESTS.md](TESTS.md) for completed initial-audit commands, counts and limitations. Tests use disposable containers, random fixture credentials and no paid AI calls. Model identity and preprocessing are preserved; schema tests ran against the rebuilt Debian PG16/pgvector candidate. The findings still fail the public-deployment vulnerability policy. Follow-up gate and alternative-base results are recorded separately.

## Compatibility and release decision

No Liquibase changes, PostgreSQL major upgrade, trained-model change, token-format change or public API change. Existing Trixie PG16 volumes remain at `/var/lib/postgresql/data`. Logical restore and container recreation must pass before any deployment. A legacy Bookworm data directory needs the existing logical migration/collation review; do not infer safety from PostgreSQL major version alone.

The Caddy binary is now locally rebuilt from standard upstream modules; repeat TLS/ACME staging, streaming, OAuth and signed-webhook acceptance for any later candidate. Public ACME issuance and the live DuckDNS warning were not tested from this private environment. Runtime GPG removal affects operators who use these tools inside the DB container; perform repository/package maintenance by rebuilding images.

**NO-GO remains until supported remediation and fresh scans clear the public-deployment vulnerability screen, acceptance is complete and the operator explicitly approves public exposure.** Candidate publication does not grant that approval. [Deployment/rollback](DEPLOYMENT.md) is a future operator procedure, not authorization or evidence of live changes. [Public acceptance and Google review checklist](ACCEPTANCE.md) includes the remaining operator steps.

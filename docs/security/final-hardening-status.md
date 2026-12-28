# Final hardening status — 2026-12-10

The December 13 follow-up records the Caddy dependency remediation, Debian ML runtime assessment, and unfiltered candidate scan. [Candidate remediation](public-release/CANDIDATE_REMEDIATION.md).

## Combined PR #99 verification

The tested merge revision is [`f977ca49d0955eb79b68b5a52f549ea1f88783b7`](https://github.com/OOO-Vector/Diplom/commit/f977ca49d0955eb79b68b5a52f549ea1f88783b7). It combines the previous security head `ac7b01a` with `develop` at `27ad879`, which includes PRs #101 and #102. Git reported no unmerged paths. The merged frontend source and tests match `develop`, and the security branch's dependency lockfile, test configuration, Alpine recipe, release workflows, Liquibase changesets and frozen ML files retained their existing contents.

| Check | Result on the merged tree |
| --- | --- |
| Frontend dependency installation and audit | `npm ci` installed 490 packages. A separate online `npm audit --audit-level=low` reported zero vulnerabilities. The lockfile uses Vite 6.4.6, Vitest 4.1.12 and the matching V8 coverage plugin. npm reported deprecation warnings for ESLint 9 and `whatwg-encoding`. |
| Frontend quality | ESLint, TypeScript, the production build and `git diff --check` passed. Vitest passed **60** tests with **72.59%** line coverage (1,995/2,748) against the unchanged 70% gate. Coverage counters use Vitest 4 and its V8 remapping. |
| Playwright | **21** passed on the isolated HTTPS stack with the merged production bundle and a local Debian PostgreSQL fixture. The opt-in live Assistant scenario was skipped. Real server cases covered ADR discard and persistence, membership revocation, specification versions and authenticated SSE. Controlled API cases covered operation recovery, dependency correction, historical citation navigation and the polished layouts. The standalone frontend-quality mode separately passed **6** cases with **16** server or live cases skipped by configuration. |
| Backend quality on Alpine | `gradlew.bat clean check bootJar jacocoUnitTestReport` passed on Java 21 with the locally built PostgreSQL 16/pgvector candidate in Testcontainers. JUnit recorded **539** regular, **51** schema, **7** security and **375** isolated unit cases, with zero failures, errors or skips. The isolated suite overlaps with the regular suite. OpenAPI validation and both combined coverage gates passed. Combined business-module line coverage was **93.89%** (4,106/4,373). Isolated business-responsibility line coverage was **77.27%** (3,127/4,047). |
| PostgreSQL migration and rollback | Built the Alpine PostgreSQL 16/pgvector candidate locally. `deployment/verify-postgres-restore.sh` passed Debian → Alpine with application-role authentication and Alpine → Debian reverse restore on synthetic data. The rehearsal compared Liquibase, schema, role and case-folding fixtures. The libc collation order differed as expected and the existing all-account rehearsal remains required before cutover. |
| ML quality | Built the test image from the merged recipe. All **24** offline ONNX and private contract tests passed, with **81.54%** coverage. The fixture suite uses controlled NLI behavior. |
| Pinned NLI and ONNX | The rebuilt runtime loaded the pinned local NLI snapshot and completed its startup prediction in a container with `--network none`. Hugging Face reported a non-blocking permission warning for a metadata tree file in the read-only Windows bind mount. The weights and actual prediction loaded successfully. |
| Release assessment tests | The **12** tests in `deployment/test_release_scans.py` passed. |

GitHub Actions passed frontend quality, ML quality, production container verification, observability configuration, the dependency scan and the secret scan on the tested merge. The separate Backend Quality run initially received HTTP 429 from Maven Central while resolving Gradle dependencies and was retried. [Frontend](https://github.com/OOO-Vector/Diplom/actions/runs/48643425610), [ML](https://github.com/OOO-Vector/Diplom/actions/runs/48643425551), [Compose and Alpine tests](https://github.com/OOO-Vector/Diplom/actions/runs/48643425683), [observability](https://github.com/OOO-Vector/Diplom/actions/runs/48643425832), [dependency scan](https://github.com/OOO-Vector/Diplom/actions/runs/48643425921), [secret scan](https://github.com/OOO-Vector/Diplom/actions/runs/48643425760), [Backend Quality](https://github.com/OOO-Vector/Diplom/actions/runs/48643425565).

## Combined candidate scan

The scan-only workflow ran with `publish=false` on `f977ca49d0955eb79b68b5a52f549ea1f88783b7`. Attempt 1 stopped at Gradle dependency resolution with Maven Central HTTP 429. Attempt 2 passed backend verification on Alpine PostgreSQL, built and scanned all four archives, and retained the evidence. Both publication steps were skipped. Trivy 0.74.0 used the vulnerability database updated on 2026-12-10 at 19:09:16 UTC. [Workflow attempt 2](https://github.com/OOO-Vector/Diplom/actions/runs/48643406881/attempts/2), [exact scan artifact](https://github.com/OOO-Vector/Diplom/actions/runs/48643406881/artifacts/16455327951).

| Candidate | Config digest (SHA-256) | Critical | High | Medium | Low | Unknown |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| Backend | `244af95700f7fc44fc56c6f815c5f9ba4957ad84d471fc1e9f730754df000592` | 0 | 0 | 122 | 12 | 6 |
| Frontend | `c51d669fe8f8918a0829dc4c3514ad835ad5252b74e12cfc45c10acb1607d3c9` | 0 | 1 | 6 | 0 | 9 |
| PostgreSQL (Alpine) | `8f4f833780a7ab2650b31f7cb388902278945d750993844963cfa634e68f95a4` | 0 | 0 | 0 | 0 | 7 |
| ML inference | `8dcb53c0de9c8e032d1dad5fff869db61b6e7d9bd0b1d4df209c3608efd61844` | 0 | 43 | 54 | 69 | 18 |
| **Total package/target matches** | | **0** | **44** | **182** | **81** | **40** |

The High rows represent 12 distinct CVEs. The frontend finding is `CVE-2026-116587` in `go-jose/v3` v3.0.5. The ML findings affect Debian ACL, ncurses, SQLite, systemd/udev, util-linux and Perl packages. Trivy reported no fixed version for the installed package lines in any of the High rows. The Alpine PostgreSQL scan did not report the Debian libxml2 finding `CVE-2026-6653`. Its seven Unknown rows cover Go standard library and `golang.org/x/sys` advisories in the image helper. Keep those rows in the release inventory for review. [Package-level scan reports](https://github.com/OOO-Vector/Diplom/actions/runs/48643406881/artifacts/16455327951).

`python deployment/check-release-scans.py EVIDENCE_DIRECTORY --purpose public` validated the downloaded artifact and returned exit code `1` for the policy decision **NO-GO** (`deployment_authorized=false`). The existing High gate blocks public deployment. The release owner still needs the protected all-account PostgreSQL case-folding rehearsal before any Alpine cutover. The completed restore checks used synthetic data. [Alpine migration and rollback procedure](public-release/POSTGRES_ALPINE_MIGRATION.md).

## PostgreSQL release qualification

PR #101 is merged into this branch. The verified Debian-to-Alpine rehearsal and reverse restore passed at `987a1e1`, along with schema and targeted application tests. The exact scanned Alpine 3.24.4 image config digest was `sha256:477dcabd347b0f27bbe170c91daeb78d9d52b2bf074fc75aee43314266610fb0`. Trivy 0.74.0 with the database updated 2026-12-09 at 13:20:02 UTC found zero Critical or High and seven Unknown entries in the Go helper. The artifact includes the complete inventory and fixed versions. [Qualification run](https://github.com/OOO-Vector/Diplom/actions/runs/48350428032), [exact scan artifact](https://github.com/OOO-Vector/Diplom/actions/runs/48350428032/artifacts/16309970437).

Both fixture databases report `en_US.utf8` with the libc provider. Debian reports collation version `2.41`; Alpine reports no version. The sample order changes from `a,A,ä,é,z,Z` to `A,Z,a,z,ä,é`. Most reviewed application lists use timestamps, numeric versions, or UUID tie-breakers. Email lookup and its case-insensitive unique index both depend on PostgreSQL `lower(email)`. The updated rehearsal compares this expression for existing fixtures and representative Unicode inputs. The operator must also compare it for every existing account on a protected rehearsal copy before approving migration.

The proposed release uses the Alpine recipe for the scan-only candidate, full backend quality checks, and Compose application acceptance. At `9426095`, the full backend gate passed using the exact PostgreSQL candidate later scanned by Trivy. Compose passed both logical restore directions, source and restored role and predicate comparisons, Unicode email case-folding fixtures, and the targeted Alpine schema and application tests. All 13 server-backed Playwright cases passed, including the new ADR and project membership workflows from PR #101. Frontend quality separately passed 60 unit tests at 72.56% line coverage. [Production container verification](https://github.com/OOO-Vector/Diplom/actions/runs/48594057539), [frontend quality](https://github.com/OOO-Vector/Diplom/actions/runs/48594057332).

The [Alpine migration and rollback procedure](public-release/POSTGRES_ALPINE_MIGRATION.md) requires a fresh persistent volume, verified logical backups and preservation of the Debian image references and volume. The account compatibility check on a protected production-data rehearsal copy remains a release-owner prerequisite.

## Pre-integration candidate evidence

| Component | Debian-era baseline Critical / High | Pre-integration Critical / High | Exact image config digest |
| --- | ---: | ---: | --- |
| Backend | 0 / 4 | 0 / 0 | `sha256:f52727500eaca6c4983d738063bcce9fe13b3c9e32e3ddd877634fad34f579ba` |
| Frontend / Caddy | 0 / 1 | 0 / 1 | `sha256:80c1b499f246b59c48ada1bb581024492c9d058dbcda66ec7f0a7636b1cef097` |
| PostgreSQL / pgvector | 1 / 62 | 0 / 0 | `sha256:4ac5297b2b517871d0e4a58a2958b0d40a877e692eee78eb0bdbd4c8e4ebeb99` |
| ML inference | 0 / 49 | 0 / 43 | `sha256:086c9f9d3b330c93f788fb044405d009a22de48983f9180239f87be7d7560c12` |

Trivy 0.74.0 used database schema 2 updated on 2026-12-10 at 13:11:34 UTC. This set had zero Critical and 44 High package matches across 12 distinct High CVEs. Alpine PostgreSQL had seven Unknown findings in the Go helper. The 44 High entries had no fixed version listed by this scan. Caddy retained CVE-2026-116587, and ML retained 11 High advisories affecting Debian OS packages. Publication was disabled. The config digests identify the scanned archives. [Verified scan artifact](https://github.com/OOO-Vector/Diplom/actions/runs/48594184304/artifacts/16429926297).

**NO-GO for production deployment.** The PostgreSQL fixture qualification passed and the Alpine candidate removes the Debian Critical finding. The strict public screen continues to block deployment on the remaining High findings.

The original base was `48cb7c6` on `develop`. The remediation baseline was `4970b88`, and the intermediate Debian image revision was `56b01bd`.

## Evidence

| Component | Historical rebuilt Critical / High | December 9 baseline | Intermediate Debian candidate |
| --- | ---: | --- | --- |
| Backend | 0 / 0 | 0 / 4 | 0 / 0 |
| Frontend / Caddy | 0 / 1 | 0 / 1 | 0 / 1 |
| PostgreSQL / pgvector | 1 / 58 | 1 / 62 | 1 / 58 |
| ML inference | 0 / 47 | 0 / 49 | 0 / 47 |

The fresh baseline contains 1 Critical and 116 High package/target matches, covering 1 distinct Critical CVE and 19 distinct High CVEs. Trivy 0.74.0 used vulnerability DB schema 2, updated 2026-12-09 at 13:20:02 UTC. The downloaded archive contains the full reports, config digests and scanner metadata. The independent `develop` run reported identical severity counts. [Downloaded baseline artifact](https://github.com/OOO-Vector/Diplom/actions/runs/48333437915/artifacts/16299863323), [develop scan](https://github.com/OOO-Vector/Diplom/actions/runs/48333430938).

The only Critical/High advisory with populated fixed versions in the fresh report was CVE-2026-136270. It accounts for 10 package matches. Backend glibc packages were at `2.43-2ubuntu2.7`, PostgreSQL packages at `2.41-12+deb13u4`, and ML packages at `2.41-12+deb13u5`. The Dockerfiles now upgrade those packages from the existing distro repositories and enforce minimum fixed versions `2.43-2ubuntu2.8` or `2.41-12+deb13u6`. [Ubuntu security notice](https://ubuntu.com/security/notices/USN-9730-1), [Debian security tracker](https://security-tracker.debian.org/tracker/CVE-2026-136270).

The patched scan verified the four built archives and recorded a reduction of 10 High package matches. The strict public screen returned NO-GO. [Patched scan evidence](https://github.com/OOO-Vector/Diplom/actions/runs/48336999410/artifacts/16303213113).

Historical counts are package/target matches. The 106 High rows represent 18 distinct CVEs across images. Trivy 0.74.0 used the DB updated on 2026-12-05 at 19:07:50 UTC. The [full historical reports and image IDs](public-release/evidence/scan-summary.json), [scanner metadata](public-release/evidence/trivy-version.json), and [finding-level data](public-release/evidence/remaining-findings.csv) retain the exact versions and available fix information. The [historical audit](public-release/AUDIT.md) documents runtime relevance for libxml2 in PostgreSQL, JOSE in Caddy, and the remaining ML and OS packages.

Debian still lists Trixie libxml2 as affected by CVE-2026-6653. The go-jose maintainers list a fix in v4.1.6 and no patched v3 release. Caddy v2.11.9 still includes v3.0.5 alongside the fixed v4 release. Keep the existing TLS configuration and treat the finding as open until a supported Caddy and Smallstep dependency combination removes v3. The production Caddy serves static files and proxies the API; it exposes no application endpoint for submitting JWKs. [Debian security tracker](https://security-tracker.debian.org/tracker/CVE-2026-6653), [go-jose advisory](https://github.com/go-jose/go-jose/security/advisories/GHSA-mgcc-cww5-fp2q), [Caddy v2.11.9 dependencies](https://github.com/caddyserver/caddy/blob/v2.11.9/go.mod), [Smallstep migration issue](https://github.com/smallstep/certificates/issues/2847).

### Frontend dependency audit

The online npm audit reproduced 17 package findings in the baseline lockfile, including four Critical and one High. The Critical package entries were Vitest, its coverage plugin, tinypool and cross-spawn. Vite was High. These entries are in development or build tooling. The Caddy image receives the built static files. Vite 6.4.6, Vitest and its coverage plugin 4.1.12, typescript-eslint 8.75.0 and cross-spawn 7.1.2 resolve the findings in the updated lockfile. Online npm audit returned zero findings after those updates. The coverage include paths and 70% line threshold remain enforced. [Vite advisory](https://github.com/vitejs/vite/security/advisories/GHSA-p4f5-76q4-ffq7), [Vitest advisories](https://github.com/vitest-dev/vitest/security).

### ML runtime

The 47 residual High entries cover 11 distinct CVEs on Debian packages. The largest group is 36 entries for four util-linux advisories. The other entries are in ACL, ncurses, SQLite, systemd/udev and Perl packages. Some fixed versions are available in Debian testing or unstable; the reviewed Trixie package lines remain affected. The ML runtime now attempts to purge only the separate mount tools package if dpkg accepts removal without changing other packages. Python dependencies, model and preprocessing remain identical. The service runs non-root on a private network with dropped capabilities, no-new-privileges, a read-only root filesystem and read-only model cache. [Debian util-linux tracker](https://security-tracker.debian.org/tracker/CVE-2026-78410), [SQLite tracker](https://security-tracker.debian.org/tracker/CVE-2026-119373), [Perl tracker](https://security-tracker.debian.org/tracker/CVE-2026-9538).

The [historical Alpine PostgreSQL trial](public-release/REVISION2_RESULTS.md) removed CVE-2026-6653 from that trial image. The CI check tests a logical restore from a migrated Debian fixture database into an empty network-isolated Alpine PostgreSQL 16 instance. It compares Liquibase checksums, extension versions, constraints, role memberships and sample records, then exercises pgvector and application-role authentication. Schema and application integration tests also target the Alpine image independently. The Debian image is retained as the rollback source and the Alpine candidate requires verified migration evidence. The ML Alpine trial could not provide the required ONNX Runtime binary.

## Changes and verification

The release workflow accepts a manual scan-only run for `fix/security-hardening-final`. Both publication steps require `develop` or `main`. The strict public assessment and evidence validation are unchanged.

- All 12 local release evidence tests passed with `py -3.11 deployment/test_release_scans.py`.
- Backend quality passed, including schema tests, OpenAPI and coverage gates. Business modules reached 93.85% line coverage. [CI run](https://github.com/OOO-Vector/Diplom/actions/runs/48333220023).
- Frontend quality passed with 75.36% line coverage and six Playwright tests. The local production dependency audit reported zero findings. [CI run](https://github.com/OOO-Vector/Diplom/actions/runs/48333220031).
- ML quality passed all 24 tests with 81.54% coverage. The isolated production stack passed and booted the pinned NLI and ONNX runtime offline. [ML run](https://github.com/OOO-Vector/Diplom/actions/runs/48333724964), [Compose run](https://github.com/OOO-Vector/Diplom/actions/runs/48333219970).
- Dependency scanning succeeded after retrying a Maven Central resolution failure. Secret scanning produced a redacted report for manual triage. The artifact contents remain unverified in this report. [Dependency run](https://github.com/OOO-Vector/Diplom/actions/runs/48333731466), [secret scan](https://github.com/OOO-Vector/Diplom/actions/runs/48333219908).

The CI results above apply to the scan-only baseline. The first patched production verification run failed during Alpine role restoration. PostgreSQL 16 recognizes the cluster bootstrap identity when replaying membership grantors. The restore check now initializes the target with the same bootstrap role name, skips its single duplicate creation statement, and checks grantor identities and the ADMIN, INHERIT and SET options against the source. The subsequent attempt stopped at a Go checksum-service stream error before the restore ran. The expanded fixture check compares indexes, functions, triggers and table counts, records actual locale and sample ordering, and rehearses a reverse logical restore into a separate Debian database. [Initial run](https://github.com/OOO-Vector/Diplom/actions/runs/48336869619), [interrupted verification](https://github.com/OOO-Vector/Diplom/actions/runs/48344688130).

No new application-level defect is confirmed. PostgreSQL and Java major versions, pgvector, Liquibase changesets, Python locks and frozen EXP-15 artifacts are unchanged. Historical auth, API, GitHub, frontend and ML results are recorded in [TESTS.md](public-release/TESTS.md).

## Reproduce and qualify a candidate

1. Run **Build, scan and optionally publish candidates** with `publish=false` on `develop` for the baseline and on `fix/security-hardening-final` for the proposed revision. Check the source revision in each evidence artifact. Retain the report, config digest, package-level findings and vulnerability DB metadata for each image. Count distinct CVE IDs across images separately from package/target matches.
2. Run the existing dependency and redacted secret scans. Run the strict public assessment with `python3 deployment/check-release-scans.py EVIDENCE_DIRECTORY --purpose public`. Reassess the historical blockers using the exact candidate results before choosing dependency or image changes.
3. Run backend and frontend quality gates, ML prediction compatibility, OpenAPI validation, database integrity and an isolated Compose smoke test. Verify registration, login, projects, decomposition, Project Memory, Conflict Detection, AI Assistant, GitHub integration and analytics using fixtures. Follow [release acceptance](public-release/ACCEPTANCE.md) and obtain the release owner's decision for the exact tested digests.
4. Follow the [deployment and rollback runbook](public-release/DEPLOYMENT.md). Retain previous immutable image references and a verified logical backup before deployment. Roll back to the recorded compatible images and restore data only if the runbook requires it.

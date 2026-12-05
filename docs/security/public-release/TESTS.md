# Verification results — 5 December 2026

This document records the initial audit. The release policy was subsequently separated into candidate evidence and public deployment screens; see [follow-up results](REVISION2_RESULTS.md) for the current gate tests and alternative-base investigation. Initial application/ML test results do not validate the Alpine trial.

All checks below ran locally against this branch. No paid OpenAI call, production VM mutation, live GitHub issue publication or Google review submission occurred. [Machine-readable test counts](evidence/test-summary.json), [scan summary](evidence/scan-summary.json) and compressed complete scan/coverage reports accompany this document.

| Check | Result |
| --- | --- |
| Backend `gradlew check bootJar jacocoUnitTestReport` | PASS; 539 main-suite tests, 51 schema tests, 7 security-spike tests; zero failed/skipped. Includes authentication/session/tenant isolation, uploads, GitHub signatures/PKCE, concurrent persistent spend reservations and failure handling. |
| Final isolated `gradlew jacocoUnitTestReport` | PASS; 375 in-process unit tests, including the new hash-capacity regression. Business responsibility scope: **3126/4047 lines = 77.24%**. No existing scope exclusion was added; the new admission class is included. |
| Existing integrated coverage gates | PASS; core 97.99%, seven business modules 93.94%; thresholds 70% core and 80% business unchanged. Whole-backend coverage 93.94%. |
| OpenAPI | PASS via existing `openApiValidate` task and pinned Redocly validation of both contracts. Runtime contract tests remain in the main suite. |
| PostgreSQL migration compatibility | PASS against `teamai/public-audit-postgres:candidate` using `TEAMAI_TEST_POSTGRES_IMAGE`; clean install, upgrade/grants/constraints and pgvector tests. Disposable test data on tmpfs; no persistent-volume claim is inferred from those tests. |
| Frontend unit/coverage | PASS, 59 tests across 13 files; **7012/9304 lines = 75.36%**, above unchanged 70% threshold. |
| Frontend lint/build | PASS, `npm run lint`, `npm run build` (TypeScript + Vite). |
| Frontend production dependency audit | `npm audit --omit=dev --json`: **0 findings**, all severities. Separate from OS/Caddy image scans. |
| Production auth browser security | PASS, 5 tests: login/register identity and same-origin HTTPS credentials, auth redirect refusal, HTTP credential refusal, CSP/GitHub callback. |
| Default complete Playwright suite | 6 passed, 8 skipped by existing environment guards. No skipped test is claimed as executed. Production-stack acceptance is separately reported below. |
| Browser acceptance against production candidates | PASS, 8 tests: real registration/login/project/upload/reload plus seven deterministic production UI/REST/SSE fixture checks. |
| ML tests | PASS, 23 passed, 1 skipped; **81.54%** coverage, above unchanged 70% gate. Test image rebuilt; network disabled during tests. Existing optional skip is not claimed as runtime validation. |
| Frozen model runtime | PASS: rebuilt production ML image loaded frozen ONNX/preprocessing and pinned NLI cache under `--network none`. Compose readiness/restart also passed. No retraining, replacement or dependency-lock changes. |
| Four candidate image builds/scans | PASS as initial measurements. Backend 0/0, frontend 0/1, PostgreSQL 1/58, ML 0/47 Critical/High. These findings block public deployment. |
| Initial release gate regression tests | PASS, 2 tests under the initial publication policy; superseded by the follow-up candidate/public separation tests. |
| Release workflow syntax | PASS with `rhysd/actionlint:1.7.7 -shellcheck=`. ShellCheck was not run by this invocation. |
| Staged secret scan | PASS with Gitleaks 8.30.0 on the exact staged text diff; no leaks found. Production secret files were not read or scanned. |
| Isolated production Compose | PASS: actual rebuilt images, TLS-validated register/login/project/SSE, signed ping webhook through Caddy, GitHub key/callback wiring, private service ports, byte-exact Search Console file before/after edge recreation, logical backup/restore, PostgreSQL volume persistence after recreation, and ML readiness after restart. Restored probe `26\|t\|42\|1`: 26 migrations, vector installed, marker 42, one expected project. |

The final browser registration/upload and fixture-based UX run against the production candidate is recorded in `evidence/production-browser.txt`. UX fixture tests validate the production frontend with deterministic REST/SSE interception; they are not evidence of live AI/GitHub calls. The specification test uses real local registration, login, project creation, upload and persistence across reload.

## Reproduce

On a Docker-capable workstation with JDK21, Node24 and Python:

```bash
docker build -t teamai/public-audit-postgres:candidate -f database/Dockerfile.release database
(cd backend && TEAMAI_TEST_POSTGRES_IMAGE=teamai/public-audit-postgres:candidate \
  ./gradlew check bootJar jacocoUnitTestReport --console=plain)
(cd backend && python tools/business_logic_coverage.py build/reports/jacoco/unitTest/jacocoUnitTestReport.xml)
(cd frontend && npm ci && npm run lint && npm run build && npm run test:coverage)
python deployment/test_release_scans.py
docker build --target test -t teamai/public-audit-ml:test ml
docker run --rm --network none teamai/public-audit-ml:test
```

For Linux Compose acceptance, build the existing verification tags and run the checked-in `deployment/verify.sh` on an isolated host, following `.github/workflows/containerization.yml`. That script generates random credentials and a separate Compose project. Provision the pinned NLI cache first; do not use production env files or volumes. Enable `TEAMAI_BROWSER_SMOKE=true` for browser verification.

Local Windows execution used an equivalent Python driver in the ignored `audit-local/` directory because the shell script assumes Unix paths. It called the unchanged `deployment/https-smoke.py`, native Docker Compose, `pg_dump`/`pg_restore`, and CA-validating Python TLS. Private random fixture keys and dumps remain outside tracked evidence. The final stack was stopped, and no existing volume was deleted.

Initial scan command pattern (use an empty evidence directory and a dedicated scanner cache; repeat for all four images). For publication, use the complete identity-recording workflow in [RELEASE_PROCESS.md](RELEASE_PROCESS.md), not these raw scans alone:

```bash
docker save IMAGE -o /absolute/evidence/image.tar
docker run --rm -v /absolute/evidence:/scan aquasec/trivy:0.74.0 \
  --cache-dir /scan/cache image --input /scan/image.tar --scanners vuln \
  --list-all-pkgs --timeout 10m --format json --output /scan/COMPONENT.json
```

Use component names `backend`, `frontend`, `postgres`, `ml-inference`. Preserve reports before rerunning with a newer database. The audit's raw reports are gzip-compressed without filtering; SHA-256 values refer to decompressed bytes.

## Limitations and initial failures

The initial backend run on host-backed Docker storage was interrupted after repeated fsync stalls; it is not counted as a pass. The complete candidate run passed using disposable tmpfs test storage, and a separate persistent-volume Compose restore/recreation check passed. The first frontend chat run failed while loading a lazy Markdown chunk; its fixture now preloads that chunk and retains all content/safety assertions. Windows curl attempts failed private-CA revocation/backend handling; final TLS checks used Python with certificate validation enabled. A verification-file comparison was corrected to compare bytes rather than Windows-normalized text.

Live public ACME issuance, DuckDNS reputation, Google Search Console status, production VM resource capacity, provider billing accuracy and paid end-to-end AI operations are not established by these local tests. Existing live acceptance is separate evidence. Fresh hosted CI results on the PR must be reviewed before merge/release; local success does not replace that review.

# Historical verification provenance

Reviewed on 4 December 2026 (Europe/Vilnius). This is a recount of existing evidence, not a new test execution.

| Field | Verified value |
| --- | --- |
| Repository | `OOO-Vector/Diplom` |
| Workflow | [Backend quality, run 47337821948](https://github.com/OOO-Vector/Diplom/actions/runs/47337821948) |
| Result | Completed / success; verification, summary and upload steps successful |
| PR source head | `c530b01ffd15b743508ca8c65deccc9e0d5dae96` |
| Actual checkout in job log | `d51e3e6ff6e770570bedce635c37d06b3dffba62` (`refs/pull/84/merge`) |
| Merge base in checkout message | `dbdd4028b792e5f408c7e289ec43c5da07334552` |
| Job | `145057615373` |
| Artifact | [15843560270](https://github.com/OOO-Vector/Diplom/actions/runs/47337821948/artifacts/15843560270), `backend-quality-d51e3e6ff6e770570bedce635c37d06b3dffba62` |
| API-reported archive size | 1,807,877 bytes |
| API-reported archive SHA-256 | `cffcaa40252e88ef5771aae22d1c7bd9332acb99baa1ab18c3eb49b22bd7064d` |
| Availability when reviewed | `expired=false`; downloaded and XML inspected |
| Created / scheduled expiry (UTC) | 2026-12-04 12:52:51 / 2027-01-18 12:52:50 |

The archive digest is GitHub metadata, not a locally recomputed ZIP digest: the local CLI download extracted files. Each inspected JUnit XML and the JaCoCo XML have independently calculated hashes in [verification-summary.json](verification-summary.json). Raw JUnit output can contain fixture payloads and is deliberately not copied into the dossier. The sanitized summary contains class names, counters and hashes only.

## Exact composition

The downloaded XML contains 217 main `test` cases, 51 `schemaTest` cases and 7 `securitySpike` cases: **275**, with zero failures, errors or skips. Source inheritance from `ProjectApiTestSupport`, `AuthApiTestSupport` or `PostgresTestSupport` identifies 137 PostgreSQL integration cases in the main suite. The remaining 80 include isolated domain/service tests, provider adapter and validation/library/logging checks. They must not be collectively relabelled as pure unit tests.

JaCoCo reports whole-backend LINE 4,043 covered / 4,404 total = 91.80%; business LINE 3,776 / 4,120 = 91.65%. The workflow log independently prints the same business counters. Gradle's report consumes `test.exec`, produced by the combined main task. `schemaTest` and `securitySpike` counts are separate from that coverage measurement. The independent unit audit is tracked separately in [Business logic unit coverage remediation](BUSINESS_LOGIC_REMEDIATION.md).

## Relationship to deployment

Application baseline/deployed revision supplied by operator: `9fd7a0208a1e48b89d443b4636c8176e53f48733`.

Local Git object comparison of historical PR head `c530b01` and baseline `9fd7a02` returned:

| Path | Git tree SHA at both revisions |
| --- | --- |
| `backend/` | `900697b6a901bf48d30b2908cdb0c688fbab53bb` |
| `docs/api/` | `76f3d3a93b89aa8afd29d45e761d64ce4eb9edb7` |

`git diff c530b01 9fd7a02 -- backend docs/api .github/workflows/backend-quality.yml` was empty. These comparisons establish unchanged relevant source between the PR head and deployment baseline; the synthetic merge SHA remains the actual tested checkout. No claim is made that the entire repository or runtime environment was identical, or that this review reran tests on the deployed host.

## Reproduce the recount

Download the named artifact with authorized GitHub read access. From repository root at the reviewed baseline or this documentation branch:

```bash
gh run download 47337821948 --repo OOO-Vector/Diplom --name backend-quality-d51e3e6ff6e770570bedce635c37d06b3dffba62 --dir /path/to/evidence
python docs/expertise/backend/submission/tools/summarize_evidence.py /path/to/evidence /path/to/recount.json
python backend/tools/coverage_summary.py /path/to/evidence/reports/jacoco/test/jacocoTestReport.xml
git rev-parse c530b01:backend 9fd7a02:backend c530b01:docs/api 9fd7a02:docs/api
```

Retain an authorized offline copy before expiry. The [summarizer source](../tools/summarize_evidence.py) and summary make the classification reviewable. The older 267-test, 91.60% report in [historical testing](../../TESTING_AND_COVERAGE.md) remains valid only for its separately identified run.

## Additional artifacts rechecked during submission

The monitoring and container artifacts were also downloaded while available and inspected. Both belong to PR head `c530b01ffd15b743508ca8c65deccc9e0d5dae96`; their runtime claims remain historical isolated CI evidence.

| Artifact | API archive SHA-256 | Scheduled expiry (UTC) | Retained evidence |
| --- | --- | --- | --- |
| [Monitoring 15843060727](https://github.com/OOO-Vector/Diplom/actions/runs/47337822047/artifacts/15843060727) | `da7b8bff4ad7e9c507d254a3977dab834e166574d76e8e6a6f90e806dbd4727d` | 2027-03-04 12:49:24 | [Smoke fields and input hash](observability-summary.json) |
| [Container 15844295613](https://github.com/OOO-Vector/Diplom/actions/runs/47337822067/artifacts/15844295613) | `bf1cd869c1e7f657159953b2d46ec773003bfa8b7427f5b7a81898dae683e7c1` | 2027-03-04 12:49:24 | [Severity recount, advisory IDs and input hashes](security-summary.json) |

Monitoring JSON confirms two healthy scrape targets, five dashboards, Loki backend/ML events, a request correlation/trace identifier, HTTP 200 conflict inference and an active BackendUnavailable alert. Identifiers are from disposable CI, not production user data. The scan recount exactly matches Critical/High backend 0/0, frontend/Caddy 0/2, ML 0/47 and PostgreSQL 1/65.

For the scan recount, parse each image JSON's `Results`, flatten `Vulnerabilities`, and count its `Severity`; retain unique `VulnerabilityID` values for High/Critical review. This does not deduplicate package/advisory counts. The existing original scan JSON remains the authoritative package/version inventory. Compare file SHA-256 before recounting. The two `summary.txt` restore records belong to disposable CI and must not be substituted for the operator's 2-user/3-project manual restore record.

# GitHub integration live acceptance — 5 December 2026

The operator verified the GitHub App connection, publication of an approved SmartCampus backlog, manual reconciliation, signed webhook synchronization and two rejection paths on the private deployment. GitHub repository data and release records were checked independently while preparing this report. Application and ingress observations are attributed to the operator. All timestamps below are UTC.

| Deployment evidence | Value | Provenance |
| --- | --- | --- |
| Backend source | `d5f92666873711f0c621a49ec39b4acc73acf0ef` | Operator record. GitHub confirms this is the merge commit of [PR #94](https://github.com/OOO-Vector/Diplom/pull/94). |
| Backend image | `ghcr.io/ooo-vector/diplom/backend@sha256:af253b04ca22b5198e51c23f741136f23103c2a3409340a50674297c9f8b8618` | Operator deployment record. The successful [release workflow](https://github.com/OOO-Vector/Diplom/actions/runs/47557066338) published this exact digest. |
| Test repository | `OOO-Vector/smartcampus-demo`, ID `1484018025` | [Repository](https://github.com/OOO-Vector/smartcampus-demo) and GitHub REST metadata. |
| Access | Private HTTPS SSH tunnel for the application. Temporary webhook ingress restricted to GitHub source IP ranges. | Operator record. Unrestricted public access is outside this acceptance. |
| Backend startup and migrations | Startup `17.373 s`. All 26 Liquibase changesets already applied. | Operator startup evidence. |
| Deployed backend image scan | Trivy reported **0 High and 0 Critical** findings. | Operator scan for the backend digest above. The result covers this image only. |

## Live acceptance evidence

Requirement IDs identify the behaviors exercised. The scope is the observed scenario for each row. [SRS](../requirements/SRS.md) · [GitHub integration design](../architecture/GitHub_Integration_MVP.md)

| Scenario | Observed result and evidence | SRS traceability |
| --- | --- | --- |
| Application entry and backlog preparation | Operator registered and authenticated a standard email/password account, created a project, uploaded a specification, ran AI decomposition and approved the resulting backlog. | FR-AUTH-001–002, FR-PRJ-001, FR-DEC-001, FR-DEC-004, FR-DEC-009, FR-UI-005 |
| GitHub App OAuth and connection | Operator completed OAuth and confirmed the selected repository. Connection became `active`, revision **1**, repository ID `1484018025`, verified at `2026-12-05T19:18:21.555633Z`. | FR-GIT-001–002, DEC-06 |
| Issues and mapping | Operator observed publication complete. GitHub reported **28 Issues and 28 unique titles**. The backlog reached version **1**, revision **5**, status `published`. [GitHub Issues](https://github.com/OOO-Vector/smartcampus-demo/issues) | FR-GIT-003, FR-GIT-005, AC-07 publication path |
| Native hierarchy and dependencies | GitHub reported **6 parent Issues**, **22 native sub-issue relationships**, and **31 native blocked-by dependencies**. Counts were independently corroborated through read-only GitHub GraphQL queries. | FR-GIT-011, DEC-06 |
| Repeat publication UI | Operator observed that the published backlog ceased to be selectable for publication. The 28 unique titles describe the published set. Exact replay, concurrent requests and recovery after uncertain remote effects are covered by separate automated cases. | FR-UI-005, FR-DEC-015, FR-GIT-008, AC-07 |
| Manual reconciliation | Operator closed Issue #8 on GitHub and ran manual reconciliation. The local mapping changed from `open` to `closed`. GitHub records the close at `2026-12-05T19:25:44Z`. [Issue #8](https://github.com/OOO-Vector/smartcampus-demo/issues/8) | FR-GIT-006 |
| Real signed webhook | GitHub records Issue #8 reopening at `2026-12-05T19:43:00Z`. The operator observed a real `issues.reopened` delivery return **204** and update the local mapping back to `open` without manual reconciliation. [Issue #8](https://github.com/OOO-Vector/smartcampus-demo/issues/8) | FR-GIT-007, DEC-06 |
| Unsigned webhook | Operator observed **401** for an unsigned request. This covers the signature rejection path exercised in this window. | FR-GIT-007, AC-19 |
| GitHub account outside the installation | A newly created external GitHub account could not connect the target repository. The diagnostic records HTTP **200** from GitHub and a denied application verification at `USER_INSTALLATIONS` because the target installation was absent from the returned list. The request never reached repository administrator verification. | FR-GIT-002, AC-19 |

Sanitized negative acceptance event supplied by the operator:

```json
{
  "correlationId": "5ecfcd56-25ae-4a54-a06b-e501331414d1",
  "verificationStage": "USER_INSTALLATIONS",
  "upstreamStatus": 200,
  "verificationOutcome": "failed",
  "failureReason": "FORBIDDEN",
  "failureDetail": "INSTALLATION_NOT_LISTED",
  "durationMs": 504,
  "timestamp": "2026-12-05T20:12:14.635156947Z"
}
```

## PR #94 and automated release evidence

The old client rejected dots in JWT-based GitHub installation tokens. A fixture reproduced the resulting `GITHUB_VERIFICATION_UNAVAILABLE` after a successful token-mint response. PR #94 made the token parser compatible with legacy and JWT-based tokens and added sanitized stage diagnostics. The live connection and publication validate the deployed fix for this repository. The original production HTTP 503 recorded only the final request outcome, so its specific upstream failure remains unconfirmed. [PR #94](https://github.com/OOO-Vector/Diplom/pull/94) · [GitHub token format](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-an-installation-access-token-for-a-github-app)

| Automated evidence | Recorded result | Revision and source |
| --- | --- | --- |
| PR local verification | **538** tests in the full Gradle test task and **374** in the separately measured isolated suite. Isolated business-responsibility lines **77.25%** (3,120/4,039). Isolated GitHub module lines **70.95%** (657/926). | PR head `b656c87276fa8baac5307871655264ad3e527b03` and [PR verification notes](https://github.com/OOO-Vector/Diplom/pull/94). These are separate suites with overlapping cases. |
| Hosted Backend Quality | Passed. Hosted isolated business-responsibility lines **77.27%** (3,121/4,039). Isolated GitHub module lines **70.95%** (657/926). | Same PR head. [CI run](https://github.com/OOO-Vector/Diplom/actions/runs/47555497356) · [JUnit and JaCoCo artifact](https://github.com/OOO-Vector/Diplom/actions/runs/47555497356/artifacts/15948091119) |
| Other PR checks and release | Applicable PR quality checks passed. The release workflow passed and published the backend digest above. | [PR checks](https://github.com/OOO-Vector/Diplom/pull/94/checks) · [Release run for `d5f9266`](https://github.com/OOO-Vector/Diplom/actions/runs/47557066338) |
| Idempotency and recovery | Automated tests cover replay without duplicate creation, concurrent publication admission, uncertain creation recovery and webhook replay handling. | [GitHub integration tests](../../backend/src/test/java/com/teamai/orchestrator/GitHubIntegrationTests.java) · [Publication ledger design](../architecture/GitHub_Integration_MVP.md#publication-ledger-and-webhook-semantics) |

## Screenshots to attach

The project owner will supply original or redacted captures. This report currently includes the recorded observations, GitHub links and the sanitized diagnostic event.

- [ ] TeamAI connection panel showing the repository, `active` and revision 1. Include the verification timestamp if visible.
- [ ] Published backlog showing version 1, revision 5, publication complete and the unavailable repeat-publication action.
- [ ] GitHub combined evidence for the 28 Issues, six parents with 22 sub-issues, and 31 dependency links. Add a read-only count summary if the UI cannot display the totals together.
- [ ] Issue #8 close and reopen timeline, plus the paired TeamAI states after manual reconciliation and webhook delivery.
- [ ] GitHub App Recent Deliveries showing `issues.reopened` and HTTP 204. Include a separate safe capture of the unsigned 401.
- [ ] External account denial and the sanitized event for the correlation ID above. Hide account identifiers.
- [ ] Deployment summary showing source SHA, image digest, backend Trivy severity totals, 26 Liquibase changesets and startup time.

Redact account identifiers, credentials, cookies, authorization headers, OAuth callback query parameters, webhook signatures and raw delivery bodies. Keep the revision, status, timestamps and non-secret correlation ID visible. This addendum covers one operator-approved private test window. Public release approval and security assessments of the other images remain separate.

# Production evidence and decomposition incident register

Recorded 4 December 2026 (Europe/Vilnius). Attribution matters: the production facts below were explicitly supplied by the operator in the submission request. No host session, cloud query, deployment, image publication or live database read was performed while preparing this package.

## Operator-confirmed production record

| Item | Confirmed statement | Evidence limit / attachment to obtain |
| --- | --- | --- |
| Provider and host | Google Cloud, Debian Linux, 4 vCPU, 8 GB RAM, 80 GB storage | Sanitized VM configuration export not supplied |
| Deployed revision | `9fd7a0208a1e48b89d443b4636c8176e53f48733` | Attach sanitized deployment record and immutable digest inventory |
| Runtime | Docker Compose, PostgreSQL 16, pgvector 0.8.7 | Source presets inspected; live runtime not re-queried |
| Registry | Backend, frontend, PostgreSQL and private ML images published to GHCR | Publication confirmed by operator; no independent production digest retrieval in this review |
| Access | Authorized private IAP tunnel | Public HTTPS pending security approval; no unrestricted external-access claim |
| Manual backup/restore | 2 users, 3 projects, 25 Liquibase changesets, pgvector 0.8.7 | Historical verification snapshot, not current live state; attach redacted restore transcript/checksums if available |

No credentials, private keys, endpoint secrets, user identities or production content are included. Aggregate backup counts are the only production data statistics reproduced.

## Decomposition reliability incident

**Status: open / resolution not verified for the submission baseline.** The request identifies ongoing decomposition reliability work. Read-only inspection found the original checkout on `fix/decomposition-reliability` at `9fd7a02` with uncommitted changes spanning AI adapters, durable operations, graph/decomposition handling, tests and frontend planning. The submission was created in its own worktree. No contents from that uncommitted work are offered as a verified fix.

The supplied request does not establish exact failing input, error/timing, root cause, incident timestamp or a successful post-fix acceptance. Those details must be supplied by the incident owner; they are not inferred from filenames. There is no committed/deployed resolution established in this evidence review.

Historical, separate evidence:

- [Live generative report](../../../../testing/GENERATIVE_LLM_LIVE_E2E_REPORT.md) records a small successful decomposition (8 nodes, 2 dependencies). It is not a regression test for the current incident.
- [Technical test report](../../../../testing/technical-report.md) records historical manual MT-07 failure: an attempted simulated error produced a local task tree; simulated failure/recovery remained unverified. This older frontend scenario must not be asserted as the root cause of the current production incident.
- [Acceptance report](../../../frontend/MVP_ACCEPTANCE_REPORT.md) explicitly excludes live decomposition from its browser specification-upload verification. Passing fixture-based integration tests does not establish production provider reliability.

Closure requires a separately reviewed fix commit, revision-matched regression tests reproducing the actual failure, authorized provider-connected verification, and a deployment/rollback record if deployed. None is claimed complete here. Do not merge or deploy the reliability branch as part of this documentation task.

### PR #86 release candidate

The earlier incident now has operator-reported operation ID, error code, duration and usage documented in the [Planning design](../../../../architecture/Planning_MVP.md). The exact provider response and rejection reason from that request remain unknown. The candidate's deterministic SmartCampus coverage and revised unit metrics are recorded in [Backend testing and coverage](../../TESTING_AND_COVERAGE.md). The [one-request acceptance procedure](../../../../testing/SMARTCAMPUS_DECOMPOSITION_ACCEPTANCE.md) requires a verified candidate deployment and separate authorization. The private deployment and paid provider were not accessed for this update.

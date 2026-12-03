# Release security review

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

Gitleaks `8.30.0` scanned tracked history reachable from base `83eb95c` with full redaction. Seven `generic-api-key` matches were reported. Four are pinned NLI snapshot SHA-256 digests and two are historical checklist lines containing known Git commit IDs. The seventh is in the SET-01 security design; see the release verification notes for its triage. No automatic suppression was applied. The branch removes committed Git merge markers from `.gitignore` while retaining ignored environment files, private keys, build and model caches. The [CI scan](../../../.github/workflows/release-secret-scan.yml) retains redacted findings for review.

## Dependency and image scanning

Trivy `0.74.0` obtained its vulnerability database and detected the Python requirements target. The executed scan used the base and CPU requirements and found zero vulnerabilities in that recognized pip target. ML deployment also installs the pinned CPU Torch wheel separately, so a lock-file scan alone does not cover the full ML image. A first filesystem scan of the Java jar detected zero language targets and is inconclusive. The [submission checklist](SUBMISSION_CHECKLIST.md) distinguishes unresolved scanner coverage, actual findings and remediation. Full image scanning and a reachable HTTPS environment remain release checks.

Reproduce the tracked-history scan using the CI command with read-only repository access. Do not copy raw diagnostic material into the dossier. Check ignore policy with `git check-ignore` and enumerate tracked paths only when checking credential locations.

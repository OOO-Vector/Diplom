# Final hardening status — 2026-12-09

Base revision: `48cb7c6` on `develop`. **NO-GO for deploying a new candidate.** The current candidate requires fresh image and compatibility evidence before release approval.

## Evidence

| Component | Historical rebuilt Critical / High | Fresh baseline | Final candidate |
| --- | ---: | --- | --- |
| Backend | 0 / 0 | Pending | Pending |
| Frontend / Caddy | 0 / 1 | Pending | Pending |
| PostgreSQL / pgvector | 1 / 58 | Pending | Pending |
| ML inference | 0 / 47 | Pending | Pending |

Historical counts are package/target matches. Trivy 0.74.0 used the DB updated on 2026-12-05 at 19:07:50 UTC. The [full historical reports and image IDs](public-release/evidence/scan-summary.json), [scanner metadata](public-release/evidence/trivy-version.json), and [finding-level data](public-release/evidence/remaining-findings.csv) retain the exact versions and available fix information. The [historical audit](public-release/AUDIT.md) documents runtime relevance for libxml2 in PostgreSQL, JOSE in Caddy, and the remaining ML and OS packages.

The [Alpine PostgreSQL trial](public-release/REVISION2_RESULTS.md) removed the historical Critical finding from that image, with database compatibility still outstanding. Preserve the existing PostgreSQL 16/pgvector format pending an isolated logical restore with roles, extensions, schema, constraints and application tests. Preserve EXP-15 weights and preprocessing. The ML Alpine trial could not provide the required ONNX Runtime binary.

## Changes and verification

The release workflow accepts a manual scan-only run for `fix/security-hardening-final`. Both publication steps require `develop` or `main`. The strict public assessment and evidence validation are unchanged.

`py -3.11 deployment/test_release_scans.py` passed all 12 release evidence tests. Docker and Trivy were unavailable locally. Fresh image and secret scans, final dependency audits, coverage, OpenAPI validation, and production-like acceptance are outstanding. No new application-level defect is confirmed in this report. Historical auth, API, GitHub, frontend and ML results are recorded in [TESTS.md](public-release/TESTS.md).

## Reproduce and qualify a candidate

1. Run **Build, scan and optionally publish candidates** with `publish=false` on `develop` for the baseline and on `fix/security-hardening-final` for the proposed revision. Check the source revision in each evidence artifact. Retain the report, config digest, package-level findings and vulnerability DB metadata for each image. Count distinct CVE IDs across images separately from package/target matches.
2. Run the existing dependency and redacted secret scans. Run the strict public assessment with `python3 deployment/check-release-scans.py EVIDENCE_DIRECTORY --purpose public`. Reassess the historical blockers using the exact candidate results before choosing dependency or image changes.
3. Run backend and frontend quality gates, ML prediction compatibility, OpenAPI validation, database integrity and an isolated Compose smoke test. Verify registration, login, projects, decomposition, Project Memory, Conflict Detection, AI Assistant, GitHub integration and analytics using fixtures. Follow [release acceptance](public-release/ACCEPTANCE.md) and obtain the release owner's decision for the exact tested digests.
4. Follow the [deployment and rollback runbook](public-release/DEPLOYMENT.md). Retain previous immutable image references and a verified logical backup before deployment. Roll back to the recorded compatible images and restore data only if the runbook requires it.

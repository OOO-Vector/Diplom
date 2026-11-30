# API-01 verification report

Run date 2026-11-30, Europe/Vilnius. Branch `feat/api-01-complete-contract`, base and HEAD `519a26b0042fe22a177de0f53374852e4d956c69`. Verification used the feature worktree, including uncommitted changes. Raw reports are in the local sibling directory `API-01-review/evidence`, with SHA-256 digests of the verified Gradle and OpenAPI inputs.

Windows PowerShell, Eclipse Temurin 21.0.12.1, Gradle wrapper 9.8.2, Node 24.16.0, Docker Engine 28.1.1 and Redocly CLI 2.82.0. Testcontainers used `pgvector/pgvector:pg16`, reporting PostgreSQL 16.16, pgvector 0.8.7, 29 domain tables and 13 changesets. Tests used disposable databases.

| Check and command | Exit / observed result |
|---|---|
| From `backend`, ` .\gradlew.bat clean check bootJar --continue --rerun-tasks --console=plain` | 0. BUILD SUCCESSFUL in 2m 3s, 15 executed tasks. |
| `test`, in the full command above | 117 passed, zero failures or skips. Includes 6 Core contract tests, 8 specification tests, 4 real HTTP multipart tests, 5 project concurrency tests and 14 refresh session tests. |
| `securitySpike`, same run | 7 passed. |
| `schemaTest`, same run | 17 passed. Refresh schema tests include clean installation and 001–012 → 013 upgrade with scoped grants. Nine original SQL files ran through psql with exit 0 and exactly 78 expected PASS notices (6+3+6+7+8+10+17+14+7). |
| `openApiValidate`, same run | Both OpenAPI 3.0.3 files valid. Spec rules check structure and references. Added rules check unique operation IDs and supplied examples. Runtime parity tests load and check existing implemented responses against the public spec. |
| `jacocoTestReport` and `jacocoTestCoverageVerification`, same run | Core 336/344 lines (97.67%), above the existing 70% gate. Report total 703/732 (96.04%), informational. |
| `bootJar`, same run | Passed. No production source additions. |
| From root, `python ../API-01-review/evidence/verify-baseline.py` | 0. Exact text comparison of all 15 existing path blocks after removing readiness annotations, plus all 24 old component definitions. 19 existing operations preserved and 33 paths added. No tracked diff in backend source, migrations, frontend, database or workflows. |
| From root, `git -c safe.directory=C:/Users/user/Desktop/Team_Ai_Orchestrator/team-ai-orchestrator diff --check` | 0. Git reports expected Windows LF/CRLF conversion notices. |
| SRS and DDL cross-check | Operation register covers mandatory public API groups. FR-DEC-001–003 map to the unchanged specification routes. FR-MEM-011 links to the Java Context Engine contract. Offline ML requirements map to delivery tasks. These are design checks. |

The initial full run exited 1 because generated shared responses had invalid YAML indentation. Eighteen HTTP contract tests could not load that specification. Redocly and the full suite passed after correction. A later incremental run revealed that the test task did not track the external OpenAPI document as an input. Gradle now tracks it, and the final full run executed all 15 tasks.

After preparing the publishable documentation, the baseline comparison passed again. From `backend`, `.\gradlew.bat test openApiValidate jacocoTestCoverageVerification --console=plain` exited 0 in 1m 32s. Tests, lint and coverage verification executed against the published API documents.

## Earlier work and evidence boundaries

| Prior work | Confirmed in the base or this run |
|---|---|
| DB-014 (#11) | Issue open. This branch reran the current 78 SQL assertions and schema tests. Manual independent outbox claim/concurrency and full role/query audit of the develop baseline were not run as DB-014 acceptance evidence. |
| SET-01 (#12) | Source and historical report present. Seven fresh spike tests passed. |
| SET-04 (#13) and CORE-07 (#20) | Existing quality workflow, isolated tests, Core parity and line coverage gate present and exercised locally. Hosted PR CI was not triggered for API-01. |
| CORE-01 (#14) | Migration 013 and refresh schema clean/upgrade/grants tests present. |
| CORE-02/03/04 (#15–17) | Registration, JWT, refresh rotation/replay, logout and CSRF implemented and tested. |
| CORE-05/06 (#18–19) | Project, membership, archive and ownership transfer implemented and tested. |
| Specification import, PR #27 | Merged into develop at `c13008d7c6501f116ef2df9898d1a395879b06f4`. Current extractor, authorization, immutable history and multipart HTTP tests present and passed. |

Issues #11–20 were open at review time. Issue status and unchecked acceptance items do not supersede source and test evidence. The BA source was unavailable. The 15 November database report and later addendum remain historical evidence.

Not run in API-01: independent DB-014 manual concurrency and performance benchmarks, external GitHub App capability smoke tests, provider and hosted CI runs, browser full-stack E2E, ML training/inference and model metrics, deployed TLS, retention, backup/restore and pilot/load measurements. Proposed endpoints have no runtime response parity until implemented. The schema/example gate covers supplied examples, not graph, authorization or cross-request invariants of future routes.

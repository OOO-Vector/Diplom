# Acceptance evidence and team leader handoff

## Preparation status

All nine requested preparation tasks have documented deliverables in this package. Baseline is PR #109 head `2338b7e256d0a38fae1906b2b758d7fc2cce2abe`. GitHub confirmed the ref twice. Application-only qualification subsequently passed on this exact SHA, as did Backend and Frontend Quality. Full-stack qualification failed at the Grafana/Tempo security gates. See [CI evidence](README.md#readiness-decision). Live acceptance remains unexecuted.

| Deliverable | Preparation result |
|---|---|
| Application and GCP review | Reviewed; retain-DB runbook ordering defect and operator dependencies recorded |
| SmartCampus scenario and synthetic data | A01–A15 with fixture variants, inputs and expected observations |
| Decomposition, memory, Context Engine, assistant, GitHub, ML, analytics | Procedures cross-checked against source contracts and prior evidence; live execution pending |
| Demonstration configuration | Isolated four-image Compose template and operator startup instructions |
| Recovery | Reviewed and disposable verifier/rehearsal procedure supplied |
| Academic video | Timed script with action and source evidence |
| Credentials/operator actions | Below and environment guide |

## Blocking items and owners

| Owner | Required action |
|---|---|
| Team leader | Confirm final qualified PR source SHA/tree; retain/transport the exact tested image bytes (the qualification artifact contains reports), supply verified image identities and registry provenance when separately authorized; resolve retain DB runbook ordering issue. |
| Release owner | Approve application-only scope and independent observability academic treatment; confirm no production deployment authorized until final manifest and approvals. |
| Demo operator | Supply isolated Linux/amd64 Docker host, trusted HTTPS origin/CA and protected env path, four qualified image inputs, demo key pair, generated DB passwords, actor UUIDs, evidence custody. |
| AI provider owner | Dedicated project API key, approved model/reasoning, budget and per-token prices, operation cap covering automatic indexing and explicit operations; no paid calls until approval. |
| GitHub operator | Dedicated App ID/client ID/secret/private PEM, installation and repo admin, state key, webhook secret/callback URL, temporary webhook-only TLS ingress and test repo. |
| Recovery operator | Confirm protected backup storage, age key custody, migration locale, source roles/grants, rollback image/volume retention, RTO/RPO and maintenance approval. |
| Examiner/academic owner | Confirm acceptance recording language, audience/access and scope; approve final video evidence. |

## Execution record — fill from actual run

Run ID / UTC window:

Operator / approver:

Source SHA / tree / acceptance documentation commit:

CI run and artifact / SHA256SUMS verification:

| Service | Qualified config ID | Observed config ID | Platform digest |
|---|---|---|---|
| backend | pending | pending | pending |
| edge | pending | pending | pending |
| postgres | pending | pending | pending |
| ml-inference | pending | pending | pending |

Approved provider model / limits / spend ceiling / enrollment count:

Actual operation count at start / end:

| Case | Status | UTC and evidence identifier | Actual result / deviation |
|---|---|---|---|
| A01 | NOT RUN | | |
| A02 | NOT RUN | | |
| A03 | NOT RUN | | |
| A04 | NOT RUN | | |
| A05 | NOT RUN | | |
| A06 | NOT RUN | | |
| A07 | NOT RUN | | |
| A08 | NOT RUN | | |
| A09 | NOT RUN | | |
| A10 | NOT RUN | | |
| A11 | NOT RUN | | |
| A12 | NOT RUN | | |
| A13 | NOT RUN | | |
| A14 | NOT RUN | | |
| A15 | NOT RUN | | |
| R01 restore/rollback | NOT RUN | | |

For each operation record ID, type, status, attempt, start/finish time, provider/model, token counts including null, duration, error code/correlation if failed and result ID. Capture requirement IDs covered by each task, exact source/version/chunk, decision/check/review, publication/mapping IDs and delivery status, measured SSE receipt lag, backup checksum and restore times. Redact secrets, tokens, cookies, signatures, raw provider payloads, key mounts and personal data. Store sanitized captures under the approved evidence directory with SHA-256 ledger.

Current decision: application NO-GO, full-stack NO-GO, deployment_authorized=false. Live acceptance and recovery are blocked by the missing isolated environment and prerequisites. Record signed approval separately once all applicable gates pass.

# Final release qualification

**Public Release Gate NO-GO. deployment_authorized=false.**

The [completed run and vulnerability triage](FINAL_RELEASE_VULNERABILITY_TRIAGE.md) records the verified results, image identities and outstanding blockers for all ten services. The inventory below describes the original qualification plan.

The [observability remediation candidates](OBSERVABILITY_REMEDIATION.md) document the follow-up qualification overlay and the remaining vendor dependencies.

Baseline develop commit 242ec7a06117458cff9c574df994e8c51870108a includes PRs #105–#108. Frontend and backend post-merge quality checks passed. The baseline ML quality check was still running when inspected. The preceding dedicated Wolfi run passed its exact-image qualification, all 11 original CVE attributions and 43 original High rows, 24 ML cases at 81.54% coverage, and zero findings across all severities. [Backend baseline](https://github.com/OOO-Vector/Diplom/actions/runs/50140272115) · [Frontend baseline](https://github.com/OOO-Vector/Diplom/actions/runs/50140271917) · [ML baseline](https://github.com/OOO-Vector/Diplom/actions/runs/50140271943) · [Wolfi qualification and archive](https://github.com/OOO-Vector/Diplom/actions/runs/50126626699/artifacts/17149849553)

The [qualification workflow](../../../.github/workflows/final-release-qualification.yml) records the exact checkout commit and Git tree for the full-stack run. Historical measurements belong to their original image IDs. [Previous stack findings](AUDIT.md) · [Wolfi CVE attribution](ML_WOLFI_FINAL_CVE_AUDIT.md) · [Public Release Gate policy](RELEASE_PROCESS.md)

## Image inventory and vulnerability matrix

| Service | Build or upstream reference | Critical / High / Medium / Low / Unknown |
| --- | --- | --- |
| Backend | Production JAR and backend/Dockerfile | Awaiting full-stack run |
| Edge | Production frontend assets and pinned Caddy from deployment/frontend.Dockerfile | Awaiting full-stack run |
| PostgreSQL / pgvector | database/Dockerfile.alpine-candidate | Awaiting full-stack run |
| Wolfi inference | ml/Dockerfile.wolfi-candidate, signed APK snapshot, embedded NLI | Awaiting full-stack run |
| Prometheus | quay.io/prometheus/prometheus:v3.12.0 | Awaiting full-stack run |
| Alertmanager | prom/alertmanager:v0.35.1 | Awaiting full-stack run |
| Grafana | grafana/grafana:13.3.0 | Awaiting full-stack run |
| Tempo | grafana/tempo:2.9.5 | Awaiting full-stack run |
| Loki | grafana/loki:3.7.0 | Awaiting full-stack run |
| Alloy | grafana/alloy:v1.22.0 | Awaiting full-stack run |

The job resolves the six observability references once, checks that each registry digest identifies the pulled linux/amd64 image, and applies those digest references through a temporary Compose override. Local images are built on the runner. Their image configuration IDs and layer IDs are checked against the running containers and both Trivy outputs. The evidence records image size, Buildx provenance for local builds and any upstream source revision labels present. The SHA-256 of a Docker save archive identifies the archive bytes. A registry manifest digest is recorded separately when supplied by the registry. The local application images have no final release registry manifests in this workflow.

The job uses Trivy 0.74.0 with a fresh vulnerability database and retains all findings, including unfixed findings. final-release-assessment.json reports every Critical/High record and flags missing OS inventory, unsupported OS, mismatched image identities, stale evidence and unfinished verification. It preserves deployment_authorized=false for every outcome.

## Verification scope

- **Isolated containers and HTTPS.** A random Compose project starts the complete production overlay with both profiles and loopback ingress. Existing deployment checks exercise trusted HTTPS, registration and login, project creation, SSE, a signed fixture webhook, production GitHub configuration wiring and edge recreation. Private service port bindings and the unshadowed embedded Wolfi cache are verified against actual containers.
- **Database and browser.** The existing backend test suite and Liquibase schema suite run against the Alpine PostgreSQL candidate, with JaCoCo reports. The HTTPS stack performs logical backup and restore, compares the data and schema fixtures, and recreates PostgreSQL to verify persistence. Existing Playwright scenarios cover real registration, projects, specification upload, and member access and revocation. Route-controlled UX scenarios remain fixtures.
- **Real offline ML.** The same runtime image passes dedicated Wolfi qualification and runs in Compose. A Java HTTP probe executes in the backend container, checks private readiness and prediction endpoints and validates the real ONNX prediction with archived input vectors. This covers transport from the backend container and the ML serving contract. Paid-provider flows and an application-driven conflict request that needs live embeddings remain outside this run.
- **Observability and lifecycle.** The existing production verifier checks Prometheus targets and Tempo restart. The extended run checks a correlated backend log and real ML prediction in Loki, its Prometheus histogram, a matching Tempo trace, Alertmanager readiness and the Grafana dashboards. Local ingress remains loopback-only. After browser verification the isolated application containers stop gracefully, including a recorded ML shutdown marker.

## Reproducibility and blockers

Run the dedicated GitHub Actions workflow on the verification branch. The workflow retains raw Trivy reports, SBOMs, database timestamps, Buildx metadata, APK provenance, the all-11-CVE matrix, test reports, checksums and the sanitized running image inventory. The temporary override contains only the six external image references.

The workflow generates FINAL_RELEASE_QUALIFICATION.md beside the raw evidence with the measured image identities, vulnerability matrix and verification outcomes. The new full-stack run has no measurements at the time of this report. Outstanding acceptance requires a complete run and review of its Critical/High findings, evidence coverage and image identities. A releasable manifest must provide reviewed immutable registry references for all ten services. Controlled public-release approval remains a separate operator decision.

# Backend submission handover checklist

Application baseline: `9fd7a0208a1e48b89d443b4636c8176e53f48733`. Review date: 4 December 2026 (Europe/Vilnius). Current unit-coverage evidence is in [PR #88](https://github.com/OOO-Vector/Diplom/pull/88), targeting `develop`.

## Package and attachments

- [x] [English academic report](BACKEND_EXPERTISE_REPORT.md), all 17 requested sections.
- [x] [Printable PDF](BACKEND_EXPERTISE_REPORT.pdf), rendered and visually checked.
- [x] [Examiner entry point](EXPERT_README.md) and [evidence index](EVIDENCE_INDEX.md).
- [x] [Historical CI provenance](evidence/VERIFICATION.md), [sanitized counters](evidence/verification-summary.json), and reproducible extraction script.
- [x] [Monitoring summary](evidence/observability-summary.json) and [image scan recount](evidence/security-summary.json), with input hashes.
- [x] [Operator production/backup attribution and incident register](evidence/PRODUCTION_AND_INCIDENT.md).
- [x] Residual security findings, public-access restrictions, and live GitHub limitations disclosed.
- [ ] Archive original artifact 15843560270 and monitoring/security/container artifacts in an approved examiner-accessible location before expiry. The sanitized counters do not replace original reports.
- [ ] Attach sanitized VM capacity, deployed image digests and manual restore transcript/checksums. Do not attach raw production database backups or user content.
- [ ] Record final documentation commit/PR URL in the university submission form after publication. No merge is required by this task.

## Access and prerequisites

- [ ] Grant examiner repository and CI artifact read access; confirm links work using their account.
- [ ] Arrange authorized IAP access and disposable reviewer identity if accepted by the university; no credentials in the report.
- [ ] Confirm whether the university requires public HTTPS. Public access remains pending security approval and release-vulnerability disposition.
- [x] Meet the mandatory 70% isolated unit coverage on the business-responsibility scope. The 339-case suite measured 75.82% and met the 75% remediation target. [Current measurement](evidence/BUSINESS_LOGIC_REMEDIATION.md)
- [ ] Archive the final PR JUnit/JaCoCo workflow artifact with the corresponding run revision. [PR checks](https://github.com/OOO-Vector/Diplom/pull/88/checks)
- [ ] Close the decomposition incident with a reviewed fix, regression evidence and authorized acceptance before relying on live demonstration.
- [ ] If claiming live GitHub functionality, obtain explicit authorized OAuth/installation/publication/webhook evidence. Fixture checks do not substitute for it.
- [ ] Obtain supported remediation or an authorized release disposition for PostgreSQL CVE-2026-6653 and remaining image/frontend findings; rescan actual candidate digests.

## Optional advanced evidence still incomplete

- [ ] External Alertmanager notification receiver and receipt evidence, if required.
- [ ] Linked spans through Python inference/outbound providers, if claimed as full distributed tracing.
- [ ] Automated remote deployment evidence, if claimed as continuous deployment.
- [ ] Sustained representative multi-user/provider-inclusive performance measurement, if a production-scale performance claim is needed.

These are submission/claim limitations, not instructions to expand or deploy the application. No Redis, Kafka, RabbitMQ, extra services or model retraining are required for this documentation package. The original decomposition worktree must remain untouched.

The original consolidated report used `docs-backend-expertise-submission`. Its production and historical CI evidence retains the original attribution.

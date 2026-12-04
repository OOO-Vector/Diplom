# Backend submission: examiner entry point

Read the [consolidated academic report](BACKEND_EXPERTISE_REPORT.md) or its [PDF version](BACKEND_EXPERTISE_REPORT.pdf). Then use the [criterion-to-evidence index](EVIDENCE_INDEX.md) and [handover checklist](SUBMISSION_CHECKLIST.md).

Application/deployment baseline: `9fd7a0208a1e48b89d443b4636c8176e53f48733`. Submission branch: `docs/backend-expertise-submission`, targeting `develop`. Use the final PR head as the documentation revision; the report does not represent that documentation commit as a newly deployed application.

The backend demonstrates Java 21/Spring Boot, PostgreSQL/JPA, layered modules, SOLID examples, OpenAPI, centralized errors, JSON logging, a durable PostgreSQL worker and private FastAPI inference. Historical CI confirms **275 JVM cases** and **91.65% combined business line coverage**. [Exact revision, breakdown and provenance](evidence/VERIFICATION.md).

Important assessment boundaries:

- Production exists on Google Cloud, accessed through authorized private IAP. Public HTTPS and independent examiner access are pending.
- The 275 historical cases include integration, schema and security checks. The separately measured isolated business-responsibility result remains below 70%. [Design of the scope and remediation evidence](evidence/BUSINESS_LOGIC_REMEDIATION.md)
- Residual image vulnerabilities include PostgreSQL CVE-2026-6653. Live GitHub integration and the decomposition incident's resolution remain unverified.
- CI/image publication is automated in scoped workflows; remote rollout is manual. Tracing and alert delivery have documented limits.

Suggested review: report sections 3-9 for implementation, section 10 plus retained counters for tests, sections 12-15 for production/compliance limits. Source and artifact links require repository read access; archive artifacts before expiry. The target 7/10 grade remains the examiner's decision.

Remote publication uses `docs-backend-expertise-submission` because the existing remote branch `docs` prevents Git from storing `docs/backend-expertise-submission`. The requested local branch remains unchanged; no existing remote branch was deleted or renamed.

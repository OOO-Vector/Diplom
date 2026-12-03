# Testing, contracts and coverage

Run the complete backend verification from `backend/` with Java 21, Node.js 24 and Docker Linux containers.

~~~powershell
.\gradlew.bat clean check bootJar
python tools/coverage_summary.py build/reports/jacoco/test/jacocoTestReport.xml
~~~

Unit tests cover graph validation, identity, provider envelopes and execution slots. Integration tests exercise authenticated HTTP and PostgreSQL 16 plus pgvector for permission, version, settlement, retry, rollback and concurrency behavior. `schemaTest` separately covers real migrations and SQL grants. `securitySpike` verifies selected Java security libraries and protocol assumptions. The `openApiValidate` task lints the public API and private ML contract. The primary evidence is the final successful CI run and its XML/HTML artifacts.

## Coverage definitions

- **Whole backend** is the complete JaCoCo Java main-source report.
- **Business scope** includes every class in `core`, `operations`, `planning`, `github`, `memory`, `ai` and `analytics`, including transport/persistence classes and difficult worker paths. It excludes only the generic bootstrap and `infrastructure` package from this aggregate. Infrastructure security and telemetry are reported separately.
- **Core** keeps its existing separate **70%** minimum. The new business gate is **80%**. The unchanged ML test line gate is separate.
- Context Engine, Conflict/ADR and Assistant subtotals are explicit source-file subsets that can overlap other categories. Use the script's output to see executed lines and denominators in each scope.

[CI workflow and evidence](CI_CD.md) · [Verification status and blockers](SUBMISSION_CHECKLIST.md)

# MVP browser acceptance

Live completion requires Spring Boot, PostgreSQL with pgvector, an authorized OpenAI provider configuration, the configured private ML service, and an authorized GitHub App installation. The local machine has PostgreSQL 16, but its installation lacks pgvector and the documented Docker environment is unavailable. No provider credentials or configured live endpoint were available for verification.

| Workflow | Initial conditions | Live result | Missing evidence |
| --- | --- | --- | --- |
| A Planning | Disposable account, project, TXT/PDF, configured decomposition provider | Not run | Generation, persisted edits, validation and approval |
| B GitHub | Approved backlog and disposable GitHub App repository | Not run | Authorization callback, publication result and remote issue links |
| C Knowledge and ADR | Indexed source, candidate proposal and Owner | Not run | Review, approval, embedding completion and retrieval |
| D ML | Populated conflict corpus and configured inference service | Not run | Real classification and cited evidence |
| E Assistant | Indexed corpus, two project accounts and configured providers | Not run | Grounded and insufficient-context responses, exact citation and cross-account isolation |
| F Analytics | Two authorized browsers, one unauthorized account, project operation or review | Not run | Live automatic updates, reset after disconnect, project isolation |

Automated fixture and local-demo checks are listed in [Tests and coverage](TESTING_AND_COVERAGE.md). The [evidence index](evidence/README.md) records the current evidence status.

## Contract and verification gaps

- The backlog review endpoint accepts `approve` and `reject`. Reviewers can give a rejection reason. The ADR review endpoint also accepts `request_revision`.
- The implemented planning API creates a backlog through decomposition. The UI can add manual tasks to an existing editable backlog.
- The OpenAPI register has no production inbox endpoint. Project membership and decision review history are available in their respective workspaces.
- Live provider failure, GitHub App installation, account isolation and reverse-proxy SSE were beyond the local fixture runs. The production integration remains a candidate for live acceptance.

## Full MVP integration follow-up

The accepted Containerization history is in the develop base. The integration branch merges frontend revision `6a6476742ff26fc7e744c59f4e27100105f34981` without rewriting its history. Production demo mode requires Vite development mode. Browser auth already serialized cookie-changing requests with Web Locks. The follow-up invalidates other tabs on login/logout using a token-free storage marker, aborts outstanding private reads and streams, and keeps the existing query-cache clearing on identity change. Transient operation-read failures get bounded retries. Mutations retain their existing idempotency behavior.

The hosted production workflow runs the Playwright registration, login, project creation, TXT versioning, reload and second-tab logout case through Caddy alongside the existing HTTPS and authenticated SSE transport smoke. The authorized live assistant test remains separately gated. Provider and browser acceptance results must identify the deployment and revision used.

### Executed on integration revision aa580980446a26d8cf058c1e8791f2c8ec828135

| Area | Observed result |
| --- | --- |
| Authentication and projects | Playwright registered and signed in over production Caddy HTTPS, created a persisted project and confirmed logout in both tabs. |
| Specifications | Playwright uploaded two TXT versions and observed the latest version after reload. Live decomposition and resulting approval were outside this run. |
| Analytics | The second tab reported an authenticated SSE connection, reconnected after reload and exited to sign-in after the first tab logged out. Provider-driven dashboard updates were not executed. |
| GitHub | The transport smoke loaded an ephemeral App key and exercised configured OAuth redirect wiring. No external OAuth exchange or remote publication was executed. |
| Knowledge, ADR, Assistant and conflict UI | Existing contract and fixture coverage remains. No provider-backed end-to-end browser result was recorded on this revision. |
| ML and production lifecycle | The pinned inference runtime and its separate observability prediction passed. The integrated Compose smoke passed HTTPS, restore, PostgreSQL persistence and ML readiness recovery on restart. |

[Browser and container artifacts](https://github.com/OOO-Vector/Diplom/actions/runs/47246668739/artifacts/15793683384) contain `analytics-connected.png`. [Pinned runtime and telemetry](https://github.com/OOO-Vector/Diplom/actions/runs/47246712743/artifacts/15794643200) · [Frontend quality](https://github.com/OOO-Vector/Diplom/actions/runs/47246668779) · [Backend quality](https://github.com/OOO-Vector/Diplom/actions/runs/47246668733)

Local frontend verification passed 53 Vitest cases, 76.43% line coverage, lint and production build. Local demo Playwright passed the specification case. The live Assistant case was skipped locally because an isolated configured stack was unavailable. No paid calls, live GitHub write or external deployment were made.

## Final production acceptance follow-up

The operator reported live production assistant recovery after replacing an invalid provider key and reindexing an existing specification through the REST API. The operator also reported a possible conflict for replacing PostgreSQL with MongoDB (score 0.937), no conflict for a Liquibase optimization (0.000), and insufficient context with no approved decision. These are historical manual observations. This branch uses disposable CI with paid providers disabled.

The workspace corrections add a responsive backlog hierarchy and editor, stable mutation feedback, current revision and publication state, and reindexing of an existing source version with its previous operation error. The Assistant renders Markdown formatting while rejecting raw HTML, embedded images and navigable model-supplied links. Structured source citations still resolve within the authorized project.

The public GitHub repository lookup sends an unauthenticated request to github.com's API only after explicit user action. Private repositories still require repository and installation IDs because the existing backend contract has no installation discovery endpoint before authorization. The GitHub App OAuth flow remains authoritative. Callback and webhook wiring can be verified in isolated CI. Live OAuth exchange and publication are unverified on the IAP-only deployment.

### Executed correction evidence

All seven workflows passed at c530b01ffd15b743508ca8c65deccc9e0d5dae96. Local frontend lint, production build and 54 tests passed with 75.96% line coverage. The PostgreSQL-backed Gradle suite ran 275 tests, including the structured JSON regression, with 91.65% business line coverage. Playwright used the production build through Caddy, verified specification persistence and authenticated SSE, and captured memory-workspace.png and analytics-connected.png. The focused Knowledge regression used a provider failure fixture to confirm retry of the original source version. The ML quality workflow and separate pinned EXP-15 smoke passed. Live provider scenarios in the operator report were not repeated.

[Browser screenshots, runtime measurements and scan reports](https://github.com/OOO-Vector/Diplom/actions/runs/47337822067/artifacts/15844295613) · [Frontend quality](https://github.com/OOO-Vector/Diplom/actions/runs/47337821813) · [Gradle reports](https://github.com/OOO-Vector/Diplom/actions/runs/47337821948/artifacts/15843560270)

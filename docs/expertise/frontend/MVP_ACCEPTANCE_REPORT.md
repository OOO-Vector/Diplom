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

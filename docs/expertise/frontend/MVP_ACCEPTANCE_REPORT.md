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

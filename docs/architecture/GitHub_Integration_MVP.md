# GitHub integration MVP

The Spring Boot GitHub module uses the existing project access checks, bearer chain, PostgreSQL and durable operations worker. It calls GitHub directly with a narrowly scoped App token. It can publish any approved Planning backlog independently of how that backlog was produced.

## GitHub App setup

1. Register a separate GitHub App for an isolated test repository. Grant repository **Issues: write** and **Metadata: read**. Subscribe to **Issues** events. Grant each test installation access only to the intended repository. Use separate GitHub users to test an administrator and a collaborator.
2. Register the exact first-party HTTPS user authorization callback URI. The page receives `code` and `state` and sends them to the authenticated connection endpoint. It must remove these values from browser history and avoid collecting them in telemetry. An installation callback supplies candidate IDs only.
3. Set the webhook URL to the application's public HTTPS `/api/v1/webhooks/github` route and share the webhook secret out of band. Use an externally mounted RSA App PEM key (PKCS#1 or PKCS#8).
4. Export the `GITHUB_*` entries shown in the root environment example to the backend process. Generate `GITHUB_STATE_KEY` as 32 random bytes encoded in standard base64 and keep it stable across instances. Keep the OAuth client secret, webhook secret, state key and signing key out of Git. Start PostgreSQL and the backend using the repository README. The backend parses configuration, serves read routes and returns an unavailable response for new integration actions that require absent credentials.

## Documented provider contract

The client pins REST API version `2026-03-10`. It uses RS256 App JWT with a short expiration and a 60-second issued-at allowance. The OAuth flow starts at `https://github.com/login/oauth/authorize` and the backend exchanges the code at `POST /login/oauth/access_token` with the exact redirect and PKCE verifier. The user token is used for `GET /user`, `GET /user/installations` and `GET /user/installations/{installation}/repositories`. Repository `permissions.admin` must be true. [GitHub user authorization](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-a-user-access-token-for-a-github-app) · [Installation endpoints](https://docs.github.com/en/rest/apps/installations)

The App JWT is used for `GET /app/installations/{installation}` and `POST /app/installations/{installation}/access_tokens` with one exact `repository_ids` entry. The installation must belong to this App and have Issues write and Metadata read. The scoped token must list the exact numeric repository at `GET /installation/repositories` and independently confirm its identity using `GET /repos/{owner}/{repo}` before reading its Issues collection. Tokens stay in memory for the current attempt. The connection stores numeric identities and display names. [Installation tokens](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-an-installation-access-token-for-a-github-app)

| Effect | REST operation relative to `/repos/{owner}/{repo}/issues` | Success evidence |
|---|---|---|
| Issue creation | `POST` with `title` and `body` ending in the stable task marker | Numeric `id`, `number`, repository-bound `html_url`, `state`, `updated_at` |
| Issue lookup | `GET /{number}`; marker recovery uses bounded `GET ?state=all` pages | Same repository and issue identity; marker recovery also verifies `performed_via_github_app.id` |
| Parent and child | `POST /{parentNumber}/sub_issues` with the child's numeric `sub_issue_id` | Child ID in the parent's `GET /sub_issues` response |
| Blocked by | `POST /{dependentNumber}/dependencies/blocked_by` with the prerequisite numeric `issue_id` | Prerequisite ID in the dependent's `GET /dependencies/blocked_by` response |

[Issues REST](https://docs.github.com/en/rest/issues/issues) · [Sub-issues](https://docs.github.com/en/rest/issues/sub-issues) · [Issue dependencies](https://docs.github.com/en/rest/issues/issue-dependencies)

The client never follows redirects. Connect timeout is three seconds, each request is bounded to five seconds and four MiB, OAuth verification to 30 seconds, and worker calls to the remaining OPS-01 deadline. Provider-side limits and explicit rejections are classified separately from unavailable or malformed outcomes. A definitive rate limit can be retried through an authorized follow-up. Before live use, test headers, secondary limits, permission denial and relationship capabilities in the isolated repository.

GitHub is rolling out JWT-based installation tokens with a `ghs_APPID_JWT` format. The client treats both legacy and stateless tokens as opaque credentials. Repository authority still requires a literal `permissions.admin: true` from the user-token installation repository list. The minted token is requested for one repository and is used to confirm repository identity and read Issues before activation. [Installation-token rollout](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-an-installation-access-token-for-a-github-app)

For connection failures, locate `github.repository_verification` by the response correlation ID. Failures are logged at WARN with the stage, elapsed milliseconds, upstream HTTP status when received and an allowlisted reason. Successful stages are logged at DEBUG. An `INSTALLATION_TOKEN` failure with HTTP 201 and `INVALID_TOKEN` distinguishes a rejected response field from an upstream failure. Logs omit URLs, credentials, identifiers returned by GitHub and response bodies. Use a fresh authorization and idempotency key for another attempt after a terminal error. Replaying a completed request returns its recorded response without exchanging the code again.

## Publication ledger and webhook semantics

Submission uses `If-Match` on the approved backlog and an idempotency key. A project lock precedes the backlog lock. The transaction creates the GitHub job and outbox record, reserves selected tasks and required relationships and freezes the exact structure. Prerequisites and parents of selected nodes must be in the selection or already mapped. All five types of public connection and authorization requests share scoped access checks. Owner activation rechecks membership, archive state and the connection revision after remote verification.

The worker commits an unknown creation state **before** sending an Issue POST. A timed-out, interrupted or expired attempt leaves that state for reconciliation. A single verified App-authored marker can bind the existing Issue. Empty, incomplete, unverified or ambiguous scans keep the outcome unknown. A definitive rejected request may be retried. No-effect release runs after job settlement and on later lease-recovery ticks. It uses only the database ledger under the project and backlog locks. A terminal job can release a frozen structure while GitHub is down, after lease exhaustion or after its actor loses authority, provided there is no active job and there are no confirmed or uncertain remote effects. Release clears only reservations proven to have had no effect and retains the original publication identities, counts and errors. Later submissions for the same repository or revision cannot rebind the released result. Confirmed and unknown effects retain the freeze. Confirmed Issue and relationship states independently determine publication completeness.

The exact webhook route uses a stateless security chain. The server verifies HMAC-SHA256 on up to 1 MiB of raw bytes before JSON decoding and records the delivery UUID, event and digest in the same transaction as updates. An authenticated duplicate is acknowledged. A conflicting delivery is rejected. Signed deliveries for unrelated installations/repositories or archived projects leave project data unchanged. The remote open/closed state stays separate from task workflow. [GitHub webhook validation](https://docs.github.com/en/webhooks/using-webhooks/validating-webhook-deliveries)

## Verification and integration limits

Automated tests use a local HTTP server and PostgreSQL 16 plus pgvector. The original implementation was verified using fixtures. The subsequent [5 December 2026 live acceptance](../testing/GITHUB_LIVE_ACCEPTANCE_2026-12-05.md) records OAuth, publication, native relationships, reconciliation and webhook evidence on the deployed PR #94 release. A bounded marker scan cannot prove uniqueness in a repository outside its scan window. General reconciliation checks up to 100 oldest local mappings per job and may require multiple sweeps. Use targeted reconciliation for an uncertain publication.

OpenAPI documents 503 for unavailable authorization setup, the active-publication conflict code, and up to 1,100 relationship results. A batch of 100 nodes can have up to 100 hierarchy links in addition to the existing 1,000 dependency links.

The frontend preview has a local-demo PAT flow, whereas the approved server contract uses GitHub App OAuth and grants publish access to both Owner and Member. The first-party frontend callback and UI integration are outside this backend change. GitHub publication itself is independent of the LLM and ML providers.

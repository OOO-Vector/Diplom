# User guide

## Browser workflow

1. Through authorized access, open the deployed application at its configured HTTPS origin. Sign in as an active Owner or Member and open a project.
2. Open **Memory** and verify that the evidence source is **Indexed**. Use an existing suitable source or ask the owner to prepare a disposable manual source. Approved ADRs and supported task snapshots become versioned system sources.
3. Open **Chat**, select **New chat**, optionally enter a title, then select **Create chat**. The private session is saved on the server. Existing sessions are available from the conversation selector.
4. Type a concrete question and select **Send message**. The source picker can narrow new questions to up to 20 indexed sources. Without a selection the assistant uses eligible sources in the current project.
5. The interface polls the server while the request is queued, running or waiting for a retry. The saved answer appears in history. Open its **Sources** to inspect the exact version and excerpt. Reopen or reload the conversation to confirm persistence.
6. On failure, review the safe error and operation state. **Retry response** appears for retryable failures in writable projects. It retries the original question. If rate-limited, follow the displayed retry time. If the answer says context is insufficient, select or index suitable evidence before asking again. Archived projects allow history reads.

## API workflow

All paths below are under `/api/v1/projects/{projectId}`. Send `Authorization: Bearer <access-token>`. JSON writes use UTF-8. For `Idempotency-Key` generate a stable random key per submission (for example a UUID) and reuse it only for the identical request. A changed body under the same key returns a conflict.

| Purpose | HTTP request | Expected result |
| --- | --- | --- |
| Start chat | `POST /chat-sessions` with `{}` or `{"title":"Release questions"}` | `201`, session UUID and `Location` |
| Reopen private chat | `GET /chat-sessions?page=0&size=20` then `GET /chat-sessions/{sessionId}` | Only your project sessions are listed, even for an Owner |
| Read dialogue | `GET /chat-sessions/{sessionId}/messages?page=0&size=20` | Messages in sequence with `content`, `sender`, reply references and citations |
| Ask | `POST /chat-sessions/{sessionId}/messages` with key and `{"question":"Which backup should we restore?"}` | `202` and operation `Location`. Optional `sourceIds` accepts 1–20 unique active source UUIDs |
| Track | `GET /operations/{operationId}` | `queued`, `running`, `completed` or `failed`. Fetch `result` when completed; re-read message pages as needed |
| Retry failed answer | `POST /operations/{operationId}/retries`, new key, empty body | `202` only for a retryable failure of your operation. The reply retains the original question ID |
| Inspect citation | Authenticated `GET` of the citation's relative `href` | Exact source/version/chunk. Display the title, excerpt and version together |

Question text must be nonblank and at most 4,000 Unicode code points. The JSON body may not exceed 256 KiB. An answer with `answerStatus=insufficient_context` means the current evidence did not support an answer. Upload or select a suitable source, wait for indexing and ask a more precise question. Provider failures are reflected in the operation error, not in an invented reply. Only retry after reviewing its `retryable` flag.

A request rejected before enqueueing returns Problem Details, for example `400 VALIDATION_ERROR`, `404 NOT_FOUND` for a missing or foreign private resource, `409 CHAT_ANSWER_PENDING`, `413 PAYLOAD_TOO_LARGE`, `422 SOURCE_SCOPE_INVALID`, `429 RATE_LIMITED` or `503 SERVICE_UNAVAILABLE`. Respect `Retry-After` on 429. If an HTTP request times out before acceptance is known, retry the same payload with the same idempotency key. A deliberate operation retry instead uses a new key and the retry URL.

A citation points to provenance and a model can still misinterpret a source. The chat is read-only advice. It cannot change a repository or approve an ADR. The interface should show queued/running and failed states separately from completed answers.


### Illustrative wire formats

The following fragments describe the contract using synthetic identifiers; they are not recorded logs. The full schemas are in [OpenAPI](../../api/openapi.yaml).

```json
{"question":"Which project backup should we restore?","sourceIds":["11111111-1111-4111-8111-111111111111"]}
```

A `202 Accepted` response includes a project operation with `id`, `type: context_chat`, `status: queued` and `stage: queued`, plus `Location: /api/v1/projects/{projectId}/operations/{operationId}`. Completed responses include a result path to messages. An assistant message includes `id`, `sequence`, `sender: assistant`, `content`, `replyToMessageId`, `operationId`, and `answerStatus`. Its citations contain `sourceId`, `sourceVersionId`, `chunkId`, `title`, `excerpt` and `href`. An error includes a safe code, retryability and a correlation ID. Tokens belong in the Authorization header and must be omitted from saved evidence.

## Controlled browser acceptance

1. Confirm the authorized IAP route, image revision and disposable application account with the operator. Public HTTPS access remains pending. Obtain explicit authorization for one chat attempt and the needed embedding request. Use a pre-indexed synthetic source to avoid a new indexing operation. If such a source is absent, budget the indexing separately before proceeding.
2. In a disposable project with that indexed source, open **Chat**, create a conversation and select the source. Ask one Cyrillic factual question tied directly to that source. Record elapsed browser time from **Send message** to a visible answer and the separate server duration and operation reference. Allow the normal operation deadline to elapse before calling the outcome inconclusive. Record the attempt count and avoid retries within this one-attempt check.
3. Inspect the citation for the source title, exact version and matching excerpt. Reload and verify the same saved reply. Verify the app shows a queued or processing state when observable. Optionally keep the existing Analytics page in a second tab to observe the operation update without creating more paid work.
4. Retain the UTC timestamp, reviewed revision, operation ID, outcome and safe metrics. Keep credentials, cookies and project content out of the report. Record this as one browser acceptance case. A separate authorized load test is needed for live ten-user performance.

The [opt-in Playwright scenario](../../../frontend/e2e/assistant-analytics.spec.ts) additionally creates a source, waits for indexing, and verifies Cyrillic grounding, a second-tab SSE update and persistence. It requires both `E2E_BACKEND_URL` and `E2E_LIVE_AI=1`; its workload includes indexing and must be authorized separately.

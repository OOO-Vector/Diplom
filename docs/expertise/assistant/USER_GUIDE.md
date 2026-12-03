# User guide

The intended users are active project Owners and Members. The backend supports real private chats. The current browser Chat page is a local preview with simulated replies. Use the API workflow below for real answers and history until the [browser integration](../../frontend/AI_ASSISTANT_EXPERTISE_HANDOFF.md) is delivered.

1. Sign in, select a project you belong to, or create one with the Core API as documented in [OpenAPI](../../api/openapi.yaml). Use the access token in the Bearer header. Keep it out of saved transcripts.
2. Upload a specification as TXT or text-layer PDF using the specification upload API, or create a manual knowledge source with `{"title":"Restore procedure","text":"…"}`. Approved ADRs and supported task snapshots become versioned system sources.
3. List the project's knowledge sources and inspect the chosen `latestVersion.indexStatus` and `indexOperationId`. Wait for the compatible index. If a valid source needs indexing, submit its version's indexing operation with an idempotency key and poll `Location`. Archived projects allow reads only.
4. Create a private conversation and ask about a concrete requirement or approved decision. You can restrict the answer to selected source IDs. Refer back to earlier questions in the same conversation for follow-ups.
5. Poll the operation. After completion, load messages and read the cited passages. Reopen the session or start a separate one for unrelated topics.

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

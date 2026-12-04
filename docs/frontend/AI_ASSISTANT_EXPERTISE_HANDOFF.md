# Historical AI Assistant browser integration handoff

This handoff describes the preview before the server integration. For the verified current workflow see the [assistant user guide](../expertise/assistant/USER_GUIDE.md). The earlier ProjectChatPage provided a composer, sidebar, attachment controls and simulated generation, stop and retry states. It used local counters and names, kept message bodies in component state and called `demoReply`. Local project document controls and timing from the preview are not server indexing, chat history or live performance measurements. The backend contract and SRS US-11 govern the integration. [API guide](../expertise/assistant/USER_GUIDE.md#api-workflow)

## Connect the real workflow

- Use the existing authenticated project client. Load sessions from `GET /chat-sessions` per authenticated account and project. Use the server UUID, pagination and session order. Post `{}` or a title to start a conversation. Fetch `/messages` on reopen and use server `sequence` and `replyToMessageId` for ordering and replies.
- Submit a nonblank UTF-8 question with a per-submission idempotency key. Count code points, for example `Array.from(text).length`. Preserve Cyrillic and emoji. Send up to 20 selected server knowledge-source UUIDs. Use specification upload or manual knowledge creation and index status. Browser attachments and local document IDs cannot stand in for active indexed sources.
- After 202, follow the same-origin operation `Location`. Display queued/running and retry-wait stages. Poll with bounded delay and cancel polling on unmount or account change. Stopping observation does not cancel server execution. On completion, read the messages via the operation `result` or revalidate the session messages. Show `insufficient_context` as a real terminal answer without citations.
- Display stable Problem Details messages. Honor `Retry-After` and keep the draft. Reload on `CHAT_ANSWER_PENDING`, show archived projects read-only, conceal 404s across users and surface 503/provider errors. Replay only the identical transport request with its original key. A deliberate retry uses the failed operation's `/retries` endpoint with a fresh key, only if `error.retryable` is true.
- Render model text as plain text or sanitized Markdown with raw HTML and unsafe URI schemes disabled. Treat text, titles and excerpts as untrusted. Render clickable citation badges from the server's structured objects. Validate same-origin relative URLs and use authenticated fetch to show the exact source/version/chunk. Do not let arbitrary model-generated links fetch resources or run scripts.
- Clear session/message query caches and in-flight requests on logout or identity change. Do not carry private chat bodies across accounts in browser storage. Use a second account to verify that even a project Owner cannot see another member's chat or poll its operation.

## Acceptance checklist

- [ ] Start, list, reopen and paginate two server-backed sessions.
- [ ] Verify Cyrillic and emoji, follow-ups, stable order and access isolation after logout/re-login.
- [ ] Show queued, running, completed, insufficient context, timeout and provider unavailable states.
- [ ] Show 429 wait feedback and verify transport replay versus retry without duplicate questions.
- [ ] Verify exact cited source/version/chunk, safe text rendering and handling of archived projects.
- [ ] Run the browser against a configured backend and record real screenshots or browser tests for review.

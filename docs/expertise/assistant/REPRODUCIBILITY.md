# Reproduce assistant evidence

Use JDK 21, Node.js 24 and Docker with Linux containers. The Gradle suite uses a disposable PostgreSQL 16 + pgvector Testcontainers instance and ephemeral RSA keys. The tests do not require OpenAI credentials. The normal project database is outside the test harness.

~~~powershell
Set-Location backend
.\gradlew.bat clean check bootJar --console=plain
.\gradlew.bat test --tests '*AssistantRateLimitTests' --tests '*OpenAiResponsesTests' --tests '*ConflictAssistantTests' --tests '*ConflictAssistantUnavailableTests' --tests '*MemoryIntegrationTests' --console=plain
~~~

Run the complete command first for aggregate evidence. An isolated targeted invocation may overwrite JaCoCo and test reports from the complete suite. Local results are under `backend/build/test-results/`, `backend/build/reports/jacoco/test/` and `backend/build/reports/contracts/openapi.txt`. The [Backend quality workflow](../../../.github/workflows/backend-quality.yml) runs the matching tests, lint, coverage gate and jar build for PRs targeting develop and uploads its reports.

## Test evidence

See [actual test counts, JaCoCo and CI status](evidence/LOCAL_VERIFICATION.md).

| Layer | What to verify |
| --- | --- |
| [AssistantRateLimitTests](../../../backend/src/test/java/com/teamai/orchestrator/operations/AssistantRateLimitTests.java) | Concurrent submission, expiry, user/project/global limits, rollback and old-window isolation. |
| [OpenAiResponsesTests](../../../backend/src/test/java/com/teamai/orchestrator/ai/OpenAiResponsesTests.java) | Actual bounded loopback HTTP request format, separate untrusted data, no tools, three routed prompts, Unicode, duplicate/invalid provider JSON, citation checks and timeout/refusal classification. |
| [ConflictAssistantTests](../../../backend/src/test/java/com/teamai/orchestrator/ConflictAssistantTests.java) | Real database plus controlled providers for API contract parity, isolated chat, early invalid-input rejection, safe logs, idempotency, rate limits, exact citations and ten authenticated clients. |
| [ConflictAssistantUnavailableTests](../../../backend/src/test/java/com/teamai/orchestrator/ConflictAssistantUnavailableTests.java), [MemoryIntegrationTests](../../../backend/src/test/java/com/teamai/orchestrator/MemoryIntegrationTests.java) | Missing providers fail explicitly. Isolated scope, indexing, current approved evidence and exact citation history. |
| [Historical live GPT-6 Luna and embeddings](../../testing/GENERATIVE_LLM_LIVE_E2E_REPORT.md) | Verified two paid assistant calls and PostgreSQL evidence. The report's live runs predate v2 templates. |

## Current browser verification

Run `npm ci` and `npm run test:coverage` in `frontend/`. The server chat router fixture verifies session creation, message submission, operation polling, persisted response and citation display. Plain `npm run test:e2e -- assistant-analytics.spec.ts` skips the opt-in live test without its two required environment variables. The [browser acceptance checklist](USER_GUIDE.md#controlled-browser-acceptance) explains the separate authorization and evidence.

## Rate configuration and logs

New questions and deliberate retries use the same anchored 60-second fixed window. The defaults are 8 admissions per user across projects, 30 per project and 120 globally per process. Configure Spring properties `teamai.assistant.rate.window-seconds`, `teamai.assistant.rate.per-user`, `teamai.assistant.rate.per-project` and `teamai.assistant.rate.global`. The window uses monotonic elapsed time. The cap bounds keys even with arbitrary rejected requests. Rollback refunds a reservation in its original window. It permits boundary bursts and resets on process restart. The quotas are not shared across instances. Keep the existing durable project/global queue limits and worker capacity. A shared limiter would be required for a deployment-wide request-rate guarantee across replicas.

The worker writes a JSON `assistant_attempt` message with operation ID and a stable attempt correlation based on that ID. It includes attempt, outcome, scenario version when reached, reported provider/model and tokens, retrieval count, retrieval/model/attempt durations and a safe failure code. The log describes computation before fenced settlement. Operation poll state is authoritative for persisted success. Unknown usage stays null. Input usage can include embeddings. There are no raw headers, prompt, message, citation text or user IDs. The log test used a unique private input marker and matched the attempted operation ID. The HTTP fixture separately verifies that retrieved instructions stay outside the trusted prompt.

For a new paid smoke, obtain explicit authorization and use the isolated [Windows Compose procedure](../../architecture/Generative_LLM_Integration.md#smoke-verification). Provide the backend key through the local process environment. Do not reuse a shared production project or copy credentials into test evidence. The submission reuses recorded paid results.

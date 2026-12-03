# AI Assistant — University Expertise

Team AI Orchestrator includes a private project knowledge assistant for software development teams. Its backend retrieves authorized evidence and answers via GPT-6 Luna with exact version citations or explicit insufficient context. The REST workflow and test evidence are available for review. The browser chat remains a local preview and an external deployment has not been verified.

[Academic report](assistant/AI_ASSISTANT_REPORT.md) · [Prompt engineering](assistant/PROMPT_ENGINEERING.md) · [Dialogue evidence](assistant/DIALOGUE_EXAMPLES.md) · [User guide and API](assistant/USER_GUIDE.md) · [Submission checklist](assistant/SUBMISSION_CHECKLIST.md)

## Minimum requirements

| Claimed criterion | Where implemented | How to verify |
| --- | --- | --- |
| Documentation — **Verified** | [Report](assistant/AI_ASSISTANT_REPORT.md), [prompts](assistant/PROMPT_ENGINEERING.md), [dialogues](assistant/DIALOGUE_EXAMPLES.md), [API guide](assistant/USER_GUIDE.md), [OpenAPI](../api/openapi.yaml) | Review purpose, audience, use cases, component and sequence diagrams, model rationale, exact prompt files, request/response formats, limitations and user workflow. |
| Architecture — **Partially satisfied** | Spring Boot business logic, [project Context Engine](../../backend/src/main/java/com/teamai/orchestrator/memory/ContextEngine.java) and [OpenAI adapter](../../backend/src/main/java/com/teamai/orchestrator/ai/OpenAiGenerative.java) | [Historical live operations](../testing/GENERATIVE_LLM_LIVE_E2E_REPORT.md) verify API-to-model flow, durable execution and real grounded answers. Connecting the browser to the API is pending. |
| Prompt engineering — **Verified structurally** | [Three chatbot scenarios](assistant/PROMPT_ENGINEERING.md) with a shared grounding policy, Unicode-aware routing and bounded inputs | Run `OpenAiResponsesTests` and `ConflictAssistantTests`. Wire tests verify separation, default and Cyrillic routing, schema, refusal, input rejection and no execution tools. Live v2 prompt behavior and unrestricted injection resistance remain unmeasured. |
| UX — **Partially satisfied** | [Chat preview and handoff](../frontend/AI_ASSISTANT_EXPERTISE_HANDOFF.md), server sessions and ordered messages | Inspect composer/sidebar and simulated states. Verify real new chat/history/error states via REST. Connect UI loading/error states, retries and citations, then run browser acceptance with two users. |
| Core implementation — **Verified** | [Chat and provider code](../../backend/src/main/java/com/teamai/orchestrator/memory/ChatAnswerHandler.java), [API](assistant/USER_GUIDE.md#api-workflow), [metadata logs](assistant/REPRODUCIBILITY.md#rate-configuration-and-logs) | Reproduce real historical model output, current PostgreSQL account isolation, input validation, strict citation checks, timeout, provider and rate-limit failures. The tests verify log exclusion of private content. |
| Security — **Verified for tested boundaries** | [Logging and admission limits](assistant/REPRODUCIBILITY.md#rate-configuration-and-logs), [prompt boundary](assistant/PROMPT_ENGINEERING.md) | Check environment-based credentials, no tools, scoped retrieval, strict UUID citations, per-user/project/global limits, retries and 429. Rate budgets are per process. |
| At least ten representative dialogues — **Verified** | [14 dialogue cases](assistant/DIALOGUE_EXAMPLES.md) | Review two recorded live cases and twelve fixture-based outcomes spanning grounded, follow-up, invalid, unsupported, Cyrillic, private and rate-limited input. |
| Performance and concurrency — **Partially satisfied** | [Performance report](assistant/PERFORMANCE_REPORT.md) | Earlier live operations were 1,480 and 1,401 ms. Verify ten authenticated users with controlled workers and providers, as well as Unicode and session continuity. Live concurrent and browser timings are pending. |
| External deployment — **Not implemented for submission** | [Reproduction and deployment](assistant/REPRODUCIBILITY.md) | Isolated Compose evidence exists. A reachable HTTPS deployment and reviewer account have not been verified. |

## Selected advanced requirements

| Claimed criterion | Where implemented | How to verify |
| --- | --- | --- |
| RAG, pgvector and semantic ranking — **Verified** | [RAG evidence](assistant/RAG_EVALUATION.md) | Review real embeddings, exact stored citation and database integration tests with isolated ranking fixtures. |
| Document processing, upload and indexing — **Verified through API** | [Project knowledge guide](assistant/USER_GUIDE.md), [Memory architecture](../architecture/Memory_ADR_MVP.md) | Submit a TXT/PDF specification or JSON manual source, monitor indexing and query indexed authorized text. Browser upload hookup is separate. |
| At least 100 pages/documents and retrieval quality metrics — **Not implemented in this package** | [Deferred evaluation scope](assistant/RAG_EVALUATION.md) | The deadline priority defers corpus and independent relevance judgments. No aggregate retrieval metric is claimed. |
| Structured output, exact citations and bounded context — **Verified** | [Prompt contract and validation](assistant/PROMPT_ENGINEERING.md) | Verify known and invented chunk IDs, schema and insufficient-context behavior. Review checked bounds and authorized history. |
| History across sessions and earlier references — **Verified through API** | [Private conversation evidence](assistant/DIALOGUE_EXAMPLES.md) | Reopen a persisted conversation, verify ordered replies and original question IDs, and check bounded follow-up context in tests. |
| Async processing and usage analytics — **Verified** | [Backend guide](assistant/USER_GUIDE.md#api-workflow), [analytics expertise](REAL_TIME_ANALYTICS.md), [live usage](../testing/GENERATIVE_LLM_LIVE_E2E_REPORT.md#results) | Poll stored status and inspect recorded operation usage/durations. Usage can combine embedding and generation totals. |
| Structured logs and OpenAPI — **Verified** | [Reproduction](assistant/REPRODUCIBILITY.md), [public contract](../api/openapi.yaml) | Run log redaction tests, API response parity and OpenAPI lint. |
| Reproducible benchmarks — **Partially satisfied** | [Performance report](assistant/PERFORMANCE_REPORT.md) | Reproduce controlled ten-client verification and compare the two prior live durations. Extensive benchmarking and external live load are deferred. |
| MCP, tools, multiple model routing/fallback, media, personalization, dedicated microservices — **Out of scope** | [Architecture and limits](assistant/AI_ASSISTANT_REPORT.md) | The current assistant uses one configured language model and read-only retrieval. |

[Submission checklist and remaining actions](assistant/SUBMISSION_CHECKLIST.md)

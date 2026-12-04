# University AI Assistant requirements and evidence

**Implemented** denotes a behavior demonstrated in the source and applicable automated evidence. **Partial** records evidence with a narrower scope than the requirement.

| Mandatory criterion | Status | Implementation and verification |
| --- | --- | --- |
| Assistant purpose, audience and use cases | Implemented | [Report](AI_ASSISTANT_REPORT.md). Owners and Members use grounded factual Q&A, technical guidance and decision comparison. |
| Architecture and component interaction diagrams | Implemented | [Topology and sequence](AI_ASSISTANT_REPORT.md#architecture-and-model-choice). Review UI, API, outbox, retrieval, model and settlement. |
| Model choice and justification | Implemented | [Model rationale](AI_ASSISTANT_REPORT.md#architecture-and-model-choice) and [historical real API evidence](../../testing/GENERATIVE_LLM_LIVE_E2E_REPORT.md#private-chat). |
| System prompt with parts explained | Implemented | [Exact policy and explanation](PROMPT_ENGINEERING.md). Compare policy, untrusted JSON and output schema. |
| At least three prompt templates | Implemented | [Knowledge, guidance and decision prompts](PROMPT_ENGINEERING.md). Check deterministic English/Cyrillic routing and wire fixtures. |
| At least ten representative dialogues including incorrect requests | Implemented | [Dialogue cases](DIALOGUE_EXAMPLES.md). Includes historical live, controlled test and illustrative examples with labels. |
| API documentation and request/response formats | Implemented | [User guide](USER_GUIDE.md#api-workflow), [approved OpenAPI](../../api/openapi.yaml), contract parity tests. |
| System limitations | Implemented | [Report](AI_ASSISTANT_REPORT.md#verification-ux-and-deployment) and [RAG evaluation](RAG_EVALUATION.md). |
| User guide | Implemented | [Browser workflow](USER_GUIDE.md) and [controlled reviewer checklist](USER_GUIDE.md#controlled-browser-acceptance). |
| Input validation and API failure handling | Implemented | Verify Unicode, JSON, body limits, scoped sources, refusal, timeout, 429 and 503 using the [fixture suites](REPRODUCIBILITY.md). |
| Processing and error indicators | Implemented | [ProjectChatPage.tsx](../../../frontend/src/pages/ProjectChatPage.tsx) shows pending, processing, failure and retry states. Verify the served UI via the [browser checklist](USER_GUIDE.md#controlled-browser-acceptance). |
| New conversation functionality | Implemented | Server-backed New chat and persisted session. Verify the [router UI test](../../../frontend/tests/router.test.tsx). |
| Conversation history | Implemented | Server history in sequence, private session ownership and linked historical retries. [Verification](REPRODUCIBILITY.md). |
| Environment-based credentials | Implemented | Backend-only `OPENAI_API_KEY`; optional provider flags and templates in the [integration guide](../../architecture/Generative_LLM_Integration.md). |
| Prompt injection protection | Implemented, structural | Separate trusted instructions and untrusted data, no tools, exact cited-ID whitelist, project checks. [Security boundaries and limits](PROMPT_ENGINEERING.md). |
| Rate limiting | Implemented | 8/user, 30/project, 120/process per 60 seconds by default, plus queue limits. Check replay, rollback, and limits in [reproduction](REPRODUCIBILITY.md). |
| Standard response time below ten seconds | Partial | Two historic single backend operations took 1,480 and 1,401 ms. Current browser E2E timing and latency distribution remain unmeasured. [Performance](PERFORMANCE_REPORT.md). |
| Support for at least ten concurrent users | Partial | Ten authenticated clients completed and read ten isolated replies within 1,446 ms under controlled providers. Live ten-user performance remains unmeasured. [Performance](PERFORMANCE_REPORT.md). |
| Cyrillic support | Implemented and fixture-tested | Unicode request, Cyrillic routing, persistence and safe logs. The opt-in [Cyrillic browser test](../../../frontend/e2e/assistant-analytics.spec.ts) additionally requires live providers and was not executed for this submission. |
| Deployment and reviewer access evidence | Partial | Private Google Cloud/IAP operator evidence. Independent examiner access still needs authorization; public HTTPS remains pending. [Attribution](../backend/submission/evidence/PRODUCTION_AND_INCIDENT.md). |

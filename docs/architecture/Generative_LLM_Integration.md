# Production generative OpenAI providers

The modular monolith uses `gpt-6-luna` through the OpenAI Responses API. The exact model is configurable. The project account returned HTTP 200 from the model metadata endpoint for that ID. [GPT-6 Luna model limits](https://developers.openai.com/api/docs/models/gpt-6-luna)

Spring AI 2.0.2 is the stable line considered for Spring Boot 4.0. Its published OpenAI module contains `OpenAiChatModel` but no Responses counterpart. The published 2.1.0 artifact contains `OpenAiResponsesChatModel`, and the 2.1 line is built on Spring Boot 4.2. The application stays on Java 21 and Spring Boot 4.0.9. Its existing bounded JDK 21 HTTP client and managed Jackson 3 handle Responses JSON directly, without adding a provider SDK or additional Jackson dependencies. This preserves the raw usage from refusals, incomplete envelopes and failed validation, and keeps the existing monotonic deadline, cancellation, bounded body and retry behavior. [Spring AI compatibility](https://docs.spring.io/spring-ai/reference/2.0/getting-started.html) · [Spring AI 2.1 upgrade](https://docs.spring.io/spring-ai/reference/2.1-SNAPSHOT/upgrading/spring-ai-2-1.html)

## Request and result boundaries

Each request sends versioned instructions separately from its untrusted JSON user payload, uses native strict `text.format` JSON Schema, disables truncation and sends `store=false`. The client supplies no tools, server conversation ID, URL fetch capability or execution callbacks. The provider-side storage flag controls Responses persistence. Account data retention and processing policies are separate. [Responses API](https://developers.openai.com/api/reference/resources/responses/methods/create)

| Template and schema | Authorized input | Validated output |
| --- | --- | --- |
| `decomposition_v1` | Exact UTF-8 specification text, title and immutable version number | Up to 300 nodes and 1,000 directed edges. Executable tasks require testable criteria and exact source references. BacklogGraph rejects cycles, invalid hierarchy and missing IDs before the draft is written. |
| `assistant_knowledge_v2`, `assistant_guidance_v2`, `assistant_decisions_v2` | Authorized question, bounded history and retrieved passages with source types | A grounded answer with unique supplied chunk IDs, or insufficient context with an empty citation list. A deterministic incomplete-context response still avoids the model where applicable. |
| `conflict_explanation_v1` | Exact proposal and up to five compared approved decisions with citation IDs, pair classes, scores, thresholds and aggregate | A bounded explanation covering the exact persisted citation set. The optional explanation can fail while frozen EXP-15 results remain available. |

The three assistant scenarios share one grounding policy and the checked-in `assistant_v1.json` schema. See [production prompts and routing](../expertise/assistant/PROMPT_ENGINEERING.md). The template and schema pairs are checked into `backend/src/main/resources/ai/`. Their names identify the configuration revision sent to OpenAI. JSON parsing rejects duplicate keys, trailing content, unknown result fields, wrong types and unexpected response items. The application validates source references, graph structure and citation ownership independently. A citation establishes provenance but cannot prove that every natural-language assertion follows from the source. Provider output has no mechanism to modify a repository, execute a tool or approve an ADR. The OpenAPI gap for explicit cross-ADR resolution remains the one recorded in the [Conflict and Assistant architecture](Conflict_Assistant_MVP.md).

## Configuration and limits

Enable `TEAMAI_LLM_ENABLED` and the specific `TEAMAI_LLM_DECOMPOSITION_ENABLED`, `TEAMAI_LLM_ASSISTANT_ENABLED` and/or `TEAMAI_LLM_EXPLANATION_ENABLED` flags as needed. All default to false. The backend receives the existing OpenAI credential. Missing credentials leave the corresponding workload unavailable. `TEAMAI_LLM_MODEL` defaults to `gpt-6-luna`. Optional `TEAMAI_LLM_REASONING_EFFORT` accepts GPT-6 Luna's supported values and is omitted when empty. Explainability retains its dedicated pool and existing handoff reserve.

| Operation | Input byte budget | Output token limit | HTTP deadline cap |
| --- | ---: | ---: | ---: |
| `DECOMPOSITION` | 830,000 | 20,000 | 80,000 ms |
| `ASSISTANT` | 48,000 | 2,000 | 20,000 ms |
| `EXPLANATION` | 330,000 | 1,500 | 9,000 ms |

Override those defaults with `TEAMAI_LLM_<OPERATION>_INPUT_BYTES`, `_OUTPUT_TOKENS` or `_TIMEOUT_MS`. The input check includes UTF-8 payload bytes, the instruction and schema, and a framing allowance. This conservative budget is separate from billing. The model documents a 1,050,000-token context window and a 128,000-token maximum output. A 200,000-code-point text fits the default input cap, including four-byte characters, as verified on the wire with a local fixture. No source text is truncated and no partial graph is saved. A deliberately smaller deployment budget, a model with a smaller context, or a request that exhausts output space or time yields an explicit failure. Full-length live semantic quality has not been evaluated. The nested explanation deadline additionally caps the HTTP deadline at the operation time remaining minus the settlement reserve.

## Usage and failure

There is one generative HTTP call per execution attempt and no adapter retry loop. Existing durable leases and retry limits remain the authority for retries. HTTP response bodies are capped at 2 MiB. Usage from parseable provider envelopes is recorded before content validation, including a refusal or unusable result. The fenced transaction adds observed usage once per settled attempt. Missing measurements stay null until reported. Explicit retries have separate operation IDs. Provider/model metadata records the actual returned generative identity when available. Mixed embedding and generative counts are operation subtotals and cannot be attributed entirely to the recorded model. An attempt lost before settlement or a response never received can leave an incomplete subtotal.

The Java worker reports safe failure codes instead of the provider body or request. Enabling generation permits sending only the already authorized inputs for the selected operation. Only Java receives the OpenAI credential. The FastAPI model and its registry identity are unchanged.

## Smoke verification

Read the existing isolated Compose setup in the [ML deployment guide](../../ml/README.md#windows-powershell-deployment-smoke). With the reviewed NLI snapshot cached and the authorized OpenAI credential available only to the current process, use the same script with `-RunGenerative -UseCachedNli`. This selects GPT-6 Luna, one durable attempt, and caps generative calls to one decomposition, two answers and one explanation. The four calls have a combined input byte allowance of 40,000 and combined output-token cap of 6,400. The accepted document, specification and approved ADR each use one bounded indexing batch. Conflict adds retrieval and one pair batch, and each chat question adds one retrieval. This gives seven embedding requests for the disposable scenario. The final Owner backlog review runs with the isolated backend recreated without provider credentials and with embeddings disabled, preventing the review's knowledge snapshots from generating additional paid work. The test stops on unexpected errors. Review the [live smoke evidence](../testing/GENERATIVE_LLM_LIVE_E2E_REPORT.md) for observed usage and environment.

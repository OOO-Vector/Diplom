# Project knowledge assistant

[University criteria](../AI_ASSISTANT.md) · [Prompt engineering](PROMPT_ENGINEERING.md) · [Observed dialogues](DIALOGUE_EXAMPLES.md) · [User guide](USER_GUIDE.md)

## Purpose and audience

The assistant helps project Owners and Members answer software development questions from their project's specifications, tasks, approved architecture decisions and indexed technical documents. A user can ask which requirement governs an implementation, request a recommendation grounded in existing constraints, or compare the applicability of two decisions. A private conversation preserves the user's earlier questions and sourced answers. The expert can verify the backend independently of the browser preview.

Project documents change, may disagree and have different authority. Retrieval-augmented generation narrows the evidence to the current authorized project and preserves citations to immutable versions and chunks. Bare model knowledge cannot establish which decision the team approved or what a specific version requires. The application treats language-model output as read-only advice. Owner review remains a separate explicit action. [SRS, US-11 and FR-CHAT-001–008](../../requirements/SRS.md#66-ai-assistant-us-11)

## Architecture and model choice

~~~mermaid
flowchart LR
    UI["Project Chat client · API hookup pending"]
    API["Spring Boot private chat REST"]
    Worker["Durable context_chat operation"]
    Context["Context Engine"]
    Store["PostgreSQL / pgvector"]
    Embeddings["OpenAI text-embedding-3-small"]
    Luna["OpenAI Responses · GPT-6 Luna"]
    Gate["Output and citation validation"]
    UI -. REST integration .-> API
    API --> Store
    API --> Worker
    Worker --> Context
    Context --> Store
    Context --> Embeddings
    Worker --> Luna
    Luna --> Gate
    Gate --> Store
    Store --> API
    API -. message history .-> UI
~~~

GPT-6 Luna is the configured default OpenAI model. The project already verified its API access and observed a real grounded answer and an explicit insufficient-context answer. Responses API provides strict JSON Schema, refusal/status envelopes and reported usage. The bounded Java adapter keeps provider details outside chat orchestration and allows repeatable HTTP fixtures. The deployment pins practical application limits to 48,000 request bytes, 2,000 output tokens and a 20 seconds assistant call cap by default, also bounded by the remaining operation deadline. No provider comparison or superiority claim is made. [Provider integration](../../architecture/Generative_LLM_Integration.md) · [Executed live smoke](../../testing/GENERATIVE_LLM_LIVE_E2E_REPORT.md)

~~~mermaid
sequenceDiagram
    actor User as Authorized API client
    participant App as Spring Boot
    participant Worker as Operation worker
    participant Context as Context Engine
    participant PG as PostgreSQL / pgvector
    participant OpenAI as Embeddings and Responses APIs
    User->>App: POST private question with an idempotency key
    App->>PG: Save question and enqueue in one transaction
    App-->>User: 202 and operation Location
    Worker->>Context: Recheck membership and retrieve authorized passages
    Context->>OpenAI: Embed bounded query when a compatible index exists
    Context->>PG: Rank current chunks
    Context-->>Worker: Evidence status, passages and missing count
    opt Complete evidence is available
        Worker->>OpenAI: Shared policy, selected scenario and separate data
        OpenAI-->>Worker: Structured answer or a classified failure
    end
    Worker->>PG: Validate citations and settle reply under current lease
    User->>App: Poll operation and load messages
    App-->>User: Ordered reply, exact citations or explicit failure
~~~

The conflict classifier EXP-15 is used by a separate conflict-check operation. A chat answer cannot invoke it, approve a decision, publish issues, execute commands or change a repository through its model output.

## Grounding, history and security

The Context Engine checks active project membership around retrieval and selects compatible active indexes. It ranks up to five passages within 2,500 context tokens and prioritizes currently approved ADR passages. A question can narrow its sources. The model receives up to three prior question/answer pairs, limited to turns already present when the question was submitted. History can clarify a reference, while project facts require retrieved evidence. If eligible evidence is incomplete, the backend returns a deterministic insufficient-context response where applicable. A missing compatible index or failed provider is reported explicitly.

The three versioned chatbot prompts share one grounding policy and are selected locally from English and Cyrillic phrases. A verified evidence ID must belong to a supplied chunk. The answer records exact source and version identifiers, a bounded excerpt and a link. Valid references identify provenance. Reviewers still need to read them to assess whether the text follows from the sources. [Prompt and schema details](PROMPT_ENGINEERING.md) · [RAG evidence](RAG_EVALUATION.md)

Authentication and authorization conceal another user's session and operation, including from the project Owner. Request bodies have a 256 KiB cap and questions allow up to 4,000 Unicode code points with nonblank content. The new rate limiter applies user, project and process budgets after replay and access checks. Valid replays return the original operation. A failure during submission rolls back the question, operation reservation and charged budget. Provider failures produce safe codes and may retry under durable limits. The attempt log carries IDs, template, timing, outcome and bounded metadata without the question, answer or retrieved text. [API workflow](USER_GUIDE.md#api-workflow) · [Security tests and configuration](REPRODUCIBILITY.md)

## Verification, UX and deployment

The [dialogue record](DIALOGUE_EXAMPLES.md) distinguishes historical live model answers, deterministic API behavior and fixture outputs. [Performance evidence](PERFORMANCE_REPORT.md) separates earlier single-operation durations from controlled multi-user behavior. The [frontend handoff](../../frontend/AI_ASSISTANT_EXPERTISE_HANDOFF.md) maps current preview controls to the public API. The browser preview displays local simulated replies. End-to-end chat UX and an externally accessible deployment are pending.

The existing RAG functionality is demonstrated with an authorized indexed source and exact citations. The expanded academic corpus, retrieval relevance benchmark, independent answer evaluation and live multi-user SLO verification are deferred. The project currently ranks candidates by distance and source type without a calibrated assistant cutoff. Retrieved material, model refusals and limited English/Cyrillic routing can still produce false positives, missed evidence or unhelpful answers. Scenario and output validation improve traceability but do not prove semantic accuracy or universal prompt-injection resistance.

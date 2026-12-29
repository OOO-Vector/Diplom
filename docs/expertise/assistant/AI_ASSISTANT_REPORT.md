# Project knowledge assistant

[Examiner entry point](EXPERT_README.md) | [Mandatory criteria](EVIDENCE_INDEX.md) | [Production prompts](PROMPT_ENGINEERING.md) | [Dialogue cases](DIALOGUE_EXAMPLES.md) | [User guide](USER_GUIDE.md)

## Purpose and audience

The assistant helps project Owners and Members answer software development questions from their project's specifications, tasks, approved architecture decisions and indexed technical documents. A user can ask which requirement governs an implementation, request a recommendation grounded in existing constraints, or compare the applicability of two decisions. A private conversation preserves the user's earlier questions and sourced answers. The browser uses the server in deployed mode. The same REST contract is available for independent verification.

Project documents change, may disagree and have different authority. Retrieval-augmented generation narrows the evidence to the current authorized project and preserves citations to immutable versions and chunks. Bare model knowledge cannot establish which decision the team approved or what a specific version requires. The application treats language-model output as read-only advice. Owner review remains a separate explicit action. [SRS, US-11 and FR-CHAT-001–008](../../requirements/SRS.md#66-ai-assistant-us-11)

## Architecture and model choice

```text
Browser Project Chat --> Spring REST --> PostgreSQL private sessions
                               |             and durable outbox
                               v
                         Operation worker
                          /            \
           Context Engine               Strict answer validation
             |       |                  ^                     |
   PostgreSQL/     OpenAI            OpenAI Responses         v
   pgvector        embeddings        (routed template)    Saved reply
```

GPT-6 Luna is the configured default OpenAI model. The project already verified its API access and observed a real grounded answer and an explicit insufficient-context answer. Responses API provides strict JSON Schema, refusal/status envelopes and reported usage. The bounded Java adapter keeps provider details outside chat orchestration and allows repeatable HTTP fixtures. The deployment pins practical application limits to 48,000 request bytes, 2,000 output tokens and a 20 seconds assistant call cap by default, also bounded by the remaining operation deadline. No provider comparison or superiority claim is made. [Provider integration](../../architecture/Generative_LLM_Integration.md) · [Executed live smoke](../../testing/GENERATIVE_LLM_LIVE_E2E_REPORT.md)

```text
Browser --> REST          POST question + idempotency key
REST --> PostgreSQL       Persist question and enqueue in one transaction
REST --> Browser          202 Accepted + operation Location
Worker --> Context Engine Recheck project membership; retrieve passages
Worker --> Responses      Send policy, scenario, and authorized data
Worker --> PostgreSQL     Validate exact citations and settle under lease
Browser --> REST          Poll operation and reload ordered messages
REST --> Browser          Saved reply and citations, or a safe failure
```

The conflict classifier EXP-15 is used by a separate conflict-check operation. A chat answer cannot invoke it, approve a decision, publish issues, execute commands or change a repository through its model output.

## Grounding, history and security

The Context Engine checks active project membership around retrieval and selects compatible active indexes. It ranks up to five passages within 2,500 context tokens and prioritizes currently approved ADR passages. A question can narrow its sources. The model receives up to three prior question/answer pairs, limited to turns already present when the question was submitted. History can clarify a reference, while project facts require retrieved evidence. If eligible evidence is incomplete, the backend returns a deterministic insufficient-context response where applicable. A missing compatible index or failed provider is reported explicitly.

The three versioned chatbot prompts share one grounding policy and are selected locally from English and Cyrillic phrases. A verified evidence ID must belong to a supplied chunk. The answer records exact source and version identifiers, a bounded excerpt and a link. Valid references identify provenance. Reviewers still need to read them to assess whether the text follows from the sources. [Prompt and schema details](PROMPT_ENGINEERING.md) · [RAG evidence](RAG_EVALUATION.md)

Authentication and authorization conceal another user's session and operation, including from the project Owner. Request bodies have a 256 KiB cap and questions allow up to 4,000 Unicode code points with nonblank content. The assistant limiter applies 8 admissions per user, 30 per project and 120 globally per process per 60 seconds by default. It runs after replay and access checks. Valid replays return the original operation. A failure during submission rolls back the question, operation reservation and charged budget. Provider failures produce safe codes and may retry under durable limits. The attempt log carries IDs, template, timing, outcome and bounded metadata without the question, answer or retrieved text. [API workflow](USER_GUIDE.md#api-workflow) · [Security tests and configuration](REPRODUCIBILITY.md)

## Verification, UX and deployment

The [dialogue record](DIALOGUE_EXAMPLES.md) distinguishes historical live model answers, deterministic API behavior, fixture output and illustrative cases. In server mode the browser creates private conversations, submits messages, polls operation state, shows processing and failure, offers explicit retry when permitted, reloads ordered history and renders versioned citations. Users can narrow searches to selected indexed sources. The older handoff recorded a previous preview and does not describe this implementation.

The operator reports an existing private Google Cloud deployment accessed through authorized IAP. Public HTTPS and independent reviewer access remain pending. The [controlled browser checklist](USER_GUIDE.md#controlled-browser-acceptance) records the remaining acceptance procedure. [Deployment attribution](../backend/submission/evidence/PRODUCTION_AND_INCIDENT.md)

Historical real assistant calls took **1,480 ms** and **1,401 ms** as stored backend durations. Ten independent authenticated clients obtained their fixture replies within **1,446 ms** of test start using disposable PostgreSQL. These measurements do not establish current browser latency or live ten-user performance. [Performance details](PERFORMANCE_REPORT.md)

The current submission passed 72 targeted backend tests and 59 frontend tests. The browser test that requires configured live providers was skipped. [Revision-matched verification](evidence/LOCAL_VERIFICATION.md)

The existing RAG functionality is demonstrated with an authorized indexed source and exact citations. The expanded academic corpus, retrieval relevance benchmark, independent answer evaluation and live multi-user SLO verification are deferred. The project currently ranks candidates by distance and source type without a calibrated assistant cutoff. Retrieved material, model refusals and limited English/Cyrillic routing can still produce false positives, missed evidence or unhelpful answers. Scenario and output validation improve traceability but do not prove semantic accuracy or universal prompt-injection resistance.


## Existing advanced capabilities

The assistant uses private scoped RAG, deterministic bilingual prompt routing and durable asynchronous jobs. It retains exact historical citations and version links and exposes safe operation diagnostics. Project analytics aggregates terminal AI operation measurements, including available token usage, durations and failures. The project analytics browser uses authenticated SSE to receive updates. The chat itself polls its operation. Recommendations about generated tasks or approved decisions remain read-only and grounded in indexed evidence. Formal conflict classification, owner approval and GitHub publication are separate workflows.

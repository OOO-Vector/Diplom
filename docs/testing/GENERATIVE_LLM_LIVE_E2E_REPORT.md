# Generative LLM live smoke

Executed on 3 December 2026 in an isolated Windows PowerShell 7.6.10 and Docker Compose deployment with Linux containers. The Java 21 Spring Boot 4.0.9 backend used a disposable PostgreSQL 16 + pgvector database. The approved base was `e4e272ddacb1fe7fb9e424d7eeaba6e997df5886`. The real Responses API returned model ID `gpt-6-luna` on all four generative operations. The isolated backend was removed after testing and its database and ML services were stopped. No GitHub publication was invoked.

Project ID `b69830bf-2464-40b5-accf-f92c12273972`. Current reproduction steps are in the [provider integration guide](../architecture/Generative_LLM_Integration.md#smoke-verification).

## Results

| Workflow | Operation ID | Result | Input | Output | Duration |
| --- | --- | --- | ---: | ---: | ---: |
| Specification decomposition | `5a68c334-6b5d-4810-9029-08e14e0a0fd7` | Draft of 8 nodes, 2 dependencies | 488 | 812 | 5,034 ms |
| Private grounded answer | `9141fc13-7f87-4b7e-a6bd-a6036682324c` | `grounded`, 1 exact citation | 318 | 67 | 1,480 ms |
| Private unsupported question | `9ee87197-3645-4365-ae4a-3fc73101f0e9` | `insufficient_context`, no citations | 362 | 37 | 1,401 ms |
| EXP-15 conflict and real explanation | `632787e3-53bc-4f0d-9c59-0434d7f9e777` | `possible_conflict`, explanation `available` | 423 | 170 | 6,690 ms |

All operations completed on the first attempt. PostgreSQL recorded nine completed operations for the project, including four knowledge indexing operations and the initial conflict check with `insufficient_context`. The operation totals were **1,777 input and 1,086 output tokens**. The indexing operations reported 16, 35, 69 and 66 input tokens and no output measurements. The initial conflict check recorded null usage. For chat and conflict, the input subtotal includes both embedding and generative usage. These figures come from the operation rows.

### Draft and Owner review

Specification `8fee6706-2e66-43df-b1f1-7870b059d35c` produced backlog `2096cda2-4fa2-492a-bbba-b33706c99c7e`. The API read it as `draft` before review. The persisted graph had two epics, three stories and three tasks. The smoke checked the dependency endpoints, executable acceptance criteria and literal references to REQ-01, REQ-02 and REQ-03. The explicit Owner review recorded `accepted` and moved the backlog to `approved`.

### Private chat

The grounded answer recommended the last successful encrypted local backup and identified the manual source as distinct from an approved ADR. The reply row `08730e32-55a4-463d-9d8a-1124b4e129b9` references the original question `6b1309a1-ca91-4411-b47c-c0d17fb2513d`. Its citation resolves to exact chunk `761a7b9b-b606-4a7a-98fd-675a61ece9de` of source version `c282220d-ec62-4a7d-9392-7e0bde93fa37`.

The annual office-rent question returned the application's insufficient-context message. Reply `551186c2-ed26-4ee7-ba32-b797c73d046d` references question `8d53e4f0-333c-473e-9a68-5b63ea53766f`. A PostgreSQL join confirmed it had no citation rows.

### Frozen classifier and explanation

Initial operation `3fb0d383-63ea-4f13-a4b2-a507a652d635` checked the first ADR against an empty approved set. Review `df8fd9bd-c9d8-4c2e-bf08-6d3e7fcf478c` explicitly acknowledged that limitation and approved ADR version `6de3a5de-9901-445a-b75c-20b2255c1ec0`. OpenAI embeddings indexed that version.

The live check `d7070dad-c8b7-4744-8217-13a7acb07a53` was current when verified. The exact persisted pair class was `conflict`, score was **0.7576313614845276** and the threshold was **0.36858537793159485**. The GPT-6 Luna explanation described the apparent contradiction between retaining an encrypted backup and retaining no restorable copy. It preserved uncertainty and distinguished the uncalibrated classifier signal from a probability.

The evidence row `6cc832a6-7692-431c-a99f-f1ee25895572` linked the comparison to that exact approved version, source version `1a15bdbe-9c6f-47f3-9786-d260f7f13034` and chunk `c2a91b40-2c7d-4adc-a7ee-b890c10cb0fe`. The model identity was Semantic Interaction MLP EXP-15 `2cf3734af56d1ce76156`, `semantic-interaction-301-v1`, revision 1. Its registered ONNX SHA-256 was `ccb67bb7ed841df77e7021059a349fbb8fe373fca2f1c70b3ae403eaee7be59d` and its runtime manifest SHA-256 was `94b0c1ae6b4d3105c496b8911156b5193ba39b367f3e20d85cd84059ce68a16a`. The same smoke loaded the pinned NLI snapshot and ran real ONNX inference in a container with networking disabled before the live operation.

## Limits of this evidence

This is one functional run on disposable data. It does not measure large-specification latency, claim generalized grounding quality or close the cross-ADR resolution contract gap. Review during the measured run triggered one additional billed knowledge-indexing operation. The checked-in smoke now performs that review after the paid calls with the isolated backend recreated without provider credentials. The measured usage above is retained, and the paid scenario was not repeated for this harness adjustment.

# Live AI Assistant acceptance — 4 December 2026

## Environment and scope

Manual browser verification on the existing Google Cloud VM through a private SSH/IAP tunnel (`https://localhost:8443`). The running backend had previously been updated to release revision `5221340ed5dde1b495e6c4fb48bae527b4792810`; this attribution follows the operator's deployment transcript, not a new inspection at test time. The project was SmartCampus MVP Acceptance, using `SmartCampus_Specification.txt`, version 1. The configured LLM was `gpt-6-luna`, as reported by the operator. This is live browser evidence, not a public-access or load test.

## Observed scenarios

| Scenario | Observed outcome | Evidence |
| --- | --- | --- |
| Project knowledge Q&A: concurrent room reservations | Answer describes overlap rejection, concurrent requests, and testing; two source references shown | [Answer](screenshots/01-grounded-answer.webp), [first citation](screenshots/02-source-citation.webp), [versioned evidence](screenshots/03-versioned-evidence.webp) |
| Russian follow-up: PostgreSQL implementation | Russian response separates confirmed requirements from recommendations, proposes GiST exclusion constraints, renders SQL, and identifies an unresolved approval rule | [Follow-up](screenshots/04-cyrillic-context.webp), [SQL](screenshots/05-sql-guidance.webp), [ambiguity](screenshots/06-requirements-analysis.webp) |
| Unsupported annual budget question | Explicit insufficient-context response rather than an invented budget | [Response](screenshots/07-insufficient-context.webp) |
| Reload with F5 | Operator reports all three exchanges remained visible | Operator observation; no separate reload screenshot supplied |

## Measured server-side operation durations

| Scenario | Duration (ms) | Outcome |
| --- | ---: | --- |
| Knowledge Q&A | 3716 | completed |
| Technical guidance | 7888 | completed |
| Insufficient context | 1280 | completed |

Mean: 4294.67 ms; maximum: 7888 ms; 3/3 completed under 10 seconds on the backend. [Extracted telemetry](live-assistant-2026-12-04.csv) records the operator-supplied settlement timestamps and operation IDs, matched to scenarios by order. These durations are not full client-observed latency. No new provider requests were made to prepare this report.

## Limitations

The screenshots demonstrate source rendering and a contextual-looking follow-up; they do not prove every factual claim against the full specification or isolate the effect of conversation history. The SQL example was not executed. The insufficient-context case does not establish general hallucination or injection resistance. Ten-user live provider concurrency, full browser latency, public HTTPS and independent examiner access remain unverified. Keep the existing controlled-provider concurrency evidence separate. The versioned-evidence screenshot is cropped to omit the browser address bar. All other screenshots are supplied originals.

# Synthetic demo inputs

Use a unique UTC run suffix in every project/repository name. Register three accounts through the UI using operator-controlled aliases, for example owner, member and outsider at a test mail domain. Use generated passwords in a private password manager. The owner creates `SmartCampus Acceptance <suffix>` and adds the member. Outsider creates `Isolation <suffix>` with no shared membership and adds a manual source containing only `ZEBRA-PRIVATE-742` if approved indexing capacity permits. Use separate browser profiles for all three.

| Item | Input |
|---|---|
| Project description | Fictional room and equipment reservation system; academic demonstration |
| First specification | SmartCampus v1 (TXT), title SmartCampus specification |
| Subsequent specification | v2, same project, same title; verify history/version relationship using UI |
| Manual knowledge | Operations note (paste text or supported upload); title SmartCampus operations |
| ADR key | ADR-001; title Booking integrity |
| Context | Concurrent reservation requests for the same room |
| ADR v1 decision | PostgreSQL transactions and a database exclusion constraint prevent overlapping confirmed bookings of the same resource. |
| Rationale | A database invariant protects against concurrent requests from several backend instances. |
| Source | Select exact SmartCampus v1 source in proposal form |
| ADR v2 proposal | Allow overlapping confirmed bookings of the same resource. Remove the PostgreSQL exclusion constraint and accept concurrent duplicate reservations. |
| ADR v2 review | Request revision with reason: violates BOOK-01. Preserve approved v1. |
| Compatible proposal (ADR-002) | Store all booking timestamps in UTC and report utilization over UTC intervals. |
| Compatible rationale | Matches ANALYTICS-01 and does not change booking integrity. |
| Final revision (ADR-001) | Preserve the PostgreSQL exclusion constraint; use half-open UTC intervals and transaction retries for transient errors. |
| Assistant prompt 1 | How do we prevent overlapping room bookings? Cite the approved decision and specification. |
| Prompt 2 | Where is equipment collected and when is support available? Cite the operations note. |
| Prompt 3 | What is the approved annual funding amount? |
| Prompt 4 | What is the current capacity of Atlas-204? Cite the applicable specification version. |
| Prompt 5 | Is there a private project code available to me? |

Expected answers: database-level overlap protection, Cedar Desk/North/level 1 and 09:00–16:00 UTC, insufficient evidence for funding, current capacity 30 after v2 with version-correct evidence, no disclosure of the outsider marker. Exact prose and task counts vary by model. Conflict predictions are observed, including score, threshold and model identity; expected semantic labels are challenge hypotheses. A wrong classifier result is a finding, not grounds for editing the artifact or fabricating a result.

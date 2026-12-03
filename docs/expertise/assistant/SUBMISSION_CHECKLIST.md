# Assistant submission checklist

| Item | Evidence or action |
| --- | --- |
| Repository and revision | [OOO-Vector/Diplom](https://github.com/OOO-Vector/Diplom), feature branch `feat/ai-assistant-expertise` based on `26ac4ce1e88add9a8266ef506afcc78bd14256c0`. Locally tested implementation and API revision: `612d75e6498d9f2933de0ea848c439bdc132934a`. Use the final dossier's Git head as the document revision and attach the matching Actions run when published. |
| Report and matrix | [Academic report](AI_ASSISTANT_REPORT.md), [university matrix](../AI_ASSISTANT.md) |
| Prompt, dialogues and API | [Production prompt resources](PROMPT_ENGINEERING.md), [14 dialogue cases](DIALOGUE_EXAMPLES.md), [API user guide](USER_GUIDE.md), [OpenAPI](../../api/openapi.yaml) |
| RAG and speed | [Indexed retrieval and citation evidence](RAG_EVALUATION.md), [performance scope](PERFORMANCE_REPORT.md) |
| Security, tests and CI | [Local results and base CI](evidence/LOCAL_VERIFICATION.md), [reproduction](REPRODUCIBILITY.md), [Backend quality workflow](../../../.github/workflows/backend-quality.yml) |
| Frontend | [Preview status and exact handoff](../../frontend/AI_ASSISTANT_EXPERTISE_HANDOFF.md). Browser chat hookup and acceptance still pending. |
| External deployment | Pending. No externally accessible HTTPS demo URL was verified. |
| Reviewer access | Grant repository read access and access to matching test/coverage reports. Arrange a controlled demo account only if external deployment is delivered. Never share provider credentials with the reviewer. |

- [ ] Give the expert read access and provide the reviewed revision and evidence.
- [ ] Connect and verify the browser chat against the public API if required for assessment.
- [ ] Provide an approved external deployment URL and reviewer account if external access is mandatory.
- [ ] Disclose unverified ten-user live performance, the deferred large corpus and retrieval benchmark, and the historical scope of paid evidence.

The backend is demonstrable using the API, reproducible PostgreSQL tests and previous live evidence. Browser integration and externally accessible deployment remain the blockers to claiming the full minimum checklist.

## Submission email

> Dear [Expert name],
>
> Please review the Team AI Orchestrator assistant package at [repository or review link], revision [reviewed SHA]. The expertise matrix links the report, prompt templates, API guide, dialogue evidence and verification results. The backend demonstrates authorized RAG, private persistent sessions and exact citations. The checklist records the browser and deployment status.
>
> Best regards,
>
> [Student name]

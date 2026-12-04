# Frontend expertise

| Claimed criterion | Where implemented | How to verify |
| --- | --- | --- |
| Protected project workspace | [AppShell](../../frontend/src/widgets/layout/AppShell.tsx), [auth session](../../frontend/src/features/account/authSession.ts) | Run the auth and router suites, then check access as Owner, Member and a foreign account on the deployed stack. |
| Revisioned planning and approval | [ServerPlanning](../../frontend/src/pages/ServerPlanning.tsx) | Upload a specification, generate a backlog, edit a task, validate and approve; reload the workspace. |
| GitHub App and issue publication | [ServerGitHub](../../frontend/src/pages/ServerGitHub.tsx) | Authorize against a disposable repository, publish selected items and inspect remote links and results. |
| ADR and knowledge provenance | [Decisions](../../frontend/src/pages/ServerProjectDecisions.tsx), [Project Memory](../../frontend/src/pages/ProjectMemoryPage.tsx) | Review a proposal, inspect its versions and open cited historical source content. |
| ML conflict result presentation | [Decisions](../../frontend/src/pages/ServerProjectDecisions.tsx) | Run an actual conflict check and inspect freshness, model metadata, scores and evidence. |
| Persistent assistant and exact citations | [Chat](../../frontend/src/pages/ProjectChatPage.tsx), [citations](../../frontend/src/pages/MemoryCitation.tsx) | Ask a Cyrillic question, inspect evidence and reopen conversation history. |
| Authenticated live analytics | [Analytics session](../../frontend/src/features/projects/model/projectAnalytics.ts), [dashboard](../../frontend/src/pages/ProjectAnalyticsPage.tsx) | Observe a server update in two authorized sessions, disconnect one and verify reset on reconnect. |

[Frontend report](frontend/FRONTEND_REPORT.md) · [Acceptance report](frontend/MVP_ACCEPTANCE_REPORT.md) · [Submission checklist](frontend/SUBMISSION_CHECKLIST.md)

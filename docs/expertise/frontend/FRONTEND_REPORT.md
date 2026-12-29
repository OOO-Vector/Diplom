# Frontend report

The React and TypeScript workspace uses the versioned REST API for authenticated project work. Vite builds the SPA, React Router provides route boundaries, TanStack Query manages server state and Zod checks consumed response fields. The production paths for planning, GitHub, decisions, knowledge, chat and analytics use server data. The local demo and controlled test fixtures are used for development and testing.

| SRS requirement | UI component | Backend endpoint under the project | Current status | Required correction |
| --- | --- | --- | --- | --- |
| US-01, FR-AUTH, FR-PRJ | Account pages, workspace, project settings, members | `/auth/*` and `/users/me` at API root, `/projects`, `/members` | Server-backed | Verify role change, archive and session expiry on live stack. |
| US-02, FR-DEC-001–003 | ServerPlanning, SpecificationUpload | `/specifications`, `/specifications/{id}/text` | Server-backed TXT/PDF upload, versions and extracted text | Verify PDF and limits on deployed stack. |
| US-03/04/09, FR-DEC | ServerPlanning | `/specifications/{id}/decompositions`, `/operations/{id}`, `/backlogs` | Server-backed generation, editing, dependencies, validation and Owner review | Verify generation, validation failure and approval after reload. |
| US-10, FR-GIT | ServerGitHub, GitHubCallback | `/github/authorizations`, `/github/connection`, `/github/publications`, `/github/issue-mappings`, `/github/reconciliations` | UI uses GitHub App and authorized server operation results | Register callback and verify with a disposable installation and repository. |
| US-05/06, FR-MEM | Decisions, Proposal, Project Memory | `/decisions`, `/versions/{id}/reviews`, `/knowledge-sources` | Proposal, review, version history and manual knowledge use REST | Verify automatic indexing of an approved decision and exact historical retrieval. |
| US-07/08, FR-CON | Decisions | `/decisions/{id}/versions/{id}/conflict-checks`, `/reviews` | Server scores, freshness, explanations and Owner review | Capture real inference outputs and the insufficient-context case. |
| US-11, FR-CHAT, FR-CE-01 | Chat, MemoryCitation | `/chat-sessions`, `/chat-sessions/{id}/messages`, `/operations/{id}`, exact knowledge version | Server history, Unicode, citations, retries, rate-limit feedback | Verify provider failure, insufficient context and cross-account privacy on live stack. |
| US-13, FR-ANL | Analytics | `/analytics`, `/analytics/events` | Authenticated fetch-based stream, UTC selection and reconnect | Capture two live browser sessions receiving an operation or review update. |
| US-14/15 | Workspace controls and evaluation materials | Applicable feature endpoints | Component feedback and keyboard controls | Run responsive, accessibility and participant evaluation on deployed build. |

[Architecture](ARCHITECTURE.md) · [API integration](API_INTEGRATION.md) · [UX report](UX_REPORT.md) · [Tests and coverage](TESTING_AND_COVERAGE.md)

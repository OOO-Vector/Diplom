# Frontend architecture

```mermaid
flowchart LR
  Browser --> Router[React Router and workspace]
  Router --> Pages[Project and account pages]
  Pages --> Query[TanStack Query]
  Pages --> Stream[Analytics fetch stream]
  Query --> Session[Authenticated session]
  Stream --> Session
  Session --> API[Same-origin API proxy]
  API --> Spring[Spring Boot REST and SSE]
```

Route-local state holds forms and drafts. The URL carries a server operation UUID so a reload can recover planning or publication status, and Planning also uses the URL for selected specification and backlog versions. The signed-in shell caches selected chat and Memory view preferences in memory by project. Changing accounts remounts this shell and clears the TanStack Query cache. Analytics persists only its ISO date pair in account- and project-scoped browser storage. Analytics history entries carry scope metadata, and the auth redirect omits those filters when authentication is required. Session JWTs stay in memory and the backend manages its refresh cookie. [App](../../../frontend/src/app/App.tsx) · [Session](../../../frontend/src/features/account/authSession.ts) · [Analytics range](../../../frontend/src/features/projects/model/useAnalyticsRange.ts)

Pages assemble workflows from project features and shared controls. Public server statuses, IDs and revisions flow through Zod schemas before rendering. UI authorization follows workspace roles and archive status. The backend enforces access.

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

Route-local state holds selections, forms and drafts. The URL holds a server operation UUID when planning or publishing so a reload can recover status. TanStack Query holds server results and consumes cancellation signals. The app clears its query cache on an authenticated identity change. Session JWTs stay in memory and the backend manages its refresh cookie. See [App](../../../frontend/src/app/App.tsx) and [authSession](../../../frontend/src/features/account/authSession.ts).

Pages assemble workflows from project features and shared controls. Public server statuses, IDs and revisions flow through Zod schemas before rendering. UI authorization follows workspace roles and archive status. The backend enforces access.

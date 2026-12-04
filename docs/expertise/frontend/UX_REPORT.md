# Frontend UX

The application reuses the project sidebar, header, upload control and established styles. The workspace links projects and feature areas. Forms have visible labels, native keyboard activation and disabled pending actions. Core views report loading, request failure and empty results. Backlog removal and repository disconnection require a second action.

Analytics shows UTC date boundaries, connection state and missing measurements. The assistant presents retrieved citations as expandable controls and renders answer text through React escaping. Decisions show conflict results and review records. Project Memory shows the index status of the selected source version.

## Frontend excellence acceptance

The audit used the application logo, Poppins, orange active navigation and blue controls from the existing interface. The repository UX specification, SRS and frontend architecture set the scope. The linked Figma prototype requires an invitation. The production entry point served through Caddy was audited with Playwright and disposable REST fixtures. The baseline reproduced the analytics defect. Applying October 12–13, then moving from Analytics to Tasks and back, restored the default range. The mobile baseline displayed the entire Projects sidebar above the active workspace.

| Surface | Audit and verification |
| --- | --- |
| Authentication, account, projects and inbox | Stronger form borders and contrast, larger auth controls and existing inline validation. The fixture suite visits sign-in, registration, account settings, the project list and inbox. |
| Workspace navigation and settings | Contextual breadcrumbs provide safe internal parent links on deep routes. The sidebar preserves project and module selection and defaults to compact on narrow screens. Project settings and member-management screens are part of the screenshot suite. |
| Planning and specifications | A collapsible hierarchy, one task editor, filtered checkbox dependencies, an unsaved-changes dialog and bounded extracted-text preview. Server authorization, revision checks and existing review controls still apply. The CI stack separately verifies the real specification upload. |
| Analytics | UTC presets and a custom calendar share an applied inclusive-date view. REST and SSE still receive inclusive `from` and exclusive `to` instants. Only date preferences are stored under the account and project key, with URL/history synchronized. Missing measurements remain `N/A`; missing daily buckets are shown as a dash. |
| Assistant and Memory | Existing safe Markdown and version-correct citations are retained. The chat composer supports Enter and Shift+Enter and preserves reading position away from the latest reply. Memory shows search, source type, version state and the existing retry action. |
| ADR and ML | Searchable proposal sources and a decision list alongside version details. Distinct outcomes, an uncalibrated score marker and the returned threshold keep human review explicit. The pictured scores are fixture data. |
| GitHub | Installation and repository ID guidance sits beside the existing fields. The visual fixture includes a repository and synced issue mapping. Production OAuth exchange and remote issue creation were outside this run. |

The UI reuses native dialog focus handling, labeled buttons, project-scoped lists, responsive split panels, existing loading and error feedback and the shared date calendar. It does not add a component framework. The Playwright matrix uses 1920×1080, 1366×768, 1024×768 and 390×844, checks horizontal overflow and captures populated workspaces as well as loading, empty and authorization errors. Screenshots are CI artifacts. The browser test can also run against a local Caddy serving `npm run build` using `E2E_BACKEND_URL` and `npx playwright test ux-acceptance.spec.ts`. The production CI stack also runs the existing real backend and authenticated SSE smoke. Paid-provider traces, participant usability testing and a full accessibility conformance audit are separate evidence.

[UX specification](../../frontend/UX/UX_specification.md) · [SRS UX requirements, section 7.5](../../requirements/SRS.md) · [Browser acceptance tests](../../../frontend/e2e/ux-acceptance.spec.ts) · [MVP browser acceptance](MVP_ACCEPTANCE_REPORT.md)

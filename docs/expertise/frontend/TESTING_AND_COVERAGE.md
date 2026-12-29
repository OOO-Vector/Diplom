# Frontend testing and coverage

Local verification on Windows with Node.js 20.11.1 on 4 December 2026.

| Command | Result |
| --- | --- |
| `npm ci --prefer-offline --no-audit --no-fund` | Passed in a clean temporary directory using the frontend lockfile. |
| `npm run lint` | Passed. |
| `npm run build` | TypeScript and production Vite build passed. |
| `npm run test:coverage` | 52 passed in 12 files. The unchanged 70% line gate passed. |
| `npm run test:e2e` | 1 local-demo browser test passed. The opted-in live assistant and analytics test was skipped because a configured stack was unavailable. |

| Metric | Covered / total | Percent |
| --- | ---: | ---: |
| Lines | 6,412 / 8,388 | 76.44% |
| Statements | 6,412 / 8,388 | 76.44% |
| Branches | 1,333 / 1,788 | 74.55% |
| Functions | 304 / 444 | 68.46% |

Vitest uses V8 coverage across authored `src/**/*.ts` and `src/**/*.tsx`, excluding colocated test sources and declaration files. The component and integration cases use controlled API responses for authentication, membership, specification upload and decomposition, assistant history and citations, ADR conflict evidence, project knowledge, GitHub issue links, and SSE update and reset. The local browser test exercises registration, project creation, specification version persistence and logout in demo mode.

Generated artifacts are `frontend/coverage/coverage-summary.json`, `frontend/coverage/index.html`, `frontend/test-results/vitest.xml` and `frontend/playwright-report/index.html`.

[Vitest configuration](../../../frontend/vite.config.ts) · [Playwright configuration](../../../frontend/playwright.config.ts) · [Live Playwright scenario](../../../frontend/e2e/assistant-analytics.spec.ts)

## Frontend excellence checks

The production Caddy check runs the real specification and authenticated SSE smoke plus a deterministic UX suite. The fixture suite exercises UTC range persistence, account and project isolation, browser history, planning, knowledge sources, chat and conflict presentation. Its screenshots are part of the `production-container-evidence` workflow artifact. Fixture responses are synthetic and provide no live provider or GitHub publication evidence.

React Router DOM was upgraded from 6.30.6 to 7.18.7 and Zod from 3.25.76 to 4.6.7. `npm audit --omit=dev` reported zero findings after the upgrade. The full audit still reported four Critical tooling entries (`vitest`, `@vitest/coverage-v8`, `tinypool` and `cross-spawn`), one High (`vite`) and 12 Moderate. The release image uses the built static files without these Node development dependencies. The findings still require a tooling upgrade and are not suppressed. [React Router advisory](https://github.com/advisories/GHSA-wrjc-x8rr-h8h6) · [Zod advisory](https://github.com/advisories/GHSA-mrhx-c7xc-m3w5)

# Authentication security review

5 December 2026 · `teamai-orchestrator.duckdns.org` · Reported issue: **Possible phishing detected on user login**.

## What we verified on the public deployment

- HTTP redirected to HTTPS on the same hostname (308). HTTPS returned the application shell for `/`, `/login` and `/register`. A clean production rebuild from `5f8d28c47bca9dd0ef30afbbe42c580b5bc5cd45` matched all 40 public asset files byte for byte. The three HTML bodies matched after normalizing line endings and blank lines. The HTML loads one same-origin module and a same-origin stylesheet. The inspected authentication code contains no third-party login script, external form handler or open redirect. This check covers the observed responses and reviewed source.
- The live CSRF endpoint returned 200 with `Cache-Control: no-store` and a `Secure`, `HttpOnly`, `SameSite=Lax` cookie. Login and registration POSTs with missing or foreign Origin returned 403. No real credentials or successful production login were used in this audit.
- Backend source and tests confirmed strict Origin and CSRF enforcement, Argon2id password hashing, generic login rejection, secure refresh cookies and redacted credential records. The browser keeps production access tokens in memory. App sign-in and GitHub App repository authorization are separate. GitHub authorization starts from an authenticated project action and validates the GitHub OAuth destination.
- The production npm manifest audit returned zero known advisories. All 136 lockfile entries with a production resolution used the npm registry and pinned integrity metadata. A [recent CI Java dependency scan](https://github.com/OOO-Vector/Diplom/actions/runs/47414073063) matched the 152 local runtime coordinates exactly. It reported three Medium package findings for two OpenTelemetry advisories and no High or Critical Java dependency findings. These affect request availability. The audit found no evidence of credential exfiltration or injected code in the reviewed paths. The source of Google's classification remains unconfirmed. [OpenTelemetry tracestate advisory](https://github.com/open-telemetry/opentelemetry-java/security/advisories/GHSA-ccrj-gw8r-854m) · [OpenTelemetry baggage advisory](https://github.com/open-telemetry/opentelemetry-java/security/advisories/GHSA-rcgg-9c38-7xpx)

## Changes prepared locally

- Sign-in and registration identify Team AI Orchestrator as an independent university project and explicitly ask for a project-specific password. The fields retain password masking and the standard `username`, `current-password` and `new-password` autocomplete values.
- Both forms declare same-origin POST targets. The production auth client checks for HTTPS before any request, acquires CSRF on the same origin and refuses redirects, including a 307 that could otherwise forward a request body. Passwords travel in the JSON body.
- The edge configuration adds HSTS and a document Content Security Policy restricting form submissions and scripts to the site origin. Browser connections allow the site and the existing GitHub repository metadata endpoint. The edge drops external `Tracestate` and `Baggage` before proxying to the backend. The OpenTelemetry dependency upgrade remains a separate release item.

## Local verification and review submission

Frontend lint and production build passed. Vitest passed 59 tests with 75.36% line coverage. Five Chromium regressions passed under the production CSP with fixture data, covering login, registration, redirect rejection, refusal to authenticate over HTTP and GitHub callback exchange. The initial focused audit passed 22 backend auth and rate-limit tests and seven Security Spike tests. The follow-up disposable Compose smoke verified HTTPS registration, login, authenticated SSE, and GitHub callback and signed fixture webhook routing.

The candidate has not been deployed and the Google review has not been submitted. After authorized deployment, verify the new page text and response headers at Search Console's affected URLs, and exercise sign-in with a disposable account. Then use **Security Issues → Request Review**. [Google Search Console instructions](https://support.google.com/webmasters/answer/9044101#fix_the_problem)

Suggested text for the review after those public checks pass:

> Team AI Orchestrator is an independent university project. We reviewed the login and registration pages after the security warning. The served frontend assets matched a clean build of the reviewed source. We clarified the project's identity on both forms and restricted authentication to same-origin HTTPS POST requests with CSRF protection. The browser refuses authentication redirects. We added a Content Security Policy restricting form and script origins and enabled HSTS. We verified the changes on the affected URLs and confirmed sign-in using a test account. Please reassess the warning.

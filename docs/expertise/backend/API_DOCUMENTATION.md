# API documentation and integration

The checked-in [public OpenAPI 3.0.3](../../api/openapi.yaml) is the source of truth. See the [implementation register](../../api/API_Implementation_Register.md), [API decisions](../../api/API_Decisions.md) and [verification notes](../../api/API_Verification.md) for implemented and deferred capabilities. The [private ML contract](../../api/ml-inference.openapi.yaml) covers typed inference, health, readiness and internal metrics. It is intended for service operators and the Java adapter.

## View and validate

From the repository root, render the checked-in public contract with the pinned Redocly CLI. Open the generated standalone HTML locally. The private contract can be rendered by changing the input and output filenames in an operator-only location. Do not serve private docs or Actuator through the public reverse proxy.

~~~powershell
New-Item -ItemType Directory -Force backend/build/reports/contracts | Out-Null
npx --yes @redocly/cli@2.82.0 build-docs docs/api/openapi.yaml -o backend/build/reports/contracts/public-api.html
Set-Location backend
.\gradlew.bat openApiValidate
~~~

Both contracts passed the pinned Redocly lint, and the public contract rendered successfully to a 495 KiB standalone HTML file in the local verification.

## Getting started

1. Over HTTPS, fetch `GET /api/v1/auth/csrf` using the configured browser Origin and credentials. Retain the Secure cookie and send its paired token as `X-CSRF-Token` on registration, login, refresh and logout. Send the configured exact Origin on auth POST. [Security Design](../../architecture/Security_Design.md)
2. Use `Authorization: Bearer <access-token>` for `GET /api/v1/users/me` and project routes. Use the refresh endpoint when needed. Never put tokens in a URL or paste them into logs.
3. Create a project and submit a multipart TXT or text-layer PDF specification. Follow the documented file and text caps. Start a decomposition by its immutable version, send an idempotency key and poll the 202 response's `Location`.
4. Send the current `If-Match` precondition on documented backlog/ADR mutations. The Owner reviews drafts explicitly. After approval, publication uses an operation with reconciliation rules. Use the same key only when retrying the identical transport request.
5. For analytics, request a UTC range and consume the documented authenticated SSE stream. Use a Fetch reader or another SSE client that sends the bearer header. A reset carries the current snapshot. Honor the revision and cursor semantics. [Analytics API evidence](../REAL_TIME_ANALYTICS.md)

RFC 9457 responses include `type`, `title`, `status`, `code` and `correlationId`. Handle validation (400), authentication (401), forbidden (403), unavailable or foreign resource (404), state/idempotency conflict (409), stale precondition (412), size (413), rate (429, honor `Retry-After`), validation deferred by provider constraints (422 where documented) and temporary provider unavailability (503). An operation may accept and later fail. Read its terminal status and retryability before retrying. Authentication responses and private resources follow the explicit OpenAPI error variants rather than the illustrative list above.

The public path prefix is `/api/v1`. Clients should follow documented schema and pagination limits, accept additive fields where appropriate and treat removals, incompatible required fields and major behavior changes as versioned decisions. The new `X-Correlation-ID` on API requests matches the generated Problem Details field for errors. The service does not echo caller-selected identifiers into operational logs.

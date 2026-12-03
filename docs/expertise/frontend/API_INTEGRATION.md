# Frontend API integration

Serve the frontend over HTTPS and forward same-origin `/api/v1` to Spring Boot. Configure `API_PROXY_TARGET` for Vite development. In production, route `/api` to the backend and serve the frontend entry document for direct SPA navigation. Preserve `Authorization`, `Last-Event-ID`, `Retry-After` and the backend cookie behavior. Disable buffering for analytics SSE and allow the heartbeat and connection lifetime to pass through the proxy.

Axios uses a common request path and Problem Details normalization. The session layer shares token refresh and retries eligible reads once. Mutating workflows use documented revision headers and idempotency keys where required. Polling reads the dedicated operation until settlement. UI navigation ends client observation.

Register the deployment's HTTPS `/github/callback` URL with the GitHub App and set the matching backend `GITHUB_APP_REDIRECT_URI`. The user confirms the first-party callback. Authorization code and state are stripped from the URL and retained in component memory during confirmation.

[OpenAPI](../../api/openapi.yaml) · [API implementation register](../../api/API_Implementation_Register.md) · [Frontend deployment](../../../frontend/README.md)

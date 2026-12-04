# Runtime verification

The [production smoke](../../../deployment/verify.sh) uses disposable credentials, loopback HTTPS and its own Compose project. It checks API routing, SPA fallback, Actuator concealment, private ports, a database restore and persistence after recreation. Results and case scope are attached to the [CI workflow](../../../.github/workflows/containerization.yml). Full-stack acceptance must be repeated after the frontend integration is accepted. Public HTTPS and provider-based workflows require authorized infrastructure and credentials.

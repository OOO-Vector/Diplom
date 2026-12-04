# Release images

CI builds a verified Gradle jar for the non-root Java 21 runtime, a lockfile-based React build in Node with only static files copied to Caddy, the PostgreSQL release image, and the reviewed EXP-15 runtime. The NLI snapshot is provisioned before startup. Use image digests from reviewed builds in the production environment file. See [ML runtime instructions](../../../ml/README.md) and [production workflow](../../../.github/workflows/containerization.yml).

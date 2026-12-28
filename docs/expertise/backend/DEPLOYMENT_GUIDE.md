# Backend deployment and recovery

## Current production status

The operator confirms Google Cloud deployment of `9fd7a0208a1e48b89d443b4636c8176e53f48733` on Debian Linux, 4 vCPU, 8 GB RAM and 80 GB storage, using Docker Compose, PostgreSQL 16 and pgvector 0.8.7. Backend, frontend, PostgreSQL and private ML images are published to GHCR. Access requires an authorized private IAP tunnel. Public HTTPS remains pending security approval; no unrestricted external access or automated remote rollout is claimed. [Attribution and missing attachments](submission/evidence/PRODUCTION_AND_INCIDENT.md).

The manual backup/restore verification matched 2 users, 3 projects, 25 Liquibase changesets and pgvector 0.8.7. These describe the verification snapshot, not the current database state. The instructions below are operator procedures and historical disposable CI evidence, not authorization to expose or redeploy production.

## Local and staged verification

Install JDK 21, Node.js 24 and Docker with Compose. Build and verify with `backend/gradlew.bat clean check bootJar` on Windows. The [backend image](../../../backend/Dockerfile) runs the built jar under a non-root identity. The [existing Compose deployment](../../../compose.yaml) provisions PostgreSQL 16 and its persistent volume, backend and private ML service. The [ML deployment guide](../../../ml/README.md#windows-powershell-deployment-smoke) covers exact model registration, pinned NLI snapshot, PostgreSQL and RSA file setup. The [optional monitoring profile](OBSERVABILITY.md) is separate.

Create an authorized env file outside Git. Set database and application credentials, exact HTTPS Origins and JWT issuer/audience/key ID. Provision readable PKCS#8 private and X.509 public keys for the non-root backend UID. Pre-fetch the pinned NLI cache. Enable providers individually and assign credentials only to services requiring them. Configure a current signed GitHub App private key only when live GitHub use is approved.

## Future approved public ingress and network policy

1. Run PostgreSQL, backend and private ML on Compose networks. Keep PostgreSQL and backend loopback host bindings for the single-host staging topology. Restrict PostgreSQL to its app/migration clients and leave private ML and management ports unbound on the host. A release override may remove the PostgreSQL host binding entirely.
2. On the authorized host give the SRS-approved public frontend origin its exact HTTPS value. Point an approved DNS name at the reverse proxy. Terminate TLS at the proxy, expose only port 443 and the HTTP redirect/challenge port, and forward permitted `/api/v1/*` requests to `127.0.0.1:8080`. Proxy the streaming responses without buffering and allow the documented SSE reconnection window. Reject other paths, including `/actuator` and internal ML endpoints. Perform the existing Origin/CSRF and Bearer checks through the proxy before granting reviewer access.
3. Pin registry digests when using published images. For PostgreSQL, build the [release variant](../../../database/Dockerfile.release), set its digest in an authorized deployment overlay and repeat the migration/restore check. The [scanner evidence](SECURITY_AUDIT.md#dependency-and-image-scanning) records unresolved release-image risk. Liquibase applies pending changes using the migration role at startup. Verify successful startup against the intended database and check the private ML readiness endpoint and application smoke before routing users. Restart policies are present in Compose. Keep rollout scoped to the named environment.

For a host Caddy ingress, the following route filters access and disables response buffering for the API, including SSE. Replace the placeholder domain with the approved hostname and set host deployment policy separately.

~~~caddyfile
api.example.test {
    handle /api/v1/* {
        reverse_proxy 127.0.0.1:8080 {
            flush_interval -1
        }
    }
    respond 404
}
~~~

## Backup and rollback

Use `pg_dump --format=custom` for a consistent logical database archive and back up deployment metadata separately from secrets. Include privileges and migration history in the recovery plan. Store files encrypted with controlled retention. Restore into a new isolated PostgreSQL 16 + pgvector database with required roles and verify schema, indexes, historical knowledge references and authentication before a cutover. Confirm database compatibility before rolling back an image after a migration. Avoid deleting existing volumes. A production manual restore snapshot is operator-confirmed above; attaching its sanitized transcript remains a handover item. Externally accessible approved HTTPS remains pending; the local procedure does not establish a public URL.

In historical disposable hosted CI, the core and monitored production presets both passed HTTPS, registration and login, project creation, authenticated SSE, restore and PostgreSQL recreation. Each restore matched 25 Liquibase records, pgvector, one probe row and one real project. ML readiness recovered after restart. The test loaded an ephemeral mounted GitHub App RSA key, obtained an authorization URL with the exact configured first-party redirect and requested the callback path through Caddy. It did not contact GitHub OAuth or test a production callback UI or installation. [Executed checks](https://github.com/OOO-Vector/Diplom/actions/runs/47242123483/artifacts/15792556000)

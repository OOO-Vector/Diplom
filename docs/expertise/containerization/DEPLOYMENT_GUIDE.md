# Single-server deployment

On an authorized Linux host install Docker Engine and Compose v2 with support for !reset and !override. Point public DNS at the server, allow inbound TCP 80/443, and prepare the pinned NLI files, JWT keys and an environment file outside the repository based on the [template](../../../deployment/production.env.example). Restrict file access to the deployment operator and container UID as appropriate.

```sh
docker compose --env-file /etc/teamai/production.env -p teamai -f compose.yaml -f compose.production.yaml --profile ml config --quiet
docker compose --env-file /etc/teamai/production.env -p teamai -f compose.yaml -f compose.production.yaml --profile ml pull
docker compose --env-file /etc/teamai/production.env -p teamai -f compose.yaml -f compose.production.yaml --profile ml up -d --no-build --wait --wait-timeout 180
```

Run the backup drill first. Verify HTTPS from another machine, ensure the SPA and API share an origin, then check login, projects and authenticated SSE without putting tokens in URLs. Use the same fixed project name for subsequent updates. Roll back to the previous reviewed image digests only after checking schema compatibility. A destructive schema rollback requires a reviewed restore into an independent database and a planned cutover. Add the existing [observability overlay](../../../compose.observability.yaml) only when provisioning its credentials and writable telemetry mount.

## Provisioning and protected release

Use an authorized amd64 Linux server with synchronized time, Docker Engine and Compose v2.36 or later. A starting allocation for evaluator staging is 4 vCPU, 8 GiB RAM and 50 GiB free SSD. Reserve separate space for encrypted database backups. This is sizing guidance with headroom for image pulls, the pinned NLI cache, monitoring and database growth. It is not a measured minimum or a throughput guarantee.

1. Approve an external hostname and create its DNS record. Permit TCP 80/443 at the firewall and keep PostgreSQL, ML and management ports private. Restrict administrative SSH and use a named operator account.
2. On trusted reviewed develop/main, run the release workflow with publish=false for a dry build. Enable publish only after approval. The workflow must be registered on the GitHub default branch for manual dispatch. The authorized command is `gh workflow run release-images.yml --repo OOO-Vector/Diplom --ref develop -f publish=true`. Inspect the workflow summary and set the four release image variables to its image@sha256 entries. Registry credentials for the server need pull-only rights. If private, use docker login ghcr.io --password-stdin through the host credential store.
3. Put private JWT and optional GitHub App RSA files in a dedicated directory mounted read-only at /app/keys. Set ownership to the container UID and use mode 0600 for private files and 0700 for the directory. Fill /etc/teamai/production.env and restrict it to the deployment account. Prepare the pinned NLI cache from the reviewed ML instructions.
4. To enable GitHub App, register the exact delivered frontend callback URL in GitHub and set GITHUB_APP_REDIRECT_URI to that value. Set GITHUB_APP_PRIVATE_KEY_FILE to the container path /app/keys/github-app.pem. Register https://your-authorized-host/api/v1/webhooks/github separately as the webhook endpoint. A valid OAuth frontend page must exchange the returned code and state via the authenticated connection API. The SPA fallback test verifies proxy routing only. Keep the GitHub App disabled for public users until a real authorized repository and the accepted callback UI are verified.
5. Execute the Compose commands above, then verify registration or reviewer login, an authorized project and authenticated SSE from another network. Check code review approval, release scan disposition and rehearsal evidence before switching users to the host. For optional monitoring use an SSH tunnel to loopback Grafana and supply the dedicated telemetry variables.

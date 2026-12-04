# Single-server deployment

On an authorized Linux host install Docker Engine and Compose v2 with support for !reset and !override. Point public DNS at the server, allow inbound TCP 80/443, and prepare the pinned NLI files, JWT keys and an environment file outside the repository based on the [template](../../../deployment/production.env.example). Restrict file access to the deployment operator and container UID as appropriate.

```sh
docker compose --env-file /etc/teamai/production.env -p teamai -f compose.yaml -f compose.production.yaml --profile ml config --quiet
docker compose --env-file /etc/teamai/production.env -p teamai -f compose.yaml -f compose.production.yaml --profile ml pull
docker compose --env-file /etc/teamai/production.env -p teamai -f compose.yaml -f compose.production.yaml --profile ml up -d --no-build --wait --wait-timeout 180
```

Run the backup drill first. Verify HTTPS from another machine, ensure the SPA and API share an origin, then check login, projects and authenticated SSE without putting tokens in URLs. Use the same fixed project name for subsequent updates. Roll back to the previous reviewed image digests only after checking schema compatibility. A destructive schema rollback requires a reviewed restore into an independent database and a planned cutover. Add the existing [observability overlay](../../../compose.observability.yaml) only when provisioning its credentials and writable telemetry mount.

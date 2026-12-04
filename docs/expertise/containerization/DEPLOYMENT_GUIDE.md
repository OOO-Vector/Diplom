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

## Opt-in evaluator admission

Use a fresh dedicated database, a separate provider project/key with its own spend controls, and a distinct Compose project. Register the evaluation accounts while paid providers are disabled, obtain each authenticated UUID using GET /api/v1/users/me, and set TEAMAI_EVALUATOR_ENABLED=true, TEAMAI_EVALUATOR_ACTORS to a comma-separated UUID list, TEAMAI_EVALUATOR_OPERATION_LIMIT to 1–100, and TEAMAI_OPERATIONS_MAX_ATTEMPTS=1. Restart the backend with the same database. Enable only the providers needed for the approved demonstration. Remove the key or turn providers off immediately after the session.

The database-wide lifetime limit counts accepted decomposition, chat, conflict checks, indexing, and deliberate retries. It covers both user and system submissions, persists across restarts, and serializes with the queue admission lock. Replaying a successful idempotency key does not consume another slot. A previously populated database consumes its existing AI operation rows toward the limit. Use a fresh database and preserve its operation rows throughout the demonstration. One admitted operation can make multiple provider requests, so use provider-side spend controls as well. Existing login, authorization, GitHub callbacks, SSE, and signed webhooks use their usual routes.

Set GITHUB_STATE_KEY to standard Base64 of exactly 32 random bytes. Generate it with openssl rand -base64 32 and place the value directly in the protected environment file. Do not copy it into shell transcripts or reports. Treat a rotation as invalidating in-flight OAuth state and start authorization again when needed.

## Paid-provider admission inventory

| Operation | Paid work reachable from its handler | Admission path |
| --- | --- | --- |
| Specification decomposition | OpenAI Responses via DecompositionHandler and GenerativeDecomposition | Operations.submit |
| Assistant answer | Retrieval query embeddings via ContextEngine, then OpenAI Responses via ChatAnswerHandler and GenerativeMemory | Operations.submit after chat ownership checks |
| ADR conflict check | Retrieval query embeddings, paired conflict embeddings in FrozenConflictInference, and optional OpenAI Responses explanation. The private EXP-15 FastAPI prediction is local. | Operations.submit |
| Knowledge indexing | Bounded embedding batches via IndexKnowledge | Operations.submit for manual work. SystemKnowledgeIndexing uses enqueueSystemIndex with the current active Owner, then the same locked admission. |
| Explicit retry | The original operation handler and its provider calls | Operations.retry submits a new job under the same cap. Replaying a reserved key returns its original admission without reserving or executing a second job. |

This inventory covers all production calls to the OpenAI Embeddings and Responses adapters in Spring Boot. ContextEngine has no direct public retrieval endpoint. Its production embedding call sites are the assistant and conflict handlers. Local ML readiness and inference, PostgreSQL, login, signed GitHub webhooks, GitHub App OAuth and GitHub publication/reconciliation do not use the paid AI adapters. Standalone operator scripts or direct provider calls outside the backend are outside this application guard.

The ceiling counts accepted operation rows, including failed rows and deliberate retries. It does not count provider requests, tokens or money. A single admission can embed several texts and then generate a response. Automatic operation retry is limited to one execution attempt in evaluator mode. Billing can still occur on a timed-out request or a response that becomes unusable locally. Use a provider project/key dedicated to the evaluator environment, apply the strongest available provider-side spend controls and remove the key after the approved session.

On an already populated database, existing rows count toward the ceiling. Workers also check enrollment before dispatch, but existing jobs may carry attempt budgets from before evaluator mode. Enable evaluator mode on a dedicated fresh deployment with no existing jobs. Never clear operation history to replenish the limit.

## Final acceptance deployment and rollback checklist

- [ ] Obtain release security approval and authorization for the target host. Keep external access private until approval. Record deployment and rollback image digests, the exact Compose revision, NLI cache revision and safe environment variable names.
- [ ] Take an encrypted PostgreSQL logical backup and rehearse a restore against a separate compatible PostgreSQL 16 plus pgvector instance. Check Liquibase and dependent rows before rollout.
- [ ] Validate Compose without printing interpolated secrets. Start with paid providers disabled. Check HTTPS, CSRF, bearer authentication, authenticated SSE, private ML readiness, signed webhooks and OAuth redirect registration. Allow only the registered callback hostname.
- [ ] Configure the evaluator operation cap and separately scoped provider spend controls. Verify an unenrolled user cannot start paid operations, including automatic specification indexing. Review public registration, per-identity and per-IP limits, project isolation, request ceilings and reviewer access before accepting public traffic.
- [ ] Check Loki and Tempo after representative operations. Compare the observed memory footprint with allocated headroom. Tempo is limited to 1 GiB RAM with total memory plus swap also limited to 1 GiB. Keep Grafana isolated and review its 512 MiB limit under load.
- [ ] Verify authorized paid workflows with disposable data and minimal volume, then disable paid features or rotate the evaluator credentials. Treat GitHub live OAuth/publication as an independent acceptance item.
- [ ] If rollback is needed, stop new traffic and paid work. Reapply the prior digest environment file and approved Compose revision after confirming schema compatibility. If incompatible, restore into a separate instance and verify before cutover. Retain the failed deployment's logs, traces and database for investigation without exposing secrets.

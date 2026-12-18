# Isolated demonstration environment

Execute only on an operator-approved, disposable Linux/amd64 host with Docker Engine and Compose supporting !reset and !override, Bash, jq, OpenSSL and curl. Use the exact four qualified images and their reviewed identity records, either transported as qualified local bytes or supplied as separately authorized digest references. No rebuild or publication is required here. Use the source checkout of the exact candidate (including Compose files). Keep the acceptance documentation at its own commit.

## Preparation

1. Operator creates a private host/workstation separate from production, with sufficient disk/memory for actual images and database; outbound access to OpenAI and GitHub only as appropriate for the test. Use localhost ports or a private tunnel with the same browser origin. For OAuth register that exact callback. For real GitHub webhook events arrange an approved temporary TLS ingress forwarding only `POST /api/v1/webhooks/github` to this isolated edge. Restrict source and signature verification; record ingress removal at end. A localhost URL alone cannot receive GitHub deliveries.
2. Obtain qualified source and tree, image config IDs and ordered DiffIDs from qualification evidence. Supply immutable references and verify local `docker image inspect` identity, OS/arch and DiffIDs against that record. For registry copies use the signed post-pull identity record. Use the same Wolfi reference for ML_RELEASE_IMAGE and ML_WOLFI_RELEASE_IMAGE.
3. Generate an independent JWT RSA pair (`openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048`, then `openssl pkey -pubout`), DB passwords (`openssl rand -hex 32`), key directory and empty search-console directory. Grant UID/GID 10001 read/traverse permission on the relevant keys and directory only. Never reuse production secrets. Copy the env example to a private absolute path outside Git with mode 0600. Set paths and images. Leave providers disabled for bootstrap. Do not mount the production PostgreSQL volume or NLI cache.

From the exact candidate checkout, use a unique project identifier, explicitly reviewed env and no additional Compose profiles. These commands are for the authorized operator's private environment.

```bash
set -euo pipefail
umask 077
: "${DEMO_ENV:?absolute path to protected demo env}"
test -r "$DEMO_ENV"
project="smartcampus-demo-$(openssl rand -hex 6)"
compose=(docker compose --env-file "$DEMO_ENV" -p "$project" \
  -f compose.yaml -f compose.production.yaml -f compose.wolfi.yaml --profile ml)
"${compose[@]}" config --quiet
"${compose[@]}" config --services | sort
"${compose[@]}" config --images
# Review only selected, non-secret configuration fields.
"${compose[@]}" config --format json | jq -e '
  (.services | keys == ["backend","edge","ml-inference","postgres"]) and
  ([.services.postgres,.services.backend,.services["ml-inference"]] |
      all((.ports // []) | length == 0)) and
  (.services.edge.ports | all(.host_ip == "127.0.0.1")) and
  ((.services["ml-inference"].volumes // []) | length == 0) and
  (.networks["ml-private"].internal == true) and
  (.volumes | to_entries | all(.value.external != true))'
test -z "$(docker ps -a --filter "label=com.docker.compose.project=$project" --format '{{.ID}}')"
test -z "$(docker volume ls --filter "label=com.docker.compose.project=$project" --format '{{.Name}}')"
# Require ports 18088 and 18443 unused before initial start.
"${compose[@]}" up -d --no-build --pull never --wait --wait-timeout 180
"${compose[@]}" ps
for s in backend edge postgres ml-inference; do
  docker inspect -f '{{.Image}} {{.State.Status}} {{json .HostConfig.PortBindings}}' "$("${compose[@]}" ps -q "$s")"
done
edge=$("${compose[@]}" ps -q edge)
for attempt in {1..60}; do
  if docker cp "$edge:/data/caddy/pki/authorities/local/root.crt" "$DEMO_ENV.root.crt" 2>/dev/null &&
     curl --cacert "$DEMO_ENV.root.crt" -fsS --max-time 5 https://localhost:18443/ -o /dev/null; then
    break
  fi
  test "$attempt" -lt 60
  sleep 2
done
curl --cacert "$DEMO_ENV.root.crt" -fsS https://localhost:18443/ -o /dev/null
test "$(curl --cacert "$DEMO_ENV.root.crt" -sS -o /dev/null -w '%{http_code}' https://localhost:18443/api/v1/users/me)" = 401
test "$(curl --cacert "$DEMO_ENV.root.crt" -sS -o /dev/null -w '%{http_code}' https://localhost:18443/actuator/health)" = 404
```

Trust only this disposable CA in the dedicated browser profile/OS trust store used for the demo. Allow TLS initialization to finish and repeat the three read-only checks if necessary. Do not disable certificate validation. Verify private bindings and exact image IDs, keep the generated project name for subsequent commands. Check no foreign Compose project is affected. Shell environment variables override env-file interpolation: use a clean shell without inherited application settings.

## Enable live providers

Register the three accounts from the fixture in provider-free mode. Record enrolled Owner and Member UUIDs from authenticated profile responses. Create no sources until budget approval. A dedicated OpenAI project/key with operator-approved budget and rate limits is required. Set approved model and reasoning effort (verify availability), nonzero daily micro-USD ceiling and correct current per-million-token prices for embeddings, input/output. Enable LLM, decomposition, assistant, embeddings and optional explanation. Leave max attempts at 1. Enable evaluator mode for exact Owner/Member UUIDs (comma-separated), optionally outsider only if its source is indexed for isolation. Set an approved operation limit between 1 and 100. Automatic operations include specification, task and accepted ADR indexing; one operation per eligible source version, plus each decomposition, assistant question and conflict check. Count current operations and expected generated task nodes with headroom, reserve capacity for later cases, and watch provider spend. If task count exceeds ceiling, record blocked later cases and arrange a new approved window. Never increase budget or retry automatically.

For GitHub App, use an independent installation restricted to the disposable repository, appropriate Issues read/write and metadata read permissions, Issues event subscription, client ID/secret, App ID, private RSA PEM mounted as /app/keys/github-app.pem, callback URL, random 32-byte Base64 state key and independent webhook secret. Authorize the test actor with repository administration rights; verify native sub-issues/dependency permissions. Set all GITHUB_* template values privately. No application repo installation or credential reuse.

Apply the approved env to the same disposable project with `"${compose[@]}" up -d --no-deps --no-build --pull never --wait backend`. Check startup, provider readiness and admission configuration from protected operator records. Count usage with `"${compose[@]}" exec -T postgres psql -X -U team_ai_admin -d team_ai_db -c "SELECT operation_type,status,count(*) FROM ai_operations GROUP BY 1,2 ORDER BY 1,2"`. Do not show credentials, raw provider payloads or interpolated Compose output in evidence.

Pause after each paid action until all background indexing settles. Recheck remaining operation and provider budgets before subsequent action. No provider credentials or real GitHub App installation are available in this preparation session. At end disable ingress and provider key, stop only this disposable Compose project (retain volumes and protected evidence until operator authorizes cleanup), remove temporary CA trust, and revoke App installation when evidence is secured.

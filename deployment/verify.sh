#!/usr/bin/env bash
set -euo pipefail
umask 077
export PUBLIC_HOST=localhost EDGE_BIND_ADDRESS=127.0.0.1 EDGE_HTTP_PORT=18088 EDGE_HTTPS_PORT=18443
export POSTGRES_PASSWORD="$(openssl rand -hex 32)" DB_APP_PASSWORD="$(openssl rand -hex 32)"
export PUBLIC_ORIGIN=https://localhost:18443
export BACKEND_RUN_AS="$(id -u):$(id -g)"
export BACKEND_RELEASE_IMAGE=teamai/backend:verify FRONTEND_RELEASE_IMAGE=teamai/edge:verify
export POSTGRES_RELEASE_IMAGE="${POSTGRES_RELEASE_IMAGE:-teamai/postgres:verify}" ML_RELEASE_IMAGE=team-ai-ml:exp15
output="$(realpath -m "${1:-deployment-evidence}")"
mkdir -p "$output"
work="$(mktemp -d)"
export APP_KEY_DIRECTORY="$work/keys"
mkdir "$APP_KEY_DIRECTORY"
export SEARCH_CONSOLE_DIRECTORY="$work/search-console"
mkdir -p "$SEARCH_CONSOLE_DIRECTORY"
printf 'google-site-verification: google0123456789abcdef.html\n' > "$SEARCH_CONSOLE_DIRECTORY/google0123456789abcdef.html"
export OPENAI_API_KEY='' TEAMAI_EMBEDDING_ENABLED=false TEAMAI_LLM_ENABLED=false
export ML_NLI_CACHE=./ml/local/nli-cache
project="teamai-verify-$(openssl rand -hex 6)"
compose=(docker compose --env-file /dev/null -p "$project" -f compose.yaml -f compose.production.yaml --profile ml)
monitoring="${2:-core}"
if [[ -n "${ML_WOLFI_RELEASE_IMAGE:-}" ]]; then
  export ML_RELEASE_IMAGE="$ML_WOLFI_RELEASE_IMAGE"
  compose+=(-f compose.wolfi.yaml)
fi
if [[ "$monitoring" == observability ]]; then
  export TEAMAI_METRICS_TOKEN="$(openssl rand -hex 32)" GRAFANA_ADMIN_PASSWORD="$(openssl rand -hex 32)"
  export TEAMAI_METRICS_TOKEN_FILE="$work/scrape-token" TEAMAI_TELEMETRY_DIR="$work/logs"
  export GRAFANA_HOST_PORT=13017
  install -d -m 0777 "$TEAMAI_TELEMETRY_DIR"
  printf '%s' "$TEAMAI_METRICS_TOKEN" > "$TEAMAI_METRICS_TOKEN_FILE"
  chmod 0644 "$TEAMAI_METRICS_TOKEN_FILE"
  compose+=(-f compose.observability.yaml --profile observability)
fi
if [[ -n "${TEAMAI_QUALIFICATION_OVERRIDE:-}" ]]; then
  compose+=(-f "$TEAMAI_QUALIFICATION_OVERRIDE")
fi
trap '"${compose[@]}" stop' EXIT
openssl genpkey -quiet -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$APP_KEY_DIRECTORY/private.pem"
openssl pkey -in "$APP_KEY_DIRECTORY/private.pem" -pubout -out "$APP_KEY_DIRECTORY/public.pem"
openssl genpkey -quiet -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$APP_KEY_DIRECTORY/github-smoke.pem"
if [[ -n "${TEAMAI_QUALIFICATION_OVERRIDE:-}" ]]; then
  # Match the production UID while giving it access only to the generated fixture keys.
  export BACKEND_RUN_AS=10001:10001
  sudo chown "$BACKEND_RUN_AS" "$APP_KEY_DIRECTORY" "$APP_KEY_DIRECTORY/"*.pem
fi
export GITHUB_APP_ID=1 GITHUB_APP_CLIENT_ID=fixture
export GITHUB_APP_CLIENT_SECRET="$(openssl rand -hex 32)"
export GITHUB_APP_PRIVATE_KEY_FILE=/app/keys/github-smoke.pem GITHUB_APP_REDIRECT_URI="$PUBLIC_ORIGIN/github/callback"
export GITHUB_STATE_KEY="$(openssl rand -base64 32)" GITHUB_WEBHOOK_SECRET="$(openssl rand -hex 32)"
"${compose[@]}" config --quiet
start="$(date +%s)"
if [[ -n "${TEAMAI_QUALIFICATION_OVERRIDE:-}" ]]; then
  compose+=(--ansi never)
  "${compose[@]}" up -d --no-build --pull never --wait --wait-timeout 180
  python deployment/final-release/stack.py verify "$output" "$work" "${compose[@]}"
else
  "${compose[@]}" up -d --no-build --wait --wait-timeout 180
fi
edge="$("${compose[@]}" ps -q edge)"
docker cp "$edge:/data/caddy/pki/authorities/local/root.crt" "$work/root.crt"
https=https://localhost:18443
for attempt in $(seq 1 60); do
  code="$(curl -sS --max-time 5 --cacert "$work/root.crt" -o /dev/null -w '%{http_code}' "$https/api/v1/users/me" || true)"
  if [[ "$code" == 401 ]]; then break; fi
  sleep 2
done
[[ "$code" == 401 ]]
curl -fsS --cacert "$work/root.crt" "$https/projects/example" | grep -q '<div id="root"'
[[ "$(curl -sS --cacert "$work/root.crt" -o /dev/null -w '%{http_code}' "$https/actuator/health")" == 404 ]]
python deployment/https-smoke.py "$https" "$work/root.crt" | tee "$output/https.txt"
verification="$https/google0123456789abcdef.html"
curl -fsS --cacert "$work/root.crt" "$verification" | cmp - "$SEARCH_CONSOLE_DIRECTORY/google0123456789abcdef.html"
[[ "$(curl -sS --cacert "$work/root.crt" -o /dev/null -w '%{http_code}' "$https/google0000000000000000.html")" == 404 ]]
"${compose[@]}" up -d --no-build --no-deps --force-recreate edge
wait_for_edge_verification() {
  local attempt code result
  for attempt in {1..15}; do
    if code="$(curl --silent --show-error --connect-timeout 2 --max-time 3 --cacert "$work/root.crt" \
                    --output "$work/google-after.html" --write-out '%{http_code}' "$verification")"; then
      if [[ "$code" == 200 ]]; then return 0; fi
      printf 'Verification file returned HTTP %s after edge recreation\n' "$code" >&2
      return 1
    else
      result=$?
      case "$result" in
        7|28|35|52|55|56)
          printf 'Waiting for edge HTTPS after recreation (attempt %s/15, curl exit %s)\n' "$attempt" "$result" >&2
          ;;
        *) return "$result" ;;
      esac
    fi
    if (( attempt < 15 )); then sleep 1; fi
  done
  printf 'Edge HTTPS did not become ready after recreation\n' >&2
  return 1
}
wait_for_edge_verification
cmp "$work/google-after.html" "$SEARCH_CONSOLE_DIRECTORY/google0123456789abcdef.html"
printf 'search_console_file_after_recreate=passed\n' | tee -a "$output/https.txt"
for service in postgres backend ml-inference; do
  container="$("${compose[@]}" ps -q "$service")"
  [[ "$(docker inspect -f '{{len .HostConfig.PortBindings}}' "$container")" == 0 ]]
done
https_seconds="$(($(date +%s)-start))"
if [[ "$monitoring" == observability ]]; then
  ready=
  for attempt in $(seq 1 36); do
    targets="$("${compose[@]}" exec -T prometheus wget -qO- 'http://127.0.0.1:9090/api/v1/targets' 2>/dev/null || true)"
    if printf '%s' "$targets" | python -c 'import json,sys; assert {x["labels"]["job"] for x in json.load(sys.stdin)["data"]["activeTargets"] if x["health"]=="up"} >= {"backend","ml"}' 2>/dev/null; then
      ready=yes
      break
    fi
    sleep 5
  done
  [[ "$ready" == yes ]]
  printf 'monitoring_ready_seconds=%s\n' "$(($(date +%s)-start))" > "$output/monitoring.txt"
  tempo="$("${compose[@]}" ps -q tempo)"
  [[ "$(docker inspect -f '{{.HostConfig.Memory}} {{.HostConfig.MemorySwap}} {{.HostConfig.RestartPolicy.Name}}' "$tempo")" == "1073741824 1073741824 unless-stopped" ]]
  before="$(docker inspect -f '{{.State.StartedAt}}' "$tempo")"
  "${compose[@]}" restart tempo
  [[ "$(docker inspect -f '{{.State.StartedAt}}' "$tempo")" != "$before" ]]
  tempo_ready=
  for attempt in $(seq 1 24); do
    if "${compose[@]}" exec -T prometheus wget -qO- -T 5 'http://tempo:3200/ready' >/dev/null 2>&1; then
      tempo_ready=yes
      break
    fi
    sleep 5
  done
  [[ "$tempo_ready" == yes ]]
  printf 'tempo_limits_and_restart=passed\n' >> "$output/monitoring.txt"
  if [[ -n "${TEAMAI_QUALIFICATION_OVERRIDE:-}" ]]; then
    python deployment/final-release/stack.py telemetry "$output" "$work" "${compose[@]}"
  fi

fi
printf 'https_startup_seconds=%s\n' "$https_seconds" | tee "$output/summary.txt"
docker image inspect --format '{{.Id}} {{.Size}} {{json .RepoTags}}' "$BACKEND_RELEASE_IMAGE" "$FRONTEND_RELEASE_IMAGE" "$POSTGRES_RELEASE_IMAGE" "$ML_RELEASE_IMAGE" > "$output/images.txt"
docker stats --no-stream --format '{{.Name}} {{.CPUPerc}} {{.MemUsage}} {{.BlockIO}}' $("${compose[@]}" ps -q) > "$output/resources.txt"
psql_db() { "${compose[@]}" exec -T postgres psql -X -v ON_ERROR_STOP=1 -At -U team_ai_admin "$@"; }
psql_db -d team_ai_db -c 'COPY (SELECT id, author, filename, md5sum FROM databasechangelog ORDER BY id, author, filename) TO STDOUT WITH (FORMAT csv)' \
  > "$output/liquibase.csv"
psql_db -d team_ai_db -c "CREATE SCHEMA deployment_verify; CREATE TABLE deployment_verify.probe (id integer primary key); INSERT INTO deployment_verify.probe VALUES (42);"
"${compose[@]}" exec -T postgres pg_dump -U team_ai_admin -Fc team_ai_db > "$work/db.dump"
psql_db -d postgres -c 'CREATE DATABASE deployment_restore'
"${compose[@]}" exec -T postgres pg_restore --exit-on-error -U team_ai_admin -d deployment_restore < "$work/db.dump"
query="SELECT (SELECT count(*) FROM databasechangelog), EXISTS(SELECT 1 FROM pg_extension WHERE extname='vector'), (SELECT id FROM deployment_verify.probe), (SELECT count(*) FROM projects WHERE name='Deployment Restore Probe')"
original="$(psql_db -d team_ai_db -c "$query")"
restored="$(psql_db -d deployment_restore -c "$query")"
[[ "$original" == "$restored" && "$restored" =~ ^[1-9][0-9]*\|t\|42\|1$ ]]
if [[ -n "${TEAMAI_POSTGRES_RESTORE_IMAGE:-}" && "$monitoring" == core ]]; then
  # Quiesce the disposable fixture stack before comparing its migrated data.
  "${compose[@]}" stop edge backend
  bash deployment/verify-postgres-restore.sh "$("${compose[@]}" ps -q postgres)" \
    "$TEAMAI_POSTGRES_RESTORE_IMAGE" "$work" | tee "$output/postgres-cross-libc-restore.txt"
  "${compose[@]}" up -d --no-build --wait --wait-timeout 180 backend edge
fi
"${compose[@]}" up -d --no-build --force-recreate --wait --wait-timeout 120 postgres
[[ "$(psql_db -d team_ai_db -c "$query")" == "$original" ]]
"${compose[@]}" restart ml-inference
"${compose[@]}" up -d --no-build --wait --wait-timeout 180 ml-inference
"${compose[@]}" exec -T ml-inference python -c "from urllib.request import urlopen; assert urlopen('http://127.0.0.1:8000/ready', timeout=5).status == 200"
if [[ "${TEAMAI_BROWSER_SMOKE:-false}" == true ]] &&
   [[ "$monitoring" == core || -n "${TEAMAI_QUALIFICATION_OVERRIDE:-}" ]]; then
  (cd frontend && E2E_BACKEND_URL="$https" npx playwright test specification.spec.ts ux-acceptance.spec.ts functional-stabilization.spec.ts)
fi
if [[ -n "${TEAMAI_QUALIFICATION_OVERRIDE:-}" ]]; then
  "${compose[@]}" stop edge backend ml-inference
  for service in edge backend ml-inference; do
    container=$("${compose[@]}" ps -aq "$service")
    state=$(docker inspect -f '{{.State.Status}} {{.State.ExitCode}} {{.State.OOMKilled}}' "$container")
    [[ "$state" == 'exited 0 false' || "$state" == 'exited 143 false' ]]
    printf '%s %s\n' "$service" "$state" >> "$output/shutdown.txt"
  done
  "${compose[@]}" logs --no-color ml-inference | grep -F 'Application shutdown complete' > "$output/ml-shutdown-log.txt"
fi
printf 'ml_ready_after_restart=passed\n' | tee -a "$output/summary.txt"
printf 'restored_and_persisted=%s\n' "$restored" | tee -a "$output/summary.txt"

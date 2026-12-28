# GCP application rollout and rollback

This is an operator procedure for a future approved release on `teamai-production`. Current state `deployment_authorized=false`. Start mutating steps only after acceptance of the separate application scope, successful technical and provider qualification, verified registry provenance, and explicit approval of the exact release and database cutover. The [release readiness record](APPLICATION_RELEASE_READINESS.md) contains the full-stack NO-GO and outstanding findings.

## 1. Read-only preflight

From the management workstation, verify the existing effective rules, interface topology and public TLS. Use the existing trusted operator IAP session with a verified host key for the VM steps.

```bash
set -euo pipefail
gcloud compute instances network-interfaces get-effective-firewalls teamai-production \
  --project team-ai-orchestrator --zone europe-west3-a --network-interface nic0 --format=json
curl -fsS --max-time 10 -o /dev/null https://teamai-orchestrator.duckdns.org/
test "$(curl -sS --max-time 10 -w '%{http_code}' -o /dev/null \
  https://teamai-orchestrator.duckdns.org/actuator/health)" = 404
```

In the existing VM shell, set `LIVE_ENV` from the actual deployment environment source. Its path and launch method are pending operator confirmation. If Compose was supplied through a protected service environment instead, recover the original protected launcher before continuing. Use the existing Compose project and file order.

```bash
set -euo pipefail
umask 077
cd /opt/teamai/repo
: "${LIVE_ENV:?set absolute path confirmed by operator}"
test -r "$LIVE_ENV"
base=(docker compose --project-directory /opt/teamai/repo --env-file "$LIVE_ENV" \
  -p teamai -f compose.yaml -f compose.production.yaml -f compose.observability.yaml \
  --profile ml --profile observability)
"${base[@]}" config --quiet
"${base[@]}" config --images
docker ps --filter label=com.docker.compose.project=teamai \
  --format '{{.ID}} {{.Label "com.docker.compose.service"}} {{.Ports}}'
ss -H -ltn
for s in postgres backend ml-inference; do
  id=$("${base[@]}" ps -q "$s")
  test -n "$id"
  test "$(docker inspect -f '{{len .HostConfig.PortBindings}}' "$id")" = 0
done
docker port "$("${base[@]}" ps -q grafana)"
"${base[@]}" exec -T postgres psql -X -v ON_ERROR_STOP=1 -U team_ai_admin -d team_ai_db \
  -c 'SHOW server_version' -c "SELECT extversion FROM pg_extension WHERE extname='vector'" \
  -c "SELECT pg_encoding_to_char(encoding), datcollate, datctype, datlocprovider, daticulocale FROM pg_database WHERE datname=current_database()" \
  -c 'SELECT id, author, filename, md5sum FROM databasechangelog ORDER BY orderexecuted'
"${base[@]}" exec -T postgres sh -ec 'cat /etc/os-release' | grep -E '^ID=|^VERSION_ID='
```

Confirm Grafana is loopback-only, the backend management port is unpublished, and Caddy exposes only the intended application and signed webhook routes. Compare environment configuration privately with the approved manifest. Verify the public origin and cookie settings, existing key mounts, GitHub App callback and webhook, enabled ML, provider budget and provider-side controls. Redact findings in shared records and avoid printing interpolated environment or full container inspection.

If current PostgreSQL is Debian/glibc, use the logical migration below. Even on Alpine, this runbook uses a separate volume for a replacement database image. If the approved PostgreSQL manifest is already the exact effective image and its schema matches, the approved rollout can omit PostgreSQL and leave it running. Review Liquibase IDs and checksums from the exact candidate. Keep backward-incompatible or unexpected changes as blockers and rehearse production-shaped data with approved handling before the maintenance window. [PostgreSQL Alpine qualification and caveats](POSTGRES_ALPINE_MIGRATION.md)

## 2. After approval, stage images and take a recoverable backup

Set `PACKAGE` to an absolute, operator-protected directory containing the reviewed `registry-identity.json` for each of the four services under its service-name subdirectory, backed by verified signatures, and `compose.wolfi.yaml` from the exact candidate. Use the files as data. The commands below check each pull against the signed package's qualified image ID and ordered DiffIDs. Acquire a deployment maintenance lock to exclude another operator.

```bash
: "${PACKAGE:?absolute path to reviewed release package}" "${BACKUP_DIR:?protected backup directory}"
: "${AGE_RECIPIENT:?approved backup encryption public recipient}"
: "${DB_ACTION:?approved database action: retain or restore}"
[[ "$DB_ACTION" == retain || "$DB_ACTION" == restore ]]
mkdir -p -m 700 "$BACKUP_DIR"
exec 9>/opt/teamai/application-release.lock
flock -n 9
backup="$(mktemp -d "$BACKUP_DIR/application-XXXXXXXX")"
for file in compose.yaml compose.production.yaml compose.observability.yaml; do
  cp -p "$file" "$backup/"
done
age -r "$AGE_RECIPIENT" -o "$backup/production-env.age" "$LIVE_ENV"
declare -A old next
for s in edge backend postgres ml-inference; do
  id=$("${base[@]}" ps -q "$s")
  test -n "$id"
  old[$s]="$(docker inspect -f '{{.Image}}' "$id")"
  docker image inspect "${old[$s]}" --format '{{.Id}} {{json .RepoDigests}}'
  record="$PACKAGE/$s/registry-identity.json"
  next[$s]="$(jq -er '.platform_reference | select(test("^ghcr\\.io/ooo-vector/diplom/candidates/[^@]+@sha256:[a-f0-9]{64}$"))' "$record")"
  docker pull --platform linux/amd64 "${next[$s]}"
  docker image inspect "${next[$s]}" | jq -e --slurpfile approved "$record" \
    '.[0] | .Os == "linux" and .Architecture == "amd64" and
    .Id == $approved[0].config_id and .RootFS.Layers == $approved[0].diff_ids and
    (.RepoDigests | index($approved[0].platform_reference) != null)' >/dev/null
done
if [[ "$DB_ACTION" == retain ]]; then
  test "${old[postgres]}" = "$(jq -er .config_id "$PACKAGE/postgres/registry-identity.json")"
fi
for s in alertmanager alloy grafana loki prometheus tempo; do
  "${base[@]}" ps -q "$s" | grep .
done > "$backup/monitoring-container-ids"
python3 - "$backup/rollback.json" "${old[edge]}" "${old[backend]}" "${old[postgres]}" "${old[ml-inference]}" <<'PY'
import json, sys
with open(sys.argv[1], "w") as file:
    json.dump({"services": {name: {"image": digest} for name, digest in
        zip(("edge", "backend", "postgres", "ml-inference"), sys.argv[2:], strict=True)}}, file)
PY
```

Confirm rollback images by recorded repository digest where available and retain their local IDs and image bytes until rollback closes. Validate the candidate overlay and use an approved change window. Quiesce traffic and writers by stopping edge and backend only, including any external jobs or database writers identified in preflight. Leave PostgreSQL and observability running. The backup contains role hashes and application data and must remain encrypted. Validate a restore in an isolated environment before cutover.

```bash
"${base[@]}" stop edge backend
source_pg="$("${base[@]}" ps -q postgres)"
test -n "$source_pg"
docker exec "$source_pg" pg_dumpall -U team_ai_admin --globals-only \
  | age -r "$AGE_RECIPIENT" -o "$backup/globals.sql.age"
docker exec "$source_pg" pg_dump -U team_ai_admin -Fc -d team_ai_db \
  | age -r "$AGE_RECIPIENT" -o "$backup/team_ai_db.dump.age"
(cd "$backup" && sha256sum ./*.age ./rollback.json > SHA256SUMS && sha256sum -c SHA256SUMS)
```

## 3. Restore a replacement PostgreSQL to a new volume

Skip this section when PostgreSQL is explicitly retained in the approved manifest. Set the approved `PG_INITDB_ARGS` from the rehearsed locale and encoding and `AGE_IDENTITY_FILE` from the authorized backup operator custody. This restores role hashes over a pipe. The source PostgreSQL volume stays attached to the original database until application cutover. Inventory custom tablespaces, roles and extension versions and resolve any mismatch before replay.

```bash
: "${RELEASE_ID:?approved release identifier}" "${AGE_IDENTITY_FILE:?path to authorized backup identity}"
: "${PG_INITDB_ARGS:?reviewed initdb locale and encoding arguments}"
test "$DB_ACTION" = restore
[[ "$RELEASE_ID" =~ ^[a-z0-9][a-z0-9-]+$ ]]
pg_volume="teamai_pg_${RELEASE_ID}"
pg_stage="teamai-restore-${RELEASE_ID}"
! docker volume inspect "$pg_volume" >/dev/null 2>&1 || exit 1
test "$(docker exec "$source_pg" psql -X -At -U team_ai_admin -d postgres \
  -c 'SELECT rolname FROM pg_roles WHERE oid=10')" = team_ai_admin
docker volume create "$pg_volume"
(
  export POSTGRES_PASSWORD="$(openssl rand -hex 32)"
  docker run -d --name "$pg_stage" --network none \
    --mount "type=volume,source=$pg_volume,target=/var/lib/postgresql/data" \
    -e POSTGRES_USER=team_ai_admin -e POSTGRES_DB=postgres -e POSTGRES_PASSWORD \
    -e "POSTGRES_INITDB_ARGS=$PG_INITDB_ARGS" "${next[postgres]}"
)
for attempt in {1..60}; do
  if docker exec "$pg_stage" pg_isready -h 127.0.0.1 -U team_ai_admin -d postgres; then break; fi
  test "$attempt" -lt 60
  sleep 1
done
age -d -i "$AGE_IDENTITY_FILE" "$backup/globals.sql.age" \
  | awk '$0=="CREATE ROLE team_ai_admin;" { n++ } END { exit !(n==1) }'
age -d -i "$AGE_IDENTITY_FILE" "$backup/globals.sql.age" \
  | awk '$0=="CREATE ROLE team_ai_admin;" { n++; next } { print } END { if (n!=1) exit 1 }' \
  | docker exec -i "$pg_stage" psql -X -q -v ON_ERROR_STOP=1 --single-transaction -U team_ai_admin -d postgres
docker exec "$pg_stage" createdb -U team_ai_admin -T template0 -O team_ai_admin team_ai_db
age -d -i "$AGE_IDENTITY_FILE" "$backup/team_ai_db.dump.age" \
  | docker exec -i "$pg_stage" pg_restore --exit-on-error --single-transaction -U team_ai_admin -d team_ai_db
```

Compare source and staged migration rows, locale and case folding, extensions, ownership and grantors, constraints and application row counts according to the [Alpine migration plan](POSTGRES_ALPINE_MIGRATION.md). Stop the staged PostgreSQL before attaching the new volume in Compose. Approve this checkpoint before restarting the application against the new volume. The global backup is a separate PostgreSQL artifact because a database dump does not contain cluster roles. [PostgreSQL 16 backup documentation](https://www.postgresql.org/docs/16/backup-dump.html)

## 4. Selective cutover and smoke

Generate a digest-only release override. For an explicitly retained PostgreSQL set `pg_volume=` and silently retain its existing mount and image. Copy the Wolfi overlay from the approved release package. The overlay order deliberately leaves existing ML telemetry active while avoiding the legacy NLI cache mount.

```bash
if [[ "$DB_ACTION" == restore ]]; then
  : "${pg_volume:?verified restored volume}" "${pg_stage:?staged database container}"
else
  pg_volume=
fi
python3 - "$backup/application.json" "${pg_volume:-}" \
  "${next[edge]}" "${next[backend]}" "${next[postgres]}" "${next[ml-inference]}" <<'PY'
import json, sys
path, volume, *images = sys.argv[1:]
services = {name: {"image": image} for name, image in
            zip(("edge", "backend", "postgres", "ml-inference"), images, strict=True)}
config = {"services": services}
if volume:
    config["volumes"] = {"release_pg": {"external": True, "name": volume}}
    services["postgres"]["volumes"] = ["release_pg:/var/lib/postgresql/data"]
else:
    del services["postgres"]
with open(path, "w") as file:
    json.dump(config, file)
PY
export ML_WOLFI_RELEASE_IMAGE="${next[ml-inference]}"
release=(docker compose --project-directory /opt/teamai/repo --env-file "$LIVE_ENV" -p teamai \
  -f compose.yaml -f compose.production.yaml -f "$PACKAGE/compose.wolfi.yaml" \
  -f compose.observability.yaml -f "$backup/application.json" --profile ml --profile observability)
"${release[@]}" config --quiet
"${release[@]}" config --format json | jq -e '
  [.services["ml-inference"].volumes[]?.target] |
  all(. != "/cache" and (startswith("/cache/") | not) and . != "/app" and (startswith("/app/") | not))' >/dev/null
if [[ -n "${pg_volume:-}" ]]; then
  "${release[@]}" config --format json | jq -e '
    [.services.postgres.volumes[] | select(.target == "/var/lib/postgresql/data") | .source] == ["release_pg"]' >/dev/null
  docker stop "$pg_stage"
  "${release[@]}" up -d --no-deps --no-build --pull never --wait --wait-timeout 180 postgres
fi
"${release[@]}" up -d --no-deps --no-build --pull never --wait --wait-timeout 180 ml-inference
"${release[@]}" up -d --no-deps --no-build --pull never --wait --wait-timeout 180 backend
"${release[@]}" exec -T ml-inference python -c \
  "from urllib.request import urlopen; assert urlopen('http://127.0.0.1:8000/ready', timeout=5).status == 200"
"${release[@]}" up -d --no-deps --no-build --pull never --wait --wait-timeout 180 edge
for s in alertmanager alloy grafana loki prometheus tempo; do
  "${release[@]}" ps -q "$s" | grep .
done | diff -u "$backup/monitoring-container-ids" -
for s in edge backend postgres ml-inference; do
  id=$("${release[@]}" ps -q "$s")
  test "$(docker inspect -f '{{.Image}}' "$id")" = "$(jq -er .config_id "$PACKAGE/$s/registry-identity.json")"
done
https=https://teamai-orchestrator.duckdns.org
curl --fail --retry 8 --retry-connrefused --retry-max-time 45 --max-time 8 -sS -o /dev/null "$https/"
test "$(curl -sS --max-time 10 -w '%{http_code}' -o /dev/null "$https/api/v1/users/me")" = 401
test "$(curl -sS --max-time 10 -w '%{http_code}' -o /dev/null "$https/actuator/health")" = 404
```

Record UTC cutover, release commit, each running config ID and platform digest, original and new PostgreSQL volume names, backup checksum and signed owner approval. Before general write traffic, perform smoke using an operator test account and a private test project. Verify login/session, permission denial across projects, multipart upload, analytics SSE, GitHub callback and signed delivery, ML readiness and backend logs for migration or inference failure. If public ingress is already open, keep the rollout in an approved maintenance window or pre-existing admission control until these checks pass. Confirm telemetry remains functional without recreating monitoring services. [Docker Compose targeted update semantics](https://docs.docker.com/reference/cli/docker/compose/up/)

## 5. Rollback

For a failed smoke **before real writes to a replacement database**, stop edge and backend, recover the original local application images and original PostgreSQL volume through the original Compose file list. If PostgreSQL stayed in place and the backend applied a migration, confirm that the original backend is compatible with the new schema before starting it. If the new database accepted real writes, keep both volumes and stop the public writes. Roll forward or reconcile and transfer the changes with an approved database recovery plan before reopening. Never switch to the old volume automatically after writes.

```bash
rollback=("${base[@]}" -f "$backup/rollback.json")
"${release[@]}" stop edge backend
if [[ -n "${pg_volume:-}" ]]; then
  "${rollback[@]}" up -d --no-deps --no-build --pull never --wait --wait-timeout 180 postgres
fi
"${rollback[@]}" up -d --no-deps --no-build --pull never --wait --wait-timeout 180 ml-inference
"${rollback[@]}" up -d --no-deps --no-build --pull never --wait --wait-timeout 180 backend
"${rollback[@]}" up -d --no-deps --no-build --pull never --wait --wait-timeout 180 edge
for s in alertmanager alloy grafana loki prometheus tempo; do
  "${rollback[@]}" ps -q "$s" | grep .
done | diff -u "$backup/monitoring-container-ids" -
```

Repeat TLS, authentication, database, inference and telemetry smoke. Preserve both PostgreSQL volumes, original image IDs, backups, TLS state and secrets. Keep the existing protected release approval mechanism disabled until commissioned separately.

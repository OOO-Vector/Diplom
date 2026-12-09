#!/usr/bin/env bash
set -euo pipefail
umask 077

source_container="$1"
target_image="$2"
work="$3"
# PostgreSQL 16 distinguishes the bootstrap grantor (OID 10) from other
# superusers when it replays GRANTED BY. Preserve that identity on the target.
source_bootstrap="$(docker exec "$source_container" psql -X -v ON_ERROR_STOP=1 -At \
  -U team_ai_admin -d postgres -c 'SELECT rolname FROM pg_roles WHERE oid = 10')"
[[ "$source_bootstrap" == team_ai_admin ]]
target_container="$(docker run --rm -d --network none \
  --tmpfs /var/lib/postgresql/data:rw \
  -e POSTGRES_USER=team_ai_admin -e POSTGRES_DB=postgres \
  -e POSTGRES_PASSWORD="$(openssl rand -hex 32)" "$target_image")"
trap 'docker stop "$target_container" >/dev/null' EXIT

for attempt in {1..60}; do
  # TCP readiness excludes the entrypoint's temporary Unix-socket-only server.
  if docker exec "$target_container" pg_isready -h 127.0.0.1 -U team_ai_admin -d postgres; then
    break
  fi
  if [[ "$attempt" == 60 ]]; then exit 1; fi
  sleep 1
done

docker exec "$source_container" pg_dumpall -U team_ai_admin --globals-only > "$work/restore-globals.sql"
docker exec "$source_container" pg_dump -U team_ai_admin -Fc -d team_ai_db > "$work/cross-libc.dump"
# initdb already created this role. Keep its ALTER ROLE and all membership
# grants intact. Require exactly one match before sending SQL to PostgreSQL.
awk '
  $0 == "CREATE ROLE team_ai_admin;" { bootstrap_creates++; next }
  { print }
  END { if (bootstrap_creates != 1) exit 1 }
' "$work/restore-globals.sql" > "$work/restore-globals-replay.sql"
docker exec -i "$target_container" psql -X -q -v ON_ERROR_STOP=1 --single-transaction \
  -U team_ai_admin -d postgres -f - < "$work/restore-globals-replay.sql"
docker exec "$target_container" createdb -U team_ai_admin -T template0 -O team_ai_admin team_ai_db
docker exec -i "$target_container" pg_restore --exit-on-error -U team_ai_admin -d team_ai_db \
  < "$work/cross-libc.dump"

snapshot() {
  docker exec -i "$1" psql -X -v ON_ERROR_STOP=1 -At -U team_ai_admin -d "$2" <<'SQL'
SELECT current_setting('server_version_num')::integer / 10000;
SELECT extname, extversion FROM pg_extension ORDER BY extname COLLATE "C";
SELECT id, author, filename, md5sum FROM databasechangelog ORDER BY orderexecuted;
SELECT conrelid::regclass, conname, pg_get_constraintdef(oid), convalidated
  FROM pg_constraint WHERE connamespace IN ('public'::regnamespace, 'deployment_verify'::regnamespace)
  ORDER BY (conrelid::regclass::text) COLLATE "C", conname COLLATE "C";
SELECT pg_get_indexdef(i.indexrelid), i.indisvalid, i.indisready
  FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid
  WHERE c.relnamespace IN ('public'::regnamespace, 'deployment_verify'::regnamespace)
  ORDER BY (i.indexrelid::regclass::text) COLLATE "C";
SELECT n.nspname, p.proname, pg_get_functiondef(p.oid)
  FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
  WHERE n.nspname IN ('public', 'deployment_verify') AND p.prokind IN ('f', 'p')
  ORDER BY n.nspname COLLATE "C", p.proname COLLATE "C",
           pg_get_function_identity_arguments(p.oid) COLLATE "C";
SELECT tgrelid::regclass, tgname, pg_get_triggerdef(oid), tgenabled
  FROM pg_trigger
  WHERE NOT tgisinternal AND tgrelid IN (
    SELECT oid FROM pg_class WHERE relnamespace IN ('public'::regnamespace, 'deployment_verify'::regnamespace)
  )
  ORDER BY (tgrelid::regclass::text) COLLATE "C", tgname COLLATE "C";
SELECT rolname, rolcanlogin, rolsuper, rolcreaterole, rolcreatedb, rolinherit,
       rolreplication, rolbypassrls, oid = 10 AS bootstrap FROM pg_roles
  WHERE rolname IN ('team_ai_admin', 'team_ai_app', 'app_read', 'app_write')
  ORDER BY rolname COLLATE "C";
SELECT granted.rolname, member.rolname, grantor.rolname,
       membership.admin_option, membership.inherit_option, membership.set_option
  FROM pg_auth_members membership
  JOIN pg_roles granted ON granted.oid = membership.roleid
  JOIN pg_roles member ON member.oid = membership.member
  JOIN pg_roles grantor ON grantor.oid = membership.grantor
  WHERE granted.rolname IN ('app_read', 'app_write')
  ORDER BY granted.rolname COLLATE "C", member.rolname COLLATE "C", grantor.rolname COLLATE "C";
SELECT pg_has_role('team_ai_app', 'app_read', 'MEMBER'),
       pg_has_role('team_ai_app', 'app_write', 'MEMBER'),
       has_table_privilege('team_ai_app', 'public.projects', 'SELECT'),
       has_table_privilege('team_ai_app', 'public.projects', 'TRUNCATE');
SELECT format('SELECT %L, count(*) FROM %I.%I', schemaname || '.' || tablename, schemaname, tablename)
  FROM pg_tables WHERE schemaname IN ('public', 'deployment_verify')
  ORDER BY schemaname COLLATE "C", tablename COLLATE "C"
\gexec
SELECT id, name FROM projects WHERE name = 'Deployment Restore Probe' ORDER BY id;
SELECT id FROM deployment_verify.probe;
SELECT '[1,2,3]'::vector <-> '[1,2,3]'::vector;
SELECT to_tsvector('english', 'Planning and plans') @@ plainto_tsquery('english', 'plan');
SELECT lower('Fixture Project' COLLATE "C");
SQL
}

snapshot "$source_container" team_ai_db > "$work/restore-source.txt"
snapshot "$target_container" team_ai_db > "$work/restore-target.txt"
diff -u "$work/restore-source.txt" "$work/restore-target.txt"
docker exec -e "PGPASSWORD=$DB_APP_PASSWORD" "$target_container" psql -X -v ON_ERROR_STOP=1 -At \
  -h 127.0.0.1 -U team_ai_app -d team_ai_db \
  -c "SELECT count(*) FROM projects WHERE name = 'Deployment Restore Probe'" | grep -Fxq 1
printf 'postgres16_cross_libc_restore_and_app_role=passed\n'

# A logical migration can change the default collation. Record its effect
# separately from schema objects that explicitly use deterministic C ordering.
for cluster in "$source_container" "$target_container"; do
  docker exec -i "$cluster" psql -X -v ON_ERROR_STOP=1 -At -U team_ai_admin -d team_ai_db <<'SQL'
SELECT datcollate, datctype, datlocprovider, coalesce(datcollversion, '')
  FROM pg_database WHERE datname = current_database();
SELECT string_agg(value, ',' ORDER BY value)
  FROM (VALUES ('a'), ('A'), ('Z'), ('z'), ('ä'), ('é')) AS sample(value);
SQL
done

# Test recovery back to Debian using an independent database in the disposable
# source fixture cluster. The original source database remains intact.
docker exec "$target_container" pg_dump -U team_ai_admin -Fc -d team_ai_db > "$work/reverse.dump"
docker exec "$source_container" createdb -U team_ai_admin -T template0 deployment_reverse_restore
docker exec -i "$source_container" pg_restore --exit-on-error -U team_ai_admin \
  -d deployment_reverse_restore < "$work/reverse.dump"
snapshot "$source_container" deployment_reverse_restore > "$work/restore-reverse.txt"
diff -u "$work/restore-source.txt" "$work/restore-reverse.txt"
printf 'postgres16_alpine_to_debian_rollback_restore=passed\n'

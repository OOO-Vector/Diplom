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
SET max_parallel_workers_per_gather = 0;
CREATE FUNCTION pg_temp.canonical_predicate(predicate text, relation regclass)
RETURNS text LANGUAGE plpgsql AS $$
DECLARE
  explanation json;
  expression text;
BEGIN
  -- The planner folds casts on constant arrays and flattens associative
  -- boolean expressions. EXPLAIN without ANALYZE does not scan table rows.
  EXECUTE format('EXPLAIN (VERBOSE, COSTS OFF, FORMAT JSON) SELECT (%s) FROM ONLY %s',
                 predicate, relation) INTO STRICT explanation;
  expression := explanation->0->'Plan'->'Output'->>0;
  IF expression IS NULL THEN
    RAISE EXCEPTION 'No planned output for predicate on %', relation;
  END IF;
  RETURN expression;
END;
$$;
DO $$
DECLARE
  original text := pg_temp.canonical_predicate(
    '(status::text = ANY ((ARRAY[''active''::varchar, ''archived''::varchar])::text[]) AND (updated_at >= created_at AND name IS NOT NULL))',
    'public.projects'::regclass);
  equivalent text := pg_temp.canonical_predicate(
    '(status::text = ANY (ARRAY[(''active''::varchar)::text, (''archived''::varchar)::text]) AND updated_at >= created_at AND name IS NOT NULL)',
    'public.projects'::regclass);
  changed text := pg_temp.canonical_predicate(
    '(status::text = ANY (ARRAY[''active''::text, ''removed''::text]) AND updated_at >= created_at AND name IS NOT NULL)',
    'public.projects'::regclass);
BEGIN
  IF original IS DISTINCT FROM equivalent OR original IS NOT DISTINCT FROM changed THEN
    RAISE EXCEPTION 'Predicate normalization failed its equivalence or drift check';
  END IF;
END;
$$;
SELECT current_setting('server_version_num')::integer / 10000;
SELECT extname, extversion FROM pg_extension ORDER BY extname COLLATE "C";
SELECT id, author, filename, md5sum FROM databasechangelog ORDER BY orderexecuted;
SELECT conrelid::regclass, conname, contype, convalidated, connoinherit, condeferrable, condeferred,
       CASE WHEN contype = 'c'
            THEN pg_temp.canonical_predicate(pg_get_expr(conbin, conrelid), conrelid::regclass)
            ELSE pg_get_constraintdef(oid) END
  FROM pg_constraint WHERE connamespace IN ('public'::regnamespace, 'deployment_verify'::regnamespace)
  ORDER BY (conrelid::regclass::text) COLLATE "C", conname COLLATE "C";
SELECT CASE WHEN i.indpred IS NULL THEN d.definition
            WHEN right(d.definition, length(d.predicate) + 7) = ' WHERE ' || d.predicate
            THEN left(d.definition, -length(d.predicate) - 7)
            ELSE d.definition END,
       i.indisvalid, i.indisready,
       CASE WHEN i.indpred IS NOT NULL
            THEN pg_temp.canonical_predicate(d.predicate, i.indrelid::regclass) END
  FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid
  CROSS JOIN LATERAL (
    SELECT pg_get_indexdef(i.indexrelid) AS definition,
           pg_get_expr(i.indpred, i.indrelid) AS predicate
  ) d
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
-- Authentication lookup and the unique email index share the default lower().
SELECT lower(email) FROM users ORDER BY id;
SELECT value, lower(value)
  FROM (VALUES ('ASCII.User'), (U&'\0130pek'), (U&'\00C4nne'), (U&'\1E9Eeta'), (U&'\039F\03A3'), (U&'\0418\0412\0410\041D')) AS samples(value)
  ORDER BY value COLLATE "C";
SQL
}

snapshot "$source_container" team_ai_db > "$work/restore-source.txt"
snapshot "$target_container" team_ai_db > "$work/restore-target.txt"
diff -u "$work/restore-source.txt" "$work/restore-target.txt"

verify_constraints() {
  docker exec -i "$1" psql -X -q -v ON_ERROR_STOP=1 -U team_ai_admin -d "$2" <<'SQL'
BEGIN;
DO $$
DECLARE
  project_id uuid;
  violated text;
BEGIN
  SELECT id INTO STRICT project_id FROM projects WHERE name = 'Deployment Restore Probe';
  UPDATE projects SET status = 'active' WHERE id = project_id;
  UPDATE projects SET status = 'archived' WHERE id = project_id;
  BEGIN
    UPDATE projects SET status = 'unknown' WHERE id = project_id;
    RAISE EXCEPTION 'Unexpectedly accepted an invalid project status';
  EXCEPTION WHEN check_violation THEN
    GET STACKED DIAGNOSTICS violated = CONSTRAINT_NAME;
    IF violated IS DISTINCT FROM 'ck_projects_01' THEN RAISE; END IF;
  END;
  BEGIN
    UPDATE projects SET name = '   ' WHERE id = project_id;
    RAISE EXCEPTION 'Unexpectedly accepted a blank project name';
  EXCEPTION WHEN check_violation THEN
    GET STACKED DIAGNOSTICS violated = CONSTRAINT_NAME;
    IF violated IS DISTINCT FROM 'ck_projects_name_nonempty' THEN RAISE; END IF;
  END;
  BEGIN
    INSERT INTO deployment_verify.probe (id) VALUES (42);
    RAISE EXCEPTION 'Unexpectedly accepted a duplicate primary key';
  EXCEPTION WHEN unique_violation THEN
    GET STACKED DIAGNOSTICS violated = CONSTRAINT_NAME;
    IF violated IS DISTINCT FROM 'probe_pkey' THEN RAISE; END IF;
  END;
END;
$$;
ROLLBACK;
SQL
}

verify_constraints "$source_container" team_ai_db
verify_constraints "$target_container" team_ai_db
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
verify_constraints "$source_container" deployment_reverse_restore
printf 'postgres16_alpine_to_debian_rollback_restore=passed\n'

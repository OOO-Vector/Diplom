# Backup and restore

Run pg_dump with custom format using the isolated migration account connection and retain a consistent archive. Encrypt archives at rest, restrict read access, record the source digest and schema revision, and set retention with the data owner. Provision the expected roles in an independent PostgreSQL 16 + pgvector instance, then run pg_restore --exit-on-error and verify Liquibase history, grants, application data and vector references before any cutover.

The [verification script](../../../deployment/verify.sh) restores into an independent database in a disposable PostgreSQL container and compares a stored probe, Liquibase change count and vector extension. Production backup retention and cutover need operator approval.

## Operator backup command

Run from the reviewed checkout. Use a protected, writable and encrypted backup filesystem. Keep database passwords in the deployment environment file.

~~~bash
umask 077
backup="/var/backups/teamai/teamai-$(date -u +%Y%m%dT%H%M%SZ).dump"
dc=(docker compose --env-file /etc/teamai/production.env -p teamai -f compose.yaml -f compose.production.yaml --profile ml)
"${dc[@]}" exec -T postgres pg_dump -U team_ai_admin -d team_ai_db -Fc > "$backup.partial"
"${dc[@]}" exec -T postgres pg_restore --list < "$backup.partial" > /dev/null
mv -- "$backup.partial" "$backup"
sha256sum "$backup" > "$backup.sha256"
~~~

Repeat the restore with an isolated Compose project and fresh volume using the approved release image. Initialize the roles with the image entrypoint, create a separate restore database and use pg_restore --exit-on-error into it. Confirm the application database before starting its backend. Use a logical restore for conversion from the old Bookworm database image. Avoid attaching the previous physical volume to Trixie without a reviewed collation and compatibility migration.

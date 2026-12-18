# Backup, recovery and rollback review

Reviewed the [GCP application rollout](../../security/public-release/APPLICATION_RELEASE_GCP_RUNBOOK.md), [Alpine migration](../../security/public-release/POSTGRES_ALPINE_MIGRATION.md), [backup/restore expertise](../../expertise/containerization/BACKUP_RESTORE.md), and existing [disposable restore verifier](../../../deployment/verify-postgres-restore.sh).

## Findings for release operator

| Priority | Finding | Required resolution |
|---|---|---|
| Blocking for retained DB rollout | Runbook section 2 checks `old[postgres]` before the associative array is declared/populated, under `set -u`. | Move retain identity test after the inventory loop and rehearse both DB_ACTION branches on disposable equipment. Team leader owns the runbook. |
| Blocking for rollback readiness | Recovery requires original image IDs/bytes and original Compose/environment. Rollback overlay records local config IDs; these must be retained and usable, and DB volume attachment must be verified before and after each rehearsal. | Record original repository digests, config IDs, volume names and image retention; validate original launch mechanism; prohibit pruning during rollback window. |
| Blocking for database migration | Debian/glibc and Alpine/musl locale, encoding, collation, roles, extension and grant compatibility require rehearsed logical migration. | Record preflight server/extension, initdb locale, role OID 10, migration checksums, grants, counts and case folding. Use new volume; no physical directory reuse across libc variants. |
| Blocking for post-write rollback | Returning to old volume after new committed writes would lose changes. Retained DB with forward schema migration can also invalidate old backend. | Quiesce writes before smoke, establish exact commit boundary and schema compatibility. After writes stop admission and use approved reconciliation or roll-forward recovery. |
| Operator dependency | Backup location, age recipient/identity custody, original LIVE_ENV, actual Compose project/mounts, maintenance lock, approved maintenance ingress controls, RTO/RPO and release manifest are pending operator confirmation. | Verify encrypted dump and globals replay, measure elapsed restore and recovery, agree permissible data loss and downtime before authorization. |

The [retained PostgreSQL investigation](postgres-retain-defect.md) records the exact failure, minimal proposed ordering change and successful shell-only reproduction. The deployment runbook requires team leader review before applying the correction.

The runbook correctly distinguishes backup of global role definitions from application DB, uses encrypted streams and checksums, preserves telemetry services, and checks image IDs after selective cutover. Production preflight and rollout remain operator-controlled. No production host, files or services were accessed by this branch.

## Disposable rehearsal after A15

Use the isolated Compose project and synthetic data, with an approved local backup directory on protected encrypted storage. Confirm project label for every container. Stop only synthetic writers (edge/backend) and wait for queued jobs to settle before the stop. Capture SmartCampus specification/backlog, indexed source, approved ADR, publication mapping and aggregate counts beforehand. Record UTC start and the selected recovery checkpoint. Keep the original synthetic database container and volume intact.

```bash
# In the demo shell from environment.md
: "${DEMO_BACKUP_DIR:?protected absolute backup directory}"
umask 077
mkdir -p -m 700 "$DEMO_BACKUP_DIR"
source_pg=$("${compose[@]}" ps -q postgres)
test "$(docker inspect -f '{{index .Config.Labels "com.docker.compose.project"}}' "$source_pg")" = "$project"
target_image=$(docker inspect -f '{{.Image}}' "$source_pg")
"${compose[@]}" stop edge backend
start=$(date -u +%FT%TZ)
work=$(mktemp -d "$DEMO_BACKUP_DIR/restore-XXXXXXXX")
bash deployment/verify-postgres-restore.sh "$source_pg" "$target_image" "$work"
(cd "$work" && sha256sum restore-globals.sql cross-libc.dump > SHA256SUMS && sha256sum -c SHA256SUMS)
printf 'Restore started %s ended %s\n' "$start" "$(date -u +%FT%TZ)"
"${compose[@]}" up -d --no-build --pull never --wait --wait-timeout 180 backend edge
```

Existing verifier creates a network-none temporary PostgreSQL, restores globals/database, compares schema, privileges, data and predicates using its built-in assertions, and stops its target automatically. The work directory contains plaintext synthetic dumps and role hashes. Keep it restricted, encrypt under approved custody before retaining, and handle plaintext per operator policy. Stop if verifier fails; the original DB is intact. For a full application recovery rehearsal on a separate new demo volume, repeat section 3 of the GCP procedure using only demo images, paths and unique names; restore to a fresh volume, verify the recorded application IDs and counts, launch a separate Compose project with its own ports and credentials matching the restored synthetic DB. Disable paid integrations and webhook ingress in the restored environment. Verify login, specification/ADR history, backlog/issues mapping, analytics and ML readiness. Measure restore plus service recovery elapsed time.

Rehearse rollback before any writes to the restored volume. Stop its edge/backend, return only the demo stack using its original images, files and volume, verify identity and application state, compare counts and record downtime. If rehearsal includes writes, record the divergence and preserve both volumes pending reconciliation; this is a separate recovery decision. Capture backup checksum, restore assertion result, original/recovered volume names and measured RTO/RPO. Do not equate the existing verifier with a completed full GCP rehearsal.

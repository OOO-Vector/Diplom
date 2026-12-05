# Deployment and rollback procedure

**Do not deploy this candidate publicly: audit disposition is NO-GO.** These commands describe the later operator procedure after a supported remediation, fresh scans and acceptance. They were not run on the VM. Follow the established [HTTPS runbook](../../../deployment/PUBLIC_HTTPS_RUNBOOK.md) for existing paths and topology; never create a second Compose project over an existing production volume accidentally.

## Prepare a reviewable release

1. Merge an approved remediation PR to `develop`; run backend-quality, frontend-quality, containerization and ML workflows on the exact revision. Retain the reports. Run `release-images.yml` with `publish=false`; all four scans must pass. This audit's candidates intentionally fail.
2. With the same reviewed revision, run the release workflow with `publish=true`. It rebuilds and scans before any push; mutable tags alone are insufficient. Record the four registry `name@sha256:...` references from the workflow summary, source commit, Trivy DB timestamps and the tested model manifest. Revalidate any image rebuilt since testing.
3. Prepare a candidate environment file by copying the existing protected production environment file. Change only the four release image references and reviewed settings. Set `TEAMAI_EVALUATOR_ENABLED=false`; preserve provider settings and the global spending guard. Set a positive `TEAMAI_AI_SPEND_DAILY_MICROUSD` and conservative current embedding/input/output rates for the actual model before enabling paid features. Zero budget deliberately denies paid operations.
4. Preserve the existing key directory, GitHub callback/state/webhook configuration, `SEARCH_CONSOLE_DIRECTORY`, pinned ML cache, public host/origin and named DB volume. Do not copy test keys/cache paths or the audit's local image IDs into production. Keep private services unpublished.

## Operator commands after GO

Run in Bash on the deployment host from the **existing deployment checkout**. Fill these values from the operator's current installation, not from assumptions. Keep ingress restricted during the maintenance and verification window.

```bash
set -euo pipefail
umask 077
cd /absolute/path/to/existing/deployment-checkout
export PROJECT='existing-compose-project-name'
export CURRENT_ENV='/absolute/path/to/protected/current.env'
export CANDIDATE_ENV='/absolute/path/to/protected/reviewed-candidate.env'
export RELEASE_REVISION='reviewed-full-git-commit'
export BACKUP_DIR="/absolute/path/to/protected/backups/$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$BACKUP_DIR"
cp "$CURRENT_ENV" "$BACKUP_DIR/rollback.env"
git rev-parse HEAD > "$BACKUP_DIR/rollback.commit"
old=(docker compose --env-file "$CURRENT_ENV" -p "$PROJECT" -f compose.yaml -f compose.production.yaml --profile ml)
"${old[@]}" config --quiet
"${old[@]}" ps
# Record immutable image IDs/references; never print the complete resolved environment.
docker inspect --format '{{.Name}} {{.Image}} {{.Config.Image}}' $("${old[@]}" ps -q) > "$BACKUP_DIR/images.txt"
# Stop writers before the consistent final backup. Retain database and all volumes.
"${old[@]}" stop edge backend ml-inference
"${old[@]}" exec -T postgres pg_dump -U team_ai_admin -Fc team_ai_db > "$BACKUP_DIR/team_ai_db.dump"
"${old[@]}" exec -T postgres pg_dumpall -U team_ai_admin --globals-only > "$BACKUP_DIR/globals.sql"
test -s "$BACKUP_DIR/team_ai_db.dump"
sha256sum "$BACKUP_DIR/team_ai_db.dump" "$BACKUP_DIR/globals.sql" > "$BACKUP_DIR/SHA256SUMS"
# Keep the deployment checkout clean; do not overwrite local edits.
test -z "$(git status --porcelain --untracked-files=no)"
git checkout --detach "$RELEASE_REVISION"
candidate=(docker compose --env-file "$CANDIDATE_ENV" -p "$PROJECT" -f compose.yaml -f compose.production.yaml --profile ml)
"${candidate[@]}" config --quiet
"${candidate[@]}" pull
"${candidate[@]}" up -d --no-build --wait --wait-timeout 240
"${candidate[@]}" ps
```

If the installation uses `compose.observability.yaml`, include that same overlay/profile in **both** arrays throughout; preserve its protected token and telemetry paths. Do not accidentally start a new monitoring topology. The globals dump contains credential hashes and must remain protected.

Before opening ingress, verify registration/login/logout/refresh, cross-project denial, uploads, AI budget and rate-limit denial, assistant citations, GitHub authorization/callback/signed webhooks, ML readiness, private ports, HTTPS/security headers and Search Console exact-file response. Do not run `https-smoke.py` blindly against production: it creates fixture data. Use the approved acceptance procedure and dedicated disposable acceptance accounts/project.

Prove restoration in an isolated stack **before** the maintenance window. Match PostgreSQL 16, pgvector and OS/collation compatibility; use `pg_restore --exit-on-error` and verify migration count, extensions, project data and indexes. This branch has no migrations and retains the Trixie base, but that does not make restoring a different deployed base automatically safe. Do not reuse a Bookworm database directory without the existing logical migration/collation review.

## Rollback

For this branch's image/application changes, there is no schema change to reverse. Keep ingress restricted, stop writers, restore the previous checkout and immutable image references, and reuse the same volume:

```bash
"${candidate[@]}" stop edge backend ml-inference
git checkout --detach "$(cat "$BACKUP_DIR/rollback.commit")"
rollback=(docker compose --env-file "$BACKUP_DIR/rollback.env" -p "$PROJECT" -f compose.yaml -f compose.production.yaml --profile ml)
"${rollback[@]}" config --quiet
"${rollback[@]}" up -d --no-build --wait --wait-timeout 240
"${rollback[@]}" ps
```

Confirm `rollback.env` references the recorded old digests, not tags that were repointed. Keep old images available before cutover. Recheck authentication, database and ML readiness before resuming the previously approved access level. **Never use `down -v`, delete the database volume, or restore over a running database.** If the volume was damaged or a later release changed schema incompatibly, restore the tested dump into a new isolated volume with the old image, validate it, then make an explicit operator-approved volume cutover. Preserve the failed volume and reconcile writes made after the backup; restoring a backup is not a lossless rollback of later user activity.

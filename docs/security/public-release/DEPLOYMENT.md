# Deployment and rollback procedure

**Do not deploy this candidate publicly: audit disposition is NO-GO.** These commands describe the later operator procedure after a supported remediation, fresh scans and acceptance. They were not run on the VM. Follow the established [HTTPS runbook](../../../deployment/PUBLIC_HTTPS_RUNBOOK.md) for existing paths and topology; never create a second Compose project over an existing production volume accidentally.

## Publish a candidate without approving deployment

1. Run `release-images.yml` on the reviewed `develop`/`main` revision with `publish=false` to build, scan and retain evidence, or `publish=true` to additionally publish candidates. Both paths fail on scan errors or incomplete/mismatched evidence. Known vulnerabilities do not block candidate publication; their counts and public NO-GO status remain explicit.
2. Record `candidate-evidence-SHA-RUN-ATTEMPT` and, when published, `candidate-publication-SHA-RUN-ATTEMPT`. Require `complete=true`, candidate status, immutable registry references, report hashes, archive/config/layer identities, source revision and scanner metadata. Candidates live under `ghcr.io/OWNER/REPOSITORY/candidates/COMPONENT:candidate-SHA-RUN-ATTEMPT`. Tags are discovery names; use digests for testing.
3. If performing controlled private acceptance, use a separate host/Compose project, new test volumes, fixture-only keys and a private/loopback ingress. Never copy production secrets or attach production data volumes for this purpose. Candidate publication itself runs no Compose, SSH, cloud deployment, environment mutation or ingress command. See [RELEASE_PROCESS.md](RELEASE_PROCESS.md).

## Prepare unrestricted public deployment only after GO

1. Review exact-digest private acceptance and current complete scan evidence. Run `python deployment/check-release-scans.py EVIDENCE_DIRECTORY --purpose public`; unresolved Critical/High findings, unsupported OS or stale/incomplete evidence prevent passing. A successful screen returns `REQUIRES_APPROVAL`, never automatic GO. The default Debian/ML/Caddy image set remains NO-GO.
2. Obtain a separate explicit release-owner approval recording source revision, exact image digests, scan/report hashes, compatibility/restore results and the intended public environment. No approval is implied by candidate publication or green build status. Repeat screening if artifacts or vulnerability evidence change.
3. Only after that approval, prepare a protected deployment environment file from the existing production configuration. Change the four reviewed image references/settings. Set `TEAMAI_EVALUATOR_ENABLED=false`; preserve provider settings and the global spending guard. Configure the approved daily budget and current conservative model rates before enabling paid features; zero budget denies paid operations.
4. Preserve the existing keys, GitHub configuration, Search Console mount, pinned ML cache and private service networking. The optional Alpine PostgreSQL recipe is **not** a drop-in volume upgrade: use an independently validated logical migration to a new volume. Do not use the same-volume commands below for a Debian-to-Alpine migration.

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

**Candidate publication alone requires no production rollback.** Do not alter production refs or data to undo a candidate push. For a failed private acceptance run, stop only its dedicated Compose project and retain its evidence/volumes for diagnosis. A partial push produces `complete=false`; it is not an accepted candidate set and must not be used for deployment. Start a fresh run/attempt rather than repointing a candidate tag.

For this branch's **same-base** image/application changes, there is no schema change to reverse. After an independently approved deployment, keep ingress restricted, stop writers, restore the previous checkout and immutable image references, and reuse the same volume:

```bash
"${candidate[@]}" stop edge backend ml-inference
git checkout --detach "$(cat "$BACKUP_DIR/rollback.commit")"
rollback=(docker compose --env-file "$BACKUP_DIR/rollback.env" -p "$PROJECT" -f compose.yaml -f compose.production.yaml --profile ml)
"${rollback[@]}" config --quiet
"${rollback[@]}" up -d --no-build --wait --wait-timeout 240
"${rollback[@]}" ps
```

Confirm `rollback.env` references the recorded old digests, not tags that were repointed. Keep old images available before cutover. Recheck authentication, database and ML readiness before resuming the previously approved access level. **Never use `down -v`, delete the database volume, or restore over a running database.** If the volume was damaged or a later release changed schema incompatibly, restore the tested dump into a new isolated volume with the old image, validate it, then make an explicit operator-approved volume cutover. Preserve the failed volume and reconcile writes made after the backup; restoring a backup is not a lossless rollback of later user activity.

For a future approved Debian-to-Alpine migration, retain the original Debian volume untouched. Roll back by stopping all writers and restoring the old Debian image **with its original volume** (or a validated new Debian restore volume), never by attaching the Alpine volume to it. Reconcile post-cutover writes explicitly. A logical migration/collation review and a tested reverse restore are prerequisites; this investigation has not established them.

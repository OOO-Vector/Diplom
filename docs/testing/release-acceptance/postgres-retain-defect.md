# PostgreSQL retained-image guard defect

Reviewed source `2338b7e256d0a38fae1906b2b758d7fc2cce2abe`, [APPLICATION_RELEASE_GCP_RUNBOOK.md lines 67–84](https://github.com/OOO-Vector/Diplom/blob/2338b7e256d0a38fae1906b2b758d7fc2cce2abe/docs/security/public-release/APPLICATION_RELEASE_GCP_RUNBOOK.md#L67-L84). Section 1 enables `set -euo pipefail` in the VM shell at line 21. Section 2 is intended to run in that same shell.

## Root cause and failure

- Lines 67–69 evaluate `${old[postgres]}` when `DB_ACTION=retain`. The associative array is declared at line 71. Its entries are populated by inspecting the running Compose containers at lines 72–75.
- In a clean Bash shell with nounset enabled, the undeclared array access fails during expansion. Bash can interpret the subscript as arithmetic before it knows the array is associative. The intended comparison with the approved PostgreSQL config ID is never performed.
- The failure occurs after creating the backup directory, acquiring the maintenance lock and copying the three Compose files (lines 60–66), before encrypting the environment, pulling candidates, writing rollback.json or stopping writers. Consequently the immediate failure blocks rollout and leaves an incomplete recovery directory. The operator should mark the attempt incomplete and close the shell/release its lock before a corrected attempt. No database or running service has yet been replaced by this code path.
- In a reused shell with an already-populated associative array, the early check may read stale state. A previously matching config ID could let the guard pass before live inventory overwrites it. Section 4 retains PostgreSQL when requested; its end-of-cutover identity check may then discover a mismatch only after application services have been restarted. A stale nonmatching entry may also block a valid release.
- With `DB_ACTION=restore` the faulty branch is skipped. Its existing inventory, backup, new-volume restore and rollback checks still apply.

## Minimal correction for team leader review

Move the existing three-line guard (67–69) to immediately after the inventory loop ending at line 84, before monitoring inventory and rollback.json are written. Preserve all existing checks, exact signed identity comparison, `set -euo pipefail`, and the restore branch. This performs the guard against the just-observed running config ID while services remain running and before cutover. It permits candidate pulls before the guard, which are already part of approved staging and do not recreate containers.

```diff
@@
-if [[ "$DB_ACTION" == retain ]]; then
-  test "${old[postgres]}" = "$(jq -er .config_id "$PACKAGE/postgres/registry-identity.json")"
-fi
 age -r "$AGE_RECIPIENT" -o "$backup/production-env.age" "$LIVE_ENV"
 declare -A old next
@@
 done
+if [[ "$DB_ACTION" == retain ]]; then
+  test "${old[postgres]}" = "$(jq -er .config_id "$PACKAGE/postgres/registry-identity.json")"
+fi
 for s in alertmanager alloy grafana loki prometheus tempo; do
```

For fail-fast before any pulls, the leader could separate original-image inventory from candidate pulling in a future change. The minimal move above suffices for correct ordering. Do not waive the identity check, initialize it to the approved digest, or disable nounset.

## Safe shell-only verification

Run this isolated Bash reproduction without Docker, registry, GCP, credentials or production files. The strings stand in for observed/approved config identity. The old guard is run in a fresh child process because nounset can terminate its shell. The corrected guard is exercised with both DB actions, and a pre-existing stale value.

```bash
set -euo pipefail

if bash -uc 'DB_ACTION=retain; if [[ "$DB_ACTION" == retain ]]; then
  test "${old[postgres]}" = approved
fi; declare -A old next; old[postgres]=approved'; then
  echo 'FAIL: original clean-shell guard unexpectedly succeeded'
  exit 1
fi

check_guard() (
  set -euo pipefail
  local_action=$1
  observed=$2
  approved=$3
  # Simulate previously populated state; the inventory overwrites it.
  declare -A old next
  old[postgres]=${4:-stale}
  old[postgres]=$observed
  if [[ "$local_action" == retain ]]; then
    test "${old[postgres]}" = "$approved" || exit 1
  fi
)

check_guard retain matching matching different
if check_guard retain different matching matching; then
  echo 'FAIL: stale matching entry bypassed mismatch'; exit 1
fi
check_guard restore different matching
echo 'PASS: original fails; corrected retain match/mismatch and restore behave as intended'
```

Executed this exact shell-only procedure locally on 2026-12-18 with Git Bash. The original guard emitted `bash: line 2: postgres: unbound variable`. The corrected match, mismatch/stale-state and restore assertions passed; the enclosing script exited 0. No containers or cloud resources were accessed.

Then on an approved disposable Linux Compose stack only, stage the corrected runbook copy against synthetic identity records. For retain match, require the inspected PostgreSQL container ID, image and volume unchanged, and rollback.json to capture the real four old IDs. For retain mismatch require nonzero exit before stopping edge/backend, with the original containers and volume unchanged. For restore, rehearse logical migration to a new volume and preserve original data. For both, verify backup checksums and refuse cutover with incomplete inventory. Use the existing [recovery rehearsal](recovery-review.md) and record results. The shared runbook has not been edited on this branch.

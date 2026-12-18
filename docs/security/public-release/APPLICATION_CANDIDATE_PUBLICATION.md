# Controlled application candidate publication

**Publication and deployment require separate approvals. Application Release Gate remains NO-GO. Full-Stack Release Gate remains NO-GO. `deployment_authorized=false`.**

## What survives the qualified runner

Run [50375692968](https://github.com/OOO-Vector/Diplom/actions/runs/50375692968) qualified source `2338b7e256d0a38fae1906b2b758d7fc2cce2abe` (tree `bc772f9ea97568d1da5dce14b1a0bdfca1b68074`) on a GitHub-hosted Ubuntu runner. The [artifact](https://github.com/OOO-Vector/Diplom/actions/runs/50375692968/artifacts/17263506817) contains evidence and four image config IDs. The job did not export image archives, and the image inventory contains no registry references. The only tar archive in the uploaded evidence is the Wolfi APK index. No retained copy of the exact four runtime images has been established. Repeated builds can produce different IDs even with identical Docker input trees.

The transfer runs on the same runner after successful four-image qualification and evidence upload. It matches the four running, scanned and local image IDs and ordered DiffIDs and streams the exact locally qualified images through gzip and age without writing a plaintext archive. The private key remains with the release operator. The upload allowlist contains the ciphertext, public recipient, capacity record and checksum ledgers. Transfer retention is seven days. Preserve the existing test output in the qualification evidence; the public artifact excludes Playwright reports and traces that may contain browser session data. [Docker archive semantics](https://docs.docker.com/reference/cli/docker/image/save/) · [GitHub artifact retention and storage](https://github.com/actions/upload-artifact/tree/v4.6.2)

The reported logical size of the previous four images totals 3,059,910,564 bytes. On the standard Ubuntu runner, the export checks actual available space against the sum of the newly qualified image sizes plus 512 MiB. It records available space, final ciphertext size and the applied 4 GiB project cap. The upload must still pass GitHub's actual repository storage and artifact service checks. [GitHub-hosted runner capacity](https://docs.github.com/en/actions/reference/runners/github-hosted-runners)

## Prepare a fresh qualified set after approval

1. Review the integration commit and verify that the application build inputs, tests and frozen artifacts match the intended source. Assign a specific owner to image custody and signing. Verify regulatory, registry visibility and public-artifact policy before enabling encrypted transfer.
2. The operator generates an age key in protected offline storage, or selects an existing approved age identity. CI uses age v1.4.0 and verifies the official Linux/amd64 archive SHA-256 before extraction. Use `age-keygen` from the same release. Record the native public recipient and set repository variable `APPLICATION_CANDIDATE_TRANSFER_RECIPIENT` to that public value for the reviewed run. Qualification preflight stops before building if the public recipient is missing. Repository checkout and qualification have read-only permissions and cannot publish images. [age v1.4.0](https://github.com/FiloSottile/age/releases/tag/v1.4.0)
3. Use a same-repository PR run from the reviewed qualification branch. If the workflow is registered for dispatch, a manual run can use the same reviewed ref. The command below reruns the **reviewed revision containing the transfer step**. Rerunning 50375692968 would run the historical definition and produce no archive. Clear the variable after the approved transfer.

```bash
set -euo pipefail
umask 077
age-keygen -o "$HOME/teamai-release.agekey"
age-keygen -y "$HOME/teamai-release.agekey" | gh variable set APPLICATION_CANDIDATE_TRANSFER_RECIPIENT --repo OOO-Vector/Diplom
: "${QUALIFICATION_RUN:?reviewed new CI run ID}"
gh run rerun "$QUALIFICATION_RUN" --repo OOO-Vector/Diplom
```

4. Record the successful run attempt, exact source revision and tree, the evidence and transfer artifact IDs and SHA-256 ledgers, all four local config IDs and the approved recipient. Record new qualification results for this set. Comparisons with the historical run are evidence, and any changed ID is a new image. Get explicit publication approval for this exact set before the next stage.

## Validate and publish only approved candidates

Use authorized disposable Linux/amd64 runners, with Docker API 1.46 or newer, age, regctl, jq, Python and Cosign. The package-writer credential is limited to the four candidate packages. Verify package visibility and ACL before pushing, and use an exclusive publishing window. Approval records must identify the scope, run/attempt, four approved config IDs, archive hash and signing identity. No credentials or plaintext archives belong in the repository or evidence uploaded publicly.

```bash
set -euo pipefail
umask 077
: "${QUALIFICATION_RUN:?approved GitHub run}" "${QUALIFICATION_ATTEMPT:?approved run attempt}"
: "${SOURCE_SHA:?approved qualified source SHA}" "${CUSTODY_DIR:?absolute protected working directory}"
: "${APPROVED_CIPHERTEXT_SHA256:?hash in the owner approval record}" "${AGE_IDENTITY_FILE:?protected key path}"
: "${APPROVED_AGE_RECIPIENT:?public age recipient in the owner approval record}"
[[ "$SOURCE_SHA" =~ ^[0-9a-f]{40}$ && "$QUALIFICATION_RUN" =~ ^[0-9]+$ &&
   "$QUALIFICATION_ATTEMPT" =~ ^[1-9][0-9]*$ ]]
evidence="$CUSTODY_DIR/evidence"
transfer="$CUSTODY_DIR/transfer"
gh api "repos/OOO-Vector/Diplom/actions/runs/$QUALIFICATION_RUN/attempts/$QUALIFICATION_ATTEMPT" \
  | jq -e --arg sha "$SOURCE_SHA" \
    '.head_sha == $sha and .conclusion == "success" and
    (.path | split("@")[0]) == ".github/workflows/application-release-qualification.yml"' >/dev/null
gh run download "$QUALIFICATION_RUN" --repo OOO-Vector/Diplom \
  --name "application-release-$SOURCE_SHA-$QUALIFICATION_ATTEMPT" --dir "$evidence"
gh run download "$QUALIFICATION_RUN" --repo OOO-Vector/Diplom \
  --name "encrypted-application-candidates-$SOURCE_SHA-$QUALIFICATION_ATTEMPT" --dir "$transfer"
qualification="$(find "$evidence" -type f -name application-release-assessment.json -print)"
test -f "$qualification"
qualification="$(dirname "$qualification")"
(cd "$qualification" && sha256sum --check SHA256SUMS && sha256sum --check "$transfer/qualification-ledger.sha256")
(cd "$transfer" && sha256sum --check SHA256SUMS)
test "$(cat "$transfer/recipient.txt")" = "$APPROVED_AGE_RECIPIENT"
test "$(sha256sum "$transfer/application-images.tar.gz.age" | cut -d' ' -f1)" = "$APPROVED_CIPHERTEXT_SHA256"
test "$(cat "$qualification/source-revision.txt")" = "$SOURCE_SHA"
PYTHONPATH=deployment/final-release python - "$qualification" <<'PY'
from pathlib import Path
import sys
from application_report import collect
result = collect(Path(sys.argv[1]))
if result["technical_qualification"] != "PASS" or result["deployment_authorized"] is not False:
    raise SystemExit(result["blockers"])
PY
age --decrypt --identity "$AGE_IDENTITY_FILE" "$transfer/application-images.tar.gz.age" | gzip -dc | docker image load

registry=ghcr.io/ooo-vector/diplom/candidates
tag="app-v1-$SOURCE_SHA-$QUALIFICATION_RUN-$QUALIFICATION_ATTEMPT"
mkdir -p "$CUSTODY_DIR/publication"
for service in backend edge postgres ml-inference; do
  id="$(jq -er --arg service "$service" '.[$service].config_id' "$qualification/images.json")"
  docker image inspect "$id" | jq -e --slurpfile inventory "$qualification/images.json" --arg s "$service" \
    '.[0] | .Os == "linux" and .Architecture == "amd64" and
      .Id == $inventory[0][$s].config_id and .RootFS.Layers == $inventory[0][$s].diff_ids' >/dev/null
  component="$service"
  if [[ "$service" == edge ]]; then component=frontend; fi
  repo="$registry/$component"
  regctl tag ls "$repo" > "$CUSTODY_DIR/publication/$service-prior-tags.txt"
  if grep -Fxq "$tag" "$CUSTODY_DIR/publication/$service-prior-tags.txt"; then
    printf 'Candidate version already exists for %s\n' "$service" >&2
    exit 1
  fi
  docker image tag "$id" "$repo:$tag"
done

for component in backend frontend postgres ml-inference; do
  repo="$registry/$component"
  docker image push --platform linux/amd64 "$repo:$tag"
  d="$(regctl manifest head "$repo:$tag")"
  [[ "$d" =~ ^sha256:[0-9a-f]{64}$ ]]
  printf '%s@%s\n' "$repo" "$d" > "$CUSTODY_DIR/publication/$component.ref"
done
```

Treat partial publication as incomplete evidence. Never overwrite those tags or use a mutable tag for deployment. Confirm package credentials and package visibility before all pushes. [Docker single-platform push](https://docs.docker.com/reference/cli/docker/image/push/) · [Registry inspector](https://regclient.org/cli/regctl/manifest/head/)

## Post-pull verification and signed provenance

On a clean verifier with read-only registry access, start from the four recorded `*.ref` entries. Use the byte/identity and raw-scan steps of the existing [registry procedure](REGISTRY_PROVENANCE_PREPARATION.md) to fetch and hash raw manifest/config objects, verify the Linux/amd64 manifest, pull by digest and validate config ID and ordered DiffIDs. For the organizational Cosign path below, signature verification follows the independent post-pull check and signing. Run fresh Trivy and SBOM with no exclusions and preserve results even when blocked. Each per-service verifier directory below contains its `registry-identity.json`, `post-pull-assessment.json`, and raw reports. Generate a combined provenance record binding the tested source, CI run, archive, bytes and post-pull decisions.

```bash
set -euo pipefail
: "${qualification:?absolute path to verified qualification evidence}"
: "${CUSTODY_DIR:?absolute path to the publication record}"
: "${VERIFIED:?absolute path for independent post-pull evidence}"
for service in backend edge postgres ml-inference; do
  component="$service"
  if [[ "$service" == edge ]]; then component=frontend; fi
  ref="$(cat "$CUSTODY_DIR/publication/$component.ref")"
  repo="ghcr.io/ooo-vector/diplom/candidates/$component"
  [[ "${ref%@*}" == "$repo" && "${ref##*@}" =~ ^sha256:[0-9a-f]{64}$ ]]
  out="$VERIFIED/$service"
  mkdir -p "$out"
  regctl manifest get "$ref" --format raw-body > "$out/registry-top.json"
  cp "$out/registry-top.json" "$out/registry-platform.json"
  config="$(jq -er '.config.digest | select(test("^sha256:[0-9a-f]{64}$"))' "$out/registry-platform.json")"
  regctl blob get "$repo" "$config" > "$out/registry-config.json"
  docker image pull --platform linux/amd64 "$ref"
  docker image inspect "$ref" | jq '[.[] | {Id,Os,Architecture,RootFS,RepoDigests}]' > "$out/post-pull-image.json"
  python deployment/final-release/verify-registry-identity.py "$qualification/images.json" "$service" "$ref" "$out"
  jq --arg s "$service" '{($s): .[$s]}' "$qualification/images.json" > "$out/images.json"
  bash deployment/final-release/scan.sh "$out"
  PYTHONPATH=deployment/final-release python - "$out" "$service" <<'PY'
from pathlib import Path
import sys
from report import assess_scan
from stack import read_json, write_json
folder, service = Path(sys.argv[1]), sys.argv[2]
result = assess_scan(folder / "scans" / service, read_json(folder / "images.json")[service])
write_json(folder / "post-pull-assessment.json", result)
PY
done
```

Use the approved signing identity only after independent verification. Some signing configurations write additional attestation objects or transparency entries. Keep signing permissions and evidence custody within the approved release procedure.

```bash
set -euo pipefail
: "${VERIFIED:?directory with one verified registry evidence directory per service}"
: "${RELEASE_SIGNING_KEY:?approved organizational Cosign key or KMS reference}"
: "${RELEASE_VERIFY_KEY:?independently trusted public verification key}"
for service in backend edge postgres ml-inference; do
  jq -e '.blockers == [] and .counts.CRITICAL == 0 and .counts.HIGH == 0' \
    "$VERIFIED/$service/post-pull-assessment.json" >/dev/null
done
(cd "$VERIFIED" && find backend edge postgres ml-inference -type f -print0 \
  | sort -z | xargs -0 sha256sum > post-pull.sha256 && sha256sum --check post-pull.sha256)
jq -n --arg sha "$SOURCE_SHA" --arg tree "$(cat "$qualification/source-tree.txt")" \
  --arg run "$QUALIFICATION_RUN" --arg attempt "$QUALIFICATION_ATTEMPT" \
  --arg ledger "$(sha256sum "$qualification/SHA256SUMS" | cut -d' ' -f1)" \
  --arg archive "$APPROVED_CIPHERTEXT_SHA256" \
  --arg postpull "$(sha256sum "$VERIFIED/post-pull.sha256" | cut -d' ' -f1)" \
  --slurpfile backend "$VERIFIED/backend/registry-identity.json" \
  --slurpfile edge "$VERIFIED/edge/registry-identity.json" \
  --slurpfile postgres "$VERIFIED/postgres/registry-identity.json" \
  --slurpfile ml "$VERIFIED/ml-inference/registry-identity.json" \
  '{source_revision:$sha,source_tree:$tree,qualification_run:$run,attempt:$attempt,
    qualification_ledger_sha256:$ledger,encrypted_archive_sha256:$archive,post_pull_ledger_sha256:$postpull,
    images:{backend:$backend[0],edge:$edge[0],postgres:$postgres[0],"ml-inference":$ml[0]},
    deployment_authorized:false}' > "$VERIFIED/candidate-provenance.json"
cosign sign-blob --key "$RELEASE_SIGNING_KEY" --bundle "$VERIFIED/candidate-provenance.bundle" \
  "$VERIFIED/candidate-provenance.json"
cosign verify-blob --key "$RELEASE_VERIFY_KEY" --bundle "$VERIFIED/candidate-provenance.bundle" \
  "$VERIFIED/candidate-provenance.json"
for service in backend edge postgres ml-inference; do
  ref="$(jq -er .platform_reference "$VERIFIED/$service/registry-identity.json")"
  cosign attest --key "$RELEASE_SIGNING_KEY" --type custom --predicate "$VERIFIED/candidate-provenance.json" "$ref"
  cosign verify-attestation --key "$RELEASE_VERIFY_KEY" --type custom "$ref" \
    > "$VERIFIED/$service/verified-release-attestation.json"
done
```

Verify the signed predicate matches the approved record and includes the exact platform subjects. This is organizational release provenance tied to archived builder evidence. If the owner requires a GitHub workflow identity, use a protected publishing job configured for GitHub attestations and verify the corresponding workflow and source digest according to the registry procedure. Do not mix trust policies or accept a self-declared signer. Seal the verified output files with a separate SHA-256 ledger. [Cosign signing and custom predicates](https://docs.sigstore.dev/cosign/signing/signing_with_containers/) · [Verification](https://docs.sigstore.dev/cosign/verifying/attestation/)

The authorization record still needs isolated provider acceptance on the exact candidate, production firewall and Compose preflight, backup and database strategy approval, approval for the independent application scope and a later explicit rollout decision. Refer to the [GCP procedure](APPLICATION_RELEASE_GCP_RUNBOOK.md). This publication procedure never accesses the production VM.

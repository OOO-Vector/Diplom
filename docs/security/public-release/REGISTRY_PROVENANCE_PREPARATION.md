# Candidate registry provenance

**Publication is pending explicit authorization. Public Release Gate remains NO-GO. `deployment_authorized=false`.** This procedure has no deploy step. Use a disposable Linux verifier with Docker, regctl, jq, GitHub CLI and read-only registry access.

## Prepare the publication manifest

1. Select the reviewed source commit and qualification artifact. Verify every checksum and retain the ten-service image inventory, raw scans, SBOMs, Buildx metadata, qualification results and immutable upstream references. The CI checkout can be a synthetic merge commit. Keep its tested tree and source SHA distinct from the PR head. Preserve per-component upstream revisions.
2. Build or retain the exact images on the authorized candidate runner. Record each Docker config ID, ordered uncompressed layer DiffIDs, source revision and platform. An image config ID and the checksum of a Docker archive do not identify a registry manifest. Archive hashes are transport checksums.
3. For an explicitly authorized future publication only, use the protected, reviewed candidate publisher. It must compare the local image against the assessed image before pushing. Use a candidate namespace and a unique commit/run/attempt tag, never a deployment tag. The existing four-image publisher must retain its scope until the remaining locally built observability components have an approved publication path. Upstream components retain their vendor registry digests.
4. Sign and attest the platform-specific image manifest with the approved candidate workflow. Retain attestation subject, issuer, workflow identity and exact source SHA. A provenance attachment in an OCI index alone is not a trusted signature. This PR creates no publisher, registry credentials or attestation signing job. [Existing release policy](RELEASE_PROCESS.md) · [OCI image specification](https://github.com/opencontainers/image-spec/blob/main/manifest.md) · [BuildKit attestations](https://docs.docker.com/build/metadata/attestations/)

## Verify a published candidate after authorization

Set these variables from the reviewed evidence and the approved publication record. The index/root digest must come from the publisher's record. Hash the raw response bytes without pretty-printing, and use the exact platform digest for pull, signatures and deployment-manifest identity.

```bash
set -euo pipefail
: "${repo:?registry repository}" "${index_digest:?approved root digest}" "${service:?inventory key}"
: "${inventory:?reviewed images.json}" "${source_sha:?tested source commit}" "${signer_workflow:?approved workflow identity}"
evidence="$(mktemp -d)"
top="$repo@$index_digest"
regctl manifest get "$top" --format raw-body > "$evidence/registry-top.json"
test "sha256:$(sha256sum "$evidence/registry-top.json" | cut -d' ' -f1)" = "$index_digest"
if jq -e 'has("manifests")' "$evidence/registry-top.json" >/dev/null; then
  platform_digest="$(jq -er '[.manifests[] |
    select(.platform.os == "linux" and .platform.architecture == "amd64" and
      ((.platform.variant // "") == "")) | .digest] |
    if length == 1 then .[0] else error("Expected one linux/amd64 manifest") end' "$evidence/registry-top.json")"
else
  platform_digest="$index_digest"
fi
platform_ref="$repo@$platform_digest"
regctl manifest get "$platform_ref" --format raw-body > "$evidence/registry-platform.json"
config_digest="$(jq -er '.config.digest' "$evidence/registry-platform.json")"
regctl blob get "$repo" "$config_digest" > "$evidence/registry-config.json"
docker pull --platform linux/amd64 "$platform_ref"
docker image inspect "$platform_ref" |
  jq '[.[] | {Id,Os,Architecture,RootFS,RepoDigests}]' > "$evidence/post-pull-image.json"
python deployment/final-release/verify-registry-identity.py "$inventory" "$service" "$top" "$evidence"
gh attestation verify "oci://$platform_ref" -R OOO-Vector/Diplom \
  --signer-workflow "$signer_workflow" --source-digest "$source_sha" \
  --format json > "$evidence/signed-provenance.json"

jq --arg service "$service" '{($service): .[$service]}' "$inventory" > "$evidence/images.json"
bash deployment/final-release/scan.sh "$evidence"
PYTHONPATH=deployment/final-release python - "$evidence" "$service" <<'PY'
from pathlib import Path
import sys
from report import assess_scan
from stack import read_json, write_json

folder, service = Path(sys.argv[1]), sys.argv[2]
scan = assess_scan(folder / "scans" / service, read_json(folder / "images.json")[service])
write_json(folder / "post-pull-assessment.json", scan)
raise SystemExit(int(bool(scan["blockers"])))
PY
```

Record host platform, Trivy and DB versions, build provenance, verified subject digests, raw report hashes and SBOM hashes. Verify the signed statement contains the expected platform manifest subject and approved workflow source. A valid signature does not excuse a different config, an extra runtime platform, missing provenance, an unfinished test or a Critical/High finding. For vendor images use the owner-approved vendor signer identity or keep provenance unresolved. Do not claim that a Docker config ID, registry index digest and platform manifest digest are interchangeable. [GitHub attestation verification](https://cli.github.com/manual/gh_attestation_verify)

The verifier rejects an unexpected additional runtime manifest, a platform/base mismatch, a changed config, reordered layers, and a pull that did not retain the exact platform digest. The local tests cover positive single-image and index cases and negative platform or identity substitutions. Real registry mapping remains pending while candidate publication is prohibited.

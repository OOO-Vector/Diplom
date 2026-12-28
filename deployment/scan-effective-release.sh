#!/usr/bin/env bash
set -euo pipefail

plan=$1
reports=$2
scratch=$(mktemp -d)
trap 'rm -f -- "$scratch/image.tar"; rm -rf -- "$scratch/cache"; rmdir -- "$scratch"' EXIT
mkdir -p "$reports" "$scratch/cache"
scanner=(docker run --rm --user "$(id -u):$(id -g)" -v "$reports:/reports" \
  -v "$scratch:/scan" aquasec/trivy:0.74.0 --cache-dir /scan/cache)

for component in backend frontend postgres ml-inference; do
  image=$(jq -er --arg name "$component" '.components[$name].image' "$plan")
  prefix="ghcr.io/${GITHUB_REPOSITORY,,}/candidates/$component@"
  [[ "$image" == "$prefix"* && "${image#"$prefix"}" =~ ^sha256:[0-9a-f]{64}$ ]]
  source=$(jq -er --arg name "$component" '.components[$name].source_commit' "$plan")
  docker pull --platform linux/amd64 "$image"
  local="controlled-scan:$component"
  docker tag "$image" "$local"
  docker save "$local" -o "$scratch/image.tar"
  config=$(docker image inspect --format '{{.Id}}' "$image")
  revision=$(docker image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$image")
  layers=$(docker image inspect --format '{{json .RootFS.Layers}}' "$image")
  test "$revision" = "$source"
  archive=$(sha256sum "$scratch/image.tar" | cut -d' ' -f1)
  jq -n --arg ref "$image" --arg source "$source" --arg config "$config" \
    --argjson layers "$layers" --arg archive "sha256:$archive" --arg at "$(date -u +%FT%TZ)" \
    '{reference:$ref,source_revision:$source,config_digest:$config,diff_ids:$layers,archive_digest:$archive,recorded_at:$at}' \
    > "$reports/$component.image.json"
  "${scanner[@]}" image --input /scan/image.tar --list-all-pkgs --scanners vuln \
    --timeout 10m --format json --output "/reports/$component.json"
  rm -f -- "$scratch/image.tar"
done
"${scanner[@]}" version --format json > "$reports/trivy-version.json"
# Historical scope is kept for review. Trivy and the public gate consume raw findings.
mkdir -p "$reports/openvex"
find docs/security/public-release/evidence -maxdepth 1 -name '*.openvex.json' -exec cp -- '{}' "$reports/openvex/" \;

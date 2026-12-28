#!/usr/bin/env bash
set -euo pipefail

reports=$(realpath "$1")
scan_dir="$reports/scans"
scratch=$(mktemp -d)
trap 'rm -f "$scratch/image.tar"; rm -rf "$scratch/cache"; rmdir "$scratch"' EXIT
mkdir -p "$scratch/cache" "$scan_dir"

scan=(docker run --rm --user "$(id -u):$(id -g)" -v "$scan_dir:/scan" \
  -v "$scratch:/scratch" ghcr.io/aquasecurity/trivy:0.74.0 --cache-dir /scratch/cache)
python - "$reports/images.json" <<'PY' > "$reports/scanning-targets.txt"
import json
import sys
for service, item in sorted(json.load(open(sys.argv[1])).items()):
    print(service, item["config_id"])
PY
result=0
while read -r service image; do
  mkdir -p "$scan_dir/$service"
  if [[ "$service" == ml-inference && -s "$reports/wolfi/trivy.json" ]]; then
    cp "$reports/wolfi/"{trivy.json,sbom.cdx.json,trivy-version.json,archive.sha256} "$scan_dir/$service/"
    continue
  fi
  if (
    set -e
    docker image save --output "$scratch/image.tar" "$image" || exit $?
    (cd "$scratch" && sha256sum image.tar) > "$scan_dir/$service/archive.sha256" || exit $?
    "${scan[@]}" image --input /scratch/image.tar --scanners vuln --list-all-pkgs --ignorefile /dev/null \
      --timeout 10m --format json --output "/scan/$service/trivy.json" || exit $?
    "${scan[@]}" image --input /scratch/image.tar --timeout 10m --format cyclonedx \
      --output "/scan/$service/sbom.cdx.json" || exit $?
    "${scan[@]}" version --format json > "$scan_dir/$service/trivy-version.json"
  ); then
    printf 'Recorded raw image evidence for %s\n' "$service"
  else
    status=$?
    printf 'Scan evidence incomplete for %s (exit %s)\n' "$service" "$status" >&2
    result=1
  fi
  rm -f "$scratch/image.tar"
done < "$reports/scanning-targets.txt"
exit "$result"

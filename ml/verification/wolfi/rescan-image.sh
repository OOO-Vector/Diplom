#!/usr/bin/env bash
set -euo pipefail

image=$1
reports=$2
[[ "$image" =~ ^sha256:[0-9a-f]{64}$ ]]
mkdir -p "$reports"
reports=$(cd "$reports" && pwd)
work=$(mktemp -d)
container=
rootfs=${4:-}
cleanup() {
  if [[ -n "$container" ]]; then docker rm "$container" >/dev/null; fi
  rm -f "$work/runtime.tar"
  rm -rf "$work/cache"
  rmdir "$work"
}
trap cleanup EXIT

docker image inspect "$image" > "$reports/image-inspect.json"
test "$(docker image inspect --format '{{.Id}} {{.Os}}/{{.Architecture}}' "$image")" = "$image linux/amd64"
inspected_container=${3:-}
if [[ -z "$inspected_container" ]]; then
  container=$(docker create --network none --read-only --cap-drop ALL --security-opt no-new-privileges:true "$image")
  inspected_container=$container
fi
test "$(docker inspect --format '{{.Image}}' "$inspected_container")" = "$image"
if [[ -n "$rootfs" ]]; then
  docker export --output "$rootfs" "$inspected_container"
  (cd "$(dirname "$rootfs")" && sha256sum "$(basename "$rootfs")") > "$reports/rootfs-export.sha256"
  tar -tvf "$rootfs" > "$reports/rootfs-list.txt"
else
  docker export "$inspected_container" | tar -tvf - > "$reports/rootfs-list.txt"
fi
docker image save --output "$work/runtime.tar" "$image"
(cd "$work" && sha256sum runtime.tar) > "$reports/archive.sha256"
mkdir "$work/cache"
scan=(docker run --rm --user "$(id -u):$(id -g)" \
  -v "$reports:/scan" -v "$work/runtime.tar:/archive/runtime.tar:ro" -v "$work/cache:/cache" \
  ghcr.io/aquasecurity/trivy:0.74.0 --cache-dir /cache)
"${scan[@]}" image --input /archive/runtime.tar --list-all-pkgs --scanners vuln --ignorefile /dev/null \
  --format json --output /scan/trivy.json
"${scan[@]}" image --input /archive/runtime.tar --format cyclonedx --output /scan/sbom.cdx.json
"${scan[@]}" version --format json > "$reports/trivy-version.json"

python - "$reports" <<'PY'
from collections import Counter
import json
from pathlib import Path
import sys

root = Path(sys.argv[1])
image, = json.loads((root / "image-inspect.json").read_bytes())
raw = json.loads((root / "trivy.json").read_bytes())
sbom = json.loads((root / "sbom.cdx.json").read_bytes())
assert raw["Metadata"]["ImageID"] == image["Id"]
assert raw["Metadata"]["DiffIDs"] == image["RootFS"]["Layers"]
assert sbom["bomFormat"] == "CycloneDX" and sbom["components"]
properties = sbom["metadata"]["component"]["properties"]
assert [item["value"] for item in properties if item["name"] == "aquasecurity:trivy:ImageID"] == [image["Id"]]
assert sorted(item["value"] for item in properties if item["name"] == "aquasecurity:trivy:DiffID") == sorted(image["RootFS"]["Layers"])
counts = Counter(item["Severity"] for target in raw["Results"] for item in target.get("Vulnerabilities") or [])
print(json.dumps({"imageId": image["Id"], "sbomComponents": len(sbom["components"]),
                  "severityCounts": dict.fromkeys(("CRITICAL", "HIGH", "MEDIUM", "LOW", "UNKNOWN"), 0)
                  | counts}, indent=2))
PY
(cd "$reports" && sha256sum image-inspect.json rootfs-list.txt archive.sha256 trivy.json \
  sbom.cdx.json trivy-version.json > SHA256SUMS && sha256sum -c SHA256SUMS)

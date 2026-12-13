#!/usr/bin/env bash
set -euo pipefail

recipe=$1
reports=$2
image="ml-trixie-verification:$(basename "$reports")"
tmp=$(mktemp -d)
container=
cleanup() {
  if [[ -n "$container" ]]; then
    docker logs "$container" > "$reports/runtime.log" 2>&1 || true
    docker rm -f "$container" >/dev/null
  fi
  rm -f "$tmp/runtime.tar"
  rm -rf "$tmp/trivy-cache"
  rmdir "$tmp" 2>/dev/null || true
}
trap cleanup EXIT
mkdir -p "$reports" ml/local/nli-cache "$reports/abi"
docker build --platform linux/amd64 --progress plain --target runtime -f "$recipe" -t "$image" ml 2>&1 |
  tee "$reports/runtime-build.log"

docker image inspect --format '{"configDigest":{{json .Id}},"sizeBytes":{{.Size}},"rootFSDiffIds":{{json .RootFS.Layers}}}' \
  "$image" | tee "$reports/image.json"
docker run --rm --network none --entrypoint dpkg-query "$image" -W \
  -f='${binary:Package}\t${Version}\t${source:Package}\t${source:Version}\t${db:Status-Status}\n' > "$reports/os-packages.tsv"

docker run --rm -i --user 0:0 --entrypoint sh "$image" -es \
  < ml/verification/trixie-remediation/inspect-packages.sh 2>&1 | tee "$reports/apt-inspection.txt"

docker save -o "$tmp/runtime.tar" "$image"
(cd "$tmp" && sha256sum runtime.tar) > "$reports/archive.sha256"
mkdir "$tmp/trivy-cache"
scan=(docker run --rm --user "$(id -u):$(id -g)" -v "$reports:/scan" -v "$tmp/runtime.tar:/archive/runtime.tar:ro" \
  -v "$tmp/trivy-cache:/cache" aquasec/trivy:0.74.0 --cache-dir /cache)
"${scan[@]}" image --input /archive/runtime.tar --list-all-pkgs --scanners vuln --timeout 10m \
  --format json --output /scan/trivy.json 2>&1 | tee "$reports/trivy.log"
"${scan[@]}" image --input /archive/runtime.tar --format cyclonedx --timeout 10m --output /scan/sbom.cdx.json
"${scan[@]}" version --format json > "$reports/trivy-version.json"
rm "$tmp/runtime.tar"
rm -rf "$tmp/trivy-cache"
python ml/verification/trixie-remediation/compare.py "$reports" | tee "$reports/security-summary.json"

docker build --platform linux/amd64 --progress plain --target test -f "$recipe" -t "$image-test" ml
docker run --rm --network none --mount "type=bind,source=$PWD/docs/api/ml-inference.openapi.yaml,target=/contract.yaml,readonly" \
  --mount "type=bind,source=$reports,target=/evidence" -e ML_OPENAPI_PATH=/contract.yaml "$image-test" \
  python -m pytest --cov=app --cov=runtime --cov=model_identity --cov=preprocessing \
  --cov-report=term-missing --cov-fail-under=70 --junitxml=/evidence/pytest.xml | tee "$reports/tests.txt"

docker run --rm --user "$(id -u):$(id -g)" -e HF_HOME=/cache -e HF_HUB_OFFLINE=0 -e TRANSFORMERS_OFFLINE=0 \
  -e HF_HUB_DISABLE_XET=1 --mount "type=bind,source=$PWD/ml/local/nli-cache,target=/cache" \
  "$image" python prefetch_nli.py
chmod -R a+rX ml/local/nli-cache
container=$(docker run -d --network none --user 10001 --read-only --cap-drop ALL \
  --security-opt no-new-privileges:true --tmpfs /tmp:rw,noexec,nosuid,size=64m \
  --mount "type=bind,source=$PWD/ml/model,target=/app/model,readonly" \
  --mount "type=bind,source=$PWD/ml/local/nli-cache,target=/cache/huggingface,readonly" "$image")
docker inspect --format 'network={{.HostConfig.NetworkMode}} rootfs_readonly={{.HostConfig.ReadonlyRootfs}} dropped={{.HostConfig.CapDrop}} options={{.HostConfig.SecurityOpt}}' \
  "$container" | tee "$reports/container-controls.txt"
docker exec -i "$container" python - < ml/verification/trixie-remediation/probe.py | tee "$reports/runtime.json"
docker exec -i "$container" python - < ml/verification/trixie-remediation/native_smoke.py | tee "$reports/native-smoke.json"
if docker exec "$container" test -d /usr/share/teamai-native; then
  docker cp "$container:/usr/share/teamai-native" "$reports/native-provenance"
fi

for library in libacl.so.1 libblkid.so.1 liblastlog2.so.2 libmount.so.1 libsmartcols.so.1 libsqlite3.so.0 libuuid.so.1; do
  docker cp -L "$container:/usr/lib/x86_64-linux-gnu/$library" "$tmp/$library"
  readelf -d "$tmp/$library" > "$reports/abi/$library.dynamic"
  objdump -T "$tmp/$library" > "$reports/abi/$library.exports"
  rm "$tmp/$library"
done
docker exec "$container" ldd /usr/bin/findmnt | tee "$reports/abi/findmnt.linkage"
docker exec "$container" sh -ec 'ldd /usr/local/lib/python3.13/lib-dynload/_sqlite3*.so; ldd /usr/lib/x86_64-linux-gnu/liblastlog2.so.2' \
  | tee "$reports/abi/sqlite.linkage"
if grep -R -F 'not found' "$reports/abi/"*.linkage; then exit 1; fi

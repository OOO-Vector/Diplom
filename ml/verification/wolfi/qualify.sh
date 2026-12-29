#!/usr/bin/env bash
set -euo pipefail
export BUILDX_METADATA_PROVENANCE=max

reports=$1
helpers=ml/verification/trixie-remediation
baseline=docs/security/public-release/evidence/wolfi/trixie-reference-runtime.json
temp=$(mktemp -d)
container=
cleanup() {
  if [[ -n "$container" ]]; then
    if [[ ! -s "$reports/container.log" ]]; then
      docker logs "$container" > "$reports/container.log" 2>&1 || true
    fi
    docker rm -f "$container" >/dev/null || true
  fi
  rm -f "$temp/rootfs.tar"
}
trap cleanup EXIT

mkdir -p "$reports"
git rev-parse HEAD > "$reports/source-revision.txt"
printf '%s  %s\n' 84b71e9802bf921f2dd2e447c8c2bd5ec36bacc41a413022185f0cd876b3e1f6 "$baseline" | sha256sum --check
python -m unittest discover -s "$helpers" -p 'test_*.py' -v 2>&1 | tee "$reports/probe-tests.txt"

python -m unittest discover -s ml/verification/wolfi -p 'test_*.py' -v 2>&1 | tee "$reports/rootfs-tests.txt"

# Verify the production merge uses the immutable Wolfi image and does not
# shadow its embedded, checksum-verified NLI cache with the legacy bind mount.
env POSTGRES_RELEASE_IMAGE=postgres:16 \
  BACKEND_RELEASE_IMAGE=example.invalid/backend:qualification \
  ML_RELEASE_IMAGE=example.invalid/ml:baseline \
  ML_WOLFI_RELEASE_IMAGE=ghcr.io/ooo-vector/diplom/ml-inference-wolfi:qualification \
  FRONTEND_RELEASE_IMAGE=example.invalid/frontend:qualification \
  APP_KEY_DIRECTORY=/tmp/teamai-qualification-keys \
  PUBLIC_HOST=teamai.example.invalid POSTGRES_PASSWORD=qualification DB_APP_PASSWORD=qualification \
  docker compose --profile ml -f compose.yaml -f compose.production.yaml -f compose.wolfi.yaml \
  config --format json > "$reports/compose-wolfi.json"
python ml/verification/wolfi/validate-compose.py "$reports/compose-wolfi.json" \
  | tee "$reports/compose-validation.txt"

snapshot="$reports/apk-snapshot"
snapshot_args=()
if [[ -n "${WOLFI_APK_SNAPSHOT:-}" ]]; then
  snapshot_args=(--archived "$WOLFI_APK_SNAPSHOT")
fi
python ml/verification/wolfi/apk_snapshot.py "$snapshot" "${snapshot_args[@]}" | tee "$reports/apk-index-verification.txt"

for stage in runtime test; do
  docker buildx build --platform linux/amd64 --load --progress plain --target "$stage" \
    --build-context "wolfi_apks=$snapshot" \
    --metadata-file "$reports/$stage-build.json" -t "teamai-ml-wolfi:$stage" \
    -f ml/Dockerfile.wolfi-candidate ml 2>&1 | tee "$reports/$stage-build.log"
done
image=$(docker image inspect --format '{{.Id}}' teamai-ml-wolfi:runtime)
test_image=$(docker image inspect --format '{{.Id}}' teamai-ml-wolfi:test)
printf 'git checkout %s\nbash ml/verification/wolfi/qualify.sh /absolute/path/to/qualification\nbash ml/verification/wolfi/rescan-image.sh %s /absolute/path/to/rescan\n' \
  "$(cat "$reports/source-revision.txt")" "$image" > "$reports/reproduction.txt"
docker image inspect "$image" > "$reports/image-inspect.json"
docker image history --no-trunc --format '{{.Size}}\t{{.CreatedBy}}' "$image" > "$reports/image-history.txt"
docker run --rm --network none --read-only --entrypoint cat "$image" /lib/apk/db/installed \
  > "$reports/apk-installed"
python ml/verification/wolfi/apk_snapshot.py "$snapshot" --installed "$reports/apk-installed" \
  | tee "$reports/apk-installed-verification.txt"
docker run --rm --network none "$test_image" python -m pip check | tee "$reports/test-pip-check.txt"
docker run --rm --network none -e ML_OPENAPI_PATH=/contract.yaml \
  --mount "type=bind,source=$PWD/docs/api/ml-inference.openapi.yaml,target=/contract.yaml,readonly" \
  --mount "type=bind,source=$reports,target=/reports" "$test_image" \
  python -m pytest --cov=app --cov=runtime --cov=model_identity --cov=preprocessing \
  --cov-report=term-missing --cov-report=xml:/reports/coverage.xml --cov-fail-under=70 \
  --junitxml=/reports/pytest.xml 2>&1 | tee "$reports/pytest.log"

container=$(docker run -d --network none --user 10001:10001 --read-only --cap-drop ALL \
  --security-opt no-new-privileges:true --tmpfs /tmp:rw,noexec,nosuid,nodev,size=64m "$image")
docker exec -i "$container" python - "$image" --wolfi-inventory < "$helpers/probe.py" > "$reports/runtime.json"
docker inspect "$container" > "$reports/container-inspect.json"
python "$helpers/compare.py" --cross-os-parity "$baseline" "$reports/runtime.json" | tee "$reports/parity.json"
docker stop --signal SIGTERM --time 20 "$container" >/dev/null
docker inspect --format '{{json .State}}' "$container" > "$reports/shutdown.json"
docker logs "$container" > "$reports/container.log" 2>&1
grep -F 'Application shutdown complete' "$reports/container.log"

bash ml/verification/wolfi/rescan-image.sh "$image" "$reports" "$container" "$temp/rootfs.tar" | tee "$reports/rescan-summary.txt"

result=0
run_verifier() {
  local name=$1 log=$2 code
  shift 2
  printf 'Running verifier %s\n' "$name"
  if "$@" | tee "$reports/$log"; then
    printf 'PASS %s\n' "$name"
  else
    code=$?
    printf 'FAIL %s (exit %s), see %s and preceding diagnostics\n' "$name" "$code" "$log" >&2
    if [[ "$result" == 0 ]]; then result=$code; fi
  fi
}
run_verifier validate-evidence.py security-summary.json \
  python ml/verification/wolfi/validate-evidence.py "$reports"
run_verifier source-provenance.py source-provenance-log.txt \
  python ml/verification/wolfi/source-provenance.py "$snapshot" "$reports/source-provenance.json" "$image"
run_verifier audit-apk-components.py component-audit-log.txt \
  python ml/verification/wolfi/audit-apk-components.py "$reports" "$reports/component-evidence"
run_verifier audit-rootfs.py rootfs-cve-log.txt \
  python ml/verification/wolfi/audit-rootfs.py "$temp/rootfs.tar" "$reports" \
  docs/security/public-release/evidence/ml-cve-elimination-matrix.csv "$reports/component-evidence/components.json"

(cd "$reports" && find . -type f ! -name SHA256SUMS -print0 | sort -z | xargs -0 sha256sum > SHA256SUMS)
(cd "$reports" && sha256sum --check SHA256SUMS)
exit "$result"

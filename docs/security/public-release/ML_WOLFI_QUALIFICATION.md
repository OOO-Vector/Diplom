# Wolfi ML image qualification

**Decision: BLOCKED.** The local Linux Docker API and Buildx did not respond. The Wolfi candidate has no qualification result. Public Release Gate remains **NO-GO**.

## Environment and inputs

| Item | Observed value |
| --- | --- |
| Date and branch | 2026-12-14, `fix/ml-cve-remediation` |
| Git base | `239e02564cb112932111a62efe3f87ce3099d01b`, with local candidate and verification files |
| Environment | Windows PowerShell, Docker Desktop, WSL2. `uname -m` in the running Docker Desktop distribution returned `x86_64`. |
| Default Docker API | `docker version` timed out after 20 seconds. An explicit `docker_engine` named-pipe probe timed out after 12 seconds. |
| Linux Engine Buildx | `docker --host npipe:////./pipe/dockerDesktopLinuxEngine buildx inspect` timed out after 20 seconds. |
| Candidate Dockerfile | [Dockerfile.wolfi-candidate](../../../ml/Dockerfile.wolfi-candidate), SHA-256 `b72420baa8e83306789d3887c191170ca0e2534b4a552e9efa7bb140e51a0870` for the working copy |
| Pinned Wolfi base | linux/amd64 manifest `sha256:82b9256bd68ff9fe705d55c60f4775679cf25b3f901c11f4429d5d26bad301e4`, base config `sha256:c756c57129a060c6b78fbc31b1a2b1e5a019e7db817c2aefe0e48772534610e4` from the previous registry check |
| Intended interpreter and native stack | Wolfi Python `3.13.18_git20261208-r0`, unchanged `requirements.lock`, `requirements-test.lock` and `requirements-torch.lock`, plus PyTorch `2.14.1+cpu`. Installed versions await a build. |

The Dockerfile and locks were inspected against the [ML Quality workflow](../../../.github/workflows/ml-quality.yml). The recipe pins the base manifest and selected APK versions. Record the resolved transitive APKs and their source provenance at build time. The base manifest and Dockerfile hash do not identify a final image.

## Qualification phases

| Phase | Result |
| --- | --- |
| Build | Blocked at engine preflight. There is no final image ID, observed image architecture, package inventory, size, or build log. |
| Runtime and ABI | Pending. Python imports, shared-library dependencies, ONNX and tokenizer loading, embedding inputs, liveness, readiness and graceful shutdown require a running Wolfi container. |
| Existing ML suite | Pending. Wolfi passed, failed and skipped counts and coverage are unmeasured. |
| EXP-15 working-tree integrity | Verified SHA-256 of all 12 manifest-listed files and the bundle manifest. The ONNX, model config and manifest hashes also matched the archived Trixie evidence. |
| Wolfi inference parity | Pending. The historical measurements below remain the comparison reference. |
| Security | Pending. There is no Wolfi raw Trivy report, severity count, SBOM, SBOM checksum or build provenance. |
| Size | Wolfi size unmeasured. The qualified Trixie image reports 1,639,345,652 bytes, about 1.64 GB. |

Seven existing local verification-tool tests passed, including filesystem probes and cross-OS parity acceptance and rejection checks. They use local fixtures and do not run the inference container.

## Historical baseline and open CVE evidence

The qualified Trixie config digest is `sha256:97668c3e803acc6027f3c7b696ecac607026e044d756c70dcac6405ac2e0325a`. Archived results record 24 ML cases passed at 81.54% coverage and Trivy 0.74.0 counts of **0 Critical, 43 High, 60 Medium, 69 Low and 14 Unknown**. The baseline and native Trixie images agreed at **0 float32 ULP** on all three fixtures with exact identity `2cf3734af56d1ce76156`, threshold `0.36858537793159485` and class `conflict`. Scores were `0.9922280311584473` for contradiction, `0.49494731426239014` for matching text and `0.9925885200500488` for Unicode contradiction. [Trixie raw scan, SBOM and inventory](https://github.com/OOO-Vector/Diplom/actions/runs/49388287467/artifacts/16810025466) · [Archived prediction and ABI results](https://github.com/OOO-Vector/Diplom/actions/runs/49388287467/artifacts/16810015584).

The [43-row CVE/package matrix](evidence/ml-cve-elimination-matrix.csv) links vendor statuses and upstream patches. Prior Wolfi APK inspection established that the ncurses package contains `infocmp` and that the sqlite-libs and libuuid payloads contain the corresponding shared libraries. A complete image inventory and authenticated source verification are still required. Wolfi secdb did not list these CVEs in the previous comparison. The following items all remain open for the final Wolfi image.

| CVE | Upstream fixed version or patch evidence | Verification still required |
| --- | --- | --- |
| CVE-2025-69720 | ncurses snapshot of 2025-12-13 | Verify fix provenance for the retained `infocmp` from ncurses `6.6.20261212-r0`. |
| CVE-2026-16742 | systemd upstream fixed release lines listed by the advisory | Verify installed package origins and home-management artifacts. If present, verify the upstream fix. |
| CVE-2026-9538 | Archive::Tar 3.10, upstream patch in the matrix | Verify Perl and Archive::Tar presence and the installed module version and provenance if present. |
| CVE-2026-76642 | util-linux 2.42.3, patch in the matrix | Check the installed util-linux package closure for affected binaries and libraries and verify the corresponding source. |
| CVE-2026-78408 | util-linux 2.42.4, patch in the matrix | Check for `nsenter` and verify the corresponding source if present. |
| CVE-2026-78409 | util-linux 2.42.3, patch in the matrix | Check actual libmount package and code presence and upstream source. |
| CVE-2026-78410 | util-linux 2.42.3, patches in the matrix | Check actual libmount package and code presence and upstream source. |
| CVE-2026-119373 | SQLite 3.54.1, FTS5 patch in the matrix | Verify Wolfi sqlite-libs source and confirm that Python loads that library. |
| CVE-2026-119374 | SQLite 3.54.1, FTS5 patches in the matrix | Verify Wolfi sqlite-libs source and confirm that Python loads that library. |
| CVE-2026-119379 | SQLite 3.54.1, Session patch in the matrix | Verify Wolfi sqlite-libs source and inspect SQLite Session extension support. |
| CVE-2026-54369 | ACL 2.4.0, patches in the matrix | Check ACL package and ABI presence, and verify any installed library against the source fixes. |

## Resume on a working linux/amd64 Docker host

From the local worktree, capture the full output of each build. Use `--load` for local tests and archive both the exact image and BuildKit metadata. If generating max-mode BuildKit attestations, export a local OCI archive and check that its image config digest matches the tested local image.

```bash
set -euo pipefail
evidence=$(mktemp -d)
for stage in runtime test; do
  docker buildx build --platform linux/amd64 --target "$stage" --load --progress plain \
    --metadata-file "$evidence/$stage-build.json" -t "teamai-ml-wolfi:$stage" \
    -f ml/Dockerfile.wolfi-candidate ml 2>&1 | tee "$evidence/$stage-build.log"
done
runtime_id=$(docker image inspect --format '{{.Id}}' teamai-ml-wolfi:runtime)
test_id=$(docker image inspect --format '{{.Id}}' teamai-ml-wolfi:test)
docker image inspect "$runtime_id" > "$evidence/image.json"
docker run --rm --network none --read-only --entrypoint cat "$runtime_id" /lib/apk/db/installed \
  > "$evidence/apk-installed"
docker run --rm --network none \
  -e ML_OPENAPI_PATH=/contract/ml-inference.openapi.yaml \
  -v "$PWD/docs/api/ml-inference.openapi.yaml:/contract/ml-inference.openapi.yaml:ro" \
  -v "$evidence:/reports" "$test_id" python -m pytest \
  --cov=app --cov=runtime --cov=model_identity --cov=preprocessing \
  --cov-report=term-missing --cov-report=xml:/reports/coverage.xml --cov-fail-under=70 \
  --junitxml=/reports/pytest.xml 2>&1 | tee "$evidence/test.log"
docker image save -o "$evidence/runtime.tar" "$runtime_id"
trivy --cache-dir "$evidence/trivy-cache" image --input "$evidence/runtime.tar" \
  --scanners vuln --list-all-pkgs --timeout 10m --format json --output "$evidence/trivy.json"
trivy --cache-dir "$evidence/trivy-cache" image --input "$evidence/runtime.tar" \
  --timeout 10m --format cyclonedx --output "$evidence/sbom.cdx.json"
trivy --cache-dir "$evidence/trivy-cache" version --format json > "$evidence/trivy-version.json"
(cd "$evidence" && sha256sum runtime.tar trivy.json sbom.cdx.json > SHA256SUMS)
```

Use the [offline runtime and cross-OS parity procedure](ML_CVE_ELIMINATION.md#remaining-qualification) with the same `runtime_id`. Capture imports, linkage, runtime startup and an explicit SIGTERM shutdown check. Correlate all results to that config digest. Review provenance and the original CVEs individually even if the raw severity counts are zero.

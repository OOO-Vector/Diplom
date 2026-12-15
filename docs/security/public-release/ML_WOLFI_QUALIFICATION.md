# Wolfi ML image qualification

**Decision: NOT QUALIFIED for production.** The project owner reported a successful isolated Linux amd64 run with 0 Critical and 0 High. Independent inspection of the original host artifacts, CI qualification and source-level CVE review are still required. The Public Release Gate remains **NO-GO**.

## Linux host results, as supplied by the project owner

| Check | Reported result |
| --- | --- |
| Source revision | `c47a98d485ba9d448fcc80d919eb2010167d51a6` |
| Runtime image | `teamai-ml-wolfi:runtime-nli-final`, config digest `sha256:5376134ef747167792e5934ffa5f2c23beca8fd133c26dcacdf9abab71888e4d` |
| Base and architecture | Pinned Wolfi amd64 manifest `sha256:82b9256bd68ff9fe705d55c60f4775679cf25b3f901c11f4429d5d26bad301e4` |
| Image size | 990,370,944 bytes, 39.6% smaller than the 1,639,345,652-byte Trixie reference |
| Offline runtime | Reported PASS for `/health`, `/ready`, hardened `/predict` and all seven NLI files. No OOM was reported. |
| Controls | Reported PASS for read-only root filesystem, isolated network and writable `/tmp`. UID/GID `10001:10001`, network `none`, all capabilities dropped and no-new-privileges enabled. |
| Parity | Reported PASS, class `conflict` in all three fixtures. Float32 ULP differences were 1 for contradiction, 0 for matching text and 0 for Unicode. |
| Model identity | `2cf3734af56d1ce76156`, ONNX SHA-256 `ccb67bb7ed841df77e7021059a349fbb8fe373fca2f1c70b3ae403eaee7be59d`, bundle SHA-256 `94b0c1ae6b4d3105c496b8911156b5193ba39b367f3e20d85cd84059ce68a16a`, `text-embedding-3-small`, 1536 dimensions. |
| Trivy 0.74.0 | Reported 0 Critical, 0 High, 0 Medium, 0 Low and 0 Unknown across 36 OS and 67 Python packages. Owner reports the Trivy image ID matched the inspected image ID. |
| SBOM | Reported CycloneDX 1.7 with 104 components and a passing structure check. Checksum unavailable in the workspace. |

The Linux originals are reported under `~/wolfi-evidence/final/` and `~/wolfi-evidence/hardening/`. The Windows worktree could not access `trivy.json`, `wolfi-sbom.cdx.json`, `image-inspect.json`, `container-inspect.json`, `container.log`, the hardening artifacts or their `SHA256SUMS`. The table records the supplied measurement summary. The full Wolfi ML suite and coverage, graceful shutdown, actual native linkage and original build provenance were not established by that summary.

## CI and release integration

The [Wolfi qualification workflow](../../../.github/workflows/ml-wolfi-qualification.yml) builds test and runtime targets on Linux amd64, compares the hardened runtime with the checksum-pinned [historical Trixie probe](evidence/wolfi/trixie-reference-runtime.json), and retains the exact-image scan, SBOM, package inventory, build metadata and checksums. Run statuses are available in [PR #105](https://github.com/OOO-Vector/Diplom/pull/105/checks).

The historical probe is copied byte-for-byte from the Trixie candidate artifact and has SHA-256 `84b71e9802bf921f2dd2e447c8c2bd5ec36bacc41a413022185f0cd876b3e1f6`. The current worktree passed eight verifier unit tests, Bash syntax and actionlint. Compose rendered with test values and confirmed the expected image selection and inherited mount. The latest full ML Quality success before this change belongs to the original Trixie workflow on `c47a98d`. [ML Quality run](https://github.com/OOO-Vector/Diplom/actions/runs/49452276167).

Base Compose selects `ml/Dockerfile` and mounts `ML_NLI_CACHE` at `/cache/huggingface`. The production overlay uses the reviewed `ML_RELEASE_IMAGE` and retains that inherited mount. The bind mount would hide Wolfi's embedded snapshot even with an empty host directory. The dedicated workflow uses the embedded cache without a bind mount. Any separately approved Wolfi Compose rollout needs an explicit overlay that resets `ml-inference.volumes` with `!reset []` and a check of the rendered service and offline readiness. The current Compose files remain unchanged.

## Historical baseline and open CVE evidence

The qualified Trixie config digest is `sha256:97668c3e803acc6027f3c7b696ecac607026e044d756c70dcac6405ac2e0325a`. Archived results record 24 ML cases passed at 81.54% coverage and Trivy 0.74.0 counts of **0 Critical, 43 High, 60 Medium, 69 Low and 14 Unknown**. The baseline and native Trixie images agreed at **0 float32 ULP** on all three fixtures with exact identity `2cf3734af56d1ce76156`, threshold `0.36858537793159485` and class `conflict`. Scores were `0.9922280311584473` for contradiction, `0.49494731426239014` for matching text and `0.9925885200500488` for Unicode contradiction. [Trixie raw scan, SBOM and inventory](https://github.com/OOO-Vector/Diplom/actions/runs/49388287467/artifacts/16810025466) · [Archived prediction and ABI results](https://github.com/OOO-Vector/Diplom/actions/runs/49388287467/artifacts/16810015584).

The [43-row CVE/package matrix](evidence/ml-cve-elimination-matrix.csv) links vendor statuses and upstream patches. Prior Wolfi APK inspection established that the ncurses package contains `infocmp` and that the sqlite-libs and libuuid payloads contain the corresponding shared libraries. A complete image inventory and authenticated source verification are still required. Wolfi secdb did not list these CVEs in the previous comparison. An empty raw scanner result is insufficient to close these items. All eleven require final-image package or source evidence.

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

## Reproduction

Run `bash ml/verification/wolfi/qualify.sh /absolute/path/to/wolfi-evidence` from the repository root on a working Linux amd64 Docker host. Preserve the resulting evidence and keep the locally built images private. The workflow retains an independent run log and artefacts for the reviewed revision.

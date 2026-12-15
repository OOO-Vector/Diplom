# ML runtime CVE elimination

Assessment dated 2026-12-14. The working branch `fix/ml-cve-remediation` starts at `239e02564cb112932111a62efe3f87ce3099d01b`. **Qualification is incomplete. Public Release Gate remains NO-GO.**

## Baseline and package inventory

The qualified Trixie comparison image has config digest `sha256:97668c3e803acc6027f3c7b696ecac607026e044d756c70dcac6405ac2e0325a` and size 1,639,345,652 bytes, about 1.64 GB. Trivy 0.74.0 reported **0 Critical, 43 High, 60 Medium, 69 Low and 14 Unknown**. The [43-row CVE/package matrix](evidence/ml-cve-elimination-matrix.csv) preserves the raw package records and joins them to the Debian tracker, available Sid binary versions and index hashes, Ubuntu Resolute package indexes and advisories, upstream patch or advisory references, and compatibility checks. The upstream patch evidence for the original Trixie builds is recorded in the [Trixie remediation report](ML_TRIXIE_REMEDIATION.md). [Raw Trivy JSON, SBOM, native provenance and package inventory](https://github.com/OOO-Vector/Diplom/actions/runs/49388287467/artifacts/16810025466).

| CVE | High records | Installed Trixie source or binary version | First fixed Debian unstable source | Ubuntu 26.04 | Trixie evidence |
| --- | ---: | --- | --- | --- | --- |
| CVE-2025-69720 | 4 | ncurses `6.5+20250216-2` | `6.6+20251231-1` | Not affected | `infocmp` absent. Library packages remain. |
| CVE-2026-16742 | 2 | systemd `257.13-1~deb13u1` | `261.2-1` | Fixed in `259.5-0ubuntu3.4` | Home-management binaries and services absent. Libraries remain. |
| CVE-2026-9538 | 1 | perl-base `5.40.1-6+deb13u1` | `5.42.3-1` | Fixed in `5.40.1-7ubuntu0.5` | `Archive/Tar.pm` absent. perl-base remains. |
| CVE-2026-76642 | 8 | util-linux `2.42.4-1~teamai13+1` | `2.42.3-1` | Fixed in `2.41.3-3ubuntu2.4` | Patched upstream source used in native build. |
| CVE-2026-78408 | 8 | util-linux `2.42.4-1~teamai13+1` | `2.42.4-1` | Fixed in `2.41.3-3ubuntu2.4` | Patched upstream source used and `nsenter` absent. |
| CVE-2026-78409 | 8 | util-linux `2.42.4-1~teamai13+1` | `2.42.3-1` | Not affected | Patched upstream source used in native build. |
| CVE-2026-78410 | 8 | util-linux `2.42.4-1~teamai13+1` | `2.42.3-1` | Ignored, changes too intrusive | Patched upstream source used in native build. |
| CVE-2026-119373 | 1 | libsqlite3-0 `3.55.0-1~teamai13+1` | `3.54.1-1` | Fixed in `3.46.1-9ubuntu0.5` | Patched upstream source. CPython linked to native SQLite. |
| CVE-2026-119374 | 1 | libsqlite3-0 `3.55.0-1~teamai13+1` | `3.54.1-1` | Fixed in `3.46.1-9ubuntu0.5` | Patched upstream source. CPython linked to native SQLite. |
| CVE-2026-119379 | 1 | libsqlite3-0 `3.55.0-1~teamai13+1` | `3.54.1-1` | Fixed in `3.46.1-9ubuntu0.5` | Patched upstream source. CPython linked to native SQLite. |
| CVE-2026-54369 | 1 | libacl1 `2.4.0-1~teamai13+1` | `2.4.0-1` | Ignored, backport too intrusive | Patched upstream source used in native build. |

Use the CSV for individual binary version strings, including epoch differences. The Debian tracker leaves the Trixie fixed version unset for all 11 records. Trivy consequently continues to report native patched builds under the Trixie advisories. The original scan remains intact. [Debian Security Tracker data](https://security-tracker.debian.org/tracker/data/json).

## Runtime alternatives

1. **Debian Sid.** The current amd64 binary index contains all 17 original package names and the fixed versions from each affected source. The snapshot contains util-linux `2.42.4-1`, SQLite `3.55.0-1`, ACL `2.4.0-1`, ncurses `6.6+20260608-2`, systemd `263~rc3-1`, and Perl `5.44.0-3`. Sid has removed Python 3.13 from the active archive and lacks the stable security-team support model. The successful archived-interpreter Forky experiment also surfaced a scanner coverage disparity. A Sid recipe was deferred. Building CPython from source would add an update lifecycle while leaving those support and qualification issues. [Sid package index](https://deb.debian.org/debian/dists/sid/main/binary-amd64/Packages.xz), [Debian Python 3.13 removal](https://bugs.debian.org/cgi-bin/bugreport.cgi?bug=1147716), [Debian unstable support](https://www.debian.org/releases/sid/), [Forky runtime experiment](https://github.com/OOO-Vector/Diplom/blob/3b4bfeb/docs/security/public-release/ML_RUNTIME_REMEDIATION_EXPERIMENT.md).
2. **Ubuntu 26.04 LTS.** Resolute supplies binary updates for the confirmed SQLite, selected util-linux, systemd and Perl issues. Canonical marks the ACL fix and one util-linux fix as too intrusive to backport. The queried main and universe indexes for the release, updates and security pockets supply no Python 3.13 interpreter or venv. An Ubuntu recipe was deferred because it would require maintaining CPython and native security backports before an acceptance build. [Ubuntu ACL advisory](https://ubuntu.com/security/CVE-2026-54369), [Ubuntu util-linux advisory](https://ubuntu.com/security/CVE-2026-78410), [SQLite USN-9259-1](https://ubuntu.com/security/notices/USN-9259-1).
3. **Wolfi trial.** The separate [candidate recipe](../../../ml/Dockerfile.wolfi-candidate) uses the linux/amd64 vendor base manifest at `sha256:82b9256bd68ff9fe705d55c60f4775679cf25b3f901c11f4429d5d26bad301e4`, checked against the registry response bytes. Its base image config digest is `sha256:c756c57129a060c6b78fbc31b1a2b1e5a019e7db817c2aefe0e48772534610e4`. The current Wolfi index offers glibc, Python `3.13.18_git20261208-r0`, sqlite-libs `3.55.0-r0`, libuuid `2.42.4-r4`, and ncurses `6.6.20261212-r0`. These are index versions. The final image package list and ABI remain to be verified. No entry for the 11 CVE IDs was found in the downloaded Wolfi secdb. Verify each affected package actually installed against authenticated source before accepting a clean scan. In particular, Wolfi ncurses provides `infocmp`, so obtain source-level proof for CVE-2025-69720. Check for systemd and Perl in the resolved package inventory and artifact inventory. The recipe is an experiment and the existing Dockerfile remains the baseline. [Wolfi documentation](https://www.chainguard.dev/docs/open-source/wolfi), [Wolfi package index](https://packages.wolfi.dev/os/x86_64/APKINDEX.tar.gz), [Wolfi secdb](https://packages.wolfi.dev/os/security.json), [Trivy OS coverage](https://trivy.dev/docs/latest/guide/coverage/os/).

## Verification completed

- Downloaded and opened the official x86_64 APK payloads for Python, ncurses, SQLite and libuuid. Python includes `venv`, `ensurepip` and the compiled `_sqlite3` extension. ncurses includes `/usr/bin/infocmp`. The library payloads contain the expected SQLite and UUID SONAME paths. This establishes package availability and file presence. Final-image linkage, independent signature verification of the downloaded payloads and fix-level source provenance remain pending.
- SHA-256 verified all 12 manifest-listed model and preprocessing files and the bundle manifest. Model identity is `2cf3734af56d1ce76156`. ONNX SHA-256 is `ccb67bb7ed841df77e7021059a349fbb8fe373fca2f1c70b3ae403eaee7be59d`. Config SHA-256 is `8df5b98b6eeb3bae7c047d20512505b3eec430d334bf06e7b4197a8e467ffa4b`. Bundle manifest SHA-256 is `94b0c1ae6b4d3105c496b8911156b5193ba39b367f3e20d85cd84059ce68a16a`.
- Local comparison of archived baseline and native Trixie results reproduced exact identity and classification and zero float32 ULP deviation for all three fixtures. The earlier workflow executed 24 ML tests at 81.54% coverage, pip check, ELF and linkage checks, and offline inference against the two Trixie images. Those results are historical with respect to the Wolfi recipe. [Trixie CI](https://github.com/OOO-Vector/Diplom/actions/runs/49388287467), [archived ABI and prediction results](https://github.com/OOO-Vector/Diplom/actions/runs/49388287467/artifacts/16810015584).
- Local Python verification ran three filesystem probe tests and four cross-OS parity comparator tests.
- The initial Windows preflight was blocked by Docker Engine. The owner subsequently ran an isolated Linux amd64 Wolfi build. The transferred raw Trivy report now verifies 0 Critical / 0 High for that image, and its service log confirms one offline prediction within 1 float32 ULP of Trixie. See the [Wolfi qualification report](ML_WOLFI_QUALIFICATION.md) for the image identity, original files and open source-level checks. The archived Trixie evidence supplies the raw scan for the original 43 rows.

| Control prediction | Both Trixie scores | Both classifications | Float32 ULP difference |
| --- | ---: | --- | ---: |
| Contradiction | 0.9922280311584473 | conflict | 0 |
| Matching text | 0.49494731426239014 | conflict | 0 |
| Unicode contradiction | 0.9925885200500488 | conflict | 0 |

The decision threshold is 0.36858537793159485. The matching-text fixture uses identical decision text and fixed synthetic vectors. The score exceeds the frozen threshold in both Trixie images. Treat this as a model-quality observation on that input. Estimating the identical-text false-positive rate requires labelled held-out pairs with runtime-compatible embeddings. The fixture, threshold and model semantics are unchanged.

## Remaining qualification

Run on a Linux amd64 Docker host with capacity for both images and their evidence. Keep the downloaded pinned NLI snapshot and exact historical `runtime.json` as read-only inputs. Use separate builds of `test` and `runtime` from `ml/Dockerfile.wolfi-candidate`. Run the test target with the OpenAPI contract mounted at `$ML_OPENAPI_PATH` and check for at least 24 tests passing and coverage of at least 70%. Retain the runtime build log containing `pip check`. Record the resolved APK inventory including package origins, the base and candidate manifests, the candidate config digest, size, source tree and BuildKit metadata. Use a local OCI export with provenance enabled and retain the attestations. No registry push is needed.

Start the runtime by config digest with `--network none --user 10001:10001 --read-only --cap-drop ALL --security-opt no-new-privileges:true`, a bounded /tmp tmpfs and the embedded model and NLI snapshot. Do not mount over those directories when qualifying Wolfi. Then run the existing endpoint and fixture probe on that exact container and compare it with the archived native Trixie result.

```bash
docker exec -i "$container_id" python - "$candidate_config_digest" --wolfi-inventory \
  < ml/verification/trixie-remediation/probe.py > candidate-runtime.json
python ml/verification/trixie-remediation/compare.py --cross-os-parity \
  native-trixie-runtime.json candidate-runtime.json
```

The Wolfi mode records binaries and installed package ownership. Compare Linux library paths and verify the loaded SQLite, C/C++ and OpenMP SONAMEs independently using the loader and the process maps. The cross-OS comparator requires CPython 3.13, exact model class, identity, threshold, dependency versions and route contract, and at most one float32 ULP deviation in each fixture. The existing Trixie comparator retains its exact Python version and loaded-path checks.

Scan a local archive of this same runtime by digest using Trivy 0.74.0 and an empty cache. Record database metadata, raw JSON with the full package list, and a CycloneDX SBOM. Review the recognized OS and dependency targets and compare all 43 original findings against the actual installed package set and verified vendor source. A valid acceptance result requires **0 Critical / 0 High** in the raw scan and corroborating package or source evidence. No VEX, ignore rules, scanner exclusions or Release Gate changes apply to this trial.

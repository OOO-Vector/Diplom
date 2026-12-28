# Security candidate remediation — 2026-12-13

## Scope and baseline

The baseline source revision is `4ec83beebd4378d50f20498fd2373c028d0152ef`. Trivy reported 2 High frontend and 43 High ML package records. Backend and Alpine PostgreSQL had zero Critical or High records. The before/after comparison uses the unfiltered Trivy inventories. [Baseline scan](https://github.com/OOO-Vector/Diplom/actions/runs/49051388820/artifacts/16650360283).

## Stable Caddy dependency update

The follow-up builds the native Caddy CLI from stable release `v2.11.9`, commit [`0d98caea58f794f88e709b1bef2880996a471bca`](https://github.com/caddyserver/caddy/commit/0d98caea58f794f88e709b1bef2880996a471bca). It checks the tag's source archive and `go.mod` sums against the pinned values and the Go checksum database. The stable module supplies the Caddy source and all standard modules. The build uses a separate Go module for normal version selection and compiles with `-mod=readonly`. The final image build validates the existing Caddyfile with its own Caddy binary and networking disabled.

| Module | Selected version | Reason |
| --- | --- | --- |
| `github.com/caddyserver/caddy/v2` | `v2.11.9` | Stable Caddy code and standard modules. |
| `github.com/smallstep/certificates` | `v0.30.3-0.20261105213751-6d5a251fbe01` | Exact dependency revision from Caddy PR #8368 that migrates the Smallstep code to go-jose/v4. |
| `go.step.sm/crypto` | `v0.92.0` | Selected through the updated Smallstep dependency. |
| `github.com/go-jose/go-jose/v4` | `v4.1.9` | Verified in the binary. The binary check rejects go-jose/v3. |
| `github.com/klauspost/compress` | `v1.20.3` | Upstream security update for `CVE-2026-116591`. |
| `golang.org/x/net` | `v0.62.0` | Retains the existing security floor from the previous candidate. |

The only explicit dependency changes are Smallstep, compress and the existing x/net security pin. `smallstep/certificates v0.30.2` directly used go-jose/v3. The selected Smallstep revision updates both those imports and the crypto dependency. Go selects the required transitive dependencies from verified versioned manifests. The Dockerfile checks the generated `go.mod` and `go.sum` SHA-256 digests after the build to detect graph drift. The stable Caddy manifest still lists go-jose/v3, which appears in `go list -m all`. The complete binary build info omits it. The build guard checks all six linked versions above and rejects module replacements. The Caddyfile, frontend build and assets, proxy configuration and headers retain their previous definitions. [Upstream Caddy dependency change](https://github.com/caddyserver/caddy/pull/8368), [Smallstep migration](https://github.com/smallstep/certificates/pull/2848).

### Stable Caddy candidate verification

Source revision `a69fc6f8c865f263567407f8731aea6e40564407` passed the Go checksum checks, `go mod verify`, reproducible manifest checks, linux/amd64 binary build, CLI version assertion and `caddy validate` with the production Caddyfile. The [complete Go evidence](evidence/caddy-stable-build-info.txt) preserves the 596 selected modules, 159 linked dependencies, and verified manifest hashes from the successful build. Local `npm ci`, `npm audit`, ESLint, TypeScript and the production frontend build passed. Vitest passed **60** tests at **72.59%** line coverage. Standalone Playwright passed **6** cases with **16** conditional skips. [Frontend quality](https://github.com/OOO-Vector/Diplom/actions/runs/49141084177).

The isolated CI Compose verification passed with the updated Caddy binary. Its HTTPS smoke verified the local CA, frontend and GitHub callback routes, CSP, HSTS, registration and login, authenticated reverse-proxy calls and SSE, the signed webhook route, and the verification file after edge recreation. Local Docker became read-only after the host disk filled, so the final container and HTTPS tests ran in CI. [Production container verification](https://github.com/OOO-Vector/Diplom/actions/runs/49141084241).

Trivy 0.74.0 used the vulnerability DB updated at `2026-12-13T13:00:50Z` on four verified archives. The frontend config digest was `sha256:e5259d2de5f72c132f727837a5f9f9fd40188c68afe94d5ce2e13ccec030c910`. Both original Caddy High findings, `CVE-2026-116587` and `CVE-2026-116591`, remain absent from the scanned image. The run used `publish=false`, and the publication steps were skipped. [Stable candidate workflow](https://github.com/OOO-Vector/Diplom/actions/runs/49141076485), [raw reports and archive metadata](https://github.com/OOO-Vector/Diplom/actions/runs/49141076485/artifacts/16687518938).

| Candidate | Critical | High | Medium | Low | Unknown |
| --- | ---: | ---: | ---: | ---: | ---: |
| Backend | 0 | 0 | 152 | 12 | 6 |
| Frontend | 0 | 0 | 2 | 0 | 8 |
| PostgreSQL Alpine | 0 | 0 | 0 | 0 | 6 |
| ML inference | 0 | 43 | 58 | 69 | 16 |

The strict public gate validated the raw reports and returned **NO-GO** (`deployment_authorized=false`, exit code `1`) due to the 43 ML High package records. The existing OpenVEX document retains its scope and original image config digest.

## Historical Caddy build

The build resolves upstream [`31f9f0cb99491fdd1a27f82793b78d216c5b2a76`](https://github.com/caddyserver/caddy/commit/31f9f0cb99491fdd1a27f82793b78d216c5b2a76) to `v2.11.8-0.20261106223313-31f9f0cb9949`. Go verifies the module archive and `go.mod` against pinned sums and the public checksum database. The build verifies the downloaded dependency graph and compiles with `-mod=readonly`. A binary inspection checks the exact Caddy version, excludes `go-jose/v3`, and requires `go-jose/v4` `v4.1.9` and `klauspost/compress` `v1.20.3`. The upstream graph retains `golang.org/x/net` `v0.62.0`. The `caddy version` command reports the pinned pseudo-version through Caddy's upstream `CustomVersion` linker setting.

The requested commit is on a different line of Caddy development from the prior `v2.11.9` tag. The new binary is identified by its verified commit and module checksum. The final image uses the existing Alpine runtime, Caddyfile, production asset build, proxy rules, CSP and HTTPS settings. [Caddy upstream dependency update](https://github.com/caddyserver/caddy/pull/8368), [upstream comparison](https://github.com/caddyserver/caddy/compare/v2.11.9...31f9f0cb99491fdd1a27f82793b78d216c5b2a76).

## Debian Trixie runtime assessment

The installed versions below are from the baseline Trivy inventory and Debian inspection. `apt-cache rdepends --installed`, `apt-cache policy` and `apt-get -s purge` were run in a disposable container, using the Trixie repositories. The Debian tracker listed all 11 advisories as open for Trixie and supplied no Trixie fixed version on December 13. Fixes tracked in Sid do not qualify as compatible updates for this image. [Debian tracker data](https://security-tracker.debian.org/tracker/data/json).

| Source and exact installed packages | APT dependency and file evidence |
| --- | --- |
| `util-linux` — `bsdutils` `1:2.41.5-0+deb13u1`; `libblkid1`, `liblastlog2-2`, `libmount1`, `libsmartcols1`, `libuuid1`, `util-linux` `2.41.5-0+deb13u1`; `login` `1:4.16.0-2+really2.41.5-0+deb13u1` | APT marked removal of `bsdutils`, `login` and `util-linux` as essential removal and rejected removal of the shared libraries. `util-linux` depends on the libraries, and `libmount1` depends on `libblkid1`. `mount` and `umount` were already absent. `util-linux` owned `/usr/bin/nsenter` and still provides `/usr/bin/findmnt`. |
| `sqlite3` — `libsqlite3-0` `3.46.1-7+deb13u2` | `liblastlog2-2` requires the library, and CPython `_sqlite3` links it. APT rejected removal. The CLI `sqlite3` was absent. The Python `sqlite3` import and an in-memory query passed after the change. |
| `ncurses` — `libncursesw6`, `libtinfo6`, `ncurses-base`, `ncurses-bin` `6.5+20250216-2` | `ncurses-bin` owned `/usr/bin/infocmp`. APT marked `ncurses-base` and `ncurses-bin` essential, and rejected removal of `libtinfo6` because it is required by Bash and other packages. Removing `libncursesw6` was possible in the APT simulation because CPython was installed outside dpkg. `ldd` showed `_curses` and `_curses_panel` require the native libraries, so removal would break supported Python imports. |
| `systemd` — `libsystemd0`, `libudev1` `257.13-1~deb13u1` | `apt`/`libapt-pkg7.0`, `util-linux`, and other essential tools require the libraries. APT rejected removal. The final runtime has neither `systemd-homed` nor `homectl`. Its PID 1 is Uvicorn. |
| `acl` — `libacl1` `2.3.2-2+b1` | APT rejected removal due to `passwd`, `tar`, `sed` and `coreutils`; the `getfacl` and `setfacl` CLIs were absent. `libacl` was not mapped by the serving process after real inference. The library remains in the image. |
| `perl` — `perl-base` `5.40.1-6+deb13u1` | The essential Perl interpreter is present. `perl-modules-5.40` and `Archive::Tar` are absent. An inventory search found no `Tar.pm` and `perl -MArchive::Tar -e 1` failed to load that module. |

The runtime stage uses `dpkg-divert` to remove only `/usr/bin/infocmp` and `/usr/bin/nsenter` from the final filesystem. It keeps both Debian packages and their metadata. The test and dependency build stages still use the standard base. The existing conditional `mount` purge remains in effect. This removes two affected programs from the runtime, with zero Debian package removals in this change.

| Advisory | Reachability in the reviewed runtime | Disposition |
| --- | --- | --- |
| [CVE-2025-69720](https://security-tracker.debian.org/tracker/CVE-2025-69720) | The affected parser belongs to the `infocmp` program. The program and diverted copy are absent from the final filesystem. The Python curses import still succeeds. | Not affected in this runtime. Package records remain. |
| [CVE-2026-78408](https://security-tracker.debian.org/tracker/CVE-2026-78408) | The affected option is implemented by `nsenter`, whose binary and diverted copy are absent from the final filesystem. | Not affected in this runtime. Package records remain. |
| [CVE-2026-16742](https://security-tracker.debian.org/tracker/CVE-2026-16742) | The affected `systemd-homed` daemon and CLI are absent. The image ships shared libraries required by essential packages. | Not affected in this runtime. Package records remain. |
| [CVE-2026-9538](https://security-tracker.debian.org/tracker/CVE-2026-9538) | The affected Perl archive module is absent. The inference API accepts bounded JSON and does not ingest tar archives. | Not affected in this runtime. Package records remain. |
| [CVE-2026-76642](https://security-tracker.debian.org/tracker/CVE-2026-76642) | Post-mount hooks such as `X-mount.idmap` and `X-mount.owner` can run after a mount helper fails. The service does not initiate local mounts. `libmount1` remains installed. | Unresolved in the package inventory. No VEX exemption. |
| [CVE-2026-78409](https://security-tracker.debian.org/tracker/CVE-2026-78409) | The `X-mount.subdir` path requires an authorized mount configuration and a controllable directory that escapes the mounted tree. The service provides no mount configuration or action. | Unresolved in the package inventory. No VEX exemption. |
| [CVE-2026-78410](https://security-tracker.debian.org/tracker/CVE-2026-78410) | Restricted bind mounting can race a user-controlled source path in `fstab`. The affected `mount` program is absent, the service drops all capabilities, and the reviewed configuration provides no user-controlled `fstab` mount. | Unresolved in the package inventory. No VEX exemption. |
| [CVE-2026-119373](https://security-tracker.debian.org/tracker/CVE-2026-119373) | Requires a `detail=none` FTS5 table populated with negative rowids and a prefix `MATCH` query. The serving path accepts no SQL or database file. | Unresolved in the package inventory. No VEX exemption. |
| [CVE-2026-119374](https://security-tracker.debian.org/tracker/CVE-2026-119374) | Requires a crafted FTS5 index and a delete with secure-delete enabled. `/predict` accepts model identity, text and numeric vectors, with no route for this input. | Unresolved in the package inventory. No VEX exemption. |
| [CVE-2026-119379](https://security-tracker.debian.org/tracker/CVE-2026-119379) | Requires a crafted SQLite changeset and `sqlite3changeset_apply()`. The service accepts no changeset. SQLite was unmapped in the serving process after the smoke request, and the native library remains accessible to Python. | Unresolved in the package inventory. No VEX exemption. |
| [CVE-2026-54369](https://security-tracker.debian.org/tracker/CVE-2026-54369) | Exploitation requires a privileged ACL caller processing an attacker-influenced path. The endpoint accepts no file paths, and the worker is unprivileged with a read-only root and model cache. The library remains installed. | Unresolved in the package inventory. No VEX exemption. |

The VEX conclusions apply to the exact final runtime filesystem under the declared container configuration. They do not cover the build stage, parent image layers, containers that add files at runtime, or a future candidate. The original, unfiltered scan remains the security policy input.

## Historical local verification of the initial candidate

| Check | Result |
| --- | --- |
| Frontend | `npm ci`, production build including TypeScript, and ESLint passed. Vitest passed **60** tests at **72.59%** line coverage (1,995/2,748). Playwright passed **6** cases with **16** server/live-only cases skipped by the standalone configuration. |
| Caddy | Module archive and dependency verification, binary compilation, version output and build-info assertions passed. `caddy validate` accepted the production Caddyfile. A loopback smoke test validated hostname and local CA trust, served the production frontend over HTTPS with HTTP 200, and returned the expected CSP and HSTS headers. |
| ML dependencies | `pip check` passed before the runtime removed pip. Under UID 10001, Python 3.13.18, PyTorch 2.14.1+cpu, ONNX Runtime 1.32.0, Transformers 5.23.0, NumPy, curses and SQLite all imported successfully. |
| ML regressions | **24** passed with **81.54%** coverage against the existing 70% gate. |
| ML offline HTTP inference | Real pinned NLI and frozen EXP-15 answered `/health`, `/ready`, and `/predict` with HTTP 200 on loopback with `--network none`, read-only root/cache, UID 10001, `CapEff=0` and `NoNewPrivs=1`. Readiness matched model version `2cf3734af56d1ce76156`, ONNX SHA-256 `ccb67bb7ed841df77e7021059a349fbb8fe373fca2f1c70b3ae403eaee7be59d`, and bundle SHA-256 `94b0c1ae6b4d3105c496b8911156b5193ba39b367f3e20d85cd84059ce68a16a`. Synthetic vectors gave `conflict`, score `0.9922280311584473`, threshold `0.36858537793159485`. Hugging Face reported a non-blocking cache metadata permission warning on the Windows bind mount, and ONNX Runtime used an in-memory telemetry ID. |
| Release tooling | All **12** assessment tests passed. `actionlint` accepted the scan-only branch condition. The publication steps still require `develop` or `main` and an explicit publish request. |

Trivy 0.74.0 independently scanned the local final Caddy archive (`sha256:ad9fa7ff9db2a78d09b13b7dce94f146699984f191c1fda952ca3b697aab5a62`, config) and ML archive (`sha256:66a594a8157cfe4d12d54a6904263541fba6a41a70031b254704e50bb002597d`, config). Their severity counts matched the CI results below.

## Initial CI candidate and disposition

The scan-only workflow completed on source revision `3b6a6ee4208753e47a528a063d9d4d978b66f05d` with `publish=false`. It ran backend quality and OpenAPI checks against the Alpine PostgreSQL candidate, built all four archives, and revalidated their identity and package inventory. Both publication steps were skipped. Trivy 0.74.0 used the vulnerability DB updated at `2026-12-13T13:00:50Z` and Java DB updated at `2026-12-13T00:59:35Z`. The per-image raw reports contain package versions, installed package identifiers, reported fixes and targets. [Scan run](https://github.com/OOO-Vector/Diplom/actions/runs/49135088334), [exact scan artifact](https://github.com/OOO-Vector/Diplom/actions/runs/49135088334/artifacts/16685716397).

All seven PR workflows passed on the same source revision. [Backend quality](https://github.com/OOO-Vector/Diplom/actions/runs/49135123931), [frontend quality](https://github.com/OOO-Vector/Diplom/actions/runs/49135123927), [ML quality](https://github.com/OOO-Vector/Diplom/actions/runs/49135123946), [production container verification](https://github.com/OOO-Vector/Diplom/actions/runs/49135123919), [observability configuration](https://github.com/OOO-Vector/Diplom/actions/runs/49135123910), [dependency scan](https://github.com/OOO-Vector/Diplom/actions/runs/49135123913), [secret scan](https://github.com/OOO-Vector/Diplom/actions/runs/49135124013).

| Candidate | Config digest (SHA-256) | Baseline Critical / High | Critical | High | Medium | Low | Unknown | Image size (bytes) |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Backend | `d7ecc77b5e3f79f928d1c98aa4452df9ba66f024cce2bfb9119dec4d9ad9ff9a` | 0 / 0 | 0 | 0 | 152 | 12 | 6 | 451,532,032 |
| Frontend | `bb093dd21b2244f8a39603f4c184e44548055a8adf6ad1cc6be520fffa1fc107` | 0 / 2 | 0 | 0 | 2 | 0 | 8 | 157,397,339 |
| PostgreSQL Alpine | `e90b5bffce818abfa433dbf2abaf67b4d3ffa3716a54fbc0a4b605fca036918c` | 0 / 0 | 0 | 0 | 0 | 0 | 6 | 306,847,154 |
| ML inference | `bbecd9599be12acdb87f7b36366601f9d5dc6244743273f8efe9490ea01722d9` | 0 / 43 | 0 | 43 | 58 | 69 | 16 | 1,630,445,579 |
| **Total package records** | | **0 / 45** | **0** | **43** | **212** | **81** | **36** | |

Image sizes are `docker image inspect .Size` from the CI runner. High findings fell from **13 to 11 unique CVEs**. The two fixed Caddy findings were `CVE-2026-116587` (`go-jose/v3`) and `CVE-2026-116591` (`klauspost/compress`). The frontend also lost four Medium records. The remaining 43 ML High records cover the 11 Debian CVEs above. Trivy reported no fixed version for any remaining High row.

The [OpenVEX assessment](evidence/candidate-remediation.openvex.json) passed validation against the [OpenVEX JSON Schema](https://github.com/openvex/spec/blob/main/openvex_json_schema.json). Four advisories, corresponding to 15 High package records, are `not_affected` for the specified ML config digest and final filesystem. Seven advisories and 28 records remain unresolved in the assessment. The VEX document was not supplied to Trivy or the gate. The strict public assessment retained all 43 High records and returned **NO-GO** (`deployment_authorized=false`, exit code `1`) after validating the exact downloaded artifact.

For a fresh four-image comparison, dispatch the [candidate workflow](https://github.com/OOO-Vector/Diplom/actions/workflows/release-images.yml) with `publish=false`. Download its `candidate-evidence-*` artifact and run `python deployment/check-release-scans.py EVIDENCE_DIRECTORY --purpose public` against the original reports. Keep the VEX assessment separate from the checker input.

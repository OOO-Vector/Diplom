# ML native Trixie remediation — 2026-12-14

## Refreshed baseline

The upstream base was `develop` at `3c8d5af7754767e0e587d88c5e19efd17500f5d4`. The baseline verification built its unmodified `ml/Dockerfile` on the pinned Python 3.13 Debian Trixie image. Signed Trixie Security and Trixie Backports indexes were refreshed on December 13. The baseline image installed `util-linux` and `libmount1` `2.41.5-0+deb13u1`, `libsqlite3-0` `3.46.1-7+deb13u2`, and `libacl1` `2.3.2-2+b1`. Trivy 0.74.0 reported 43 High records across 11 CVEs, with zero Critical, 58 Medium, 69 Low and 16 Unknown. The build, refresh and raw inventory are in the baseline artifacts. [Original refreshed scan](https://github.com/OOO-Vector/Diplom/actions/runs/49167304443/artifacts/16698168086), [completed baseline with APT inventory](https://github.com/OOO-Vector/Diplom/actions/runs/49167751507/artifacts/16698548740).

The Debian Security Tracker marks the seven target CVEs open for the installed Trixie sources. Debian's first fixed revisions for the target groups are util-linux `2.42.3-1`, SQLite `3.54.1-1`, and ACL `2.4.0-1`. APT marked removal of `bsdutils`, `login` and `util-linux` as essential removal and rejected removal of the shared libraries. `libacl1` is required by core utilities, `passwd`, `sed` and `tar`. `libsqlite3-0` is required by `liblastlog2-2` and CPython's `_sqlite3` extension. The upgrade keeps those clients and libraries installed. The baseline evidence includes the simulated removals, package ownership, SUID/SGID inventory and serving process mappings. [Debian Security Tracker](https://security-tracker.debian.org/tracker/).

The seven targets account for 28 of the 43 High records. Each util-linux target maps to eight installed binaries from the same Debian source. Each SQLite and ACL target maps to one installed library package. APT found no newer Trixie or Trixie Security binary for the three affected source packages. [Matched baseline package and Trivy evidence](https://github.com/OOO-Vector/Diplom/actions/runs/49172088546/artifacts/16699904834).

## Source build approach

The candidate builds the official Debian source packages `util-linux 2.42.4-1`, `sqlite3 3.55.0-1`, and `acl 2.4.0-1` against Trixie. It verifies the SHA-256 of every descriptor and archive against the checked-in lock and Debian's signed source index from the December 13 snapshot (`20261213T090000Z`). The builder enables the snapshot as `deb-src` for this verification and resolves binary dependencies from Trixie and Trixie Backports. The build retains `.buildinfo`, package checksums and APT's install plan. The `~teamai13+1` suffix identifies a local rebuild. The final image uses Trixie binary repositories. The build first simulates and applies the runtime's existing `mount` purge because that package requires the old libmount. The subsequent APT simulation and installation reject all further removals. The source inputs are immutable. Trixie build and security dependencies are resolved at build time and recorded for review. [Source lock](../../../ml/security/trixie-native/sources.lock), [native build recipe](../../../ml/security/trixie-native/build-packages.sh).

- **util-linux.** Review of a selective backport considered the three upstream advisories and the older Debian security patch series. Upstream's `2.42.3` notes identify fixes for mount-helper return handling, source-path pinning and canonicalization, and detached-tree subdirectory resolution. A selective port would need to adapt those interdependent changes to the older source. Building `2.42.4` keeps libmount and its installed util-linux siblings on one source version. The runtime keeps the existing `mount` purge and the `nsenter` diversion. [Upstream 2.42.3 release notes](https://github.com/util-linux/util-linux/blob/v2.42.4/Documentation/releases/v2.42.3-ReleaseNotes).
- **SQLite.** Build the complete Debian sibling release `3.55.0` and install the normal `libsqlite3-0` package. The only source-package adaptation is using Trixie's Tcl 8.6 for the build path instead of Tcl 9.1 for the unshipped binding. FTS5, Session and the legacy shared library SONAME remain enabled. The installed library is used by CPython `_sqlite3` and by `liblastlog2`. [SQLite releases](https://sqlite.org/chronology.html), [SQLite security fixes](https://sqlite.org/cves.html).
- **ACL.** Build full ACL `2.4.0`, including the upstream `acl_*_at` interfaces and tree-walk changes. Keep `libacl1` installed because essential Trixie tools depend on it. Legacy pathname calls retain their ABI and symlink semantics. Consumers must opt into the new interfaces for the stronger behavior. Debian also documents a compile-time symbol name collision if GNU tar is rebuilt against the new headers. The runtime keeps the existing Trixie tar binary and checks a normal ACL-enabled archive round trip. [Debian ACL advisory](https://security-tracker.debian.org/tracker/CVE-2026-54369), [upstream compatibility notes](https://www.openwall.com/lists/oss-security/2026/06/29/1), [Debian tar bug](https://bugs.debian.org/1141146).

| Target | Upstream fix provenance |
| --- | --- |
| `CVE-2026-76642` | util-linux [`1d14676`](https://github.com/util-linux/util-linux/commit/1d14676ea70003e9f5b2a6a76af0cadb1190411a) |
| `CVE-2026-78409` | util-linux [`ce4e181`](https://github.com/util-linux/util-linux/commit/ce4e181aa967a06079851410d82ca4428341ba7b) |
| `CVE-2026-78410` | util-linux [`6051830`](https://github.com/util-linux/util-linux/commit/6051830a27a852fed92ebd8493e57aa3d5d9cf18) and [`9a8d0d6`](https://github.com/util-linux/util-linux/commit/9a8d0d60c55d3a55f89f6f75a17bae31bc5ee1c6) |
| `CVE-2026-119373` | SQLite [`e1c9934`](https://github.com/sqlite/sqlite/commit/e1c9934f9f11a499029abb020ea715a08970da80) |
| `CVE-2026-119374` | SQLite [`d9de6ee`](https://github.com/sqlite/sqlite/commit/d9de6eedbe918c074c7556400fa21df5960704d9) and [`68c0da6`](https://github.com/sqlite/sqlite/commit/68c0da6f66f6468aae09f7976ecf95cdeebca4e6) |
| `CVE-2026-119379` | SQLite [`64459c8`](https://github.com/sqlite/sqlite/commit/64459c87cc702d600704fb77ee40ca1782398a52) |
| `CVE-2026-54369` | ACL [`5906d28`](https://cgit.git.savannah.nongnu.org/cgit/acl.git/commit/?id=5906d2868ec8d3b08be556153696e6b1122eeeda), [`0071c6d`](https://cgit.git.savannah.nongnu.org/cgit/acl.git/commit/?id=0071c6d1fea0a8a6270333baa85fb609be325c26) and [`170dbd3`](https://cgit.git.savannah.nongnu.org/cgit/acl.git/commit/?id=170dbd3beff9bd5bdab3f72db1a04bf282f6087c) |

The six affected libmount implementation files and SQLite's `fts5_index.c` and `sqlite3session.c` matched the upstream release versions byte for byte in the locked Debian archives. Debian's patch series leaves those implementation files intact. The SHA-256 of Debian's ACL source archive also matched the official ACL 2.4.0 archive. Its Debian patches touch `getfacl` and the example Makefile. [Official ACL archive](https://download.savannah.nongnu.org/releases/acl/acl-2.4.0.tar.xz).

The util-linux source also includes the incidental `CVE-2026-78408` fix in `nsenter.c`, which matched upstream `2.42.4`. The existing runtime diversion and removal of the executable remain in place. [Debian tracker for CVE-2026-78408](https://security-tracker.debian.org/tracker/CVE-2026-78408), [upstream fix](https://github.com/util-linux/util-linux/commit/286dd3ff41526b582ef48830de239dffbaa61f90).

## Runtime verification boundaries

Each image is built for `linux/amd64` and checked using the same API contract, pinned NLI snapshot and frozen EXP-15 artifact. The inference container runs as UID `10001` with no network, all capabilities dropped, `no-new-privileges`, and read-only root, model and cache. The probes check the serving process's UID, capabilities, seccomp mode and library mappings, exercise `/health`, `/ready` and `/predict`, and compare full prediction responses. Inference fixtures provide deterministic vectors and cover an English contradiction, identical text and Unicode input. They measure parity across images.

The ABI check compares seven library SONAMEs and their versioned dynamic exports. It pairs those checks with `ldd` on the existing CPython SQLite extension, `liblastlog2` and `findmnt` and normal smoke tests for FTS5, Session, ACL file modes, the installed tar client and mount enumeration.

In BuildKit, ordinary `setarch` targets that require a blocked `personality()` flag produce `EPERM`. The build probes for that condition and excludes only `setarch/setarch` when the denial is observed. All other util-linux test targets are left enabled. The build does not request additional sandbox permissions. [Native package build log with the sandbox result](https://github.com/OOO-Vector/Diplom/actions/runs/49170794751/artifacts/16699723379).

## Measured candidate

Source revision `aa951d329ee8f6fed11a10baa07fd5ab79e92b5b` built the baseline and candidate on Ubuntu 24.04 GitHub-hosted Docker runners. Both measurement jobs completed successfully. The table compares the exact archived images from the same run. [CI run](https://github.com/OOO-Vector/Diplom/actions/runs/49172088546), [baseline evidence](https://github.com/OOO-Vector/Diplom/actions/runs/49172088546/artifacts/16699904834), [candidate evidence](https://github.com/OOO-Vector/Diplom/actions/runs/49172088546/artifacts/16700769855).

| Measurement | Baseline | Native Trixie candidate |
| --- | --- | --- |
| Docker image config SHA-256 | `7f265f5379024ecada977be5fc8512ea4346085a09b7dfde63ddd7a8ebff2f50` | `87b30be605fe6341c282b65dd2e50886864a66bb5a84ec3f9314e350d2d0edd8` |
| Docker archive SHA-256 | `6445fb748d771f15f135a6bcd53e31d726c87def84cf0bb3ad23402609b68d76` | `3f2c5d9c0dc412fd33f6c696291cd187d76cbbd0f29482368525e5006b967de0` |
| Docker image size, bytes | 1,630,445,145 | 1,638,472,493 |
| Installed Debian packages | 86 | 86 |
| Trivy Critical / High / Medium / Low / Unknown | 0 / 43 / 58 / 69 / 16 | 0 / 43 / 58 / 69 / 16 |
| Unique reported CVEs, all severities / High | 92 / 11 | 92 / 11 |
| ML tests | 24 passed | 24 passed |
| Covered ML lines | 349/428 (81.54%) | 349/428 (81.54%) |

APT upgraded ten Debian packages and installed or removed zero additional packages after the separate `mount` purge. The baseline runtime already lacked `mount`. `mount`, `umount` and `nsenter` are absent in the candidate. The `login` upgrade no longer ships the old setuid `newgrp` entry. No setuid or setgid entries were added or changed. The installed package versions, hashes, APT plan, build receipts, executable ownership and mode inventory are in the candidate artifact.

| Installed packages | Candidate version |
| --- | --- |
| `util-linux`, `libmount1`, `libblkid1`, `liblastlog2-2`, `libsmartcols1`, `libuuid1` | `2.42.4-1~teamai13+1` |
| `bsdutils` | `1:2.42.4-1~teamai13+1` |
| `login` | `1:4.16.0-2+really2.42.4-1~teamai13+1` |
| `libsqlite3-0` | `3.55.0-1~teamai13+1` |
| `libacl1` | `2.4.0-1~teamai13+1` |

The seven SONAMEs match. `libmount` preserved its 330 old versioned exports and added 10. ACL preserved its 41 old exports and added its four `acl_*_at` interfaces. SQLite preserved its public ABI. Seven private SQLite exports disappeared and the size of one private opcode data symbol changed. The baseline declarations for those eight names are only in `sqliteInt.h`, `vdbe.h` and `vdbeInt.h`. The baseline public C, FTS5, Session and R-Tree headers do not declare them. The updated comparator records those eight exact differences and continues to reject all unexpected export changes. CPython `_sqlite3` and `liblastlog2` resolve `libsqlite3.so.0`, and CPython reports SQLite `3.55.0`. FTS5 query, Session initialization, ACL file mode, tar ACL round trip and `findmnt` all passed. [SQLite's public C API](https://sqlite.org/c3ref/intro.html), [baseline SQLite source tree](https://github.com/sqlite/sqlite/tree/version-3.46.1).

Both images used Python `3.13.18`, PyTorch `2.14.1+cpu`, ONNX Runtime `1.32.0` and Transformers `5.23.0`. `pip check` passed during the image build. Offline `/health`, `/ready` and all three `/predict` calls returned 200. The readiness identity was EXP-15 version `2cf3734af56d1ce76156`, with ONNX SHA-256 `ccb67bb7ed841df77e7021059a349fbb8fe373fca2f1c70b3ae403eaee7be59d`, config SHA-256 `8df5b98b6eeb3bae7c047d20512505b3eec430d334bf06e7b4197a8e467ffa4b` and manifest SHA-256 `94b0c1ae6b4d3105c496b8911156b5193ba39b367f3e20d85cd84059ce68a16a`. Two prediction scores matched exactly. The contradiction score was `0.992228090763092` versus `0.9922280311584473`, a difference of one float32 ULP. Every classification, model field and threshold (`0.36858537793159485`) matched. The comparison allows at most one float32 ULP and requires exact equality for other response fields and serving controls. Bitwise score equality was not established across the independently hosted runners.

The initial combined CI comparison failed because the first comparator required equality of every SQLite export, including private implementation symbols. The corrected ABI and inference checks passed locally using the unchanged run artifacts. Negative controls rejected loss of `sqlite3_open`, a new setuid entry, a classification change, a threshold change and an out-of-tolerance score. The existing release scan validator also passed all 12 local tests. [Repeated CI verification](https://github.com/OOO-Vector/Diplom/actions/runs/49174234883).

## CVE disposition and evidence

Trivy `0.74.0` fetched fresh databases in both jobs. The vulnerability DB was updated at `2026-12-13T19:11:20.665019061Z`. Debian `13.8` was recognized, and both reports inventoried all 86 OS packages. The unfiltered findings remain unchanged because the Debian Trixie entries supply no `FixedVersion` for these independently rebuilt packages. The exact candidate SHA-256 values are `7bdad082bc33f1269bcfcbfb4164bd4bdcefb0056c8f6dc90499a43302bc9554` for `trivy.json`, `9e795e14b5e2b2c368add79f3a40bfacd468d470d8ae9fa7b8abba5f8faddc35` for the CycloneDX SBOM and `7e9dec4e9b94681c1b51ecd1e36a6ede9030538e5a5d2c08d527bbae3bbfeab6` for the OS package inventory. [Complete candidate evidence](https://github.com/OOO-Vector/Diplom/actions/runs/49172088546/artifacts/16700769855).

| CVE | Unfiltered High records before → after | Exact candidate disposition |
| --- | ---: | --- |
| `CVE-2026-76642` | 8 → 8 | Fixed upstream libmount source installed in the native util-linux set. |
| `CVE-2026-78409` | 8 → 8 | Fixed upstream libmount source installed in the native util-linux set. |
| `CVE-2026-78410` | 8 → 8 | Fixed upstream libmount source installed in the native util-linux set. |
| `CVE-2026-119373` | 1 → 1 | Fixed upstream FTS5 source installed in `libsqlite3-0`. |
| `CVE-2026-119374` | 1 → 1 | Fixed upstream FTS5 source installed in `libsqlite3-0`. |
| `CVE-2026-119379` | 1 → 1 | Fixed upstream Session source installed in `libsqlite3-0`. |
| `CVE-2026-54369` | 1 → 1 | Upstream ACL 2.4.0 remediation installed, including the new APIs. Legacy callers still have the constraints described above. |

The [OpenVEX assessment](evidence/ml-trixie-native.openvex.json) passed OpenVEX schema validation. It covers the seven targets and the 28 exact package records for the candidate config digest above. The other raw High findings are `CVE-2026-78408` (eight rows for the rebuilt util-linux source), `CVE-2025-69720` (four), `CVE-2026-16742` (two) and `CVE-2026-9538` (one). The last three cover unchanged ncurses, systemd and Perl sources. Their previous image-specific assessments remain scoped to that earlier image. [OpenVEX schema](https://github.com/openvex/spec/blob/main/openvex_json_schema.json), [earlier candidate assessment](CANDIDATE_REMEDIATION.md).

## Reproduce the verification

Run the following on an amd64 Linux Docker host from the repository root. The fixture prefetch needs network access to the pinned NLI files. The serving container runs with no network. The script runs the ML tests with the existing 70% coverage gate and collects `trivy.json`, `trivy-version.json`, a CycloneDX SBOM, the Debian inventory, build provenance and runtime results. Keep the report directories outside the build context.

```bash
evidence=$(mktemp -d)
git show 3c8d5af7754767e0e587d88c5e19efd17500f5d4:ml/Dockerfile > "$evidence/Dockerfile.baseline"
bash ml/verification/trixie-remediation/verify-image.sh "$evidence/Dockerfile.baseline" "$evidence/baseline"
bash ml/verification/trixie-remediation/verify-image.sh ml/Dockerfile "$evidence/candidate"
python ml/verification/trixie-remediation/compare_abi.py "$evidence/baseline/abi" "$evidence/candidate/abi"
python ml/verification/trixie-remediation/compare.py --parity "$evidence/baseline/runtime.json" "$evidence/candidate/runtime.json"
```

## Maintenance and release disposition

### Runtime evidence and complete High matrix

The verification workflow scans the archive saved from the immutable local image ID. It hashes its config directly and checks that Trivy's config ID and layer diff IDs match. The same image ID runs the file ownership, diversion, ABI and inference checks. `filesystem.json` checks the embedded EXP-15 bundle before any model mount. `runtime.json` checks that the mounted model has the same hashes. `evidence-manifest.json` binds those reports, the raw scan and SBOM, and the per-package data to the config digest.

`cve-package-evidence.csv` emits all 43 tracked CVE × package combinations for each image, including entries that disappear from the raw scan. It records the installed package version, upstream fix, Debian advisory status as returned by Trivy, and the runtime assertion and residual risk. Consult raw `trivy.json` for any additional findings. The 43 combinations cover:

| CVE | Package records | Verification and residual risk |
| --- | ---: | --- |
| `CVE-2025-69720` | 4 | Verify `infocmp` and diverted copies are absent. Terminal data and libraries remain. |
| `CVE-2026-16742` | 2 | Verify homed executable, client, services and runtime artifacts are absent. Existing systemd libraries remain. |
| `CVE-2026-9538` | 1 | Verify `Archive/Tar.pm` and diverted copies are absent. `perl-base` remains essential. |
| `CVE-2026-78408` | 8 | Verify `nsenter` and diverted copies are absent. Native util-linux also contains the upstream fix. |
| `CVE-2026-76642` | 8 | Verify native libmount package and ABI. Keep provenance and raw findings for review. |
| `CVE-2026-78409` | 8 | Verify native libmount package and ABI. Keep provenance and raw findings for review. |
| `CVE-2026-78410` | 8 | Verify native libmount package and ABI. Keep provenance and raw findings for review. |
| `CVE-2026-119373` | 1 | Verify native SQLite, FTS5 and loaded library. Keep consumer linkage under test. |
| `CVE-2026-119374` | 1 | Verify native SQLite, FTS5 and loaded library. Keep consumer linkage under test. |
| `CVE-2026-119379` | 1 | Verify native SQLite, Session and loaded library. Keep consumer linkage under test. |
| `CVE-2026-54369` | 1 | Verify native ACL exports and archive round trip. Legacy callers still have pathname semantics. |

Treat the matrix as runtime evidence for its exact image only. A passing absence assertion does not patch a source package or close a CVE. The workflow retains raw findings and applies no VEX exclusions. The strict public release disposition remains **NO-GO** while the effective image set has blocking findings.

### Verification-only run 49388287467

All three jobs passed at `30040011c33d66a9927680a439111a27b92ef7b1`. The baseline config digest is `sha256:1c11cc8170b4c427a1dda1c70d1f9f1935970cc93b395288355ffbe0c5033262`. The native candidate config digest is `sha256:97668c3e803acc6027f3c7b696ecac607026e044d756c70dcac6405ac2e0325a` and its saved archive SHA-256 is `b232b86d217fa37c79425801e17b6d1a3a2ccae94858ebc97d259beaa79bcbf4`. Both images had **24 passing ML tests**, **81.54% line coverage**, successful `pip check`, and offline HTTP 200 on `/health`, `/ready`, and all three `/predict` calls. Baseline and candidate returned identical classification, model identity and threshold in those calls. The candidate passed the seven-library ABI comparison and linkage probes.

| Fixture | Classification on both images | Score on both images | Float32 ULP distance |
| --- | --- | ---: | ---: |
| Contradiction | `conflict` | `0.9922280311584473` | 0 |
| Matching | `conflict` | `0.49494731426239014` | 0 |
| Unicode | `conflict` | `0.9925885200500488` | 0 |

The threshold was `0.36858537793159485`. The matching fixture documents existing model behavior. Embedded and mounted hashes matched the frozen ONNX file, model configuration and bundle manifest. The filesystem probes found no forbidden artifacts. `dpkg` ownership and registered diversions for `infocmp` and `nsenter` remained visible while originals and diverted copies were absent. The first verification run caught a Bash completion file with the same basename. The final run includes a regression test covering that distinction.

Trivy 0.74.0 reported **0 Critical / 43 High / 60 Medium / 69 Low / 14 Unknown** for both images. The 43-row evidence matrix and full raw scan are in the candidate artifact. An independent download check verified 47 files against the candidate evidence manifest. No new VEX was issued. Public Release Gate remains **NO-GO**. [Workflow result](https://github.com/OOO-Vector/Diplom/actions/runs/49388287467) · [Baseline evidence](https://github.com/OOO-Vector/Diplom/actions/runs/49388287467/artifacts/16808720341) · [Candidate evidence and 43-row matrix](https://github.com/OOO-Vector/Diplom/actions/runs/49388287467/artifacts/16810025466) · [ABI and parity](https://github.com/OOO-Vector/Diplom/actions/runs/49388287467/artifacts/16810015584)

Treat the local Debian packages as maintained overrides. Review new advisories against their actual source versions and refresh the locked sources when necessary. A future Trixie fix on a lower upstream version will require an explicit switch back to Debian's binary packages. APT will keep the numerically newer local package during an ordinary upgrade.

The verification workflow produces runtime and security evidence for the ML image only. The raw High findings keep the public release disposition at **NO-GO** under the existing gate. A source assessment or VEX document has no effect on that gate. No images were published and no deployment was performed. [Release policy](RELEASE_PROCESS.md).

The later [Wolfi qualification](ML_WOLFI_QUALIFICATION.md) concerns a separate image and preserves these Trixie findings and image-scoped evidence.

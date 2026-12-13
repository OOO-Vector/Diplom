# ML runtime remediation experiment — 2026-12-13

## Baseline and experiment boundary

The experiment branches from `develop` at `3c8d5af7754767e0e587d88c5e19efd17500f5d4`. The reference Trixie candidate had 43 High package matches across 11 CVEs. Four advisories already have image-specific `not_affected` statements for the reference image. Seven advisories remain open in the release assessment. The trial uses a separate Dockerfile, rebuilds Trixie from the existing recipe for comparison, and uses the same model, preprocessing, application, and Python locks in both environments. [Reference Trivy evidence](https://github.com/OOO-Vector/Diplom/actions/runs/49141076485/artifacts/16687518938), [existing OpenVEX](evidence/candidate-remediation.openvex.json).

## Debian Forky package availability

The trial pins the official amd64 Forky slim manifest `sha256:532db59ad86eca09993d85f10a77e61c835597f45abaa9167d31ae2be0b83079`. It enforces installed floors of util-linux 2.42.4, SQLite 3.54.1 and ACL 2.4.0 using `dpkg --compare-versions`. APT resolves OS dependencies from Forky. The trial permits only the named CPython interpreter and venv package family at `3.13.15-1` from the signed Forky snapshot dated October 30, verified against its amd64 package index. Its expiry override is scoped to the immutable archive and APT signature verification remains enabled. The snapshot source and pin are removed after the interpreter installation. [Forky base](https://hub.docker.com/_/debian), [archived signed Forky index](https://snapshot.debian.org/archive/debian/20261030T120000Z/dists/forky/InRelease).

Debian removed Python 3.13 from Testing on November 2. SQLite 3.54.1-2 migrated on November 13. A single current Forky snapshot therefore cannot provide the requested CPython and SQLite together. Debian does not support Python 3.13 as a Forky interpreter. The archived package selection tests ABI compatibility while leaving the lack of a maintained Forky Python 3.13 security update channel explicit. [Python tracker history](https://tracker.debian.org/pkg/python3.13/news/), [SQLite tracker history](https://tracker.debian.org/pkg/sqlite3/news/), [Forky Python removal](https://bugs.debian.org/cgi-bin/bugreport.cgi?bug=1146693).

Debian Testing receives fixes through migration and can lag during transitions. This differs from Stable's security update channel. The archived interpreter also predates upstream 3.13.18 security changes, including `tarfile` and TLS trust corrections. Absence of findings from a scanner would leave both maintenance questions open. [Debian security FAQ](https://www.debian.org/security/faq#testing), [CPython changelog](https://docs.python.org/3.13/whatsnew/changelog.html#python-3-13-18-final).

## Reproduction

The [experiment workflow](../../../.github/workflows/ml-forky-runtime.yml) builds each runtime, checks dependencies, runs the existing ML regression suite, and sends the same synthetic HTTP requests to each image. Its evidence records the pinned NLI startup, exact `/ready` model identity, artifact checksums, and `/predict` JSON before comparing responses. The service runs with no network, UID 10001, read-only root, read-only model and cache mounts, all capabilities dropped, and `no-new-privileges`. Trivy scans the exact saved runtime archive, with complete JSON and a CycloneDX SBOM retained as workflow artifacts. A separate OS-stage package inventory can diagnose package selection when a full runtime build fails.

## Verified runtime and inference parity

Both runtime jobs and the exact-equality job passed on commit `ac67a0856eda58d8f616d780254837afe3b4c0bf`. Wheel-only installation used the existing locks. `pip check` passed for both builds. Trixie used Python **3.13.18** and Forky used Debian Python **3.13.15**. Both loaded the same PyTorch **2.14.1+cpu**, ONNX Runtime **1.32.0**, Transformers **5.23.0** and locked dependencies. Each regression suite passed **24 tests** at **81.54%** coverage. The final Forky filesystem removed the temporary Debian venv and wheel bootstrap packages after constructing the runtime. [Experiment run](https://github.com/OOO-Vector/Diplom/actions/runs/49162196690).

`/health`, `/ready` and all three `/predict` calls returned HTTP 200 on both images with real frozen ONNX and the pinned offline NLI snapshot `fa2804872c3b4bd748f38c0185cc85775361e735`. Equality was exact for the ready identity, locked dependency versions, three artifact SHA-256 values, response objects, and benign rejection cases. The tested model was EXP-15 `2cf3734af56d1ce76156`, feature schema `semantic-interaction-301-v1`, threshold `0.36858537793159485`. [Parity JSON](https://github.com/OOO-Vector/Diplom/actions/runs/49162196690/artifacts/16696730650).

| Artifact | SHA-256 in both runtimes |
| --- | --- |
| `model.onnx` | `ccb67bb7ed841df77e7021059a349fbb8fe373fca2f1c70b3ae403eaee7be59d` |
| `model_config.json` | `8df5b98b6eeb3bae7c047d20512505b3eec430d334bf06e7b4197a8e467ffa4b` |
| `artifact-manifest.json` and reported bundle digest | `94b0c1ae6b4d3105c496b8911156b5193ba39b367f3e20d85cd84059ce68a16a` |

| Synthetic fixture | Trixie score | Forky score | Both classes |
| --- | ---: | ---: | --- |
| Contradictory booking policies | 0.9922280311584473 | 0.9922280311584473 | `conflict` |
| Matching decision text and vector | 0.49494731426239014 | 0.49494731426239014 | `conflict` |
| Cyrillic input | 0.9925885200500488 | 0.9925885200500488 | `conflict` |

These are parity fixtures with synthetic vectors. The result does not measure classification quality or generalize numerical parity to other inputs or CPU architectures.

## Complete image scans

Trivy **0.74.0** scanned both saved runtime archives with the same fresh database, updated `2026-12-13T19:11:20Z`. The scan image IDs match `docker image inspect`. The evidence includes the image config digest, size, layer IDs, archive SHA-256, full JSON, package-level findings and fixes, installed OS manifest, unique IDs and CycloneDX SBOM. The workflow retains evidence files and keeps image archives separate from the upload directory. [Trixie evidence](https://github.com/OOO-Vector/Diplom/actions/runs/49162196690/artifacts/16696124486), [Forky evidence](https://github.com/OOO-Vector/Diplom/actions/runs/49162196690/artifacts/16696124541).

| Runtime | Image config digest (SHA-256) | Image size (bytes) | Critical | High | Medium | Low | Unknown | Unique IDs / unique High |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Trixie 13.8 rebuild | `5de6f5f9ee9c86155247c664cfa384a576ea1957f36e93e79fa8951460b197b3` | 1,630,485,138 | 0 | 43 | 58 | 69 | 16 | 92 / 11 |
| Forky trial, raw Trivy output | `36ff008444acd92a0c7ed7331edcb261482b40a5192c16129a47b79eb3e05f42` | 1,633,565,689 | 0 | 0 | 0 | 0 | 0 | 0 / 0 |

The Trixie scan inventoried 86 OS packages and 154 CycloneDX components. Forky had 91 OS packages and 159 components. Trivy keyed the Forky OS vulnerability lookup as `forky/sid` and warned that it was outside its EOL table. The same scanner resolved Trixie to Debian release `13`. The zero Forky rows establish only what this scanner emitted. The seven targeted fixes are confirmed by the installed versions and Debian tracker entries above. [Trivy OS coverage](https://trivy.dev/docs/v0.74/guide/coverage/os/), [Trivy 0.74 Debian scanner code](https://github.com/aquasecurity/trivy/blob/v0.74.0/pkg/detector/ospkg/debian/debian.go).

A separate join of the final Forky `os-packages.tsv` with Debian Security Tracker matched **32 open source-package/CVE records** by exact `repositories.forky` source version. Examples are `CVE-2025-66382` in `expat 2.11.0-2` and `CVE-2026-121481` in `openssl 3.6.5-2`. The 32 entries are tracker records and carry Debian's individual urgency assessments. They are separate from Trivy severity counts and from runtime applicability decisions. This comparison shows that the raw zero count leaves known advisories unrepresented. [Tracker data](https://security-tracker.debian.org/tracker/data/json), [Expat advisory](https://security-tracker.debian.org/tracker/CVE-2025-66382), [OpenSSL advisory](https://security-tracker.debian.org/tracker/CVE-2026-121481).

## Installed packages and advisory disposition

The table compares installed Debian **source versions**. APT provides the package inventory and the Debian Security Tracker provides the fixed-version thresholds. The version comparison is independent of Trivy's Debian Testing coverage. [Debian Security Tracker](https://security-tracker.debian.org/tracker/).

| Source package | Trixie installed | Forky installed | Advisories and first Debian fixed version |
| --- | --- | --- | --- |
| `util-linux` | `2.41.5-0+deb13u1` | `2.42.4-1` | `CVE-2026-76642`, `CVE-2026-78409`, `CVE-2026-78410` from `2.42.3-1`. `CVE-2026-78408` from `2.42.4-1`. |
| `sqlite3` (`libsqlite3-0`) | `3.46.1-7+deb13u2` | `3.54.1-2` | `CVE-2026-119373`, `CVE-2026-119374`, `CVE-2026-119379` from `3.54.1-1`. |
| `acl` (`libacl1`) | `2.3.2-2+b1` | `2.4.0-1` | `CVE-2026-54369` from `2.4.0-1`. |
| `ncurses` | `6.5+20250216-2` | `6.6+20260608-2` | `CVE-2025-69720` from `6.6+20251231-1`. |
| `systemd` (`libsystemd0`, `libudev1`) | `257.13-1~deb13u1` | `262.2-1` | `CVE-2026-16742` from `261.2-1`. |
| `perl` (`perl-base`) | `5.40.1-6+deb13u1` | `5.44.0-3` | `CVE-2026-9538` from `5.42.3-1`. |

The installed Forky package versions include Debian fixes for all seven targeted vulnerabilities and the four advisories covered by the earlier Trixie OpenVEX review. The previous `not_affected` statements apply to their original Trixie image digest and remain separate from this package upgrade evidence.

## Trixie runtime reachability

The probe captured PID 1 after successful inference requests. `CapEff`, `CapPrm` and `CapBnd` were zero. `/proc/1/status` reported UID 10001, `NoNewPrivs=1` and `Seccomp=2`. The root, model and NLI cache were read-only. Process mappings contained none of `libmount.so`, `libsqlite3.so` or `libacl.so` after the observed calls. The package-owned libraries were present with mode `0644`. A separate probe process loaded SQLite 3.46.1 with both `ENABLE_FTS5` and `ENABLE_SESSION`. The executable inventory found no `mount`, `umount`, `nsenter`, `sqlite3`, `getfacl` or `setfacl`. `findmnt` was present with mode `0755`. The remaining SUID/SGID programs included `su`, `passwd` and `unix_chkpwd`. Their ownership and modes are in `runtime.json`.

The production Caddy proxy forwards API requests to Java. The ML container is on the internal `ml-private` network. The direct offline HTTP probe tested the actual private interface on loopback. `/predict` accepted only a model identity, two decision texts, project context and two numeric vectors. It returned 400 for extra `database`, `sql`, `changeset`, `path`, `mountOptions` and `acl` fields. It returned 415 for SQLite, tar and generic binary content types. These benign probes establish the observed HTTP boundary and process state. [Private API contract](../../api/ml-inference.openapi.yaml), [network and mount configuration](../../../compose.yaml).

| Unresolved Trixie CVE | Criterion for reachability and observed evidence |
| --- | --- |
| [CVE-2026-76642](https://security-tracker.debian.org/tracker/CVE-2026-76642) | Requires local mounts and a privileged mount-hook path. The mount CLI was absent, the service had zero capabilities, and the probe found no libmount mapping. |
| [CVE-2026-78409](https://security-tracker.debian.org/tracker/CVE-2026-78409) | Requires an authorized mount configuration and a controllable directory. The private API rejected mount options and paths. No libmount mapping appeared during serving. |
| [CVE-2026-78410](https://security-tracker.debian.org/tracker/CVE-2026-78410) | Requires a privileged restricted bind mount and control of the configured source path. The affected mount executable was absent and no mount capability or API argument was available. |
| [CVE-2026-119373](https://security-tracker.debian.org/tracker/CVE-2026-119373) | Requires SQL operations on an FTS5 table. The SQLite shared library was present. The serving worker did not map it, and the API rejected SQL and database input. |
| [CVE-2026-119374](https://security-tracker.debian.org/tracker/CVE-2026-119374) | Requires a malformed FTS5 index and a delete operation. The API rejected databases and exposed no query or index operation. |
| [CVE-2026-119379](https://security-tracker.debian.org/tracker/CVE-2026-119379) | Requires supplying a SQLite changeset to the session extension. The API rejected changeset input and the serving worker did not map SQLite. |
| [CVE-2026-54369](https://security-tracker.debian.org/tracker/CVE-2026-54369) | Requires a privileged caller using a path-based ACL function on an attacker-controlled path. The worker ran unprivileged with a read-only filesystem, rejected paths and ACL fields, and did not map libacl. |

The probes found no route to the seven vulnerable operations through the inference API. The installed Trixie libraries and the raw findings remain. This is bounded evidence from the reviewed image, configuration and exercised routes. Retain all seven unresolved findings and the existing OpenVEX scope pending separate release review.

## Production recommendation

Keep the production baseline on Debian Stable and retain the current public-release **NO-GO**. Pursue Debian-supported Trixie fixes or qualify a maintained Stable-based image with Python 3.13 support, the locked wheels and an independently supported OS advisory feed. Require fresh unfiltered scans, the existing hardening checks and exact offline parity before approving that image. The Forky trial demonstrates ABI and model compatibility. Its archived interpreter and incomplete scanner coverage prevent a production security sign-off.

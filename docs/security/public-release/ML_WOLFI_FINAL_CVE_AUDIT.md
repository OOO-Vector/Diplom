# Final Wolfi CVE attribution

The audit targets develop commit d54245991eb22f4c1ee728237ff9c279fe822f9e. Its Git tree matches c116870c2c4aaf7149b12723023b86a73a102970, the source revision recorded inside the successful Wolfi qualification artifact. The matrix applies to that CI image, config digest sha256:95c8888dce67aff4dbaf31fba84569f8a91e9c17aec2d5ba0f9e95f666b2addc. [Qualification run](https://github.com/OOO-Vector/Diplom/actions/runs/50084586701) · [Original qualification archive](https://github.com/OOO-Vector/Diplom/actions/runs/50084586701/artifacts/17129043818)

The historical local Wolfi result belongs to sha256:5376134ef747167792e5934ffa5f2c23beca8fd133c26dcacdf9abab71888e4d at c47a98d. The historical Trixie comparison belongs to sha256:97668c3e803acc6027f3c7b696ecac607026e044d756c70dcac6405ac2e0325a and contained 43 High records across 11 CVEs. [Local host evidence](evidence/wolfi/host/final) · [Trixie native report](ML_TRIXIE_REMEDIATION.md) · [Original 43-row matrix](evidence/ml-cve-elimination-matrix.csv)

## CVE matrix

“Absent in observed scope” combines the complete 36-package APK database, 1,791 scanner-recorded package paths, filesystem probes and live process mappings from the archived run. The existing probe covers executable and module names but uses Debian-specific paths for some libraries. The full merged-rootfs check for unowned files remains open for all six absence claims.

| CVE | Trixie High rows | Wolfi disposition | Component attribution and evidence |
| --- | ---: | --- | --- |
| CVE-2025-69720 | 4 | Fixed, source revalidated | Live probe resolves infocmp to /usr/bin/infocmp, owned by ncurses-6.6.20261212-r0. Its signed APK recipe identifies commit 4963a38f4099aa29f2c0d199e4b21c869aa6eecf. The upstream NEWS at that commit records the December 13, 2025 bounds fix. ELF inspection identifies the extracted executable. [Debian tracker](https://security-tracker.debian.org/tracker/CVE-2025-69720) |
| CVE-2026-16742 | 2 | Absent in observed scope | No systemd APK origin, homed executable, client, unit or service artifact appears in the verified database or targeted filesystem probe. The serving process mapped neither libsystemd nor libudev. [systemd advisory](https://github.com/systemd/systemd/security/advisories/GHSA-jm29-p7hh-vjhv) |
| CVE-2026-9538 | 1 | Absent in observed scope | The affected component is Perl Archive::Tar before 3.10. No Perl APK origin was installed and the filesystem probe found no Archive/Tar.pm. [Debian tracker](https://security-tracker.debian.org/tracker/CVE-2026-9538) |
| CVE-2026-76642 | 8 | Absent in observed scope | The advisory identifies util-linux libmount. The only installed util-linux-origin APK is libuuid-2.42.4-r4. Its x86-64 ELF has SONAME libuuid.so.1 and needs only libc.so.6. The APK inventory lists no libmount and the serving process mapped none. [Debian tracker](https://security-tracker.debian.org/tracker/CVE-2026-76642) |
| CVE-2026-78408 | 8 | Implementation replaced | Every observed nsenter alias resolves to /usr/bin/busybox owned by busybox-1.38.0-r4. The APK identity matches the signed index and installed package. The inspected ELF contains no join-cgroup option, and the vendor recipe's exact BusyBox source lacks the affected util-linux code. [Debian tracker](https://security-tracker.debian.org/tracker/CVE-2026-78408) · [BusyBox source](https://github.com/vda-linux/busybox_mirror/blob/fc71374dfccd46448c62947269a35f1420d7ee28/util-linux/nsenter.c) |
| CVE-2026-78409 | 8 | Absent in observed scope | The affected component is util-linux libmount. The exact libuuid archive and ELF identify the remaining subpackage. APK inventory and serving process maps contain no libmount. [Debian tracker](https://security-tracker.debian.org/tracker/CVE-2026-78409) |
| CVE-2026-78410 | 8 | Absent in observed scope | The affected component is util-linux libmount. The verified image evidence contains no libmount APK or mapped shared library. The retained library has SONAME libuuid.so.1. [Debian tracker](https://security-tracker.debian.org/tracker/CVE-2026-78410) |
| CVE-2026-119373 | 1 | Fixed, source revalidated | The Python SQLite probe maps /usr/lib/libsqlite3.so.3.55.0 and reports FTS5. The authenticated recipe identifies the SQLite 3.55.0 source archive. Patch e1c9934f is an ancestor of the pinned release. [Debian tracker](https://security-tracker.debian.org/tracker/CVE-2026-119373) |
| CVE-2026-119374 | 1 | Fixed, source revalidated | The same loaded FTS5 library is bound to the authenticated 3.55.0 source. Both patches d9de6ee and 68c0da6 passed release ancestry verification. [Debian tracker](https://security-tracker.debian.org/tracker/CVE-2026-119374) |
| CVE-2026-119379 | 1 | Fixed, source revalidated | The loaded SQLite 3.55.0 library reports ENABLE_SESSION. The authenticated release includes patch 64459c8. [Debian tracker](https://security-tracker.debian.org/tracker/CVE-2026-119379) |
| CVE-2026-54369 | 1 | Absent in observed scope | The advisory identifies pathname-based libacl functions. There is no ACL APK origin or libacl entry in the checked APK file inventory and the serving process mapped no libacl. [Debian tracker](https://security-tracker.debian.org/tracker/CVE-2026-54369) |

Total **43 original rows**. Attribution covers **11/11 CVEs**, with four source fixes, one different implementation, and six absence findings bounded by the recorded inventory and probes. Each of the six retains an open full-rootfs check.

## Exact-image evidence

- The successful CI artifact passed its original SHA256SUMS. Rechecked the installed database against all 36 pinned APK identities. Raw Trivy matches the independently captured config digest and all rootfs DiffIDs. [Original archive](https://github.com/OOO-Vector/Diplom/actions/runs/50084586701/artifacts/17129043818)
- CI executed 24 ML tests at 81.54% coverage, offline inference with seven verified NLI files, exact EXP-15 identity, all three control scores at 0 ULP against Trixie, and graceful shutdown. Locally reran 10 verifier tests, checked ELF metadata for BusyBox, infocmp, libuuid and sqlite-libs against the authenticated package bytes, and revalidated the four upstream fixes. [Extracted ELF and provenance evidence](evidence/wolfi/final-cve-audit)
- In the original CI archive, Trivy 0.74.0 with vulnerability DB updated December 17, 2026 at 13:12:33 UTC reported **0 Critical, 0 High, 0 Medium, 0 Low, 0 Unknown**. The CycloneDX SBOM has 104 components. Raw SHA-256 values are 7ce8510fb795ec5418b1631e423f7ecb6d0c45aff4377f75449c19da65eeb007 for trivy.json and b289a8d4a9304ddc383b51fc8d480ccb17572ea21f001e29ee341f924dfcf3b4 for sbom.cdx.json. [Original archive](https://github.com/OOO-Vector/Diplom/actions/runs/50084586701/artifacts/17129043818)
- **Fresh local scan BLOCKED.** The local Docker Engine timed out after 15 seconds. The downloaded CI artifact retains the archive checksum and reports. The actual image archive is unavailable in that artifact. Rebuilding can produce a different config digest.

## Repeat the checks

Use the unmodified CI evidence extracted to an absolute path and an OpenSSL and GNU readelf installation.

~~~bash
(cd "$evidence" && sha256sum -c SHA256SUMS)
python ml/verification/wolfi/validate-evidence.py "$evidence"
python ml/verification/wolfi/apk_snapshot.py "$evidence/apk-snapshot" --installed "$evidence/apk-installed"
python ml/verification/wolfi/audit-apk-components.py "$evidence" "$output"
python ml/verification/wolfi/source-provenance.py "$evidence/apk-snapshot" \
  "$output/source-provenance.json" sha256:95c8888dce67aff4dbaf31fba84569f8a91e9c17aec2d5ba0f9e95f666b2addc
~~~

On the isolated Linux Docker host that retains the target image, use the actual locally stored config digest. The following example targets the historical local image. For the CI-qualified image, use the CI digest if the original image has been retained. The script creates an unstarted container for the full filesystem listing and scans an exact image archive with an empty Trivy cache.

~~~bash
bash ml/verification/wolfi/rescan-image.sh \
  sha256:5376134ef747167792e5934ffa5f2c23beca8fd133c26dcacdf9abab71888e4d \
  /absolute/path/to/local-wolfi-rescan
~~~

Review the full filesystem evidence for the six bounded absence findings, including the Wolfi library locations and unowned files. Retain the exact selected image archive and release-manifest identity alongside the qualification evidence. Complete the independent stack-wide Public Release Gate and deployment approval before rollout. This audit leaves the Public Release Gate at **NO-GO**.

## Same-runner verification

The extended Wolfi qualification exports the stopped runtime container after the existing offline inference, parity and shutdown tests. It checks the container image identity before export and scans a Docker save archive of that same image with a fresh Trivy cache. The existing zero-Critical and zero-High gate remains in effect.

The rootfs audit reads the merged tar without extracting files into the runner filesystem. It inventories each path, ownership from the installed APK database where available, link targets, modes and regular-file hashes. It inspects ELF headers and dynamic information, including files in the virtual environment and native libraries outside APK ownership. It also examines ZIP and TAR payloads and inventories the embedded model and NLI blobs. It flags recognized archives outside its supported formats or inspection bounds as unresolved. The CVE report requires matching authenticated hashes for the inspected BusyBox, ncurses, SQLite and UUID binaries and preserves suspicious paths for review.

The CI upload retains rootfs-inventory.jsonl, rootfs-elf.jsonl, rootfs-cve-matrix.json, APK and source evidence, raw Trivy, CycloneDX SBOM, database timestamps and SHA256SUMS. The image configuration ID identifies the tested local image. archive.sha256 hashes the bytes emitted by Docker save, while rootfs-export.sha256 hashes the separate merged filesystem tar. Registry manifest digests, when present in RepoDigests, are recorded separately. A locally built image can have an empty RepoDigests list. A Buildx exporter descriptor remains in runtime-build.json for build provenance.

The table above describes the historical archive review. Closure of the six bounded absence findings depends on the new job's digest-specific matrix and its matching raw evidence. A failed or incomplete audit leaves the applicable entries unresolved.

### First same-runner audit failure

Run 50117081470 tested config digest sha256:865e4e01115a230ca6cad96b465db6e1e37ef6eb434c526b87ad6f9adac94208. Its checksums, all 24 ML cases (81.54% coverage), source provenance, authenticated binary hashes, Trivy (zero across all severities) and 104-component SBOM passed. The rootfs verifier returned 1 and left all 11 CVEs unresolved because two NumPy archives could not be inspected. There were no suspicious component matches in the matrix. [Run and original evidence](https://github.com/OOO-Vector/Diplom/actions/runs/50117081470/artifacts/17145173780)

The two files were libnpymath.a and libnpyrandom.a in NumPy 2.4.6. Their bytes matched the files in the official CPython 3.13 manylinux wheel and the recorded rootfs SHA-256 values 113818ad2378e570f10895bf0cd4778505476417c289a0cf4ac617e59aa03fae and b9d7d11751ddf00f1d7d5384821dfd89cfefa78a2aadf5e07e6185d6070bfb6d. The updated audit reads ordinary ar archives and examines each object. It records malformed, ambiguous or thin archives as unresolved. [NumPy wheel](https://pypi.org/project/numpy/2.4.6/#files)

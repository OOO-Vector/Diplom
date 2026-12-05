# Supported base-image investigation

Investigation date: 2026-12-05. These are experimental alternatives, not deployment approval. Production database and ML Dockerfiles remain unchanged. Complete reports, package inventories, findings and build logs are in [revision2 evidence](evidence/revision2/).

| Alternative | Measured result | Compatibility decision |
| --- | --- | --- |
| Official PostgreSQL 16.16 Alpine 3.24, pgvector 0.8.7, updated Alpine packages and rebuilt gosu | Final trial: 0 Critical, 0 High, 0 Medium, 0 Low, 1 Unknown; CVE-2026-6653 absent | Promising remediation candidate; database application/schema and logical restore acceptance are incomplete. Do not promote. |
| Official Python 3.13.18 Alpine 3.24 | Frozen requirements cannot download a compatible binary for onnxruntime 1.32.0 | Reject as a drop-in replacement. Do not change the frozen model or substitute runtime versions to force a build. |
| Official Python 3.13.18 slim Bookworm | Base only: 2 Critical, 33 High. Full runtime dependency installation and pip check completed, but image export failed | No final runtime scan or model smoke-test result. Not approved. |
| Distroless Python 3 Debian 13 nonroot | Image pulled; runtime inspection was interrupted | Further investigation only; no vulnerability or model-compatibility claim. |

## CVE-2026-6653 priority

The [Debian tracker](https://security-tracker.debian.org/tracker/CVE-2026-6653) still identified the stable Trixie libxml2 line as vulnerable during this investigation. Mixing unstable Debian packages into the existing database is not an accepted remediation.

[Docker's official PostgreSQL image](https://hub.docker.com/_/postgres) supports PostgreSQL 16 on Alpine. The optional [Alpine recipe](../../../database/Dockerfile.alpine-candidate) pins PostgreSQL 16.16 Alpine 3.24 and builds the existing pgvector 0.8.7 source with the matching LLVM toolchain and portable CPU flags.

The unmodified Alpine base had 1 Critical and 39 High findings, so changing the distribution alone was insufficient. Updating supported Alpine packages and rebuilding gosu produced the final trial image `sha256:fd46043117ea9e6074a31333a866bda0ead4cdf9c0ba68c065291e472904eb2a`. Its libxml2 version is 2.13.9-r5; CVE-2026-6653 was absent from the complete scan. The remaining Unknown finding, CVE-2026-39824 in golang.org/x/sys, is retained without suppression. Counts describe the recorded scan, not a permanent guarantee.

Alpine uses musl rather than glibc. Never mount the existing Debian PostgreSQL volume into this image. Acceptance requires a fresh volume, logical dump/restore, extension verification, application/schema tests, collation and index checks, and backup/restore and rollback rehearsal. The attempted application/schema tests were interrupted by local disk exhaustion and JVM/Docker failures; they did not pass. Retain the current production base until these checks succeed. See [rollback instructions](DEPLOYMENT.md).

## Frozen ML runtime

[Official Python images](https://hub.docker.com/_/python) provide the investigated Python 3.13 variants. Alpine's missing compatible ONNX Runtime wheel is documented in `alpine-wheel-check.txt`. Bookworm retained the locked dependencies and trained model; its base scan includes Critical CVE-2025-7458 and CVE-2023-45853. Base findings cannot substitute for a full application-image scan. The experimental Dockerfile and interrupted build log are retained. The final image export failed after dependency installation because the local Docker/containerd connection failed during disk exhaustion.

[Distroless](https://github.com/GoogleContainerTools/distroless) lists Python 3 Debian 13 and nonroot variants. A reduced runtime may remove package-manager/shell surface, but this is only a hypothesis here. Python ABI, native libraries, model hashes, inference parity, health checks and full-image scanning still require validation. No dependency lock, trained model or production ML base was changed.

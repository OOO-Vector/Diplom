# Controlled continuous delivery

Production commissioning is **NO-GO**. See the [independent review and commissioning checklist](CONTROLLED_CD_FINAL_REVIEW.md) for the controls and evidence still required.

## Architecture for review

```mermaid
flowchart LR
  Push[Eligible develop revision] --> Quality[Existing quality workflows]
  Quality --> Build[Build and scan four candidate images]
  Build --> Registry[Immutable staged GHCR digests and attestations]
  Registry --> Fixture[Isolated compatibility and restore checks]
  Fixture --> Candidate[Signed candidate manifest]
  Candidate --> Plan[Manual dispatch on main with candidate, baseline and selection]
  Plan --> Fresh[Fresh effective-image scans and exact Compose fixture]
  Fresh --> Seal[Signed manifest, digest and release report]
  Seal -->|Gate passes and deployment enabled| Approval[Protected production Environment]
  Approval -->|Owner approved the run| Verify[Recheck manifest, refs, review and evidence]
  Verify --> Apply[Restricted VM executor]
  Apply --> Health[Smoke and deployed record]
  Apply -->|Health fails| Rollback[Restore previous selected application images]
```

An eligible `develop` push runs existing reusable backend, frontend, ML, dependency and redacted secret scans. The same candidate workflow builds and validates the exact images, runs the existing Database/Compose verification, saves Trivy JSON and CycloneDX SBOMs and binds signed GitHub build provenance to each immutable registry manifest. UI tests and release compatibility are different checks. Compatibility uses the published bytes and fixture credentials. It verifies HTTPS, auth, SSE, a signed webhook, Search Console file persistence, offline EXP-15 readiness and an isolated PostgreSQL dump/restore. The secret scanner's existing redacted findings and manual triage remain part of review. [Candidate orchestration](../../.github/workflows/controlled-candidates.yml) · [Publication and attestation](../../.github/workflows/release-images.yml)

Preparation builds a complete candidate set under the existing four-image evidence policy. A separate deployment proposal selects which of those images to replace. For an `frontend` release the executor targets Compose `edge` only. Backend, ML, PostgreSQL and monitoring retain their existing images and containers. The proposal includes inherited digests and their original source commits, so a newer candidate cannot stand in for the bytes staying on the VM. [Controlled production workflow](../../.github/workflows/controlled-production.yml)

## Inputs and approvals

- `candidate_run`: the ID of a successful `controlled-candidates.yml` run from `develop` in this repository. Failed or expired evidence is rejected.
- `baseline_run`: a successful previous controlled deployment receipt, or the candidate run for an independently commissioned byte-identical baseline. The VM compares the previous config digest of every application image with the running stack. An arbitrary caller-supplied image reference is insufficient.
- `components`: comma-separated typed component IDs, such as `frontend`, `backend,frontend` or `ml-inference`.
- `mode`: `dry-run` by default. This produces the report and never enters `production`. `deploy` holds at `production` only if the effective-stack gate and enable flag permit it.

Planning reruns the existing isolated Compose suite on the exact mixed image set and refreshes the four raw image scans. Shared thresholds remain the same: any Critical, High or unsupported OS in an effective image gives `NO-GO`. Unselected versions remain in the assessment because they remain public. Archived OpenVEX is retained for review and its statements have no filtering effect. Compatibility imports the fixture's Liquibase history and rejects a different backend changelog tree. [Release policy](public-release/RELEASE_PROCESS.md)

The immutable release manifest includes component source and config digests, SBOM, raw scan and provenance hashes, quality receipts, migration status, exact selected services and previous image references. The job summary names the sealed SHA-256. The protected job retrieves the artifact by its exact ID, verifies its attestation and hash, checks the GitHub approval record and compares current `main` and `develop` refs with the reviewed revisions. A rejected review, rerun, changed manifest, expired scan or advanced branch requires a new plan and approval. The environment and approval checks also run on the VM. [GitHub environments](https://docs.github.com/en/actions/reference/workflows-and-actions/deployments-and-environments)

## GitHub and GCP settings required before activation

1. Protect `develop` and `main` through reviewed merges, and require review for the CD definitions and executor. Install the reviewed `controlled-production.yml` and its deployment tooling on default branch `main`. Keep the application build on `develop`. A manual workflow must exist on the default branch. [GitHub manual triggers](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/manually-run-a-workflow)
2. Verify Environment `production`: sole reviewer `cherrySunset`, only the `main` branch, admin bypass disabled. Self-review remains allowed because the sole owner may dispatch the request and must still explicitly approve the job. Verify the environment via its API after setup. `cd-approval-rehearsal` has only the implementation branch and the same reviewer. Its job holds a synthetic manifest and cannot access GCP.
3. Keep the repository variable `TEAMAI_CD_ENABLED` unset until review and commissioning. Set it to `true` only when enabling the production job. First configure the `production` Environment variables `TEAMAI_CD_WIF_PROVIDER`, `TEAMAI_CD_SERVICE_ACCOUNT`, `TEAMAI_CD_GCP_PROJECT`, `TEAMAI_CD_GCP_ZONE` and `TEAMAI_CD_SSH_HOST_KEYS`. Confirm the existing VM zone and verify its pinned public SSH key out of band for `compute.<instance-id>`. Bind the OIDC provider to repository ID `1432168958`, subject `repo:OOO-Vector/Diplom:environment:production`, ref `refs/heads/main`, and workflow ref `OOO-Vector/Diplom/.github/workflows/controlled-production.yml@refs/heads/main`, using the actual claim values from the reviewed workflow. Restrict IAP and non-admin OS Login to the dedicated deploy principal and target VM. No application credentials belong in Actions. [GitHub OIDC for GCP](https://docs.github.com/en/actions/how-tos/secure-your-work/security-harden-deployments/oidc-in-google-cloud-platform)
4. On `teamai-production`, confirm the existing Compose invocation and protected env paths. Install a root-owned wrapper `/usr/local/sbin/teamai-controlled-rollout` and its reviewed Python modules. Use a restrictive sudo rule granting the deploy principal this wrapper only, with no arbitrary Docker group access, arbitrary arguments or forwarded environment. The wrapper accepts only `--apply sha256:…` and the manifest on stdin. The host needs read-only GitHub artifact/approval verification and digest pull access. Any credential used for them stays root-managed on the VM. Configure the [disabled host example](../../deployment/controlled-cd/host.example.json) at `/etc/teamai/cd/host.json` after review.
5. Commission a known-good baseline and bind all normal invocations to the root-owned `/etc/teamai/cd/active-images.env` as the final env overlay. Use canonical `KEY=digest-reference` lines for the four image pins, sorted by component ID. Compare live config IDs and the immutable registry references to the attested baseline. The legacy `adae4fd` publication predates CD attestations. It cannot be silently imported as a new verified candidate. Establish a signed, byte-identical baseline and resolve current Release Gate findings before enabling any production apply. Host configuration must explicitly set `enabled: true` after those checks.

Repository and host enablement are independent controls. An approval alone does not satisfy the Release Gate. A job that cannot verify protection rules or its owner review stops before cloud auth.

## Rollout, rollback and dry run

The executor serializes releases locally, verifies a signed manifest and GitHub approval and matches the live project against the previous images. It compares resolved Compose models and permits only selected image changes. It saves the previous pin file, approved manifest and before/after container, mount and port snapshots in a root-owned release history. It pulls only selected immutable refs and runs `up -d --no-deps --no-build --pull never --wait` with exact selected service names. Unselected services must retain their container ID, image, mount, port and start time. The executor checks trusted HTTPS, the unauthenticated API boundary and private actuator exposure.

For application rollback, it reuses locally available previous digest pins, repeats the same scoped Compose command and checks health. A pending record survives a crash or failed rollback and blocks further releases until the owner reconciles actual container state with `previous.env` and `next.env`. No volume deletion, database restoration or migration rollback is invoked. PostgreSQL replacement and changed Liquibase trees produce `NO-GO` in this initial executor. A same-tree backend release also compares the live Liquibase history with the exact fixture manifest before starting. Use the existing separately reviewed logical-backup and restore procedure for DB cutovers. [Database migration procedure](public-release/POSTGRES_ALPINE_MIGRATION.md)

Use the [read-only example manifest](../../deployment/controlled-cd/example-release-manifest.json) and `python -m unittest discover -s deployment -p 'test_*.py'`. The example has synthetic image IDs, `dry_run: true` and a blocked retained ML image. The hosted rehearsal freezes an artifact and its hash, waits for owner review in a sandbox environment, then verifies hash and approval receipt without production credentials. Review the real dry-run report on `main` using `mode=dry-run` after the workflow is registered. Production deploy, source promotion and VM provisioning remain separate authorized actions.

In [rehearsal run 49298943743](https://github.com/OOO-Vector/Diplom/actions/runs/49298943743) at `0f509dbfa1f1e1f04073f94b25bf252a39e8246a`, the fixture job passed, GitHub held the second job at `cd-approval-rehearsal`, and `cherrySunset` explicitly approved it. The [approved job](https://github.com/OOO-Vector/Diplom/actions/runs/49298943743/job/151685853359) verified the owner review and the exact fixture manifest SHA-256 `b6fcb78c0969ede0e7467097001b43af9bf54d473f1e2bbd2d2d59b9e6710472`. This run did not use a production credential, build or publish application images, or connect to a VM.

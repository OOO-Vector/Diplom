# Candidate artifacts and public approval are separate

The manual `release-images.yml` workflow builds/scans candidate images and may publish them for controlled private acceptance. It never deploys them. The default images retain public release blockers; publication is not a waiver.

| Stage | Required evidence | Result |
| --- | --- | --- |
| Build and scan | Exact source revision, candidate labels, single-platform image archive, config digest/layer identities, full Trivy report and current-at-scan DB metadata for each of four components | Scan/process failure or incomplete/mismatched evidence fails the job. No candidate publication. Partial reports are retained for diagnosis. |
| Candidate publication | Complete evidence uploaded successfully; operator selected `publish=true`; local image identities still match; each pushed registry manifest matches the scanned config digest | Explicit candidates published under `/candidates/`, with source/run/attempt tags and immutable digest references. Vulnerabilities remain visible. `deployment_authorized=false` always. |
| Public vulnerability screen | Same complete evidence, unexpired vulnerability database, no Critical/High findings or end-of-support OS | `--purpose public` is the CLI default. Blockers return nonzero and `NO-GO`. Clean results only return `REQUIRES_APPROVAL`. |
| Public deployment approval | Release-owner decision for exact digests, current reports, private acceptance, database restore/compatibility, capacity and public acceptance checklist | Separate operator approval and deployment procedure. No workflow in this change performs this stage. |

## Evidence and identities

For each component, the workflow saves one Docker archive and records its SHA-256, config digest, layer diff IDs, local Docker ID, source revision and candidate reference **before** invoking Trivy. Trivy must complete successfully with all packages/severities included. The validator rejects missing reports/identities/DB metadata, wrong config/layers, missing package inventories, malformed vulnerabilities, mixed revisions and stale-at-scan databases. The archive is then disposable; the identity record and full reports remain.

`candidate-assessment.json` contains counts for every severity, report hashes and the independent public disposition. The workflow uploads all JSON evidence before logging into GHCR. A failed evidence upload prevents publication too. No severity filtering, ignore-unfixed option, ignore file or `continue-on-error` is used.

Each workflow attempt builds a distinct tag:

```text
ghcr.io/OWNER/REPOSITORY/candidates/COMPONENT:candidate-SOURCE_SHA-RUN_ID-RUN_ATTEMPT
```

`io.teamai.release.status=candidate` and OCI source/revision labels are embedded in each image. The publication helper checks every local image before pushing any, then verifies each immutable registry manifest's config digest against its scan record. `candidate-publication.json` records exact `name@sha256:...` references and remains `complete=false` if any push/verification fails. Preserve partial publication evidence; it does not authorize an incomplete set.

Registry tags can be moved by an authorized registry writer; only digest references are immutable. Never use a mutable tag as acceptance/deployment identity. Evidence artifacts have 45-day retention; archive the approved evidence before expiry if longer retention is needed. Losing evidence means it must be regenerated, not presumed valid.

## Why publication cannot deploy

The workflow has only repository-read and package-write permissions. It has no deployment/cloud/VM credentials, no environment or ingress mutation, no Compose/SSH command, and no deployment job or downstream deployment trigger. It writes a separate candidate package namespace and never updates old release tags, production environment files, registry `latest` tags or deployed containers. Private acceptance is a separate explicit operator action. External automation must not treat this candidate namespace as a production release channel.

Selecting `publish=true` explicitly approves uploading the scanned **candidate artifacts**, including known findings. It does not assert that they are safe for public access. The workflow summary prints the public disposition and candidate-only warning; a green candidate job is not GO.

## Commands

The workflow runs the evidence validator with the explicit candidate purpose:

```bash
python deployment/check-release-scans.py EVIDENCE_DIRECTORY --purpose candidate
```

The later public review uses the strict default (or explicit `--purpose public`):

```bash
python deployment/check-release-scans.py EVIDENCE_DIRECTORY --purpose public
```

Do not pass `--purpose candidate` as a public approval check. Even a clean public check leaves `deployment_authorized=false`. The owner must record approval separately with commit, four digests, report hashes, DB timestamps and acceptance evidence. The existing public NO-GO policy is not weakened by this distinction.

For a build-only run, choose `publish=false`. A later run with publication enabled builds/scans a new candidate set; it does not silently reuse or promote unverified bytes. For private/public rollback and the Alpine volume boundary, see [DEPLOYMENT.md](DEPLOYMENT.md).

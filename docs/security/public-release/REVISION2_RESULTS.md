# PR #96 candidate release revision results

Recorded on 2026-12-05. Public deployment remains **NO-GO** for the existing release images with unresolved release-blocking findings. No deployment, production-secret change, public ingress change or registry publication was performed during this revision.

The release workflow now builds and scans exact candidate images, preserves full reports before publication, and permits explicitly marked candidates to be published for controlled private acceptance despite recorded vulnerabilities. Missing or invalid scan evidence fails publication closed. Publication verifies local image identity and remote immutable manifest/config identity, records partial failures, and grants no deployment authorization. Public assessment remains a separate strict gate and requires subsequent owner approval. See [release process](RELEASE_PROCESS.md).

Validation:

- 12 release-gate tests pass, covering vulnerable versus clean candidates, malformed/missing evidence, stale database evidence, image/layer identity, package inventory, end-of-life OS, candidate labels, changed local images, remote manifest mismatch and partial push failure. Registry operations in these tests are mocked.
- Native actionlint 1.7.7 accepts the revised workflow with no diagnostics.
- Full experimental scans are retained as compressed JSON, with raw SHA-256 values and counts in [scan-summary.json](evidence/revision2/scan-summary.json); [findings.csv](evidence/revision2/findings.csv) preserves all severities. No ignore rule or vulnerability suppression was added.
- PostgreSQL Alpine trial: 0 Critical / 0 High, CVE-2026-6653 absent, 1 Unknown retained. This is scan evidence only; compatibility acceptance is incomplete.
- ML Alpine is incompatible with the frozen ONNX Runtime binary requirement. Bookworm base has 2 Critical / 33 High; its full runtime export and model acceptance did not complete. Distroless remains unvalidated.

Local disk exhaustion interrupted the database compatibility tests and ML export and left Docker unresponsive. Generated local artifacts were cleaned up; production was untouched. These interrupted checks are not reported as successes. Historical application/browser results in [TESTS.md](TESTS.md) apply to the original audit, not the experimental alternative images.

CI completion is not awaited; the user will report its outcome. Current results do not claim a successful hosted release workflow or published candidate set. Alternative-image details and remaining acceptance requirements are in [ALTERNATIVES.md](ALTERNATIVES.md).

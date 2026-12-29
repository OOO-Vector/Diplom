# Tempo CVE-2026-28377 attribution report

Draft for upstream review. Public Release Gate remains **NO-GO**. `deployment_authorized=false`.

## Trivy reports a signed Tempo security backport as affected through its Go pseudo-version

Trivy 0.74.0 with vulnerability database updated at `2026-12-18T13:11:18.336681352Z` reports CVE-2026-28377 (GHSA-ffqx-q65f-36jf) against the `tempo` executable. The affected package in the raw record is `github.com/grafana/tempo`, with installed version `v0.0.0-20261210095244-81b03def2c89+dirty`, fixed version `2.10.3`, and data source `ghsa`. The current raw severity is High. [GitHub advisory](https://github.com/advisories/GHSA-ffqx-q65f-36jf) · [Grafana advisory](https://grafana.com/security/security-advisories/cve-2026-28377/)

The candidate builds the exact verified upstream release commit `81b03def2c89a82c65402ac338ec5bfa943da85b` (Tempo v2.10.11). That commit descends from the verified release-branch backport `4aeafc237b8d9a8d62e45735131e8a89eb741a00`, which changes how the S3 SSE-C key is represented and adds `TestSSEConfigEncryptionKeyRedacted`. The upstream test passed during preflight. Trace ingestion, query and recovery also passed on image configuration ID `sha256:508dc584eddfdad2006d6d137b040b46274ea96ee9aa8e270f71c90f6f18bce8`. [Release source](https://github.com/grafana/tempo/commit/81b03def2c89a82c65402ac338ec5bfa943da85b) · [Backport](https://github.com/grafana/tempo/commit/4aeafc237b8d9a8d62e45735131e8a89eb741a00) · [Ancestry](https://github.com/grafana/tempo/compare/4aeafc237b8d9a8d62e45735131e8a89eb741a00...81b03def2c89a82c65402ac338ec5bfa943da85b)

The repository root declares the unsuffixed Go module `github.com/grafana/tempo`. Go did not resolve the tested `v2.10.11` or `v2.10.11+incompatible` as a version of that module from the public Go proxy. Native release checkout and build still produced the pseudo-version in `go version -m`. The newer Tempo 3.1.2 release examined also uses an unsuffixed module path and does not provide equivalent qualification for the working Collector dependencies, security pins or storage recovery. A later development revision using a major-version suffix would require fresh runtime qualification. [Tempo v3.1.2](https://github.com/grafana/tempo/releases/tag/v3.1.2) · [Go module version rules](https://go.dev/ref/mod#major-version-suffixes)

## Reproduce the scanner observation from retained evidence

Download and unpack [artifact 17247132850](https://github.com/OOO-Vector/Diplom/actions/runs/50341072892/artifacts/17247132850). The following commands need only the retained scan and build evidence.

```bash
set -euo pipefail
cd "$EVIDENCE"
sha256sum --check SHA256SUMS
jq '.Metadata | {ImageID, DiffIDs}' scans/tempo/trivy.json
jq -e '.Results[] as $r | ($r.Vulnerabilities // [])[] |
  select(.VulnerabilityID == "CVE-2026-28377") |
  {target: $r.Target, VulnerabilityID, PkgName, InstalledVersion,
   FixedVersion, Severity, DataSource}' scans/tempo/trivy.json
grep -F TestSSEConfigEncryptionKeyRedacted preflight/CVE-2026-28377-test.log
grep -F 81b03def2c89 binaries.json
```

CI run 50341072892 built repository merge revision `c3747c41f11f5cf858a61f2a89947e6771cffcae`. See [the recorded component job](https://github.com/OOO-Vector/Diplom/actions/runs/50341072892/job/155293485997) for the exact build invocation and full security evidence. A new build may produce a different configuration ID. The artifact binds the scan, SBOM, build metadata and runtime checks to the candidate above.

## Requested upstream outcome

Review the Go advisory data and Trivy version matching for this module. Identify a supported mapping from the fixed release-branch backport to its Go pseudo-version range, retaining detection for genuinely affected versions and other branches. Please confirm whether the correction belongs in the advisory range, the package identification or both. The Go vulnerability record notes that affected ranges have yet to be mapped to Go modules. Keep the existing record in the local release gate until a fresh raw scan confirms the upstream correction or an authenticated replacement passes qualification. [Go vulnerability record](https://go.googlesource.com/vulndb/+/refs/heads/master/data/osv/GO-2026-5359.json)

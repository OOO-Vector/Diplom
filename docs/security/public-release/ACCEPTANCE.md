# Public release acceptance and Google review checklist

Status: **NO-GO**. Checked items below describe this audit's evidence; unchecked items require the release owner/operator. No live VM or Search Console change was performed.

## Release acceptance

- [x] Ordinary email/name/password registration retained; no invitation, guest mode, CAPTCHA, mandatory verification or identity-provider dependency.
- [x] Global persistent daily AI spending guard retained; no lifetime AI quota added; evaluator mode defaults to false.
- [x] Actual candidate images rebuilt and scanned with current vulnerability DB; full before/after reports retained without suppression.
- [x] Authentication hashing admission bounded across login and registration; failure releases capacity and returns 429.
- [x] Backend tests, real PG16 migrations, security protocol tests, frontend build/tests/browser auth checks, ML tests and isolated coverage measured.
- [ ] Resolve remaining Critical/High findings with supported compatible remediation and fresh scans. Public deployment remains blocked; complete scanned candidates may be published for private acceptance under the separate [candidate process](RELEASE_PROCESS.md).
- [ ] Complete fresh containerization workflow and review all artifacts on the exact release commit.
- [ ] Verify actual deployed PostgreSQL OS/collation version, pgvector, named volume, backup and independent restore; retain old image digests.
- [ ] Verify HTTPS certificate issuance/renewal on staging ACME, exact public Origin, private backend/DB/ML/telemetry ports, and read-only key/cache mounts.
- [ ] Verify current model prices against configured reserve rates and approve the daily spending amount; test concurrent reservations and midnight behavior. Alert on budget exhaustion and provider billing discrepancies.
- [ ] Confirm VM capacity, bounded disk/log retention and monitoring/response to account farms, storage growth, 429s and overload. Restarting a single-instance limiter resets its windows.
- [ ] Reproduce public-facing registration/login/logout/refresh, project and nested-object isolation, upload bounds, assistant citations and review-before-publication with dedicated acceptance data.
- [ ] Confirm real GitHub installation authorization, callback, signed-webhook synchronization and rejection of an unauthorized user using the separate live acceptance evidence. Do not overwrite that task's reports.
- [ ] Confirm Search Console verification response remains byte-exact after edge recreation and unknown verification filenames return 404.
- [ ] Operator explicitly records GO and then changes ingress through the established deployment process. This audit does not authorize or perform that change.
- [ ] Before private candidate acceptance, verify the exact registry digest against the publication manifest and its complete scan reports; retain candidate status and do not repoint production tags, env files or volumes.

## Google Safe Browsing evidence

The source and production-build browser tests show Team AI Orchestrator branding and an independent-project explanation; the forms request this application's credentials. Login/register send credentials only to the same-origin HTTPS `/api/v1/auth/*` endpoints. Tests reject auth redirects and HTTP submission. No Google/GitHub password form or third-party credential collection was found. GitHub OAuth is an explicit repository integration flow. Fonts/assets are bundled locally; the CSP permits the established GitHub API callback request. Frontend production dependency audit has zero reported vulnerabilities at audit time.

This establishes behavior of the reviewed candidate, **not the current live domain's reputation or absence of compromise**. The domain was not publicly crawled, Search Console findings were not accessed, and no security review was submitted. Do not claim the warning has been resolved.

- [ ] In the domain owner's Search Console, record the exact Security Issues category, discovery date and example URLs. Examples may not be exhaustive.
- [ ] Preserve the existing verification HTML file and `SEARCH_CONSOLE_DIRECTORY` mount; record HTTP status, content and ownership verification after deployment/recreation.
- [ ] Compare the live login/register pages and static asset hashes with the reviewed release. Check every reported URL, redirect chain and unexpected script under representative user-agent/referrer conditions.
- [ ] Capture redacted screenshots showing application name, independent-project explanation, password guidance and explicit GitHub integration purpose. Never attach actual credentials/tokens/cookies.
- [ ] Capture a sanitized network trace proving credentials go only to the same-origin HTTPS auth API, no credential-bearing redirect is followed, and no unauthorized third-party requests occur. Include response security headers and a valid certificate chain.
- [ ] Investigate and remove any injected content, unauthorized redirects, domain/DNS changes or compromised deployment credentials if observed. Do not describe a source-code review as a live compromise investigation.
- [ ] After all reported issues are corrected, manually request review explaining the specific issue, concrete changes, deployed revision/date and test evidence. State remaining uncertainty honestly; do not promise a resolution date or repeatedly resubmit while pending.

Google's [Security Issues report guidance](https://support.google.com/webmasters/answer/9044101?hl=en) is the authoritative review procedure. The owner should use that report to establish status; a browser warning's absence in one session does not establish clearance.

# Release security

Use reviewed immutable images, exact HTTPS Origin, protected JWT files and the PostgreSQL application role. Caddy proxies only the documented API prefix and blocks Actuator. PostgreSQL and inference have no host port. Use protected files for private keys and never pass provider secrets to the frontend build. Rotate JWT, provider and database credentials in a coordinated maintenance window, updating both service configuration and database roles before resuming traffic.

[Backend audit](../backend/SECURITY_AUDIT.md) records unresolved OS findings. The production workflow scans the newly built images. Review the attached reports and obtain a release security decision before external exposure. No hosting or GHCR authorization is inferred from this package.

## Built-image scan results

Trivy 0.74.0 scanned image archives from revision `b01aca4ea5fea38a2218735672e4de612d9f2c86`. Counts are scanner matches across package and binary targets.

| Image | Critical | High |
| --- | ---: | ---: |
| Backend | 0 | 0 |
| Frontend and Caddy | 0 | 9 |
| PostgreSQL | 4 | 125 |
| ML | 2 | 35 |

Critical IDs in PostgreSQL are CVE-2023-45853, CVE-2025-68121, CVE-2025-7458 and CVE-2026-6653. The ML scan reports CVE-2023-45853 and CVE-2025-7458. Full-image counts differ from the earlier base-layer scans because the release scans include additional targets. Resolve these findings using compatible patched images or obtain a documented applicability and release decision. [Full reports](https://github.com/OOO-Vector/Diplom/actions/runs/47240348305/artifacts/15790278404)

# Release security

Use reviewed immutable images, exact HTTPS Origin, protected JWT files and the PostgreSQL application role. Caddy proxies only the documented API prefix and blocks Actuator. PostgreSQL and inference have no host port. Use protected files for private keys and never pass provider secrets to the frontend build. Rotate JWT, provider and database credentials in a coordinated maintenance window, updating both service configuration and database roles before resuming traffic.

[Backend audit](../backend/SECURITY_AUDIT.md) records unresolved OS findings. The production workflow scans the newly built images. Review the attached reports and obtain a release security decision before external exposure. No hosting or GHCR authorization is inferred from this package.

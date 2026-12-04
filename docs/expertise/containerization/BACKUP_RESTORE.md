# Backup and restore

Run pg_dump with custom format using the isolated migration account connection and retain a consistent archive. Encrypt archives at rest, restrict read access, record the source digest and schema revision, and set retention with the data owner. Provision the expected roles in an independent PostgreSQL 16 + pgvector instance, then run pg_restore --exit-on-error and verify Liquibase history, grants, application data and vector references before any cutover.

The [verification script](../../../deployment/verify.sh) restores into an independent database in a disposable PostgreSQL container and compares a stored probe, Liquibase change count and vector extension. Production backup retention and cutover need operator approval.

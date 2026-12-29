# Containerization and production deployment

The production overlay packages the existing React build and Caddy ingress together. Spring Boot and FastAPI remain separate runtime boundaries. PostgreSQL 16 plus pgvector provides durable application storage. Monitoring remains optional.

The current develop frontend is a packaging baseline. The integration branch requires repeat acceptance after merge. No exact university rubric was found in the repository. The [matrix](../CONTAINERIZATION.md) maps engineering targets and Issue #63.

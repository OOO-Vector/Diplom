# Container topology

```mermaid
flowchart LR
  Browser -->|HTTPS| Edge["Caddy + React static files"]
  Edge -->|HTTP proxy /api/v1| Backend["Spring Boot, JWT key mount"]
  Backend -->|App and Liquibase roles| DB["PostgreSQL 16 + pgvector"]
  Backend -->|Internal DNS| ML["FastAPI / EXP-15, read-only NLI cache"]
  DB --> Data[(Database volume)]
  Edge --> TLS[(TLS state volume)]
  Backend -. optional telemetry .-> Monitoring
  ML -. optional telemetry .-> Monitoring
```

Only Caddy publishes ports in the production baseline. PostgreSQL starts before the backend. The inference service binds to the internal ML network and exposes readiness only there. Enabled external providers use the backend's outbound access.

# DB-GIT — Repository connections and remote effects (017)

Migration 017 preserves the existing connection, issue, job and outbox records. A partial unique index selects one current connection per project. Repository ID and installation ID are immutable for each connection row. Replacements retain previous rows and their mappings. A connection inherited from 016 has no verification timestamp and requires fresh verification before outbound use.

`github_authorization_attempts` stores a SHA-256 state digest, project, actor, action, installation, repository and replacement revision. The PKCE verifier is AES-256-GCM encrypted with the state digest as associated data. A successful claim clears the verifier even if the provider subsequently fails. Terminal snapshots support exact authorized replay. Outstanding attempts expire after five minutes and consumed entries are retained for 24 hours.

The existing `github_issues` table tracks reserved, unknown, rejected and confirmed creation separately from remote state. The repository ID is derived from the connection and enforced by a foreign key. Unique repository/task and repository/issue identifiers span installation history within a project. `github_publication_items` and `github_relationship_effects` retain the selected nodes and relation outcomes for a specific publication or frozen revision. Insert guards verify project, backlog, task and relation scope. History references task snapshots so a no-effect release can allow further edits. Legacy mappings lacking sufficient identity remain uncertain.

`github_webhook_deliveries` records only the delivery UUID, event name, body digest and receipt time. Its primary key serializes concurrent duplicate deliveries. The receipt and mapping updates share a transaction. The application cannot update or delete receipt rows. The guides and schema tests distinguish durable local reservations from external effects, whose outcomes may be uncertain.

Run `./gradlew schemaTest` from `backend/` with Docker. The migration suite checks clean install, populated upgrade from 016, historical checksums, scoped references, repository-wide uniqueness and application grants.

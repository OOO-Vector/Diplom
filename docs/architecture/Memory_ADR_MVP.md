# Shared Project Memory and ADRs

The Spring Boot Memory module implements the [knowledge and decision API](../api/openapi.yaml), using existing project authorization, Problem Details and operation workers. Members and Owners can write proposals and manual knowledge in active projects. Existing access rules conceal foreign projects and constrain archived projects to reads.

## Decisions and source versions

Decision keys are unique per project. Proposal versions have immutable content and ordered, exact source references. Creating a version locks the project and decision, checks the aggregate revision from If-Match, and inserts the next version in the same transaction. An accepted version remains current until the future review workflow supersedes it. The database supports proposed, accepted, rejected, revision_requested and superseded version states.

The frontend architecture draft describes a combined decision POST, an inline version history and code/currentVersionId fields. The approved OpenAPI uses separate version routes, decisionKey and latestVersionId/currentApprovedVersionId. The backend follows the OpenAPI. Its manual knowledge API defines source creation and version reads. The module has an internal, revision-checked append command for manual documents. A public append contract remains to be approved.

Source versions carry immutable content, checksum, title and exact provenance. Specification imports and Planning writes create snapshots in the same database transaction. Structural task and dependency edits capture the final backlog revision and retire deleted task sources. Historical citations resolve by source, version and optional chunk ID. They retain the original excerpt across reindexing or source replacement.

## Indexing and retrieval

Indexing uses context_indexing operations keyed to an exact source version. With an EmbeddingProvider bean, creation of a manual source queues indexing and eligible sources can be indexed or reindexed explicitly. The default runtime persists sources as pending and returns the contracted 503 for explicit indexing. System snapshots are available for explicit indexing. The worker passes its remaining budget to the provider and validates one finite, nonzero 1536-dimensional text-embedding-3-small vector per chunk. JTokkit 1.1.0 uses cl100k_base with a 500-token target and 100-token overlap within byte, code-point and chunk-count bounds. The operation lease fences a single transaction that records the chunks and activates the complete generation. Old citations remain available. Failed reindexing preserves the prior usable generation for the same version.

The internal Context Engine verifies active membership and filters project, source restrictions, purpose, current snapshots and model compatibility before cosine ranking. Conflict checks can retrieve current approved ADRs. Ranking is deterministic on ties, returns at most five passages, and uses explicit query, candidate, context and execution budgets. Empty eligible knowledge, insufficient results, unavailable providers and incomplete required evidence have distinct outcomes. Project text is untrusted data and the engine grants it no execution authority.

Real embedding integration, conflict inference and explanations, Owner review with conflict freshness checks, the assistant and destructive retention remain future work. See the [database supplement](../../database/docs/DB-ADR_Memory_Versions.md) for migration and grant details.

# API-to-database mapping

Baseline is Liquibase 001–013, with 29 domain tables. This table maps the contract to existing persistence.

| Resource and requirements | Existing tables and guarantees |
|---|---|
| Users and access, FR-AUTH-001–006, DEC-02 | `users.email` case-insensitive uniqueness, `password_hash`, `is_active`. `refresh_token_families.expires_at/revoked_at` and `refresh_sessions.token_hash/consumed_at/replacement_id` enforce digest identity and family integrity in 013. |
| Projects and membership, FR-PRJ-001–007 | `projects.status`, `project_members(project_id,user_id,role)`, unique Owner plus deferred ownership trigger. |
| Specifications, FR-DEC-001–003 | `specifications(project_id,version,uploaded_by,title,original_filename,content,status)`. Unique project/version. |
| Operation polling/retry and asynchronous submissions, FR-AGT-001–007, FR-DEC-011, NFR-REL-003–005 | `ai_operations` stores project, actor, four AI types, status/timing/token constraints and error message. `outbox_events` stores JSON envelope, retry counters, due time, project dedup key and status. |
| Backlog and task graph, FR-DEC-004–016, NFR-AI-001/002 | `backlogs(specification_id,project_id,version,status,approved_at)`, composite same-project spec FK, unique specification/version. `tasks` same-backlog deferred parent FK and self-parent check. `task_dependencies(blocking_task_id,blocked_task_id)` same-backlog FKs and migration 010 DAG check. |
| GitHub connection, publication, mappings, reconciliation and ingestion, FR-GIT-001–003/005–012 | `github_connections` unique project and positive installation/repo IDs. `github_issues` scoped through project, connection, backlog and task, unique task/repo mapping and remote issue identifiers. |
| Decision identity, exact version and review history, FR-MEM-007–010, FR-CON-007–009 | `architectural_decisions(project_id,decision_key,status)`, unique project key. `decision_versions(decision_id,version,context_text,decision_text,rationale,consequences)`, unique decision/version. `decision_resolutions` requires two distinct decisions in one project. |
| Knowledge sources, citations and Context Engine, FR-MEM-001–006/011–015, FR-CE-01 | `knowledge_sources` binds to spec or decision identity according to source type. `knowledge_chunks(source_id,chunk_index,content,embedding,embedding_model)` has unique ordered chunks and compatibility metadata only. |
| Conflict checks, FR-CON-001–011, FR-ML-009 | `conflict_checks` binds to exact proposal and operation and has a non-null ternary result. `conflict_evidence`, `ml_predictions` bind compared decision/version in the same project and model, with optional score in [0,1]. Existing checks require explanation for some results. |
| Internal inference, FR-ML-001–012 | `ml_datasets`, `ml_training_examples`, `ml_models` store version, checksum, artifact reference, seed, train config and selected metrics. |
| Private chat, FR-CHAT-001–008 | `chat_sessions(project_id,created_by)`, `chat_messages(project_id,session_id,sender,author_id,ai_operation_id)`, `chat_message_sources` same-project source/chunk/message references. |
| Analytics, FR-ANL-001–009, DEC-14 | `review_events(ai_operation_id,reviewer_id,outcome,duration_ms,corrections_count,reviewed_at)`, `activity_events` and `v_ai_review_stats`. View aggregates review rows across outcomes, with nullable measured duration. |

# API implementation register and operation traceability

Base `519a26b0042fe22a177de0f53374852e4d956c69`. `{project}` expands to `/api/v1/projects/{projectId}`. Status describes code and dependencies, independently of Issue closure.

API-G01 database persistence is available through migration 014 for DB-OPS (#32). OPS-01 implements polling and retry, with [bounded execution, lease recovery and provider metadata](../architecture/OPS-01_Operations.md). Domain submissions and result handlers remain separate. See the [database mapping](API_Database_Mapping.md).

| Module | IMPLEMENTED | PLANNED | REQUIRES_SCHEMA_CHANGES | REQUIRES_DECISION |
|---|---:|---:|---:|---:|
| Authentication | 5 | 0 | 0 | 0 |
| Users | 1 | 0 | 0 | 0 |
| Projects | 5 | 0 | 0 | 0 |
| Members | 4 | 0 | 0 | 0 |
| Specifications | 4 | 0 | 0 | 0 |
| Operations | 2 | 0 | 0 | 0 |
| Planning | 11 | 0 | 0 | 0 |
| GitHub | 10 | 0 | 0 | 0 |
| Memory | 14 | 0 | 0 | 0 |
| Conflict | 3 | 0 | 0 | 0 |
| Chat | 5 | 0 | 0 | 0 |
| Analytics | 2 | 0 | 0 | 0 |
| Internal ML | 3 | 0 | 0 | 0 |

The 19 original Core and Specification operations are IMPLEMENTED. The two Operations routes also have runtime support. OpenAPI retains their paths, schemas, statuses, headers and security and adds the readiness annotation. Core evidence routes through `CoreContractTests` and dedicated auth, project and membership tests. Specification evidence routes through `SpecificationTests`, `SpecificationMultipartHttpTests` and `SpecificationExtractorTests`. The requirement links on those operations are preserved.

Planning exposes ten backlog management operations and production decomposition. The default application returns 503 for new decomposition requests while the production adapter is disabled or lacks credentials. See the [Planning guide](../architecture/Planning_MVP.md).

GitHub exposes ten operations backed by Liquibase 017 and the durable jobs worker. Automated coverage uses a controlled HTTP fixture. Live verification is tracked by GIT-01. See the [GitHub integration guide](../architecture/GitHub_Integration_MVP.md).

| Implemented operation IDs | SRS | Source boundary |
|---|---|---|
| getCsrfToken, register, login, refresh, logout, getCurrentUser | FR-AUTH-001–006, DEC-02 | Core auth/user controllers and dedicated browser/security chains |
| listProjects, createProject, getProject, updateProject, archiveProject | FR-PRJ-001–003/006, FR-AUTH-004/005 | Core project controller and project access guard |
| listMembers, addMember, removeMember, transferOwnership | FR-PRJ-004/005/007 | Core members controller and atomic ownership transfer |
| uploadSpecification, listSpecifications, getSpecification, getSpecificationText | FR-DEC-001–003, FR-AUTH-005 | Planning specification controller, extractor and immutable version storage |

| Operation ID | Method and resource | Status | Schema and decision references | SRS |
|---|---|---|---|---|
| getProjectOperation | GET {project}/operations/{operationId} | IMPLEMENTED | Migration 014, OPS-01 | FR-AGT-001, FR-AGT-002, FR-AGT-003, FR-AGT-004, FR-AGT-005, FR-AGT-006, FR-AGT-007, FR-DEC-011, FR-CHAT-008, NFR-REL-005 |
| retryProjectOperation | POST {project}/operations/{operationId}/retries | IMPLEMENTED | Migration 014, OPS-01 | FR-AGT-005, FR-CHAT-008, NFR-REL-004 |
| startDecomposition | POST {project}/specifications/{specificationId}/decompositions | IMPLEMENTED | Migrations 014–015, optionally enabled OpenAI provider | FR-DEC-004, FR-DEC-005, FR-DEC-006, FR-DEC-007, FR-DEC-010, FR-DEC-011, FR-DEC-012, FR-DEC-016, FR-AGT-001, FR-AGT-002, FR-AGT-003, FR-AGT-004, FR-AGT-005, FR-AGT-006, FR-AGT-007 |
| listBacklogs | GET {project}/backlogs | IMPLEMENTED | Migrations 015–016 | FR-DEC-010 |
| getBacklog | GET {project}/backlogs/{backlogId} | IMPLEMENTED | Migrations 015–016 | FR-DEC-008, FR-DEC-009, FR-DEC-010, FR-DEC-011, FR-DEC-012, FR-DEC-013, FR-DEC-014, FR-DEC-015 |
| createBacklogTask | POST {project}/backlogs/{backlogId}/tasks | IMPLEMENTED | Migrations 015–016 | FR-DEC-008, FR-DEC-009, FR-DEC-010, FR-DEC-011, FR-DEC-012, FR-DEC-013, FR-DEC-014, FR-DEC-015 |
| getBacklogTask | GET {project}/backlogs/{backlogId}/tasks/{taskId} | IMPLEMENTED | Migrations 015–016 | FR-DEC-008, FR-DEC-009, FR-DEC-010, FR-DEC-011, FR-DEC-012, FR-DEC-013, FR-DEC-014, FR-DEC-015 |
| replaceBacklogTaskStructure | PUT {project}/backlogs/{backlogId}/tasks/{taskId} | IMPLEMENTED | Migrations 015–016 | FR-DEC-008, FR-DEC-009, FR-DEC-010, FR-DEC-011, FR-DEC-012, FR-DEC-013, FR-DEC-014, FR-DEC-015 |
| deleteBacklogTask | DELETE {project}/backlogs/{backlogId}/tasks/{taskId} | IMPLEMENTED | Migrations 015–016 | FR-DEC-008, FR-DEC-009, FR-DEC-010, FR-DEC-011, FR-DEC-012, FR-DEC-013, FR-DEC-014, FR-DEC-015 |
| replaceBacklogDependencies | PUT {project}/backlogs/{backlogId}/dependencies | IMPLEMENTED | Migrations 015–016 | FR-DEC-006, FR-DEC-007, FR-DEC-013, FR-DEC-014, FR-DEC-015 |
| validateBacklog | POST {project}/backlogs/{backlogId}/validation | IMPLEMENTED | Migrations 015–016 | FR-DEC-007 |
| reviewBacklog | POST {project}/backlogs/{backlogId}/reviews | IMPLEMENTED | Migrations 014–016, API-D04 | FR-DEC-009, FR-DEC-015, FR-DEC-016, FR-ANL-002 |
| transitionBacklogTask | PATCH {project}/backlogs/{backlogId}/tasks/{taskId}/status | IMPLEMENTED | Migrations 015–016 | FR-DEC-014, FR-DEC-015 |
| startGitHubAuthorization | POST {project}/github/authorizations | IMPLEMENTED | API-G03, API-D02 (resolved) | FR-GIT-001, FR-GIT-002, FR-GIT-012 |
| getGitHubConnection | GET {project}/github/connection | IMPLEMENTED | API-G03 | FR-GIT-001, FR-GIT-002, FR-GIT-012 |
| connectGitHubRepository | POST {project}/github/connection | IMPLEMENTED | API-G01, API-G03, API-D02 (resolved) | FR-GIT-001, FR-GIT-002, FR-GIT-012 |
| replaceGitHubRepository | PUT {project}/github/connection | IMPLEMENTED | API-G01, API-G03, API-D02/D03 (resolved) | FR-GIT-001, FR-GIT-002, FR-GIT-005 |
| disconnectGitHubRepository | DELETE {project}/github/connection | IMPLEMENTED | API-G03 | FR-GIT-001, FR-GIT-005, DEC-06 |
| publishGitHubIssues | POST {project}/github/publications | IMPLEMENTED | API-G01, API-G02, API-G03, API-D14 (resolved) | FR-GIT-003, FR-GIT-005, FR-GIT-006, FR-GIT-007, FR-GIT-008, FR-GIT-009, FR-GIT-010, FR-GIT-011 |
| getGitHubPublication | GET {project}/github/publications/{publicationId} | IMPLEMENTED | API-G03 | FR-GIT-005, FR-GIT-006, FR-GIT-007, FR-GIT-008, FR-GIT-009, FR-GIT-010, FR-GIT-011 |
| listGitHubIssueMappings | GET {project}/github/issue-mappings | IMPLEMENTED | API-G03 | FR-GIT-005, FR-GIT-006 |
| startGitHubReconciliation | POST {project}/github/reconciliations | IMPLEMENTED | API-G01, API-G03 | FR-GIT-006, FR-GIT-007, FR-GIT-008, FR-GIT-009, FR-GIT-010, FR-GIT-011 |
| receiveGitHubWebhook | POST /api/v1/webhooks/github | IMPLEMENTED | API-G03 | FR-GIT-007, NFR-SEC-012 |
| listKnowledgeSources | GET {project}/knowledge-sources | IMPLEMENTED | API-G05 | FR-MEM-001, FR-MEM-002, FR-MEM-012, FR-MEM-013 |
| createKnowledgeSource | POST {project}/knowledge-sources | IMPLEMENTED | API-G01, API-G05 | FR-MEM-001, FR-MEM-002, FR-MEM-003, FR-MEM-004, FR-MEM-005, FR-MEM-012, FR-MEM-013 |
| getKnowledgeSource | GET {project}/knowledge-sources/{sourceId} | IMPLEMENTED | API-G05 | FR-MEM-001, FR-MEM-002, FR-MEM-012, FR-MEM-013 |
| listKnowledgeSourceVersions | GET {project}/knowledge-sources/{sourceId}/versions | IMPLEMENTED | API-G05 | FR-MEM-012, FR-MEM-013 |
| getKnowledgeSourceVersion | GET {project}/knowledge-sources/{sourceId}/versions/{sourceVersionId} | IMPLEMENTED | API-G05 | FR-MEM-012, FR-MEM-013 |
| indexKnowledgeSourceVersion | POST {project}/knowledge-sources/{sourceId}/versions/{sourceVersionId}/indexing-operations | IMPLEMENTED | API-G01, API-G05 | FR-MEM-003, FR-MEM-004, FR-MEM-005, FR-MEM-006, FR-MEM-012, FR-MEM-013, FR-MEM-014, FR-MEM-015 |
| createDecision | POST {project}/decisions | IMPLEMENTED | API-G04, API-G05 | FR-MEM-007, FR-MEM-008 |
| listDecisions | GET {project}/decisions | IMPLEMENTED | API-G04, API-G05 | FR-MEM-007, FR-MEM-008, FR-MEM-009, FR-MEM-010 |
| getDecision | GET {project}/decisions/{decisionId} | IMPLEMENTED | API-G04, API-G05 | FR-MEM-007, FR-MEM-008, FR-MEM-009, FR-MEM-010 |
| createDecisionVersion | POST {project}/decisions/{decisionId}/versions | IMPLEMENTED | API-G04, API-G05 | FR-MEM-007, FR-MEM-008, FR-MEM-009, FR-MEM-010 |
| listDecisionVersions | GET {project}/decisions/{decisionId}/versions | IMPLEMENTED | API-G04, API-G05 | FR-MEM-007, FR-MEM-008, FR-MEM-009, FR-MEM-010 |
| getDecisionVersion | GET {project}/decisions/{decisionId}/versions/{versionId} | IMPLEMENTED | API-G04, API-G05 | FR-MEM-007, FR-MEM-008, FR-MEM-009, FR-MEM-010 |
| reviewDecisionVersion | POST {project}/decisions/{decisionId}/versions/{versionId}/reviews | IMPLEMENTED | API-G04, API-G05, API-G06 | FR-MEM-009, FR-MEM-010, FR-CON-007, FR-CON-008, FR-CON-009, FR-CON-010, FR-CON-011 |
| listDecisionReviews | GET {project}/decisions/{decisionId}/versions/{versionId}/reviews | IMPLEMENTED | API-G04, API-G06 | FR-MEM-009, FR-CON-007, FR-CON-008, FR-CON-009 |
| startConflictCheck | POST {project}/decisions/{decisionId}/versions/{versionId}/conflict-checks | IMPLEMENTED | API-G01, API-G04, API-G05, API-G06 | FR-CON-001, FR-CON-002, FR-CON-003, FR-CON-004, FR-CON-005, FR-CON-006, FR-CON-010, FR-CON-011 |
| listConflictChecks | GET {project}/decisions/{decisionId}/versions/{versionId}/conflict-checks | IMPLEMENTED | API-G06 | FR-CON-005, FR-CON-006, FR-CON-007, FR-CON-008 |
| getConflictCheck | GET {project}/decisions/{decisionId}/versions/{versionId}/conflict-checks/{checkId} | IMPLEMENTED | API-G05, API-G06 | FR-CON-003, FR-CON-004, FR-CON-005, FR-CON-006, FR-CON-007, FR-CON-008, FR-CON-010, FR-CON-011, FR-ML-009 |
| createChatSession | POST {project}/chat-sessions | IMPLEMENTED | — | FR-CHAT-001 |
| listChatSessions | GET {project}/chat-sessions | IMPLEMENTED | — | FR-CHAT-001, FR-CHAT-002 |
| getChatSession | GET {project}/chat-sessions/{sessionId} | IMPLEMENTED | — | FR-CHAT-001, FR-CHAT-002 |
| listChatMessages | GET {project}/chat-sessions/{sessionId}/messages | IMPLEMENTED | API-G07 | FR-CHAT-001, FR-CHAT-002, FR-CHAT-003, FR-CHAT-004, FR-CHAT-005, FR-CHAT-006, FR-CHAT-007, FR-CHAT-008 |
| askChatQuestion | POST {project}/chat-sessions/{sessionId}/messages | IMPLEMENTED | API-G01, API-G05, API-G07 | FR-CHAT-001, FR-CHAT-002, FR-CHAT-003, FR-CHAT-004, FR-CHAT-005, FR-CHAT-006, FR-CHAT-007, FR-CHAT-008, FR-CE-01 |
| streamProjectAnalytics | GET {project}/analytics/events | IMPLEMENTED | Migration 025, full snapshot resync | FR-ANL-006, FR-ANL-007 |
| getProjectAnalytics | GET {project}/analytics | IMPLEMENTED | Migration 025, API-D04, DEC-14-R1 | FR-ANL-001, FR-ANL-002, FR-ANL-003, FR-ANL-004, FR-ANL-005, FR-ANL-006, FR-ANL-007, FR-ANL-008, FR-ANL-009 |
| getMlHealth | GET /health (internal) | IMPLEMENTED | — | FR-ML-008, NFR-MNT-006 |
| getMlReadiness | GET /ready (internal) | IMPLEMENTED | — | FR-ML-006, FR-ML-008, NFR-ML-008 |
| predictDecisionConflict | POST /predict (internal) | IMPLEMENTED | — | FR-ML-002, FR-ML-006, FR-ML-008, FR-ML-009, FR-ML-011 |

See [permissions and requirements beyond REST](API_Review.md), [schema gaps](API_Database_Mapping.md) and [resolved or pending decisions](API_Decisions.md).

[Memory and ADR MVP](../architecture/Memory_ADR_MVP.md) implements source and proposal management. Indexing and the internal Context Engine run with an embedding provider. Hitting the explicit indexing route in the default deployment returns the documented 503. Owner review validates settled, fresh evidence. Conflict submission can use the configured EXP-15 and Java embedding providers. Assistant generation and optional explanations can use the configured generative provider. See [Conflict and Assistant MVP](../architecture/Conflict_Assistant_MVP.md).

The assistant's new question and explicit retry routes share a per-user, per-project and instance-wide admission limit. The question and operation still commit together. See the [assistant API guide](../expertise/assistant/USER_GUIDE.md#api-workflow).

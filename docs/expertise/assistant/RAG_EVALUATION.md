# RAG evidence and evaluation scope

The existing production [Context Engine](../../../backend/src/main/java/com/teamai/orchestrator/memory/ContextEngine.java) uses compatible 1,536-dimensional `text-embedding-3-small` vectors in PostgreSQL 16 with pgvector. It ranks authorized chunks by cosine distance, prioritizes approved ADRs for assistant requests, limits candidates to 5,000 by default and bounds context to five passages and 2,500 tokens. Indexing uses CL100K, 500 tokens per chunk and 100-token nominal overlap with authorizations and generation fencing. Exact version references survive successful reindexing. [Versioning and indexing](../../architecture/Memory_ADR_MVP.md)

| Evidence | Observed outcome |
| --- | --- |
| [Historical live smoke](../../testing/GENERATIVE_LLM_LIVE_E2E_REPORT.md#private-chat) | Real OpenAI indexing, a sourced backup recommendation and one exact chunk citation. The unrelated office-rent question produced insufficient context and no citation rows. |
| [MemoryIntegrationTests](../../../backend/src/test/java/com/teamai/orchestrator/MemoryIntegrationTests.java) | Disposable PostgreSQL/pgvector with controlled vectors verifies project scope, bounded ranking, approved ADR priority, explicit partial evidence, compatible generation activation and citation stability. |
| [ConflictAssistantTests](../../../backend/src/test/java/com/teamai/orchestrator/ConflictAssistantTests.java) | Indexed specification content reaches the chat pipeline. Unknown citation IDs are rejected; private and historic citation boundaries are verified. |

The shortlist is based on rank and has no calibrated assistant similarity cutoff. Citation correctness and retrieval hit quality are different measures. The live smoke demonstrates these two cases under the recorded inputs and configuration, with no population-level retrieval estimate. The 100-document/page corpus and independently labeled retrieval measurements are deferred for the deadline. Precision@1/3/5, Recall@1/3/5, MRR and hit rate are unmeasured.

A future evaluation should freeze in-scope reusable documents and SHA-256 digests, independently label the exact source-version relevance of questions before retrieval, and score distinct source versions rather than counting repeated chunks as additional hits. Report unanswerable cases separately and distinguish retrieval ranking from answer correctness. Use an isolated project and obtain authorization before external embedding calls.


The current browser passes selected source IDs to the same server-side retrieval boundary. Supported indexed task snapshots and current approved decisions can be cited for read-only advice. A valid citation proves the referenced chunk exists in the retrieved set. Reviewers must check that the answer follows from it. [Browser workflow](USER_GUIDE.md)

package com.teamai.orchestrator;

import com.teamai.orchestrator.memory.ContextEngine;
import com.teamai.orchestrator.memory.SystemKnowledgeIndexing;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class MemoryUnavailableTests extends ProjectApiTestSupport {
    @Autowired ContextEngine contextEngine;
    @Autowired SystemKnowledgeIndexing systemIndexing;

    @Test void defaultRuntimePersistsNewDocumentsAndRejectsProviderDependentWork() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        var query=new ContextEngine.ContextQuery(project,owner.getId(),ContextEngine.Purpose.PROJECT,Set.of(),
                "Relevant context",ContextEngine.RetrievalBudget.defaults());
        assertEquals(ContextEngine.EvidenceStatus.EMPTY,contextEngine.retrieve(query,()->Duration.ofSeconds(1)).evidenceStatus());
        var root="/api/v1/projects/"+project+"/knowledge-sources";
        var created=mvc.perform(as(owner,body(post(root).header("Idempotency-Key","default-memory-source"),
                Map.of("title","Document","text","Manual content")))).andReturn().getResponse();
        assertEquals(201,created.getStatus(),created.getContentAsString());
        var source=json.readTree(created.getContentAsString());
        var version=source.get("latestVersion");
        assertEquals("pending",version.get("indexStatus").asString());
        assertTrue(version.get("indexOperationId").isNull());
        var indexed=mvc.perform(as(owner,post(created.getHeader("Location")+"/versions/"+version.get("id").asString()
                +"/indexing-operations").header("Idempotency-Key","default-no-embedding"))).andReturn().getResponse();
        assertEquals(503,indexed.getStatus(),indexed.getContentAsString());
        assertEquals(ContextEngine.FailureReason.UNAVAILABLE,assertThrows(ContextEngine.RetrievalFailure.class,
                ()->contextEngine.retrieve(query,()->Duration.ofSeconds(1))).reason());
        jdbc.update("""
                INSERT INTO specifications(id,project_id,uploaded_by,title,content,version)
                VALUES (?,?,?,'Deferred','System content',1)
                """,UUID.randomUUID(),project,owner.getId());
        assertEquals(0,systemIndexing.enqueuePending());
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM knowledge_source_versions WHERE project_id=?",Integer.class,project));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM ai_operations WHERE project_id=?",Integer.class,project));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM knowledge_index_generations WHERE project_id=?",Integer.class,project));
    }
}

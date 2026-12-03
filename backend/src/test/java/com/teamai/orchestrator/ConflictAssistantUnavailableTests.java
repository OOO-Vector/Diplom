package com.teamai.orchestrator;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

class ConflictAssistantUnavailableTests extends ProjectApiTestSupport {
    @Test void defaultRuntimePreservesPrivateCrudAndProposalsWithoutFabricatedOutcomes() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        String root="/api/v1/projects/"+project;
        var source=mvc.perform(as(owner,body(post(root+"/knowledge-sources").header("Idempotency-Key",UUID.randomUUID()),
                Map.of("title","Original","text","Unindexed project text")))).andReturn().getResponse();
        assertEquals(201,source.getStatus(),source.getContentAsString());
        var document=json.readTree(source.getContentAsString());
        var draft=mvc.perform(as(owner,body(post(root+"/decisions").header("Idempotency-Key",UUID.randomUUID()),
                Map.of("title","Proposal","context","Context","decision","Decision","rationale","Rationale","sourceReferences",
                java.util.List.of(Map.of("sourceId",document.get("id").asString(),
                        "sourceVersionId",document.get("latestVersion").get("id").asString())))))).andReturn().getResponse();
        assertEquals(201,draft.getStatus(),draft.getContentAsString());
        String version=draft.getHeader("Location");
        int unavailable=mvc.perform(as(owner,post(version+"/conflict-checks").header("Idempotency-Key",UUID.randomUUID())))
                .andReturn().getResponse().getStatus();
        assertEquals(503,unavailable);
        var rejected=mvc.perform(as(owner,body(post(version+"/reviews").header("Idempotency-Key",UUID.randomUUID())
                .header("If-Match","\"1\""),Map.of("outcome","approve")))).andReturn().getResponse();
        assertEquals(409,rejected.getStatus(),rejected.getContentAsString());
        assertEquals("CONFLICT_CHECK_REQUIRED",json.readTree(rejected.getContentAsString()).get("code").asString());

        var session=mvc.perform(as(owner,body(post(root+"/chat-sessions"),Map.of()))).andReturn().getResponse();
        assertEquals(201,session.getStatus(),session.getContentAsString());
        var ask=mvc.perform(as(owner,body(post(session.getHeader("Location")+"/messages")
                .header("Idempotency-Key",UUID.randomUUID()),Map.of("question","What can we verify?")))).andReturn().getResponse();
        assertEquals(503,ask.getStatus(),ask.getContentAsString());
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM chat_messages WHERE project_id=?",Integer.class,project));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM conflict_checks WHERE project_id=?",Integer.class,project));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM ai_operations WHERE project_id=?",Integer.class,project));
    }
}

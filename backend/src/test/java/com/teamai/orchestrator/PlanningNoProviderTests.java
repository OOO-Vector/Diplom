package com.teamai.orchestrator;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class PlanningNoProviderTests extends ProjectApiTestSupport {
    @Test void noConfiguredProviderReturnsUnavailableWithoutQueuingOrCreatingResults() throws Exception {
        var owner = actor();
        UUID project = create(owner), spec = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO specifications(id,project_id,uploaded_by,version,title,content)
                VALUES (?,?,?,1,'Example','Example')
                """,spec,project,owner.getId());
        var response = mvc.perform(as(owner,post("/api/v1/projects/"+project+"/specifications/"+spec+"/decompositions")
                        .header("Idempotency-Key","decomposition-00001"))).andReturn().getResponse();
        assertEquals(503,response.getStatus(),response.getContentAsString());
        assertEquals("SERVICE_UNAVAILABLE",json.readTree(response.getContentAsString()).get("code").asString());
        for (String table : java.util.List.of("ai_operations","outbox_events","backlogs","job_idempotency"))
            assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM "+table+" WHERE project_id=?",Integer.class,project));
    }
}

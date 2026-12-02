package com.teamai.orchestrator;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class GitHubUnavailableTests extends ProjectApiTestSupport {
    @Test void defaultRuntimeRejectsOutboundSetupAndWebhookWithoutCredentials() throws Exception {
        var owner=actor();
        var project=create(owner);
        var authorize=mvc.perform(as(owner,body(post("/api/v1/projects/"+project+"/github/authorizations"),
                Map.of("intent","connect","installationId","501","repositoryId","901")))).andReturn().getResponse();
        assertEquals(503,authorize.getStatus(),authorize.getContentAsString());
        assertEquals("GITHUB_VERIFICATION_UNAVAILABLE",json.readTree(authorize.getContentAsString()).get("code").asString());
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM github_authorization_attempts WHERE project_id=?",Integer.class,project));
        var delivery=mvc.perform(post("/api/v1/webhooks/github").contentType("application/json").content("{}")
                .header("X-GitHub-Delivery",UUID.randomUUID()).header("X-GitHub-Event","ping"))
                .andReturn().getResponse();
        assertEquals(503,delivery.getStatus(),delivery.getContentAsString());
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM github_webhook_deliveries",Integer.class));
    }
}

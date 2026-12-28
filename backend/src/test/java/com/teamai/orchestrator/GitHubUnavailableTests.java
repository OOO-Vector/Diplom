package com.teamai.orchestrator;

import com.teamai.orchestrator.operations.Operations;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@TestPropertySource(properties={"teamai.operations.worker-enabled=false","teamai.github.app-id=",
        "teamai.github.private-key-file=","teamai.github.state-key=","teamai.github.webhook-secret=",
        "spring.datasource.hikari.maximum-pool-size=2"})
class GitHubUnavailableTests extends ProjectApiTestSupport {
    @Autowired Operations operations;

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

    @Test void restartWithoutCredentialsCanDrainPreviouslyReservedPublication() throws Exception {
        var owner=actor();
        var project=create(owner);
        UUID connection=UUID.randomUUID(), specification=UUID.randomUUID(), backlog=UUID.randomUUID();
        UUID job=UUID.randomUUID(), task=UUID.randomUUID(), event=UUID.randomUUID();
        jdbc.update("""
                INSERT INTO github_connections(id,project_id,connected_by,installation_id,repository_id,
                    repository_owner,repository_name,verified_at)
                VALUES (?,?,?,501,901,'example','demo',now())
                """,connection,project,owner.getId());
        jdbc.update("""
                INSERT INTO specifications(id,project_id,uploaded_by,title,content,version)
                VALUES (?,?,?,'Original spec','Original content',1)
                """,specification,project,owner.getId());
        jdbc.update("""
                INSERT INTO backlogs(id,project_id,specification_id,version,status,approved_at,
                    publication_frozen_at,publication_connection_id)
                VALUES (?,?,?,1,'approved',now(),now(),?)
                """,backlog,project,specification,connection);
        jdbc.update("INSERT INTO tasks(id,backlog_id,task_type,title) VALUES (?,?,'epic','Previously reserved')",task,backlog);
        jdbc.update("""
                INSERT INTO github_jobs(id,project_id,initiated_by,operation_type,connection_id,
                    backlog_id,structure_revision,publishable_task_count,required_relationship_count)
                VALUES (?,?,?,'github_publication',?,?,1,1,0)
                """,job,project,owner.getId(),connection,backlog);
        jdbc.update("INSERT INTO github_publication_items(project_id,publication_id,task_id) VALUES (?,?,?)",project,job,task);
        jdbc.update("INSERT INTO github_issues(id,project_id,connection_id,backlog_id,task_id) VALUES (?,?,?,?,?)",
                UUID.randomUUID(),project,connection,backlog,task);
        jdbc.update("""
                INSERT INTO outbox_events(id,project_id,event_type,aggregate_type,aggregate_id,payload,github_job_id,max_attempts)
                VALUES (?,?,'github.job.ready','github_job',?,
                    jsonb_build_object('event_id',?::text,'schema_version',1,'occurred_at',now(),'data','{}'::jsonb),?,1)
                """,event,project,job,event,job);

        assertTrue(operations.dispatchOne(UUID.randomUUID()));
        String path="/api/v1/projects/"+project+"/operations/"+job;
        var response=mvc.perform(as(owner,get(path))).andReturn().getResponse();
        assertEquals(200,response.getStatus());
        var result=json.readTree(response.getContentAsString());
        assertEquals("failed",result.get("status").asString());
        assertEquals("RETRY_EXHAUSTED",result.get("error").get("code").asString());
        assertNull(jdbc.queryForObject("SELECT publication_frozen_at FROM backlogs WHERE id=?",java.sql.Timestamp.class,backlog));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM github_issues WHERE project_id=?",Integer.class,project));
    }
}

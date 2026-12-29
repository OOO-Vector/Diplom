package com.teamai.orchestrator;

import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.ai.SmartCampusFixture;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.teamai.orchestrator.core.domain.User;
import com.teamai.orchestrator.operations.Operations;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockPart;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@Import(PlanningIntegrationTests.FixtureConfiguration.class)
@TestPropertySource(properties = {"teamai.operations.worker-enabled=false", "teamai.operations.max-attempts=2"})
class PlanningIntegrationTests extends ProjectApiTestSupport {
    @Autowired Operations operations;

    @TestConfiguration(proxyBeanMethods = false)
    static class FixtureConfiguration {
        @Bean AiProviders.DecompositionProvider decompositionFixture() {
            return (spec, budget, usage) -> {
                budget.check();
                if (spec.text().startsWith("SmartCampus"))
                    return SmartCampusFixture.generate(spec,budget,usage);
                if (spec.text().equals("fixture-timeout")) throw new AiProviders.Failure(AiProviders.Reason.TIMEOUT);
                boolean invalid = spec.text().startsWith("fixture-invalid");
                String reference = spec.text().split("\\s+",2)[0];
                var tasks = List.of(
                        node("sub","task","a",3,reference),node("a","task","story",1,reference),node("b","task","epic",2,reference),
                        node("story","story","epic",0,reference),node("epic","epic",null,0,reference));
                var edges = new ArrayList<>(List.of(new AiProviders.Edge("a","b")));
                if (invalid) edges.add(new AiProviders.Edge("b","a"));
                usage.record(21,13);
                return new AiProviders.Result<>(new AiProviders.Decomposition(tasks,edges),"fixture","fixture-v1",21,13);
            };
        }

        private static AiProviders.Node node(String id, String type, String parent, int order, String reference) {
            return new AiProviders.Node(id,type,parent,id,"Work description","Observable result",3,order,List.of(reference));
        }
    }

    private record Draft(UUID project, String spec, String operation, String path) {}

    private String projectPath(UUID project) { return "/api/v1/projects/" + project; }

    private MockHttpServletResponse check(RequestBuilder request, int status) throws Exception {
        var result = mvc.perform(request).andReturn();
        var response = result.getResponse();
        assertEquals(status,response.getStatus(),response.getContentAsString());
        var modeled = SimpleResponse.Builder.status(status);
        response.getHeaderNames().forEach(name -> modeled.withHeader(name,response.getHeaders(name)));
        if (!response.getContentAsString().isEmpty()) modeled.withBody(response.getContentAsString());
        var report = CoreContractTests.CONTRACT.validateResponse(result.getRequest().getRequestURI(),
                Request.Method.valueOf(result.getRequest().getMethod()),modeled.build());
        assertFalse(report.hasErrors(),() -> report.getMessages().toString());
        assertTrue(response.getHeader("Cache-Control").contains("no-store"));
        return response;
    }

    private JsonNode tree(MockHttpServletResponse response) throws Exception {
        return json.readTree(response.getContentAsString());
    }

    private String upload(UUID project, String token, String text) throws Exception {
        var file = new MockPart("file","spec.txt",text.getBytes(StandardCharsets.UTF_8));
        file.getHeaders().setContentType(MediaType.TEXT_PLAIN);
        return tree(check(multipart(projectPath(project)+"/specifications")
                .part(file,new MockPart("title","Specification".getBytes(StandardCharsets.UTF_8)))
                .header("Authorization","Bearer "+token),201)).get("id").asString();
    }

    private MockHttpServletRequestBuilder start(UUID project, String spec, String key) {
        return post(projectPath(project)+"/specifications/"+spec+"/decompositions").header("Idempotency-Key",key);
    }

    private Draft produce(UUID project, String token, String spec, String key) throws Exception {
        var queued = check(start(project,spec,key).header("Authorization","Bearer "+token),202);
        String operation = queued.getHeader("Location");
        assertTrue(operations.dispatchOne(UUID.randomUUID()));
        var done = tree(check(get(operation).header("Authorization","Bearer "+token),200));
        assertEquals("completed",done.get("status").asString(),done.toString());
        return new Draft(project,spec,operation,done.get("result").asString());
    }

    private Draft produce(User owner) throws Exception {
        UUID project = create(owner);
        String token = tokens.issue(owner.getId());
        return produce(project,token,upload(project,token,"Keep this immutable specification"),"decomposition-00001");
    }

    private static String tag(int revision) { return "\"" + revision + "\""; }

    private static String task(JsonNode backlog, String title) {
        for (JsonNode node : backlog.get("tasks"))
            if (node.get("title").asString().equals(title)) return node.get("id").asString();
        throw new AssertionError("Missing test task "+title);
    }

    private static String structure(String title, String parent) {
        return """
                {"type":"task","title":"%s","description":"Execute this task","acceptanceCriteria":"Outcome is observable",
                 "parentTaskId":%s,"priority":2,"sortOrder":5,"requirementReferences":["FR-DEC-008"]}
                """.formatted(title,parent == null ? "null" : "\"" + parent + "\"");
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, int revision, String payload) {
        return request.header("If-Match",tag(revision)).contentType(MediaType.APPLICATION_JSON).content(payload);
    }

    private static MockHttpServletRequestBuilder approve(Draft draft, int revision, String key) {
        return json(post(draft.path+"/reviews"),revision,"{\"outcome\":\"approve\"}").header("Idempotency-Key",key);
    }

    private static String dependencies(String from, String to, boolean cycle) {
        var one = "{\"blockingTaskId\":\"%s\",\"blockedTaskId\":\"%s\"}".formatted(from,to);
        var other = "{\"blockingTaskId\":\"%s\",\"blockedTaskId\":\"%s\"}".formatted(to,from);
        return "{\"dependencies\":[" + one + (cycle ? ","+other : "") + "]}";
    }

    private int count(String sql, Object... parameters) {
        return jdbc.queryForObject(sql,Integer.class,parameters);
    }

    @Test void registrationThroughDecompositionApprovalAndReviewHistory() throws Exception {
        String email = UUID.randomUUID()+"@example.test";
        check(registration(body(email),csrf()),201);
        var csrf = csrf();
        var login = post("/api/v1/auth/login").secure(true).header("Origin",ORIGIN).cookie(csrf.cookie())
                .header("X-CSRF-Token",csrf.token());
        String token = tree(check(body(login,Map.of("email",email,"password",PASSWORD)),200)).get("accessToken").asString();
        var created = check(body(post("/api/v1/projects").header("Authorization","Bearer "+token),
                Map.of("name","Planning","description","Fixture")),201);
        var project = UUID.fromString(tree(created).get("id").asString());
        var owner = users.findAll().getFirst();
        String spec = upload(project,token,"First specification");
        String later = upload(project,token,"Second specification");
        var draft = produce(project,token,spec,"decomposition-00001");
        assertNotEquals(later,draft.spec);
        var initial = check(get(draft.path).header("Authorization","Bearer "+token),200);
        var graph = tree(initial);
        assertEquals(tag(1),initial.getHeader("ETag"));
        assertEquals("draft",graph.get("status").asString());
        assertEquals(spec,graph.get("specificationId").asString());
        assertTrue(graph.get("effectiveFinalReview").isNull());
        String first = task(graph,"a"), second = task(graph,"b");
        assertEquals(5,graph.get("tasks").size());
        assertEquals(1,count("select count(*) from backlog_generated_baselines where project_id=?",project));
        assertEquals("fixture",jdbc.queryForObject("select provider from ai_operations where project_id=?",String.class,project));
        assertEquals(1,tree(check(as(owner,get(projectPath(project)+"/backlogs").param("specificationId",spec)),200)).get("totalElements").asInt());
        assertEquals(first,tree(check(as(owner,get(draft.path+"/tasks/"+first)),200)).get("id").asString());

        var createdTask = check(as(owner,json(post(draft.path+"/tasks"),1,structure("manual",null))
                .header("Idempotency-Key","create-planning-00001")),201);
        assertEquals(tag(2),createdTask.getHeader("ETag"));
        check(as(owner,json(put(draft.path+"/dependencies"),2,dependencies(first,second,true))),422);
        assertEquals(tag(2),check(as(owner,get(draft.path)),200).getHeader("ETag"));
        var changed = check(as(owner,json(put(draft.path+"/dependencies"),2,dependencies(second,first,false))),200);
        assertEquals(tag(3),changed.getHeader("ETag"));
        var replay = check(as(owner,json(post(draft.path+"/tasks"),1,structure("manual",null))
                .header("Idempotency-Key","create-planning-00001")),201);
        assertEquals(createdTask.getHeader("Location"),replay.getHeader("Location"));
        assertEquals(tree(createdTask),tree(replay));
        check(as(owner,json(post(draft.path+"/tasks"),1,structure("different",null))
                .header("Idempotency-Key","create-planning-00001")),409);
        check(as(owner,post(draft.path+"/validation")),428);
        assertTrue(tree(check(as(owner,post(draft.path+"/validation").header("If-Match",tag(3))),200)).get("valid").asBoolean());
        var member = actor();
        fixtureMember(project,member);
        check(as(member,approve(draft,3,"review-planning-0001")),403);
        var approved = check(as(owner,approve(draft,3,"review-planning-0001")),200);
        assertEquals(tag(4),approved.getHeader("ETag"));
        var outcome = tree(approved).get("effectiveFinalReview");
        assertEquals("modified",outcome.get("outcome").asString());
        assertEquals(3,outcome.get("correctionsCount").asInt());
        assertTrue(outcome.get("activeReviewDurationMs").isNull());
        assertEquals(tree(approved),tree(check(as(owner,approve(draft,3,"review-planning-0001")),200)));
        assertEquals(tree(approved),tree(check(as(owner,approve(draft,4,"review-planning-0002")),200)));
        assertEquals(1,count("select count(*) from backlog_review_history where project_id=?",project));

        var invalidated = check(as(member,json(put(draft.path+"/tasks/"+first),4,structure("changed",null))),200);
        assertEquals(tag(5),invalidated.getHeader("ETag"));
        assertTrue(tree(invalidated).get("effectiveFinalReview").isNull());
        assertEquals(2,count("select count(*) from backlog_review_history where project_id=?",project));
        assertEquals(12,count("select count(*) from backlog_task_status_history where project_id=?",project));
        var next = produce(project,token,spec,"decomposition-00002");
        assertEquals(2,tree(check(as(owner,get(next.path)),200)).get("version").asInt());
        assertEquals(1,tree(check(as(owner,get(draft.path)),200)).get("version").asInt());
    }

    @Test void revisionsSerializeRacesAndConcealForeignResources() throws Exception {
        var owner = actor();
        var draft = produce(owner);
        var other = actor();
        var foreign = create(other);
        var graph = tree(check(as(owner,get(draft.path)),200));
        String first = task(graph,"a"), second = task(graph,"b");
        check(get(draft.path),401);
        check(as(other,get(draft.path)),404);
        check(as(owner,get(projectPath(foreign)+"/backlogs/"+draft.path.substring(draft.path.lastIndexOf('/')+1))),404);
        check(as(owner,start(draft.project,UUID.randomUUID().toString(),"decomposition-00002")),404);
        check(as(owner,json(put(draft.path+"/dependencies"),1,dependencies(first,UUID.randomUUID().toString(),false))),422);
        check(as(owner,json(put(draft.path+"/tasks/"+second),1,structure("cycle",second))),422);
        check(as(owner,json(put(draft.path+"/tasks/"+second),1,structure("injected",null).replace("\"sortOrder\":5","\"status\":\"done\",\"sortOrder\":5"))),400);
        check(as(owner,json(put(draft.path+"/tasks/"+second),1,structure("duplicate",null).replace("\"sortOrder\":5","\"sortOrder\":1,\"sortOrder\":5"))),400);

        check(as(owner,json(put(draft.path+"/tasks/"+second),1," ".repeat(256*1024+1))),413);
        var malformedUtf8 = put(draft.path+"/tasks/"+second).header("If-Match",tag(1))
                .contentType(MediaType.APPLICATION_JSON).content(new byte[]{(byte)0xC3,0x28});
        check(as(owner,malformedUtf8),400);
        check(as(owner,post(draft.path+"/validation").header("If-Match","W/"+tag(1))),400);

        var go = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> {
                assertTrue(go.await(5,TimeUnit.SECONDS));
                return mvc.perform(as(owner,json(put(draft.path+"/tasks/"+first),1,structure("edited",null))))
                        .andReturn().getResponse().getStatus();
            });
            var b = pool.submit(() -> {
                assertTrue(go.await(5,TimeUnit.SECONDS));
                return mvc.perform(as(owner,approve(draft,1,"review-planning-0001"))).andReturn().getResponse().getStatus();
            });
            go.countDown();
            assertEquals(List.of(200,412),java.util.stream.Stream.of(a.get(15,TimeUnit.SECONDS),b.get(15,TimeUnit.SECONDS)).sorted().toList());
        }
        assertEquals(tag(2),check(as(owner,get(draft.path)),200).getHeader("ETag"));
        check(as(owner,post(projectPath(draft.project)+"/archive")),200);
        check(as(owner,get(draft.path)),200);
        check(as(owner,post(draft.path+"/validation").header("If-Match",tag(2))),409);
        check(as(owner,json(put(draft.path+"/dependencies"),2,dependencies(first,second,false))),409);
    }

    @Test void concurrentDependencyCommandsCannotCombineIntoCycleAndRejectionIsTerminal() throws Exception {
        var owner = actor();
        var draft = produce(owner);
        var graph = tree(check(as(owner,get(draft.path)),200));
        String first = task(graph,"a"), second = task(graph,"b"), third = task(graph,"sub");
        var go = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> competeForEdges(owner,draft,go,dependencies(first,third,false)));
            var b = pool.submit(() -> competeForEdges(owner,draft,go,dependencies(third,first,false)));
            go.countDown();
            assertEquals(List.of(200,412),java.util.stream.Stream.of(a.get(15,TimeUnit.SECONDS),b.get(15,TimeUnit.SECONDS)).sorted().toList());
        }
        check(as(owner,json(put(draft.path+"/dependencies"),2,dependencies(first,third,true))),422);
        assertEquals(1,tree(check(as(owner,get(draft.path)),200)).get("dependencies").size());
        var invalid = json(post(draft.path+"/reviews"),2,"{\"outcome\":\"reject\"}").header("Idempotency-Key","review-planning-0001");
        check(as(owner,invalid),400);
        var rejected = check(as(owner,json(post(draft.path+"/reviews"),2,"{\"outcome\":\"reject\",\"reason\":\"Revise scope\"}")
                .header("Idempotency-Key","review-planning-0001")),200);
        assertEquals("rejected",tree(rejected).get("effectiveFinalReview").get("outcome").asString());
        assertEquals(tag(3),rejected.getHeader("ETag"));
        check(as(owner,approve(draft,3,"review-planning-0002")),409);
        check(as(owner,json(put(draft.path+"/tasks/"+second),3,structure("No longer editable",null))),409);
    }

    private int competeForEdges(User actor, Draft draft, CountDownLatch go, String edges) throws Exception {
        assertTrue(go.await(5,TimeUnit.SECONDS));
        return mvc.perform(as(actor,json(put(draft.path+"/dependencies"),1,edges))).andReturn().getResponse().getStatus();
    }

    @Test void enforcesTaskWorkflowChildDeletionAndPublicationFreeze() throws Exception {
        var owner = actor();
        var draft = produce(owner);
        var graph = tree(check(as(owner,get(draft.path)),200));
        String first = task(graph,"a"), second = task(graph,"b"), sub = task(graph,"sub");
        check(as(owner,delete(draft.path+"/tasks/"+first).header("If-Match",tag(1))),409);
        check(as(owner,json(put(draft.path+"/tasks/"+sub),1,structure("foreign parent",UUID.randomUUID().toString()))),422);
        check(as(owner,delete(draft.path+"/tasks/"+sub).header("If-Match",tag(1))),200);
        var approved = check(as(owner,approve(draft,2,"review-planning-0001")),200);
        assertEquals("modified",tree(approved).get("effectiveFinalReview").get("outcome").asString());
        assertEquals("TASK_BLOCKED",tree(check(as(owner,changeStatus(draft,second,3,"in_progress")),409)).get("code").asString());
        check(as(owner,changeStatus(draft,first,3,"done")),409);
        check(as(owner,changeStatus(draft,first,3,"in_progress")),200);
        check(as(owner,changeStatus(draft,first,4,"in_review")),200);
        check(as(owner,changeStatus(draft,first,5,"done")),200);
        assertEquals(2,tree(check(as(owner,changeStatus(draft,second,6,"in_progress")),200)).get("structureRevision").asInt());
        assertEquals(8,count("select count(*) from backlog_task_status_history where project_id=?",draft.project));

        UUID id = UUID.fromString(graph.get("id").asString());
        jdbc.update("update backlogs set revision=revision+1,publication_frozen_at=clock_timestamp() where id=?",id);
        assertEquals("pending",tree(check(as(owner,get(draft.path)),200)).get("publicationState").asString());
        check(as(owner,json(put(draft.path+"/tasks/"+first),8,structure("frozen",null))),409);
        jdbc.update("""
                update backlogs set revision=revision+1,status='published',publication_confirmed_at=clock_timestamp()
                where id=?
                """,id);
        check(as(owner,delete(draft.path+"/tasks/"+second).header("If-Match",tag(9))),409);
        assertEquals("published",tree(check(as(owner,changeStatus(draft,second,9,"in_review")),200)).get("status").asString());
    }

    private static MockHttpServletRequestBuilder changeStatus(Draft draft, String task, int revision, String status) {
        return json(patch(draft.path+"/tasks/"+task+"/status"),revision,"{\"status\":\""+status+"\"}");
    }

    @Test void failedBaselineInsertRollsBackTasksAndOperationResult() throws Exception {
        var owner = actor();
        UUID project = create(owner);
        String spec = upload(project,tokens.issue(owner.getId()),"Fixture with persistence failure");
        var queued = check(as(owner,start(project,spec,"decomposition-00001")),202);
        try (var connection = java.sql.DriverManager.getConnection(DATABASE.getJdbcUrl(),DATABASE.getUsername(),DATABASE.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("alter table backlog_generated_baselines add constraint planning_test_fail check (project_id <> '"+project+"') not valid");
            try {
                assertTrue(operations.dispatchOne(UUID.randomUUID()));
            } finally {
                statement.execute("alter table backlog_generated_baselines drop constraint planning_test_fail");
            }
        }
        var failed = tree(check(as(owner,get(queued.getHeader("Location"))),200));
        assertEquals("failed",failed.get("status").asString(),failed.toString());
        assertFalse(failed.has("result"));
        assertEquals(0,count("select count(*) from backlogs where project_id=?",project));
        assertEquals(0,count("select count(*) from tasks"));
        assertEquals(0,count("select count(*) from task_dependencies"));
    }

    @Test void invalidProviderGraphAndExhaustedRetryDoNotPersistAnyDrafts() throws Exception {
        var owner = actor();
        UUID project = create(owner);
        String token = tokens.issue(owner.getId());
        String invalid = upload(project,token,"fixture-invalid");
        var queued = check(as(owner,start(project,invalid,"decomposition-00001")),202);
        assertTrue(operations.dispatchOne(UUID.randomUUID()));
        var failed = tree(check(as(owner,get(queued.getHeader("Location"))),200));
        assertEquals("failed",failed.get("status").asString(),failed.toString());
        assertFalse(failed.has("result"));
        String timeout = upload(project,token,"fixture-timeout");
        var delayed = check(as(owner,start(project,timeout,"decomposition-00002")),202);
        assertTrue(operations.dispatchOne(UUID.randomUUID()));
        jdbc.update("update outbox_events set next_attempt_at=clock_timestamp() where aggregate_id=?",
                UUID.fromString(tree(delayed).get("id").asString()));
        assertTrue(operations.dispatchOne(UUID.randomUUID()));
        var exhausted = tree(check(as(owner,get(delayed.getHeader("Location"))),200));
        assertEquals("failed",exhausted.get("status").asString(),exhausted.toString());
        assertEquals(0,count("select count(*) from backlogs where project_id=?",project));
        assertEquals(0,count("select count(*) from backlog_generated_baselines where project_id=?",project));
    }

    @Test void smartCampusResponsePersistsACompleteDraftAndExactUsage() throws Exception {
        var owner = actor();
        var project = create(owner);
        var token = tokens.issue(owner.getId());
        var draft = produce(project,token,upload(project,token,SmartCampusFixture.read("smartcampus.txt")),"smart-campus-generation");
        var saved = tree(check(as(owner,get(draft.path())),200));
        assertEquals("draft",saved.get("status").asString());
        assertEquals(12,saved.get("tasks").size());
        assertEquals(8,saved.get("dependencies").size());
        var references = new java.util.HashSet<String>();
        for (var task : saved.get("tasks")) {
            if ("task".equals(task.get("type").asString())) {
                assertFalse(task.get("acceptanceCriteria").asString().isBlank());
                task.get("requirementReferences").forEach(ref -> references.add(ref.asString()));
            }
        }
        assertEquals(java.util.Set.of("AUTH-01","RESOURCE-01","BOOK-01","APPROVAL-01","NOTICE-01","ANALYTICS-01",
                "DATA-01","DEPLOY-01","TEST-01"),references);
        var operation = tree(check(as(owner,get(draft.operation())),200));
        assertEquals(320,operation.get("inputTokens").asInt());
        assertEquals(1540,operation.get("outputTokens").asInt());
        assertEquals("openai",operation.get("provider").asString());
        assertEquals("gpt-6-luna",operation.get("model").asString());
    }

    @Test void invalidGraphHasOneExplicitRecoveryAndSafeCorrelatedDiagnostics() throws Exception {
        var owner = actor();
        var project = create(owner);
        var spec = upload(project,tokens.issue(owner.getId()),"fixture-invalid PRIVATE_SPECIFICATION_MARKER");
        String path = check(as(owner,start(project,spec,"diagnostics-original")),202).getHeader("Location");
        var logger = (Logger) LoggerFactory.getLogger("com.teamai.orchestrator.operations.OperationTelemetry");
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        try {
            assertTrue(operations.dispatchOne(UUID.randomUUID()));
        } finally {
            logger.detachAppender(events);
            events.stop();
        }
        var first = tree(check(as(owner,get(path)),200));
        var error = first.get("error");
        assertEquals("INVALID_PROVIDER_RESPONSE",error.get("code").asString());
        assertTrue(error.get("retryable").asBoolean());
        assertEquals(1,first.get("attempt").asInt()); // No automatic correction attempt.
        assertEquals(21,first.get("inputTokens").asInt());
        assertEquals(13,first.get("outputTokens").asInt());
        assertEquals(1,events.list.size());
        var logged = events.list.getFirst();
        assertNull(logged.getThrowableProxy());
        var fields = logged.getKeyValuePairs().stream().collect(java.util.stream.Collectors.toMap(pair -> pair.key, pair -> pair.value));
        assertEquals("DEPENDENCY_CYCLE",fields.get("diagnosticReason"));
        assertEquals(error.get("correlationId").asString(),fields.get("errorCorrelationId").toString());
        assertEquals(first.get("id").asString(),fields.get("operationId").toString());
        assertFalse((logged.getFormattedMessage() + fields).contains("PRIVATE_SPECIFICATION_MARKER"));

        String retries = path + "/retries";
        var accepted = check(as(owner,post(retries).header("Idempotency-Key","diagnostics-first-retry")),202);
        var replay = check(as(owner,post(retries).header("Idempotency-Key","diagnostics-first-retry")),202);
        assertEquals(accepted.getHeader("Location"),replay.getHeader("Location"));
        check(as(owner,post(retries).header("Idempotency-Key","diagnostics-other-retry")),409);
        assertTrue(operations.dispatchOne(UUID.randomUUID()));
        var retry = tree(check(as(owner,get(accepted.getHeader("Location"))),200));
        assertFalse(retry.get("error").get("retryable").asBoolean());
        assertEquals(0,count("select count(*) from backlogs where project_id=?",project));
    }
}

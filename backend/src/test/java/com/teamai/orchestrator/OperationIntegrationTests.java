package com.teamai.orchestrator;

import com.teamai.orchestrator.core.domain.User;
import com.teamai.orchestrator.operations.OperationHandler;
import com.teamai.orchestrator.operations.OperationView;
import com.teamai.orchestrator.operations.Operations;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.TestPropertySource;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@Import(OperationIntegrationTests.FixtureConfiguration.class)
@TestPropertySource(properties = {"teamai.operations.worker-enabled=false", "teamai.operations.max-attempts=2", "teamai.operations.project-limit=1"})
class OperationIntegrationTests extends ProjectApiTestSupport {
    @Autowired Operations operations;
    @Autowired FixtureHandler handler;

    @TestConfiguration(proxyBeanMethods = false)
    static class FixtureConfiguration {
        @Bean FixtureHandler fixtureHandler() { return new FixtureHandler(); }
    }

    @FunctionalInterface interface Action {
        OperationHandler.Result run(OperationHandler.Work work) throws OperationHandler.TransientFailure;
    }

    static class FixtureHandler implements OperationHandler {
        final ConcurrentHashMap<UUID,Action> actions = new ConcurrentHashMap<>();
        @Override public Kind kind() { return Kind.task_decomposition; }
        @Override public void validate(UUID project, UUID actor, Input input) { }
        @Override public Result execute(Work work) throws TransientFailure {
            return actions.getOrDefault(((Decomposition)work.input()).specificationId(),
                w -> new Result(UUID::randomUUID, 4, 9)).run(work);
        }
    }

    private record Fixture(User who, UUID project, UUID spec) {}
    private Fixture fixture() throws Exception {
        var who = actor();
        UUID project = create(who), spec = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO specifications(id,project_id,uploaded_by,version,title,content)
            VALUES (?,?,?,1,'Example','Example')
            """, spec,project,who.getId());
        return new Fixture(who,project,spec);
    }

    private static <T> T asActor(User user, Supplier<T> action) {
        var ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(new JwtAuthenticationToken(Jwt.withTokenValue("fixture")
            .header("alg","RS256").subject(user.getId().toString()).build(), java.util.List.of()));
        SecurityContextHolder.setContext(ctx);
        try { return action.get(); } finally { SecurityContextHolder.clearContext(); }
    }

    private OperationView submit(Fixture f, String key) {
        return asActor(f.who, () -> operations.submit(f.project,new OperationHandler.Decomposition(f.spec),f.spec,key,new byte[32]));
    }

    private String path(Fixture f, UUID id) { return "/api/v1/projects/"+f.project+"/operations/"+id; }

    private static void parity(String path, com.atlassian.oai.validator.model.Request.Method method,
                               org.springframework.mock.web.MockHttpServletResponse response) throws Exception {
        var modeled = com.atlassian.oai.validator.model.SimpleResponse.Builder.status(response.getStatus())
                .withBody(response.getContentAsString());
        response.getHeaderNames().forEach(name -> modeled.withHeader(name, response.getHeaders(name)));
        var report = CoreContractTests.CONTRACT.validateResponse(path, method, modeled.build());
        assertFalse(report.hasErrors(), () -> report.getMessages().toString());
    }

    @Test void concurrentReplayReturnsSameAcceptanceAndPollIsScoped() throws Exception {
        var f = fixture();
        String key = "queue-replay-00001";
        var ready = new CountDownLatch(2);
        var go = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<OperationView> submit = () -> {
                ready.countDown();
                if (!go.await(5,TimeUnit.SECONDS)) throw new IllegalStateException("Start signal not received");
                return submit(f,key);
            };
            var one = pool.submit(submit);
            var two = pool.submit(submit);
            boolean bothReady = ready.await(5,TimeUnit.SECONDS);
            go.countDown();
            assertTrue(bothReady);
            var accepted = one.get(10,TimeUnit.SECONDS);
            assertEquals(accepted,two.get(10,TimeUnit.SECONDS));
            UUID otherSpec = UUID.randomUUID();
            jdbc.update("INSERT INTO specifications(id,project_id,uploaded_by,version,title,content) VALUES (?,?,?,2,'Second','Second')",
                    otherSpec,f.project,f.who.getId());
            var limit = assertThrows(com.teamai.orchestrator.core.application.CoreException.class, () ->
                asActor(f.who, () -> operations.submit(f.project,new OperationHandler.Decomposition(otherSpec),
                        otherSpec,"second-execution-0001",new byte[32])));
            assertEquals(429,limit.status());
            assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE ai_operation_id=?",Integer.class,accepted.id()));
            String path = path(f,accepted.id());
            assertEquals(401,mvc.perform(get(path)).andReturn().getResponse().getStatus());
            assertEquals(404,mvc.perform(as(actor(),get(path))).andReturn().getResponse().getStatus());
            assertTrue(operations.dispatchOne(UUID.randomUUID()));
            var response = mvc.perform(as(f.who,get(path))).andReturn().getResponse();
            assertEquals(200,response.getStatus(),response.getContentAsString());
            assertEquals("no-store",response.getHeader("Cache-Control"));
            parity(path, com.atlassian.oai.validator.model.Request.Method.GET, response);
            var body = json.readTree(response.getContentAsString());
            assertEquals("completed",body.get("status").asString());
            assertEquals(9,body.get("outputTokens").asInt());
            assertTrue(body.has("result"));
            assertFalse(body.has("error"));
            assertEquals(accepted,submit(f,key)); // Original immutable acceptance, even after completion.
        }
    }

    @Test void exhaustedFailureCanBeRetriedByOriginalActorOnly() throws Exception {
        var f = fixture();
        handler.actions.put(f.spec, w -> { throw new OperationHandler.TransientFailure(); });
        var accepted = submit(f,"transient-submit-0001");
        assertTrue(operations.dispatchOne(UUID.randomUUID()));
        assertEquals("retry_wait",asActor(f.who, () -> operations.get(f.project,accepted.id())).stage());
        jdbc.update("UPDATE outbox_events SET next_attempt_at=created_at WHERE ai_operation_id=?",accepted.id());
        assertTrue(operations.dispatchOne(UUID.randomUUID()));
        var failed = asActor(f.who, () -> operations.get(f.project,accepted.id()));
        assertEquals("RETRY_EXHAUSTED",failed.error().code());
        assertTrue(failed.error().retryable());
        var member = actor();
        fixtureMember(f.project,member);
        String retry = path(f,accepted.id())+"/retries";
        String key = "retry-operation-00001";
        assertEquals(403,mvc.perform(as(member,post(retry).header("Idempotency-Key",key))).andReturn().getResponse().getStatus());
        var again = mvc.perform(as(f.who,post(retry).header("Idempotency-Key",key))).andReturn().getResponse();
        assertEquals(202,again.getStatus(),again.getContentAsString());
        parity(retry, com.atlassian.oai.validator.model.Request.Method.POST, again);
        var retryId = UUID.fromString(json.readTree(again.getContentAsString()).get("id").asString());
        assertEquals(path(f,retryId),again.getHeader("Location"));
        var replay = mvc.perform(as(f.who,post(retry).header("Idempotency-Key",key))).andReturn().getResponse();
        assertEquals(202,replay.getStatus());
        assertEquals(again.getContentAsString(),replay.getContentAsString());
        handler.actions.remove(f.spec);
        assertTrue(operations.dispatchOne(UUID.randomUUID()));
    }

    @Test void staleWorkerCannotPersistAfterReclaim() throws Exception {
        var f = fixture();
        var written = new AtomicInteger();
        handler.actions.put(f.spec,w -> {
            if (w.attempt() == 2) return new OperationHandler.Result(UUID::randomUUID, null, null);
            jdbc.update("UPDATE outbox_events SET lease_until=created_at+interval '1 microsecond' WHERE ai_operation_id=?",w.id());
            assertTrue(operations.dispatchOne(UUID.randomUUID())); // A second worker reclaims and settles generation 2.
            return new OperationHandler.Result(() -> { written.incrementAndGet(); return UUID.randomUUID(); }, null, null);
        });
        var accepted = submit(f,"lease-restart-00001");
        assertTrue(operations.dispatchOne(UUID.randomUUID()));
        assertEquals(0,written.get());
        var completed = asActor(f.who, () -> operations.get(f.project,accepted.id()));
        assertEquals("completed",completed.status());
        assertEquals(2,completed.attempt());
    }

    @Test void actorLosingMembershipCannotPersistComputedResult() throws Exception {
        var owner = fixture();
        java.util.UUID project = owner.project;
        var member = actor();
        fixtureMember(project,member);
        var f = new Fixture(member,project,owner.spec);
        var written = new AtomicInteger();
        handler.actions.put(f.spec,w -> {
            jdbc.update("DELETE FROM project_members WHERE project_id=? AND user_id=?",project,member.getId());
            return new OperationHandler.Result(() -> { written.incrementAndGet(); return UUID.randomUUID(); }, null,null);
        });
        var accepted = submit(f,"revocation-test-0001");
        assertTrue(operations.dispatchOne(UUID.randomUUID()));
        assertEquals(0,written.get());
        var failed = asActor(owner.who, () -> operations.get(project,accepted.id()));
        assertEquals("OPERATION_ACCESS_REVOKED",failed.error().code());
        assertEquals(404,mvc.perform(as(member,get(path(f,accepted.id())))).andReturn().getResponse().getStatus());
    }

    @Test void chatPollingConcealsAnotherMembersOperationFromProjectOwner() throws Exception {
        var f = fixture();
        var member = actor();
        fixtureMember(f.project,member);
        UUID session = UUID.randomUUID(), question = UUID.randomUUID(), id = UUID.randomUUID();
        jdbc.update("INSERT INTO chat_sessions(id,project_id,created_by) VALUES (?,?,?)",session,f.project,member.getId());
        jdbc.update("""
            INSERT INTO chat_messages(id,project_id,session_id,author_id,sender,content)
            VALUES (?,?,?,?,'user','Example')
            """,question,f.project,session,member.getId());
        jdbc.update("""
            INSERT INTO ai_operations(id,project_id,initiated_by,operation_type,stage,question_message_id)
            VALUES (?,?,?,'context_chat','queued',?)
            """,id,f.project,member.getId(),question);
        assertEquals(404,mvc.perform(as(f.who,get(path(f,id)))).andReturn().getResponse().getStatus());
        assertEquals(200,mvc.perform(as(member,get(path(f,id)))).andReturn().getResponse().getStatus());
    }
}

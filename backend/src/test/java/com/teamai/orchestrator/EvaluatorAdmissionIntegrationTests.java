package com.teamai.orchestrator;

import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.core.domain.User;
import com.teamai.orchestrator.memory.SystemKnowledgeIndexing;
import com.teamai.orchestrator.operations.OperationHandler;
import com.teamai.orchestrator.operations.OperationView;
import com.teamai.orchestrator.operations.Operations;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

@Import(EvaluatorAdmissionIntegrationTests.Providers.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestPropertySource(properties = {
        "teamai.evaluator.enabled=true",
        "teamai.evaluator.actors=" + EvaluatorAdmissionIntegrationTests.ENROLLED,
        "teamai.evaluator.operation-limit=2",
        "teamai.operations.max-attempts=1",
        "spring.datasource.hikari.maximum-pool-size=5",
        "spring.datasource.hikari.minimum-idle=0"
})
class EvaluatorAdmissionIntegrationTests extends ProjectApiTestSupport {
    static final String ENROLLED = "fc9891be-b2d0-41d7-a86e-4167076c3336";
    private static final UUID INVALID_GRAPH_SPEC = UUID.fromString("6a7c8930-a26f-40c8-840d-938399f921d3");

    @Autowired Operations operations;
    @Autowired SystemKnowledgeIndexing systemIndex;
    @Autowired Environment environment;

    @TestConfiguration(proxyBeanMethods = false)
    static class Providers {
        @Bean OperationHandler testDecomposition() {
            return new OperationHandler() {
                @Override public Kind kind() { return Kind.task_decomposition; }
                @Override public void validate(UUID project, UUID actor, Input input) { }
                @Override public Result execute(Work work) throws TransientFailure {
                    if (((Decomposition)work.input()).specificationId().equals(INVALID_GRAPH_SPEC))
                        throw new ClassifiedFailure(FailureCode.INVALID_PROVIDER_RESPONSE, AiProviders.Diagnostic.INVALID_JSON);
                    throw new TransientFailure();
                }
            };
        }

        @Bean AiProviders.EmbeddingProvider noExternalEmbeddings() {
            return (text, budget) -> { throw new AssertionError("This test must not execute an embedding"); };
        }
    }

    private User enrolled() {
        var id = UUID.fromString(ENROLLED);
        jdbc.update("""
                INSERT INTO users (id,email,password_hash,display_name,created_at,updated_at)
                VALUES (?,?,?,'Evaluator',now(),now())
                """, id, "enrolled@example.test", passwords.encode(PASSWORD));
        return users.findById(id).orElseThrow();
    }

    private UUID specification(UUID project, User actor, int version) {
        return specification(project, actor, version, UUID.randomUUID());
    }

    private UUID specification(UUID project, User actor, int version, UUID id) {
        jdbc.update("""
                INSERT INTO specifications (id,project_id,uploaded_by,version,title,content)
                VALUES (?,?,?,?,'Fixture title','Fixture requirements')
                """, id, project, actor.getId(), version);
        return id;
    }

    private static <T> T asActor(User actor, Supplier<T> action) {
        var previous = SecurityContextHolder.getContext();
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new JwtAuthenticationToken(Jwt.withTokenValue("fixture")
                .header("alg", "RS256").subject(actor.getId().toString()).build(), List.of()));
        SecurityContextHolder.setContext(context);
        try {
            return action.get();
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    private OperationView submit(Operations service, User actor, UUID project, UUID specification, String key) {
        return asActor(actor, () -> service.submit(project, new OperationHandler.Decomposition(specification),
                specification, key, new byte[32]));
    }

    private long admitted() {
        return jdbc.queryForObject("SELECT count(*) FROM ai_operations", Long.class);
    }

    @Test void concurrentSubmissionsShareTheBudgetAndReplayDoesNotSpendItAgain() throws Exception {
        var actor = enrolled();
        var project = create(actor);
        var specs = List.of(specification(project, actor, 1), specification(project, actor, 2),
                specification(project, actor, 3));
        var ready = new CountDownLatch(3);
        var go = new CountDownLatch(1);
        var results = new ArrayList<Future<OperationView>>();
        try (var pool = Executors.newFixedThreadPool(3)) {
            for (int i = 0; i < specs.size(); i++) {
                int index = i;
                results.add(pool.submit(() -> {
                    ready.countDown();
                    if (!go.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Start signal missing");
                    try {
                        return submit(operations, actor, project, specs.get(index), "concurrent-evaluator-" + index);
                    } catch (CoreException error) {
                        assertEquals(429, error.status());
                        assertEquals("Evaluator operation budget exhausted", error.getMessage());
                        return null;
                    }
                }));
            }
            boolean allReady = ready.await(5, TimeUnit.SECONDS);
            go.countDown();
            assertTrue(allReady);
            int acceptedCount = 0;
            for (int i = 0; i < results.size(); i++) {
                var accepted = results.get(i).get(10, TimeUnit.SECONDS);
                if (accepted != null) {
                    acceptedCount++;
                    assertEquals(accepted.id(),
                            submit(operations, actor, project, specs.get(i), "concurrent-evaluator-" + i).id());
                }
            }
            assertEquals(2, acceptedCount);
            assertEquals(2, admitted());
        }
    }

    @Test void aFreshApplicationContextReadsTheSameExhaustedBudget() throws Exception {
        var actor = enrolled();
        var project = create(actor);
        var firstSpec = specification(project, actor, 1);
        var first = submit(operations, actor, project, firstSpec, "restart-evaluator-first");
        submit(operations, actor, project, specification(project, actor, 2), "restart-evaluator-second");
        var thirdSpec = specification(project, actor, 3);

        var args = new ArrayList<>(List.of("--server.port=0", "--spring.main.banner-mode=off",
                "--spring.datasource.hikari.maximum-pool-size=2", "--spring.datasource.hikari.minimum-idle=0"));
        for (String key : List.of("spring.datasource.url", "spring.datasource.username", "spring.datasource.password",
                "spring.liquibase.url", "spring.liquibase.user", "spring.liquibase.password",
                "app.security.allowed-origins", "app.security.jwt.issuer", "app.security.jwt.audience",
                "app.security.jwt.key-id", "app.security.jwt.private-key", "app.security.jwt.public-key",
                "teamai.operations.worker-enabled", "teamai.analytics.processor-enabled", "teamai.operations.max-attempts",
                "teamai.evaluator.enabled", "teamai.evaluator.actors", "teamai.evaluator.operation-limit")) {
            args.add("--" + key + "=" + environment.getRequiredProperty(key));
        }
        try (var fresh = new SpringApplicationBuilder(OrchestratorApplication.class, Providers.class)
                .run(args.toArray(String[]::new))) {
            var restarted = fresh.getBean(Operations.class);
            assertNotSame(operations, restarted);
            assertEquals(first.id(), submit(restarted, actor, project, firstSpec, "restart-evaluator-first").id());
            assertEquals(429, assertThrows(CoreException.class,
                    () -> submit(restarted, actor, project, thirdSpec, "restart-evaluator-third")).status());
            assertEquals(2, admitted());
        }
    }

    @Test void explicitRetrySpendsOneNewAdmissionAndKeepsItsIdempotencyKey() throws Exception {
        var actor = enrolled();
        var project = create(actor);
        var spec = specification(project, actor, 1);
        var first = submit(operations, actor, project, spec, "retry-evaluator-original");
        assertTrue(operations.dispatchOne(UUID.randomUUID()));
        var failed = asActor(actor, () -> operations.get(project, first.id()));
        assertEquals("failed", failed.status());
        assertEquals(1, failed.attempt());
        assertTrue(failed.error().retryable());

        var retry = asActor(actor, () -> operations.retry(project, first.id(), "retry-evaluator-explicit"));
        assertEquals(first.id(), retry.retryOf());
        assertEquals(retry.id(),
                asActor(actor, () -> operations.retry(project, first.id(), "retry-evaluator-explicit")).id());
        assertEquals(429, assertThrows(CoreException.class,
                () -> asActor(actor, () -> operations.retry(project, first.id(), "retry-evaluator-another"))).status());
        assertEquals(2, admitted());
    }

    @Test void invalidGenerationRecoveryCannotBypassAnExhaustedEvaluatorBudget() throws Exception {
        var actor = enrolled();
        var project = create(actor);
        var first = submit(operations, actor, project, specification(project, actor, 1, INVALID_GRAPH_SPEC),
                "invalid-generation-first");
        assertTrue(operations.dispatchOne(UUID.randomUUID()));
        var failed = asActor(actor, () -> operations.get(project, first.id()));
        assertEquals(1, failed.attempt());
        assertEquals("INVALID_PROVIDER_RESPONSE", failed.error().code());
        assertTrue(failed.error().retryable());
        assertFalse(operations.dispatchOne(UUID.randomUUID()));
        submit(operations, actor, project, specification(project, actor, 2), "consume-evaluator-budget");
        assertEquals(429, assertThrows(CoreException.class,
                () -> asActor(actor, () -> operations.retry(project, first.id(), "invalid-generation-retry"))).status());
        assertEquals(2, admitted());
        assertTrue(asActor(actor, () -> operations.get(project, first.id())).error().retryable());
    }

    @Test void systemIndexingUsesCurrentOwnerEnrollmentAndTheSameAdmissionBudget() throws Exception {
        var outsider = actor();
        var outsideProject = create(outsider);
        specification(outsideProject, outsider, 1);
        assertEquals(0, systemIndex.enqueuePending());
        assertEquals(0, admitted());

        var reviewer = enrolled();
        var project = create(reviewer);
        for (int version = 1; version <= 3; version++) specification(project, reviewer, version);
        assertEquals(1, systemIndex.enqueuePending());
        assertEquals(1, systemIndex.enqueuePending());
        assertEquals(0, systemIndex.enqueuePending());

        assertEquals(2, jdbc.queryForObject("""
                SELECT count(*) FROM ai_operations
                WHERE project_id=? AND initiated_by=? AND operation_type='context_indexing'
                """, Long.class, project, reviewer.getId()));
        assertEquals(2, admitted());
    }
}

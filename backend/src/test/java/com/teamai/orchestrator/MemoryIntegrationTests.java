package com.teamai.orchestrator;

import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.core.domain.User;
import com.teamai.orchestrator.memory.ContextEngine;
import com.teamai.orchestrator.memory.ContextEngine.*;
import com.teamai.orchestrator.memory.Knowledge;
import com.teamai.orchestrator.memory.SystemKnowledgeIndexing;
import com.teamai.orchestrator.operations.Operations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockPart;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@Import({MemoryIntegrationTests.FixtureConfiguration.class,PlanningIntegrationTests.FixtureConfiguration.class})
@TestPropertySource(properties={"teamai.operations.worker-enabled=false","spring.datasource.hikari.maximum-pool-size=4"})
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class MemoryIntegrationTests extends ProjectApiTestSupport {
    @Autowired Operations operations;
    @Autowired ContextEngine contextEngine;
    @Autowired Knowledge knowledge;
    @Autowired SystemKnowledgeIndexing systemIndexing;
    @Autowired FixtureProvider embeddings;

    @TestConfiguration(proxyBeanMethods=false)
    static class FixtureConfiguration {
        @Bean FixtureProvider embeddingFixture() { return new FixtureProvider(); }
    }

    static class FixtureProvider implements AiProviders.BatchEmbeddingProvider {
        final AtomicInteger calls=new AtomicInteger();
        volatile int failAt;
        final java.util.List<Integer> batches=new java.util.concurrent.CopyOnWriteArrayList<>();
        volatile int truncateBatch;
        volatile int timeoutBatch;
        volatile boolean incompatible;
        volatile Runnable beforeResult=()->{};

        @Override public AiProviders.Result<List<AiProviders.Embedding>> embedBatch(List<String> texts,AiProviders.Budget budget)
                throws AiProviders.Failure {
            batches.add(texts.size());
            if (batches.size()==timeoutBatch) throw new AiProviders.Failure(AiProviders.Reason.TIMEOUT);
            var vectors=new java.util.ArrayList<AiProviders.Embedding>();
            for (String text : texts) vectors.add(embed(text,budget).value());
            if (batches.size()==truncateBatch) vectors.removeLast();
            return new AiProviders.Result<>(vectors,"fixture",incompatible?"different-model":AiProviders.EMBEDDING_MODEL,
                    3*texts.size(),null);
        }
        @Override public AiProviders.Result<AiProviders.Embedding> embed(String text,AiProviders.Budget budget) throws AiProviders.Failure {
            budget.check();
            if (calls.incrementAndGet()==failAt) throw new AiProviders.Failure(AiProviders.Reason.UNAVAILABLE);
            beforeResult.run();
            float[] vector=new float[AiProviders.EMBEDDING_DIMENSIONS];
            vector[text.contains("Tokyo")?0:1]=1;
            return new AiProviders.Result<>(new AiProviders.Embedding(vector),"fixture",
                    incompatible?"different-model":AiProviders.EMBEDDING_MODEL,3,null);
        }
    }

    @BeforeEach void reset() {
        embeddings.calls.set(0);
        embeddings.batches.clear();
        embeddings.truncateBatch=0;
        embeddings.timeoutBatch=0;
        embeddings.failAt=0;
        embeddings.incompatible=false;
        embeddings.beforeResult=()->{};
    }

    record Source(UUID id,UUID version,String path,String operation) {}

    private String project(UUID id) { return "/api/v1/projects/"+id; }
    private String sourcePath(UUID id) { return project(id)+"/knowledge-sources"; }

    private MockHttpServletResponse check(RequestBuilder request,int status) throws Exception {
        var result=mvc.perform(request).andReturn();
        var response=result.getResponse();
        assertEquals(status,response.getStatus(),response.getContentAsString());
        var model=SimpleResponse.Builder.status(status);
        response.getHeaderNames().forEach(name->model.withHeader(name,response.getHeaders(name)));
        if (!response.getContentAsString().isBlank()) model.withBody(response.getContentAsString());
        var report=CoreContractTests.CONTRACT.validateResponse(result.getRequest().getRequestURI(),
                Request.Method.valueOf(result.getRequest().getMethod()),model.build());
        assertFalse(report.hasErrors(),()->report.getMessages().toString());
        return response;
    }

    private JsonNode json(MockHttpServletResponse response) throws Exception { return json.readTree(response.getContentAsString()); }
    private static UUID uuid(JsonNode node,String field) { return UUID.fromString(node.get(field).asString()); }

    private Source manual(User owner,UUID project,String text,String key) throws Exception {
        var response=check(as(owner,body(post(sourcePath(project)).header("Idempotency-Key",key),
                Map.of("title","Manual knowledge","text",text))),201);
        var source=json(response);
        var version=source.get("latestVersion");
        return new Source(uuid(source,"id"),uuid(version,"id"),response.getHeader("Location"),
                project(project)+"/operations/"+uuid(version,"indexOperationId"));
    }

    private MockHttpServletRequestBuilder requestIndex(Source source,String key) {
        return post(source.path+"/versions/"+source.version+"/indexing-operations").header("Idempotency-Key",key);
    }

    private void run() { assertTrue(operations.dispatchOne(UUID.randomUUID())); }

    private ContextQuery query(User actor,UUID project,Purpose purpose,Set<UUID> scope,RetrievalBudget budget) {
        return new ContextQuery(project,actor.getId(),purpose,scope,"Tokyo",budget);
    }

    private ContextPackage retrieve(User actor,UUID project,Purpose purpose,Set<UUID> scope) {
        return contextEngine.retrieve(query(actor,project,purpose,scope,RetrievalBudget.defaults()),()->Duration.ofSeconds(10));
    }

    private static <T> T asActor(User user,Supplier<T> command) {
        var context=SecurityContextHolder.createEmptyContext();
        var token=Jwt.withTokenValue("fixture").header("alg","RS256").subject(user.getId().toString()).build();
        context.setAuthentication(new JwtAuthenticationToken(token,List.of()));
        SecurityContextHolder.setContext(context);
        try {
            return command.get();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test void invalidManualPayloadsFailWithoutPersistingOrQueueing() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        var uri=sourcePath(project);
        check(post(uri).contentType(MediaType.APPLICATION_JSON).header("Idempotency-Key","memory-anonymous-test")
                .content("{}"),401);
        check(as(owner,post(uri).contentType(MediaType.APPLICATION_JSON).header("Idempotency-Key","memory-duplicate-json")
                .content("{\"title\":\"Title\",\"text\":\"First\",\"text\":\"Second\"}")),400);
        check(as(owner,body(post(uri).header("Idempotency-Key","memory-mass-assignment"),
                Map.of("title","Title","text","Document","indexStatus","indexed"))),400);
        check(as(owner,body(post(uri).header("Idempotency-Key","memory-large-document"),
                Map.of("title","Title","text","x".repeat(1024*1024)))),413);
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM knowledge_sources WHERE project_id=?",Integer.class,project));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM ai_operations WHERE project_id=?",Integer.class,project));
    }

    @Test void registrationThroughTaskSnapshotsProposalsIndexingAndRetainedCitation() throws Exception {
        String email=UUID.randomUUID()+"@example.test";
        check(registration(body(email),csrf()),201);
        var csrf=csrf();
        var login=body(post("/api/v1/auth/login").secure(true).header("Origin",ORIGIN).cookie(csrf.cookie())
                .header("X-CSRF-Token",csrf.token()),Map.of("email",email,"password",PASSWORD));
        String accessToken=json(check(login,200)).get("accessToken").asString();
        UUID project=uuid(json(check(body(post("/api/v1/projects").header("Authorization","Bearer "+accessToken),
                Map.of("name","Memory project","description","Fixture")),201)),"id");
        var owner=users.findAll().getFirst();
        var member=actor();
        fixtureMember(project,member);

        var file=new MockPart("file","source.txt","Tokyo requirements".getBytes(StandardCharsets.UTF_8));
        file.getHeaders().setContentType(MediaType.TEXT_PLAIN);
        var spec=json(check(multipart(project(project)+"/specifications")
                .part(file,new MockPart("title","Specification".getBytes(StandardCharsets.UTF_8)))
                .header("Authorization","Bearer "+accessToken),201));
        var sources=json(check(as(owner,get(sourcePath(project)).param("sourceType","specification")),200)).get("items");
        UUID specSource=uuid(sources.get(0),"id"), specVersion=uuid(sources.get(0).get("latestVersion"),"id");
        assertEquals(spec.get("id"),sources.get(0).get("latestVersion").get("provenance").get("specificationId"));
        assertEquals(1,systemIndexing.enqueuePending());
        assertEquals(0,systemIndexing.enqueuePending());
        run();
        assertEquals("indexed",json(check(as(owner,get(sourcePath(project)+"/"+specSource)),200))
                .get("latestVersion").get("indexStatus").asString());
        var accepted=check(as(owner,post(project(project)+"/specifications/"+uuid(spec,"id")+"/decompositions")
                .header("Idempotency-Key","memory-decomposition")),202);
        run();
        String backlog=json(check(as(owner,get(accepted.getHeader("Location"))),200)).get("result").asString();
        var before=check(as(owner,get(backlog)),200);
        var tasks=json(check(as(owner,get(sourcePath(project)).param("sourceType","task")),200)).get("items");
        assertEquals(5,tasks.size());
        var leaf=java.util.stream.StreamSupport.stream(tasks.spliterator(),false)
                .filter(s->s.get("latestVersion").get("title").asString().equals("sub")).findFirst().orElseThrow();
        UUID taskSource=uuid(leaf,"id"), oldTaskVersion=uuid(leaf.get("latestVersion"),"id");
        UUID task=uuid(leaf.get("latestVersion").get("provenance"),"taskId");
        String taskPath=sourcePath(project)+"/"+taskSource;
        var patch=json.createObjectNode().put("type","task").put("title","Tokyo edited task").put("description","Exact snapshot")
                .put("acceptanceCriteria","Pass").put("priority",2).put("sortOrder",10).putNull("parentTaskId");
        var edited=check(as(owner,body(put(backlog+"/tasks/"+task).header("If-Match",before.getHeader("ETag")),patch)),200);
        var newTask=json(check(as(owner,get(taskPath)),200)).get("latestVersion");
        assertEquals(2,newTask.get("version").asInt());
        assertEquals(2,newTask.get("provenance").get("taskRevision").asInt());
        assertEquals(1,systemIndexing.enqueuePending());
        for (int i=0; i<5; i++) {
            run();
            systemIndexing.enqueuePending();
        }
        var taskPassage=retrieve(owner,project,Purpose.TASK,Set.of(taskSource)).passages().getFirst();
        assertEquals(uuid(newTask,"id"),taskPassage.sourceVersionId());
        var originalTask=json(check(as(owner,get(taskPath+"/versions/"+oldTaskVersion)),200));
        assertTrue(originalTask.get("text").asString().startsWith("sub"));

        var document=manual(owner,project,"Venus manual context","memory-manual-first");
        run();
        UUID newer=asActor(member,()->knowledge.appendManual(project,document.id,document.version,
                new Knowledge.Document("New manual version","Tokyo exact manual context")));
        run();
        assertEquals(2,json(check(as(owner,get(document.path+"/versions")),200)).get("items").size());
        assertEquals("Venus manual context",json(check(as(owner,get(document.path+"/versions/"+document.version)),200)).get("text").asString());
        var stale=assertThrows(CoreException.class,()->asActor(member,()->knowledge.appendManual(project,document.id,
                document.version,new Knowledge.Document("Stale","Stale text"))));
        assertEquals(412,stale.status());
        assertEquals(2,json(check(as(owner,get(document.path+"/versions")),200)).get("items").size());
        var proposal=proposal("First proposal",specSource,specVersion);
        var created=check(as(member,body(post(project(project)+"/decisions").header("Idempotency-Key","memory-proposal-start"),proposal)),201);
        UUID decision=uuid(json(created),"decisionId");
        String decisionPath=project(project)+"/decisions/"+decision;
        String tag=check(as(owner,get(decisionPath)),200).getHeader("ETag");
        var append=body(post(decisionPath+"/versions").header("If-Match",tag).header("Idempotency-Key","memory-proposal-next"),
                proposal("Second proposal",document.id,newer));
        check(as(owner,append),201);
        assertEquals("First proposal",json(check(as(owner,get(created.getHeader("Location"))),200)).get("title").asString());
        assertEquals(2,json(check(as(owner,get(decisionPath+"/versions")),200)).get("items").size());
        assertTrue(json(check(as(owner,get(decisionPath)),200)).get("currentApprovedVersionId").isNull());

        var found=retrieve(owner,project,Purpose.PROJECT,Set.of(document.id));
        assertEquals(EvidenceStatus.AVAILABLE,found.evidenceStatus());
        var first=found.passages().getFirst();
        assertEquals(newer,first.sourceVersionId());
        var target=new Source(document.id,newer,document.path,null);
        check(as(owner,requestIndex(target,"memory-reindex-same")),202);
        run();
        var second=retrieve(owner,project,Purpose.ASSISTANT,Set.of(document.id)).passages().getFirst();
        assertNotEquals(first.chunkId(),second.chunkId());
        var resolved=json(check(as(member,get(document.path+"/versions/"+newer).param("chunkId",first.chunkId().toString())),200));
        assertEquals(first.excerpt(),resolved.get("chunk").get("text").asString());

        var blocked=java.util.stream.StreamSupport.stream(tasks.spliterator(),false)
                .filter(source->source.get("latestVersion").get("title").asString().equals("b")).findFirst().orElseThrow();
        String blockedPath=sourcePath(project)+"/"+uuid(blocked,"id");
        UUID blockedVersion=uuid(blocked.get("latestVersion"),"id");
        var oldBlocked=json(check(as(owner,get(blockedPath+"/versions/"+blockedVersion)),200));
        assertTrue(oldBlocked.get("text").asString().contains("Blocked by:"));
        var changedEdges=check(as(owner,body(put(backlog+"/dependencies").header("If-Match",edited.getHeader("ETag")),
                Map.of("dependencies",List.of()))),200);
        var latestBlocked=json(check(as(owner,get(blockedPath)),200)).get("latestVersion");
        assertEquals(2,latestBlocked.get("version").asInt());
        assertEquals(3,latestBlocked.get("provenance").get("taskRevision").asInt());
        var changedBlocked=json(check(as(owner,get(blockedPath+"/versions/"+uuid(latestBlocked,"id"))),200));
        assertFalse(changedBlocked.get("text").asString().contains("Blocked by:"));

        check(as(member,delete(backlog+"/tasks/"+task).header("If-Match",changedEdges.getHeader("ETag"))),200);
        assertEquals(EvidenceStatus.EMPTY,retrieve(owner,project,Purpose.TASK,Set.of(taskSource)).evidenceStatus());
        check(as(owner,get(taskPath+"/versions/"+oldTaskVersion)),200);
        assertEquals(EvidenceStatus.EMPTY,retrieve(owner,project,Purpose.CONFLICT,Set.of()).evidenceStatus());
        UUID foreign=create(actor());
        assertEquals(EvidenceStatus.EMPTY,retrieve(owner,project,Purpose.PROJECT,Set.of(UUID.randomUUID())).evidenceStatus());
        assertThrows(CoreException.class,()->retrieve(owner,foreign,Purpose.PROJECT,Set.of()));
    }

    @Test void rankingIsBoundedAndProviderFailuresNeverBecomeEmptyContext() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        var tokyo=manual(owner,project,"Tokyo first","memory-tokyo-source");
        var other=manual(owner,project,"Venus second","memory-venus-source");
        assertEquals(FailureReason.INDEX_NOT_READY,assertThrows(RetrievalFailure.class,
                ()->retrieve(owner,project,Purpose.PROJECT,Set.of())).reason());
        run();
        run();
        var results=retrieve(owner,project,Purpose.PROJECT,Set.of());
        assertEquals(List.of(tokyo.id,other.id),results.passages().stream().map(Passage::sourceId).toList());
        assertEquals(0,results.passages().getFirst().cosineDistance(),0.000001);
        assertEquals(1,contextEngine.retrieve(query(owner,project,Purpose.PROJECT,Set.of(),new RetrievalBudget(1,2500,100)),
                ()->Duration.ofSeconds(5)).passages().size());
        assertEquals(EvidenceStatus.INSUFFICIENT_CONTEXT,contextEngine.retrieve(
                query(owner,project,Purpose.PROJECT,Set.of(),new RetrievalBudget(5,1,100)),()->Duration.ofSeconds(5)).evidenceStatus());
        assertEquals(FailureReason.CANDIDATE_BUDGET_EXCEEDED,assertThrows(RetrievalFailure.class,()->contextEngine.retrieve(
                query(owner,project,Purpose.PROJECT,Set.of(),new RetrievalBudget(5,2500,1)),()->Duration.ofSeconds(5))).reason());
        assertEquals(FailureReason.TIMEOUT,assertThrows(RetrievalFailure.class,()->contextEngine.retrieve(
                query(owner,project,Purpose.PROJECT,Set.of(),RetrievalBudget.defaults()),()->Duration.ZERO)).reason());
        var member=actor();
        fixtureMember(project,member);
        embeddings.beforeResult=()->jdbc.update("DELETE FROM project_members WHERE project_id=? AND user_id=?",project,member.getId());
        assertThrows(CoreException.class,()->retrieve(member,project,Purpose.PROJECT,Set.of()));
        embeddings.beforeResult=()->{};
        embeddings.failAt=embeddings.calls.get()+1;
        assertEquals(FailureReason.UNAVAILABLE,assertThrows(RetrievalFailure.class,
                ()->retrieve(owner,project,Purpose.PROJECT,Set.of())).reason());
        embeddings.incompatible=true;
        assertEquals(FailureReason.INVALID_EMBEDDING,assertThrows(RetrievalFailure.class,
                ()->retrieve(owner,project,Purpose.PROJECT,Set.of())).reason());
    }

    @Test void systemIndexSurvivesCapacityAndConcurrentPollsAndSkipsArchivedProjects() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        UUID spec=UUID.randomUUID();
        try (var conn=DriverManager.getConnection(DATABASE.getJdbcUrl(),DATABASE.getUsername(),DATABASE.getPassword());
             var insert=conn.prepareStatement("""
                 INSERT INTO specifications(id,project_id,uploaded_by,title,content,version)
                 VALUES (?,?,?,'Deferred','Tokyo system snapshot',1)
                 """)) {
            insert.setObject(1,spec);
            insert.setObject(2,project);
            insert.setObject(3,owner.getId());
            insert.executeUpdate();
        }
        var source=json(check(as(owner,get(sourcePath(project)).param("sourceType","specification")),200)).get("items").get(0);
        UUID version=uuid(source.get("latestVersion"),"id");
        for (int i=0; i<8; i++) manual(owner,project,"Fill queue "+i,"memory-fill-queue-"+i);
        assertEquals(0,systemIndexing.enqueuePending());
        run();
        try (var conn=DriverManager.getConnection(DATABASE.getJdbcUrl(),DATABASE.getUsername(),DATABASE.getPassword());
             var lock=conn.prepareStatement("SELECT id FROM projects WHERE id=? FOR UPDATE")) {
            conn.setAutoCommit(false);
            lock.setObject(1,project);
            lock.executeQuery().close();
            assertEquals(0,systemIndexing.enqueuePending());
            conn.rollback();
        }
        var go=new CountDownLatch(1);
        try (var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->{ go.await(); return systemIndexing.enqueuePending(); });
            var b=pool.submit(()->{ go.await(); return systemIndexing.enqueuePending(); });
            go.countDown();
            assertEquals(1,a.get(15,TimeUnit.SECONDS)+b.get(15,TimeUnit.SECONDS));
        }
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM ai_operations WHERE source_version_id=?",Integer.class,version));
        for (int i=0; i<7; i++) run();
        embeddings.failAt=embeddings.calls.get()+1;
        run();
        UUID job=jdbc.queryForObject("SELECT id FROM ai_operations WHERE source_version_id=?",UUID.class,version);
        assertEquals("retry_wait",json(check(as(owner,get(project(project)+"/operations/"+job)),200)).get("stage").asString());
        assertEquals(0,systemIndexing.enqueuePending());
        jdbc.update("UPDATE outbox_events SET next_attempt_at=clock_timestamp() WHERE ai_operation_id=?",job);
        run();
        assertEquals("indexed",json(check(as(owner,get(sourcePath(project)+"/"+uuid(source,"id"))),200))
                .get("latestVersion").get("indexStatus").asString());
        assertEquals(0,systemIndexing.enqueuePending());

        var decision=check(as(owner,body(post(project(project)+"/decisions").header("Idempotency-Key","memory-archive-adr"),
                proposal("Archived proposal",uuid(source,"id"),version))),201);
        var proposal=json(decision);
        seedApproval(uuid(proposal,"decisionId"),uuid(proposal,"id"));
        check(as(owner,post(project(project)+"/archive")),200);
        assertEquals(0,systemIndexing.enqueuePending());
    }

    @Test void conflictRequiresCompleteApprovedEvidenceAndAssistantPrioritizesApprovedPassages() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        var manual=manual(owner,project,"Tokyo reference","memory-assistant-manual");
        run();
        var first=json(check(as(owner,body(post(project(project)+"/decisions").header("Idempotency-Key","memory-first-approved"),
                proposal("Venus design",manual.id,manual.version))),201));
        seedApproval(uuid(first,"decisionId"),uuid(first,"id"));
        assertEquals(1,systemIndexing.enqueuePending());
        run();
        var second=json(check(as(owner,body(post(project(project)+"/decisions").header("Idempotency-Key","memory-second-approved"),
                proposal("Venus pending design",manual.id,manual.version))),201));
        seedApproval(uuid(second,"decisionId"),uuid(second,"id"));

        var strict=assertThrows(RetrievalFailure.class,()->retrieve(owner,project,Purpose.CONFLICT,Set.of()));
        assertEquals(FailureReason.INDEX_NOT_READY,strict.reason());
        assertEquals(1,strict.missingVersions());
        var general=retrieve(owner,project,Purpose.PROJECT,Set.of());
        assertEquals(manual.id,general.passages().getFirst().sourceId());
        var assistant=retrieve(owner,project,Purpose.ASSISTANT,Set.of());
        assertEquals(EvidenceStatus.INSUFFICIENT_CONTEXT,assistant.evidenceStatus());
        var approved=assistant.passages().getFirst();
        assertNotEquals(manual.id,approved.sourceId());
        assertEquals(0,retrieve(owner,project,Purpose.CONFLICT,Set.of(approved.sourceId())).missingVersions());
    }

    @Test void pendingAndFailedSourcesLeaveExplicitPartialEvidenceWithoutBlockingGeneralRetrieval() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        var ready=manual(owner,project,"Tokyo reference","memory-partial-ready");
        run();
        var pending=manual(owner,project,"Venus pending","memory-partial-pending");
        var general=retrieve(owner,project,Purpose.PROJECT,Set.of());
        assertEquals(EvidenceStatus.AVAILABLE,general.evidenceStatus());
        assertEquals(1,general.missingVersions());
        assertEquals(ready.id,general.passages().getFirst().sourceId());
        var tightBudget=contextEngine.retrieve(query(owner,project,Purpose.PROJECT,Set.of(),new RetrievalBudget(1,500,1)),
                ()->Duration.ofSeconds(5));
        assertEquals(general,tightBudget);
        var assistant=retrieve(owner,project,Purpose.ASSISTANT,Set.of());
        assertEquals(EvidenceStatus.INSUFFICIENT_CONTEXT,assistant.evidenceStatus());
        assertEquals(1,assistant.missingVersions());
        assertEquals(general.passages(),assistant.passages());
        assertEquals(0,retrieve(owner,project,Purpose.PROJECT,Set.of(ready.id)).missingVersions());

        embeddings.incompatible=true;
        run();
        embeddings.incompatible=false;
        assertEquals("failed",json(check(as(owner,get(pending.operation)),200)).get("status").asString());
        assertEquals(general,retrieve(owner,project,Purpose.PROJECT,Set.of()));
        var failure=assertThrows(RetrievalFailure.class,()->retrieve(owner,project,Purpose.PROJECT,Set.of(pending.id)));
        assertEquals(FailureReason.INDEX_NOT_READY,failure.reason());
        assertEquals(1,failure.missingVersions());
    }

    @Test void largeDocumentUsesBoundedBatchesAndInvalidBatchCannotReplaceCitations() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        var doc=manual(owner,project," Tokyo".repeat(33_333),"memory-large-batch");
        run();
        var completed=json(check(as(owner,get(doc.operation)),200));
        assertEquals("completed",completed.get("status").asString());
        assertTrue(completed.get("durationMs").asLong()<90_000);
        assertEquals(List.of(32,32,20),embeddings.batches);
        var original=retrieve(owner,project,Purpose.PROJECT,Set.of(doc.id));
        var citation=original.passages().getFirst();
        assertEquals(84,jdbc.queryForObject("SELECT count(*) FROM knowledge_chunks WHERE source_version_id=?",Integer.class,doc.version));

        var reindex=check(as(owner,requestIndex(doc,"memory-invalid-batch")),202);
        embeddings.batches.clear();
        embeddings.truncateBatch=2;
        run();
        embeddings.truncateBatch=0;
        assertEquals("failed",json(check(as(owner,get(reindex.getHeader("Location"))),200)).get("status").asString());
        assertEquals(original,retrieve(owner,project,Purpose.PROJECT,Set.of(doc.id)));
        var historical=json(check(as(owner,get(doc.path+"/versions/"+doc.version).param("chunkId",citation.chunkId().toString())),200));
        assertEquals(citation.excerpt(),historical.get("chunk").get("text").asString());

        var timed=check(as(owner,requestIndex(doc,"memory-timed-batches")),202);
        embeddings.batches.clear();
        embeddings.timeoutBatch=2;
        run();
        var waiting=json(check(as(owner,get(timed.getHeader("Location"))),200));
        assertEquals("retry_wait",waiting.get("stage").asString());
        assertEquals(List.of(32,32),embeddings.batches);
        assertEquals(original,retrieve(owner,project,Purpose.PROJECT,Set.of(doc.id)));
    }

    @Test void failedReindexKeepsPreviousGenerationAndFencingRejectsLateWrite() throws Exception {
        var actor=actor();
        UUID project=create(actor);
        var doc=manual(actor,project,"Tokyo regional excerpt and context. ".repeat(110),"memory-many-chunks");
        run();
        var original=retrieve(actor,project,Purpose.PROJECT,Set.of(doc.id));
        assertTrue(original.passages().size()>1);
        var failed=check(as(actor,requestIndex(doc,"memory-failed-reindex")),202);
        embeddings.failAt=embeddings.calls.get()+2;
        run();
        var status=json(check(as(actor,get(failed.getHeader("Location"))),200));
        assertEquals("retry_wait",status.get("stage").asString());
        assertEquals(original,retrieve(actor,project,Purpose.PROJECT,Set.of(doc.id)));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM knowledge_index_generations WHERE project_id=?",Integer.class,project));
        check(as(actor,requestIndex(doc,"memory-active-reindex-conflict")),409);

        UUID interrupted=uuid(status,"id");
        jdbc.update("UPDATE outbox_events SET next_attempt_at=clock_timestamp() WHERE ai_operation_id=?",interrupted);
        embeddings.beforeResult=()->jdbc.update("""
                UPDATE outbox_events SET lease_until=created_at+interval '1 microsecond'
                   WHERE ai_operation_id=? AND status='processing'
                """,interrupted);
        run();
        embeddings.beforeResult=()->{};
        assertEquals(original,retrieve(actor,project,Purpose.PROJECT,Set.of(doc.id)));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM knowledge_index_generations WHERE project_id=?",Integer.class,project));
    }

    @Test void concurrentReindexAndFailedChunkWriteLeaveOneUsableGeneration() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        var doc=manual(owner,project,"Tokyo excerpt","memory-rollback-initial");
        run();
        var original=retrieve(owner,project,Purpose.PROJECT,Set.of(doc.id));
        var start=new CountDownLatch(1);
        MockHttpServletResponse accepted;
        try (var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->{ start.await(); return mvc.perform(as(owner,requestIndex(doc,"memory-race-first")))
                    .andReturn().getResponse(); });
            var b=pool.submit(()->{ start.await(); return mvc.perform(as(owner,requestIndex(doc,"memory-race-second")))
                    .andReturn().getResponse(); });
            start.countDown();
            var first=a.get(15,TimeUnit.SECONDS);
            var second=b.get(15,TimeUnit.SECONDS);
            assertEquals(Set.of(202,409),Set.of(first.getStatus(),second.getStatus()));
            accepted=first.getStatus()==202?first:second;
        }

        UUID op=uuid(json(accepted),"id");
        try (var conn=DriverManager.getConnection(DATABASE.getJdbcUrl(),DATABASE.getUsername(),DATABASE.getPassword());
             var statement=conn.createStatement()) {
            statement.execute("ALTER TABLE knowledge_chunks ADD CONSTRAINT fixture_reject_new_chunk "
                    +"CHECK (generation_id <> '"+op+"') NOT VALID");
            try {
                run();
            } finally {
                statement.execute("ALTER TABLE knowledge_chunks DROP CONSTRAINT fixture_reject_new_chunk");
            }
        }
        var state=json(check(as(owner,get(accepted.getHeader("Location"))),200));
        assertEquals("failed",state.get("status").asString());
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM knowledge_index_generations WHERE id=?",Integer.class,op));
        assertEquals(original,retrieve(owner,project,Purpose.PROJECT,Set.of(doc.id)));
    }

    @Test void proposalRaceConcealsForeignReferencesAndPreservesApprovedVersion() throws Exception {
        var owner=actor();
        var member=actor();
        UUID project=create(owner);
        fixtureMember(project,member);
        var local=manual(owner,project,"Local evidence","memory-local-evidence");
        var outsider=actor();
        UUID foreign=create(outsider);
        var outside=manual(outsider,foreign,"Foreign evidence","memory-foreign-evidence");
        run();
        run();
        check(as(owner,get(sourcePath(project)+"/"+outside.id)),404);
        check(as(outsider,get(sourcePath(project))),404);
        var create=post(project(project)+"/decisions").header("Idempotency-Key","memory-conceal-citation");
        check(as(owner,body(create,proposal("Foreign",outside.id,outside.version))),404);
        var response=check(as(member,body(post(project(project)+"/decisions").header("Idempotency-Key","memory-seeded-accepted"),
                proposal("Approved Tokyo",local.id,local.version))),201);
        var old=json(response);
        UUID id=uuid(old,"decisionId"), version=uuid(old,"id");
        String path=project(project)+"/decisions/"+id;
        seedApproval(id,version);
        var adr=json(check(as(owner,get(sourcePath(project)).param("sourceType","decision")),200)).get("items").get(0);
        UUID adrId=uuid(adr,"id"), adrVersion=uuid(adr.get("latestVersion"),"id");
        var source=new Source(adrId,adrVersion,sourcePath(project)+"/"+adrId,null);
        assertEquals(1,systemIndexing.enqueuePending());
        assertEquals(0,systemIndexing.enqueuePending());
        run();
        assertEquals(adrId,retrieve(member,project,Purpose.CONFLICT,Set.of()).passages().getFirst().sourceId());

        var tag=check(as(owner,get(path)),200).getHeader("ETag");
        var go=new CountDownLatch(1);
        try (var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->race(member,local,path,tag,"memory-race-version-a",go));
            var b=pool.submit(()->race(owner,local,path,tag,"memory-race-version-b",go));
            go.countDown();
            assertEquals(List.of(201,412),java.util.stream.Stream.of(a.get(12,TimeUnit.SECONDS),b.get(12,TimeUnit.SECONDS)).sorted().toList());
        }
        var state=json(check(as(owner,get(path)),200));
        assertEquals(version,uuid(state,"currentApprovedVersionId"));
        assertNotEquals(version,uuid(state,"latestVersionId"));
        assertEquals(adrVersion,retrieve(member,project,Purpose.CONFLICT,Set.of()).passages().getFirst().sourceVersionId());
        var newVersion=uuid(state,"latestVersionId");
        seedApproval(id,newVersion);
        assertEquals(FailureReason.INDEX_NOT_READY,assertThrows(RetrievalFailure.class,
                ()->retrieve(member,project,Purpose.CONFLICT,Set.of())).reason());
        var latest=json(check(as(owner,get(source.path)),200)).get("latestVersion");
        var replacement=new Source(adrId,uuid(latest,"id"),source.path,null);
        assertEquals(1,systemIndexing.enqueuePending());
        run();
        assertEquals(replacement.version,retrieve(owner,project,Purpose.CONFLICT,Set.of()).passages().getFirst().sourceVersionId());
        check(as(member,get(source.path+"/versions/"+adrVersion)),200);
        check(as(owner,post(project(project)+"/archive")),200);
        check(as(owner,requestIndex(replacement,"memory-archived-index")),409);
        check(as(owner,get(path)),200);
    }

    private int race(User owner,Source source,String path,String tag,String key,CountDownLatch go) throws Exception {
        assertTrue(go.await(5,TimeUnit.SECONDS));
        var request=body(post(path+"/versions").header("If-Match",tag).header("Idempotency-Key",key),
                proposal("New proposal",source.id,source.version));
        return mvc.perform(as(owner,request)).andReturn().getResponse().getStatus();
    }

    private Map<String,Object> proposal(String title,UUID source,UUID version) {
        return Map.of("title",title,"context","Relevant context","decision","Proposed design","rationale","Rationale",
                "sourceReferences",List.of(Map.of("sourceId",source,"sourceVersionId",version)));
    }

    private static void seedApproval(UUID decision,UUID version) throws Exception {
        try (var conn=DriverManager.getConnection(DATABASE.getJdbcUrl(),DATABASE.getUsername(),DATABASE.getPassword())) {
            conn.setAutoCommit(false);
            try (var supersede=conn.prepareStatement("UPDATE decision_versions SET version_status='superseded' WHERE decision_id=? AND version_status='accepted'");
                 var approve=conn.prepareStatement("UPDATE decision_versions SET version_status='accepted' WHERE id=?");
                 var point=conn.prepareStatement("UPDATE architectural_decisions SET current_approved_version_id=?,revision=revision+1 WHERE id=?")) {
                supersede.setObject(1,decision);
                supersede.executeUpdate();
                approve.setObject(1,version);
                approve.executeUpdate();
                point.setObject(1,version);
                point.setObject(2,decision);
                point.executeUpdate();
            }
            conn.commit();
        }
    }
}

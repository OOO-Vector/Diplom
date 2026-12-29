package com.teamai.orchestrator;

import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.core.domain.User;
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
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@Import(ConflictAssistantTests.Fixtures.class)
@TestPropertySource(properties={"teamai.operations.worker-enabled=false","spring.datasource.hikari.maximum-pool-size=4",
        "teamai.conflict.explanation-timeout-ms=400"})
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class ConflictAssistantTests extends ProjectApiTestSupport {
    private static final AiProviders.ModelIdentity MODEL=new AiProviders.ModelIdentity("fixture-classifier","v1","mlp",
            "a".repeat(64),"pair-6145-v1",AiProviders.EMBEDDING_MODEL,1536);
    @Autowired Operations operations;
    @Autowired SystemKnowledgeIndexing indexing;
    @Autowired Control control;

    @TestConfiguration(proxyBeanMethods=false)
    static class Fixtures {
        @Bean Control conflictControl() { return new Control(); }
        @Bean AiProviders.EmbeddingProvider workflowEmbedding() {
            return (text,budget)->{
                budget.check();
                return new AiProviders.Result<>(vector(),"fixture",AiProviders.EMBEDDING_MODEL,1,null);
            };
        }
        @Bean AiProviders.ConflictInferenceProvider workflowInference(Control c) {
            return new AiProviders.ConflictInferenceProvider() {
                @Override public AiProviders.ModelIdentity model() { return MODEL; }
                @Override public AiProviders.Prediction predict(AiProviders.DecisionPair input,AiProviders.Budget budget,
                                                                 AiProviders.TokenUsage usage)
                        throws AiProviders.Failure {
                    budget.check();
                    assertNotNull(input.existing().versionId());
                    assertNotNull(input.proposed().versionId());
                    assertNotEquals(input.existing().versionId(),input.proposed().versionId());
                    usage.record(7,null);
                    if (c.predictions.incrementAndGet()==c.failPair)
                        throw new AiProviders.Failure(AiProviders.Reason.UNAVAILABLE);
                    c.onInference.run();
                    var identity=c.invalidModel?new AiProviders.ModelIdentity(MODEL.modelName(),"unexpected",MODEL.algorithm(),
                            MODEL.artifactSha256(),MODEL.featureSchemaVersion(),MODEL.embeddingModel(),MODEL.embeddingDimensions()):MODEL;
                    return new AiProviders.Prediction(identity,c.conflicts?"conflict":"no_conflict",c.conflicts?0.8:0.1,0.5);
                }
            };
        }
        @Bean AiProviders.ConflictExplanationProvider workflowExplanation(Control c) {
            return (input,budget,usage)->{
                budget.check();
                c.onExplanation.run();
                if (c.explanationUnavailable) throw new AiProviders.Failure(AiProviders.Reason.UNAVAILABLE);
                var cite=c.badExplanationCitation?UUID.randomUUID():input.evidence().getFirst().id();
                usage.record(3,2);
                return new AiProviders.Result<>(new AiProviders.Explanation("Fixture explanation",List.of(cite)),"fixture","fixture-v1",3,2);
            };
        }
        @Bean AiProviders.AssistantProvider workflowAssistant(Control c) {
            return (question,budget,usage)->{
                budget.check();
                c.assistantCalls.incrementAndGet();
                c.lastQuestion=question;
                c.onAnswer.run();
                if (c.answerTimeout) throw new AiProviders.Failure(AiProviders.Reason.TIMEOUT);
                assertEquals(0,question.missingVersions());
                assertTrue(question.history().size()<=6);
                var cite=c.badAnswerCitation?UUID.randomUUID():question.passages().getFirst().id();
                usage.record(4,2);
                return new AiProviders.Result<>(new AiProviders.Answer("Fixture answer for "+question.text(),false,List.of(cite)),
                        "fixture","fixture-v1",4,2);
            };
        }
    }

    static class Control {
        volatile boolean conflicts,invalidModel,explanationUnavailable,badExplanationCitation,answerTimeout,badAnswerCitation;
        volatile int failPair;
        final AtomicInteger predictions=new AtomicInteger(),assistantCalls=new AtomicInteger();
        volatile Runnable onInference=()->{},onAnswer=()->{},onExplanation=()->{};
        volatile AiProviders.Question lastQuestion;
    }

    private static AiProviders.Embedding vector() {
        var coordinates=new float[1536];
        coordinates[0]=1;
        return new AiProviders.Embedding(coordinates);
    }

    @BeforeEach void registerModel() throws Exception {
        control.conflicts=false;
        control.invalidModel=false;
        control.explanationUnavailable=false;
        control.badExplanationCitation=false;
        control.answerTimeout=false;
        control.badAnswerCitation=false;
        control.failPair=0;
        control.predictions.set(0);
        control.assistantCalls.set(0);
        control.onInference=()->{};
        control.onAnswer=()->{};
        control.onExplanation=()->{};
        control.lastQuestion=null;
        try (var conn=DriverManager.getConnection(DATABASE.getJdbcUrl(),DATABASE.getUsername(),DATABASE.getPassword())) {
            UUID dataset=UUID.randomUUID();
            try (var q=conn.prepareStatement("""
                    INSERT INTO ml_datasets(id,name,version,origin,content_sha256)
                    VALUES (?,'Fixture dataset','v1','synthetic',repeat('b',64))
                    """)) {
                q.setObject(1,dataset);
                q.executeUpdate();
            }
            try (var q=conn.prepareStatement("""
                    INSERT INTO ml_models(id,dataset_id,name,version,model_type,algorithm,artifact_uri,artifact_sha256,training_config,trained_at,is_active)
                    VALUES (gen_random_uuid(),?,?,?,'classifier',?,'fixture-only',?,jsonb_build_object(
                        'featureSchemaVersion',?::text,'embeddingModel',?::text,'embeddingDimensions',?::int),now(),true)
                    """)) {
                q.setObject(1,dataset);
                q.setString(2,MODEL.modelName());
                q.setString(3,MODEL.modelVersion());
                q.setString(4,MODEL.algorithm());
                q.setString(5,MODEL.artifactSha256());
                q.setString(6,MODEL.featureSchemaVersion());
                q.setString(7,MODEL.embeddingModel());
                q.setInt(8,MODEL.embeddingDimensions());
                q.executeUpdate();
            }
        }
    }

    record Source(UUID id,UUID version) {}
    record Proposal(String path,String aggregate,UUID decision,UUID version) {}
    record Submitted(String path,UUID id) {}

    private String project(UUID id) { return "/api/v1/projects/"+id; }
    private String key() { return UUID.randomUUID().toString(); }

    private MockHttpServletResponse check(RequestBuilder request,int status) throws Exception {
        var exchange=mvc.perform(request).andReturn();
        var response=exchange.getResponse();
        assertEquals(status,response.getStatus(),response.getContentAsString());
        var model=SimpleResponse.Builder.status(status);
        response.getHeaderNames().forEach(name->model.withHeader(name,response.getHeaders(name)));
        if (!response.getContentAsString().isBlank()) model.withBody(response.getContentAsString());
        var result=CoreContractTests.CONTRACT.validateResponse(exchange.getRequest().getRequestURI(),
                Request.Method.valueOf(exchange.getRequest().getMethod()),model.build());
        assertFalse(result.hasErrors(),()->result.getMessages().toString());
        return response;
    }

    private JsonNode json(MockHttpServletResponse response) throws Exception { return json.readTree(response.getContentAsString()); }
    private UUID id(JsonNode node,String property) { return UUID.fromString(node.get(property).asString()); }

    private Source imported(User owner,UUID project) throws Exception {
        var file=new MockPart("file","context.txt","Verified requirements for the isolated project.".getBytes(StandardCharsets.UTF_8));
        file.getHeaders().setContentType(MediaType.TEXT_PLAIN);
        check(multipart(project(project)+"/specifications")
                .part(file,new MockPart("title","Project specification".getBytes(StandardCharsets.UTF_8)))
                .header("Authorization","Bearer "+tokens.issue(owner.getId())),201);
        var source=json(check(as(owner,get(project(project)+"/knowledge-sources").param("sourceType","specification")),200))
                .get("items").get(0);
        assertEquals(1,indexing.enqueuePending());
        run();
        return new Source(id(source,"id"),id(source.get("latestVersion"),"id"));
    }

    private Proposal proposal(User actor,UUID project,Source source,String title) throws Exception {
        var response=check(as(actor,body(post(project(project)+"/decisions").header("Idempotency-Key",key()),proposalBody(source,title))),201);
        var version=json(response);
        UUID decision=id(version,"decisionId");
        return new Proposal(response.getHeader("Location"),project(project)+"/decisions/"+decision,decision,id(version,"id"));
    }

    private Map<String,Object> proposalBody(Source source,String title) {
        return Map.of("title",title,"context","Application boundary","decision","Constrain the persistence boundary",
                "rationale","Preserve traceability","sourceReferences",List.of(Map.of("sourceId",source.id,"sourceVersionId",source.version)));
    }

    private Submitted start(User actor,Proposal proposal,String key) throws Exception {
        var response=check(as(actor,post(proposal.path+"/conflict-checks").header("Idempotency-Key",key)),202);
        return new Submitted(response.getHeader("Location"),id(json(response),"id"));
    }

    private JsonNode operation(User actor,Submitted operation) throws Exception {
        return json(check(as(actor,get(operation.path)),200));
    }

    private void assertUsage(User owner,Submitted submitted,Integer input,Integer output) throws Exception {
        var status=operation(owner,submitted);
        assertTokenCount(input,status.get("inputTokens"));
        assertTokenCount(output,status.get("outputTokens"));
        assertEquals(input,jdbc.queryForObject("SELECT input_tokens FROM ai_operations WHERE id=?",Integer.class,submitted.id));
        assertEquals(output,jdbc.queryForObject("SELECT output_tokens FROM ai_operations WHERE id=?",Integer.class,submitted.id));
    }

    private static void assertTokenCount(Integer expected,JsonNode actual) {
        if (expected==null) assertTrue(actual==null || actual.isNull());
        else assertEquals(expected,actual.asInt());
    }

    private JsonNode completed(User actor,Submitted operation) throws Exception {
        var status=operation(actor,operation);
        assertEquals("completed",status.get("status").asString(),status::toString);
        return json(check(as(actor,get(status.get("result").asString())),200));
    }

    private void run() { assertTrue(operations.dispatchOne(UUID.randomUUID())); }
    private String tag(User actor,Proposal proposal) throws Exception {
        return check(as(actor,get(proposal.aggregate)),200).getHeader("ETag");
    }

    private MockHttpServletRequestBuilder review(Proposal proposal,String tag,String key,Map<String,?> input) {
        return body(post(proposal.path+"/reviews").header("If-Match",tag).header("Idempotency-Key",key),input);
    }

    private void approveFirst(User owner,Proposal first) throws Exception {
        var job=start(owner,first,key());
        run();
        var check=completed(owner,job);
        assertEquals("insufficient_context",check.get("result").asString());
        check(as(owner,review(first,tag(owner,first),key(),Map.of("outcome","approve","conflictCheckId",id(check,"id"),
                "acknowledgeInsufficientContext",true))),200);
    }

    private String session(User actor,UUID project) throws Exception {
        return check(as(actor,body(post(project(project)+"/chat-sessions"),Map.of("title","Private fixture"))),201).getHeader("Location");
    }

    private Submitted ask(User actor,String session,String token,Source source) throws Exception {
        Map<String,?> input=source==null?Map.of("question","Where is project evidence?")
                :Map.of("question","Where is project evidence?","sourceIds",List.of(source.id));
        var accepted=check(as(actor,body(post(session+"/messages").header("Idempotency-Key",token),input)),202);
        return new Submitted(accepted.getHeader("Location"),id(json(accepted),"id"));
    }

    @Test void acceptanceCoversExactConflictOverrideAndPrivateGroundedRetry() throws Exception {
        var owner=actor();
        var member=actor();
        var peer=actor();
        UUID project=create(owner);
        fixtureMember(project,member);
        fixtureMember(project,peer);
        Source source=imported(owner,project);
        var first=proposal(member,project,source,"First design");
        String initialTag=tag(owner,first);
        check(as(owner,review(first,initialTag,key(),Map.of("outcome","approve"))),409);
        var empty=start(member,first,key());
        run();
        var emptyCheck=completed(owner,empty);
        assertEquals("insufficient_context",emptyCheck.get("result").asString());
        assertEquals(0,control.predictions.get());
        assertUsage(owner,empty,null,null);
        UUID checkId=id(emptyCheck,"id");
        check(as(owner,review(first,initialTag,key(),Map.of("outcome","approve","conflictCheckId",checkId))),422);
        var approval=Map.of("outcome","approve","conflictCheckId",checkId,"acknowledgeInsufficientContext",true);
        check(as(member,review(first,initialTag,key(),approval)),403);
        String approveKey=key();
        var approved=check(as(owner,review(first,initialTag,approveKey,approval)),200);
        assertEquals("accepted",json(approved).get("status").asString());
        assertEquals(approved.getHeader("ETag"),check(as(owner,review(first,initialTag,approveKey,approval)),200).getHeader("ETag"));
        assertEquals("1",jdbc.queryForObject("SELECT generation::text FROM approved_decision_generations WHERE project_id=?",String.class,project));
        assertEquals(1,indexing.enqueuePending());
        run();

        var pending=proposal(member,project,source,"Will require a fresh check");
        var oldJob=start(member,pending,key());
        run();
        UUID staleId=id(completed(owner,oldJob),"id");
        var second=proposal(member,project,source,"Conflict design");
        control.conflicts=true;
        var conflicting=start(member,second,key());
        run();
        var evidence=completed(owner,conflicting);
        assertEquals("possible_conflict",evidence.get("result").asString());
        assertEquals("available",evidence.get("explanationStatus").asString());
        assertUsage(owner,conflicting,11,2);
        var citation=evidence.get("evidence").get(0).get("citation");
        var linked=json(check(as(owner,get(citation.get("href").asString())),200));
        assertEquals(citation.get("excerpt"),linked.get("chunk").get("text"));
        assertEquals(first.version,id(evidence.get("evidence").get(0),"versionId"));
        check(as(owner,get(second.path+"/conflict-checks")),200);
        String secondTag=tag(owner,second);
        UUID conflictId=id(evidence,"id");
        check(as(owner,review(second,secondTag,key(),Map.of("outcome","approve","conflictCheckId",conflictId,
                "relatedDecisionId",first.decision))),400);
        check(as(owner,review(second,secondTag,key(),Map.of("outcome","approve","conflictCheckId",conflictId))),422);
        check(as(owner,review(second,secondTag,key(),Map.of("outcome","approve","conflictCheckId",conflictId,
                "overrideJustification","Constrained project scope makes the tradeoff acceptable"))),200);
        assertEquals("stale",completed(owner,conflicting).get("freshness").asString());
        assertEquals(first.version,id(json(check(as(owner,get(first.aggregate)),200)),"currentApprovedVersionId"));
        var stale=check(as(owner,review(pending,tag(owner,pending),key(),
                Map.of("outcome","approve","conflictCheckId",staleId))),409);
        assertEquals("STALE_CONFLICT_CHECK",json(stale).get("code").asString());
        check(as(member,get(second.path+"/reviews")),200);
        assertEquals(1,indexing.enqueuePending());
        run();

        String privateChat=session(member,project);
        check(as(member,get(privateChat)),200);
        check(as(peer,get(privateChat+"/messages")),404);
        check(as(owner,get(privateChat)),404);
        assertEquals(0,json(check(as(owner,get(project(project)+"/chat-sessions")),200)).get("items").size());
        String token=key();
        var job=ask(member,privateChat,token,source);
        assertEquals(job,ask(member,privateChat,token,source));
        check(as(member,body(post(privateChat+"/messages").header("Idempotency-Key",token),Map.of("question","Changed"))),409);
        check(as(member,body(post(privateChat+"/messages").header("Idempotency-Key",key()),Map.of("question","Another question"))),409);
        check(as(owner,get(job.path)),404);
        control.answerTimeout=true;
        for (int i=0; i<3; i++) {
            if (i>0) due(job);
            run();
        }
        assertEquals("failed",operation(member,job).get("status").asString());
        assertUsage(member,job,3,null);
        check(as(owner,post(job.path+"/retries").header("Idempotency-Key",key())),404);
        var retryResponse=check(as(member,post(job.path+"/retries").header("Idempotency-Key",key())),202);
        var retry=new Submitted(retryResponse.getHeader("Location"),id(json(retryResponse),"id"));
        control.answerTimeout=false;
        run();
        var messages=completed(member,retry).get("items");
        assertUsage(member,retry,5,2);
        assertEquals(2,messages.size());
        assertEquals(1,messages.get(0).get("sequence").asInt());
        assertEquals(2,messages.get(1).get("sequence").asInt());
        assertEquals(messages.get(0).get("id"),messages.get(1).get("replyToMessageId"));
        assertEquals("grounded",messages.get(1).get("answerStatus").asString());
        var answerCite=messages.get(1).get("citations").get(0);
        assertEquals(source.version,id(answerCite,"sourceVersionId"));
        check(as(member,get(answerCite.get("href").asString())),200);
        jdbc.update("DELETE FROM project_members WHERE project_id=? AND user_id=?",project,member.getId());
        check(as(member,get(privateChat)),404);
        check(as(member,get(retry.path)),404);
    }

    @Test void settledAutomaticRetryAccumulatesUsageOnceAndIdempotentReplayAddsNothing() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        var source=imported(owner,project);
        approveFirst(owner,proposal(owner,project,source,"Approved for comparison"));
        assertEquals(1,indexing.enqueuePending());
        run();
        var proposal=proposal(owner,project,source,"Usage on retry");
        String key=key();
        var submitted=start(owner,proposal,key);

        control.failPair=1;
        run();
        assertUsage(owner,submitted,8,null);
        assertEquals("retry_wait",operation(owner,submitted).get("stage").asString());

        due(submitted);
        run();
        assertEquals("no_conflict",completed(owner,submitted).get("result").asString());
        assertUsage(owner,submitted,19,2);
        assertEquals(submitted,start(owner,proposal,key));
        assertUsage(owner,submitted,19,2);
    }

    @Test void inferenceFailuresAreAtomicAndModelOrGenerationChangesInvalidateApproval() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        Source source=imported(owner,project);
        var first=proposal(owner,project,source,"First accepted");
        approveFirst(owner,first);
        assertEquals(1,indexing.enqueuePending());
        run();

        var second=proposal(owner,project,source,"Second accepted");
        var secondJob=start(owner,second,key());
        run();
        var secondCheck=completed(owner,secondJob);
        assertEquals("no_conflict",secondCheck.get("result").asString());
        check(as(owner,review(second,tag(owner,second),key(),Map.of("outcome","approve","conflictCheckId",id(secondCheck,"id")))),200);

        var candidate=proposal(owner,project,source,"Failure tests");
        var missing=start(owner,candidate,key());
        run();
        assertEquals("retry_wait",operation(owner,missing).get("stage").asString());
        assertEquals(1,control.predictions.get());
        assertUsage(owner,missing,null,null);
        assertEquals(1,indexing.enqueuePending());
        // The retry is in backoff so the newly queued approved source can be indexed.
        run();

        control.failPair=control.predictions.get()+2;
        due(missing);
        run();
        assertEquals("retry_wait",operation(owner,missing).get("stage").asString());
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM conflict_checks WHERE ai_operation_id=?",Integer.class,missing.id));
        assertUsage(owner,missing,15,null);
        control.failPair=0;
        control.invalidModel=true;
        due(missing);
        run();
        assertEquals("failed",operation(owner,missing).get("status").asString());
        assertEquals("INVALID_PROVIDER_RESPONSE",operation(owner,missing).get("error").get("code").asString());
        assertUsage(owner,missing,23,null);
        control.invalidModel=false;
        control.badExplanationCitation=true;
        var partial=start(owner,candidate,key());
        run();
        var kept=completed(owner,partial);
        assertEquals("no_conflict",kept.get("result").asString());
        assertEquals(2,kept.get("evidence").size());
        assertEquals("failed",kept.get("explanationStatus").asString());
        assertEquals("INVALID_PROVIDER_RESPONSE",kept.get("explanationError").get("code").asString());
        assertUsage(owner,partial,18,2);
        control.badExplanationCitation=false;
        control.explanationUnavailable=true;

        var stale=start(owner,candidate,key());
        control.onInference=()->{
            control.onInference=()->{};
            try {
                check(as(owner,review(candidate,tag(owner,candidate),key(),Map.of("outcome","approve","conflictCheckId",id(kept,"id")))),200);
            } catch (Exception error) {
                throw new IllegalStateException(error);
            }
        };
        run();
        var staleEvidence=completed(owner,stale);
        assertEquals("stale",staleEvidence.get("freshness").asString());
        assertEquals("failed",staleEvidence.get("explanationStatus").asString());
        assertEquals("PROVIDER_UNAVAILABLE",staleEvidence.get("explanationError").get("code").asString());
        assertUsage(owner,stale,15,null);

        assertEquals(1,indexing.enqueuePending());
        run();
        var modelProposal=proposal(owner,project,source,"Model freshness");
        var modelJob=start(owner,modelProposal,key());
        run();
        var modelEvidence=completed(owner,modelJob);
        try (var conn=DriverManager.getConnection(DATABASE.getJdbcUrl(),DATABASE.getUsername(),DATABASE.getPassword());
             var change=conn.prepareStatement("UPDATE ml_models SET is_active=false WHERE name=?")) {
            change.setString(1,MODEL.modelName());
            change.executeUpdate();
        }
        var invalidated=check(as(owner,review(modelProposal,tag(owner,modelProposal),key(),
                Map.of("outcome","approve","conflictCheckId",id(modelEvidence,"id")))),409);
        assertEquals("STALE_CONFLICT_CHECK",json(invalidated).get("code").asString());
        assertEquals("stale",completed(owner,modelJob).get("freshness").asString());
    }

    @Test void reviewRaceAndSupersessionPreserveExactHistory() throws Exception {
        var owner=actor();
        var member=actor();
        UUID project=create(owner);
        fixtureMember(project,member);
        Source source=imported(owner,project);
        var first=proposal(member,project,source,"Initial version");
        approveFirst(owner,first);
        assertEquals(1,indexing.enqueuePending());
        run();
        var append=check(as(owner,body(post(first.aggregate+"/versions").header("If-Match",tag(owner,first))
                .header("Idempotency-Key",key()),proposalBody(source,"Second version"))),201);
        var second=new Proposal(append.getHeader("Location"),first.aggregate,first.decision,id(json(append),"id"));
        var result=start(member,second,key());
        run();
        UUID conflict=id(completed(member,result),"id");
        String expected=tag(owner,second);
        var wrong=check(as(owner,review(second,expected,key(),Map.of("outcome","approve","conflictCheckId",UUID.randomUUID()))),404);
        assertEquals("NOT_FOUND",json(wrong).get("code").asString());
        var go=new CountDownLatch(1);
        try (var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->reviewRace(owner,second,expected,conflict,go));
            var b=pool.submit(()->reviewRace(owner,second,expected,conflict,go));
            go.countDown();
            assertEquals(List.of(200,412),java.util.stream.Stream.of(a.get(15,TimeUnit.SECONDS),b.get(15,TimeUnit.SECONDS)).sorted().toList());
        }
        assertEquals("superseded",json(check(as(owner,get(first.path)),200)).get("status").asString());
        assertEquals("accepted",json(check(as(owner,get(second.path)),200)).get("status").asString());
        assertEquals("2",jdbc.queryForObject("SELECT generation::text FROM approved_decision_generations WHERE project_id=?",String.class,project));
        assertEquals(1,json(check(as(owner,get(second.path+"/reviews")),200)).get("items").size());
        var rejected=proposal(owner,project,source,"Rejected test");
        var revision=proposal(owner,project,source,"Revision test");
        check(as(owner,review(rejected,tag(owner,rejected),key(),Map.of("outcome","reject"))),422);
        assertEquals("rejected",json(check(as(owner,review(rejected,tag(owner,rejected),key(),
                Map.of("outcome","reject","reason","Rejected with reason"))),200)).get("status").asString());
        assertEquals("revision_requested",json(check(as(owner,review(revision,tag(owner,revision),key(),
                Map.of("outcome","request_revision","reason","Revision needed"))),200)).get("status").asString());
        check(as(member,post(revision.path+"/conflict-checks").header("Idempotency-Key",key())),409);
        UUID foreign=create(actor());
        check(as(owner,get(revision.path.replace(project.toString(),foreign.toString())+"/reviews")),404);
        var archived=proposal(owner,project,source,"Archived test");
        String etag=tag(owner,archived);
        check(as(owner,post(project(project)+"/archive")),200);
        check(as(owner,review(archived,etag,key(),Map.of("outcome","reject","reason","Read only"))),409);
    }

    private int reviewRace(User actor,Proposal proposal,String revision,UUID conflict,CountDownLatch go) throws Exception {
        assertTrue(go.await(5,TimeUnit.SECONDS));
        return mvc.perform(as(actor,review(proposal,revision,key(),Map.of("outcome","approve","conflictCheckId",conflict))))
                .andReturn().getResponse().getStatus();
    }

    @Test void emptyPartialAndInvalidCitationsKeepAssistantHonestAndLeaseFenceBlocksLateWrite() throws Exception {
        var owner=actor();
        var peer=actor();
        UUID project=create(owner);
        fixtureMember(project,peer);
        String session=session(owner,project);
        var empty=ask(owner,session,key(),null);
        run();
        var initial=completed(owner,empty).get("items").get(1);
        assertEquals("insufficient_context",initial.get("answerStatus").asString());
        assertEquals(0,control.assistantCalls.get());

        Source ready=imported(owner,project);
        // Keep a second eligible source unindexed to establish partial evidence.
        var payload=Map.of("title","Pending","text","Unindexed project text");
        var pending=check(as(owner,body(post(project(project)+"/knowledge-sources").header("Idempotency-Key",key()),payload)),201);
        UUID indexOperation=id(json(pending).get("latestVersion"),"indexOperationId");
        jdbc.update("UPDATE outbox_events SET next_attempt_at=clock_timestamp()+interval '1 hour' WHERE ai_operation_id=?",indexOperation);
        var partial=ask(owner,session,key(),null);
        run();
        var partialAnswer=completed(owner,partial).get("items").get(3);
        assertEquals("insufficient_context",partialAnswer.get("answerStatus").asString());
        assertEquals(0,partialAnswer.get("citations").size());
        assertEquals(0,control.assistantCalls.get());
        check(as(owner,body(post(session+"/messages").header("Idempotency-Key",key()),
                Map.of("question","Foreign source","sourceIds",List.of(UUID.randomUUID())))),422);
        check(as(peer,get(session)),404);

        control.badAnswerCitation=true;
        var invalid=ask(owner,session,key(),ready);
        run();
        assertEquals("INVALID_PROVIDER_RESPONSE",operation(owner,invalid).get("error").get("code").asString());
        assertEquals(5,json(check(as(owner,get(session+"/messages")),200)).get("items").size());
        control.badAnswerCitation=false;

        var late=ask(owner,session,key(),ready);
        control.onAnswer=()->jdbc.update("UPDATE outbox_events SET lease_until=created_at+interval '1 microsecond' WHERE ai_operation_id=?",late.id);
        run();
        control.onAnswer=()->{};
        assertEquals(6,json(check(as(owner,get(session+"/messages")),200)).get("items").size());
        assertTrue(operations.recoverExpired());
        due(late);
        run();
        assertEquals(7,completed(owner,late).get("items").size());
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM chat_messages WHERE ai_operation_id=?",Integer.class,late.id));
    }

    @Test void reviewAndAnswerRollbackWhenDependentWritesFail() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        Source source=imported(owner,project);
        var proposal=proposal(owner,project,source,"Atomic approval");
        var conflict=start(owner,proposal,key());
        run();
        var result=completed(owner,conflict);
        String expected=tag(owner,proposal);
        String token=key();
        var payload=Map.of("outcome","approve","conflictCheckId",id(result,"id"),"acknowledgeInsufficientContext",true);

        try (var conn=DriverManager.getConnection(DATABASE.getJdbcUrl(),DATABASE.getUsername(),DATABASE.getPassword());
             var statement=conn.createStatement()) {
            statement.execute("ALTER TABLE adr_version_reviews ADD CONSTRAINT fixture_reject_review CHECK (decision_version_id <> '"
                    +proposal.version+"') NOT VALID");
            try {
                check(as(owner,review(proposal,expected,token,payload)),500);
            } finally {
                statement.execute("ALTER TABLE adr_version_reviews DROP CONSTRAINT fixture_reject_review");
            }
        }
        assertEquals(expected,tag(owner,proposal));
        assertEquals("proposed",json(check(as(owner,get(proposal.path)),200)).get("status").asString());
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM approved_decision_generations WHERE project_id=?",Integer.class,project));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM knowledge_sources WHERE decision_id=?",Integer.class,proposal.decision));
        check(as(owner,review(proposal,expected,token,payload)),200);

        String session=session(owner,project);
        var answer=ask(owner,session,key(),source);
        try (var conn=DriverManager.getConnection(DATABASE.getJdbcUrl(),DATABASE.getUsername(),DATABASE.getPassword());
             var statement=conn.createStatement()) {
            statement.execute("ALTER TABLE chat_message_sources ADD CONSTRAINT fixture_reject_answer_citation CHECK (source_id <> '"
                    +source.id+"') NOT VALID");
            try {
                run();
            } finally {
                statement.execute("ALTER TABLE chat_message_sources DROP CONSTRAINT fixture_reject_answer_citation");
            }
        }
        var state=operation(owner,answer);
        assertEquals("failed",state.get("status").asString());
        assertEquals(1,json(check(as(owner,get(session+"/messages")),200)).get("items").size());
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM chat_message_sources WHERE project_id=?",Integer.class,project));
    }

    @Test void checkedModelRevisionSurvivesConcurrentConfigChangeAndBlocksApprovalEvenAfterRevert() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        var source=imported(owner,project);
        var baseline=proposal(owner,project,source,"Approved evidence");
        approveFirst(owner,baseline);
        assertEquals(1,indexing.enqueuePending());
        run();
        var candidate=proposal(owner,project,source,"Configuration race");
        var job=start(owner,candidate,key());
        var entered=new CountDownLatch(1);
        var resume=new CountDownLatch(1);
        control.onInference=()->{
            entered.countDown();
            try {
                assertTrue(resume.await(10,TimeUnit.SECONDS));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
        };
        try (var pool=Executors.newSingleThreadExecutor()) {
            var running=pool.submit(this::run);
            try {
                assertTrue(entered.await(10,TimeUnit.SECONDS));
                try (var conn=DriverManager.getConnection(DATABASE.getJdbcUrl(),DATABASE.getUsername(),DATABASE.getPassword());
                     var sql=conn.createStatement()) {
                    sql.executeUpdate("UPDATE ml_models SET training_config=training_config||'{\"encoderRevision\":2}'::jsonb WHERE is_active");
                    sql.executeUpdate("UPDATE ml_models SET training_config=training_config-'encoderRevision' WHERE is_active");
                }
            } finally {
                resume.countDown();
            }
            running.get(10,TimeUnit.SECONDS);
        }
        control.onInference=()->{};
        var historical=completed(owner,job);
        assertEquals("stale",historical.get("freshness").asString());
        assertEquals(baseline.version,id(historical.get("evidence").get(0),"versionId"));
        var persisted=jdbc.queryForMap("""
                SELECT c.model_configuration_revision pinned,m.configuration_revision current_revision,
                    c.approved_generation,c.model_identity->>'artifactSha256' artifact,c.model_identity->>'modelVersion' model_version
                FROM conflict_checks c JOIN ml_models m ON m.id=c.model_id WHERE c.id=?
                """,id(historical,"id"));
        assertEquals(1L,persisted.get("pinned"));
        assertEquals(3L,persisted.get("current_revision"));
        assertEquals(1L,persisted.get("approved_generation"));
        assertEquals(MODEL.artifactSha256(),persisted.get("artifact"));
        assertEquals(MODEL.modelVersion(),persisted.get("model_version"));
        var rejected=check(as(owner,review(candidate,tag(owner,candidate),key(),
                Map.of("outcome","approve","conflictCheckId",id(historical,"id")))),409);
        assertEquals("STALE_CONFLICT_CHECK",json(rejected).get("code").asString());

        var newJob=start(owner,candidate,key());
        run();
        var current=completed(owner,newJob);
        assertEquals("current",current.get("freshness").asString());
        String revision=tag(owner,candidate);
        try (var conn=DriverManager.getConnection(DATABASE.getJdbcUrl(),DATABASE.getUsername(),DATABASE.getPassword());
             var observe=DriverManager.getConnection(DATABASE.getJdbcUrl(),DATABASE.getUsername(),DATABASE.getPassword());
             var sql=conn.createStatement();
             var pool=Executors.newSingleThreadExecutor()) {
            conn.setAutoCommit(false);
            sql.executeUpdate("UPDATE ml_models SET is_active=false WHERE is_active");
            var review=pool.submit(()->mvc.perform(as(owner,review(candidate,revision,key(),
                    Map.of("outcome","approve","conflictCheckId",id(current,"id"))))).andReturn().getResponse());
            try {
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                boolean blocked=false;
                try (var monitor=observe.createStatement()) {
                    while (System.nanoTime()<deadline && !blocked) {
                        try (var rows=monitor.executeQuery("""
                                SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE wait_event_type='Lock'
                                    AND query LIKE 'SELECT apply_managed_adr_review%')
                                """)) {
                            rows.next();
                            blocked=rows.getBoolean(1);
                        }
                        if (!blocked) TimeUnit.MILLISECONDS.sleep(25);
                    }
                }
                assertTrue(blocked,"approval must wait for the in-flight model update");
            } finally {
                conn.commit();
            }
            var response=review.get(10,TimeUnit.SECONDS);
            assertEquals(409,response.getStatus(),response.getContentAsString());
            assertEquals("STALE_CONFLICT_CHECK",json(response).get("code").asString());
        }
    }

    @Test void nonCooperativeExplanationsCannotDiscardClassificationOrOccupyOperationWorkers() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        var source=imported(owner,project);
        var baseline=proposal(owner,project,source,"Indexed evidence");
        approveFirst(owner,baseline);
        assertEquals(1,indexing.enqueuePending());
        run();
        var blocked=new CountDownLatch(2);
        var release=new CountDownLatch(1);
        var released=new CountDownLatch(2);
        control.onExplanation=()->{
            blocked.countDown();
            boolean stopped=false;
            while (!stopped) {
                try {
                    release.await();
                    stopped=true;
                } catch (InterruptedException ignored) {
                    // Simulate an adapter that ignores cancellation.
                }
            }
            released.countDown();
        };
        UUID firstCheck=null;
        try (var pool=Executors.newSingleThreadExecutor()) {
            try {
                for (int i=0; i<3; i++) {
                    var candidate=proposal(owner,project,source,"Explanation attempt "+i);
                    var job=start(owner,candidate,key());
                    pool.submit(this::run).get(5,TimeUnit.SECONDS);
                    var check=completed(owner,job);
                    assertEquals("no_conflict",check.get("result").asString());
                    assertEquals("failed",check.get("explanationStatus").asString());
                    assertEquals(i<2?"OPERATION_TIMEOUT":"PROVIDER_RATE_LIMITED",check.get("explanationError").get("code").asString());
                    assertEquals(baseline.version,id(check.get("evidence").get(0),"versionId"));
                    assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM ml_predictions WHERE conflict_check_id=?",
                            Integer.class,id(check,"id")));
                    if (i==0) firstCheck=id(check,"id");
                }
                assertEquals(0,blocked.getCount());
            } finally {
                release.countDown();
            }
        }
        assertTrue(released.await(5,TimeUnit.SECONDS));
        assertEquals("failed",jdbc.queryForObject("SELECT explanation_status FROM conflict_checks WHERE id=?",String.class,firstCheck));

        var next=proposal(owner,project,source,"Lease fence");
        var fenced=start(owner,next,key());
        control.onExplanation=()->jdbc.update("""
                UPDATE outbox_events SET lease_until=created_at+interval '1 microsecond' WHERE ai_operation_id=?
                """,fenced.id);
        run();
        control.onExplanation=()->{};
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM conflict_checks WHERE ai_operation_id=?",Integer.class,fenced.id));
        assertTrue(operations.recoverExpired());
        due(fenced);
        run();
        assertEquals("no_conflict",completed(owner,fenced).get("result").asString());
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM conflict_checks WHERE ai_operation_id=?",Integer.class,fenced.id));
    }

    @Test void historicalChatRetryKeepsOriginalContextAndPairsLaterHistoryByQuestion() throws Exception {
        var owner=actor();
        var peer=actor();
        UUID project=create(owner);
        fixtureMember(project,peer);
        Source source=imported(owner,project);
        String session=session(owner,project);
        askText(owner,session,source,"Introduction");
        run();
        control.answerTimeout=true;
        var old=askText(owner,session,source,"Older failed question");
        for (int i=0; i<3; i++) {
            if (i>0) due(old);
            run();
        }
        assertEquals("failed",operation(owner,old).get("status").asString());
        control.answerTimeout=false;
        var newer=askText(owner,session,source,"Newer question");
        check(as(owner,post(old.path+"/retries").header("Idempotency-Key",key())),409);
        run();
        var inOrder=completed(owner,newer).get("items");
        UUID oldQuestion=id(inOrder.get(2),"id");
        UUID newerAnswer=id(inOrder.get(4),"id");
        check(as(peer,post(old.path+"/retries").header("Idempotency-Key",key())),404);
        var response=check(as(owner,post(old.path+"/retries").header("Idempotency-Key",key())),202);
        var retried=new Submitted(response.getHeader("Location"),id(json(response),"id"));
        run();
        assertEquals("Older failed question",control.lastQuestion.text());
        assertEquals(List.of("Introduction","Fixture answer for Introduction"),historyText());
        var timeline=completed(owner,retried).get("items");
        assertEquals(6,timeline.size());
        assertEquals(newerAnswer,id(timeline.get(4),"id"));
        assertEquals(oldQuestion,id(timeline.get(5),"replyToMessageId"));
        assertEquals(6,timeline.get(5).get("sequence").asInt());
        check(as(owner,post(old.path+"/retries").header("Idempotency-Key",key())),409);

        askText(owner,session,source,"Follow-up");
        run();
        assertEquals(List.of("Introduction","Fixture answer for Introduction","Older failed question",
                "Fixture answer for Older failed question","Newer question","Fixture answer for Newer question"),historyText());
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM chat_messages WHERE reply_to_message_id=?",Integer.class,oldQuestion));
    }

    @Test void chatRejectsMalformedRequestsAndLogsOnlyOperationalMetadataForUnicode() throws Exception {
        var owner=actor();
        var peer=actor();
        UUID project=create(owner);
        fixtureMember(project,peer);
        Source source=imported(owner,project);
        var session=session(owner,project);
        var messages=session+"/messages";
        for (String invalid : List.of("", " \u00a0 ", "🧪".repeat(4001))) {
            check(as(owner,body(post(messages).header("Idempotency-Key",key()),Map.of("question",invalid))),400);
        }
        check(as(owner,post(messages).header("Idempotency-Key",key()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"question\":\"first\",\"question\":\"second\"}")),400);
        check(as(owner,post(messages).header("Idempotency-Key",key()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"question\":")),400);
        check(as(owner,post(messages).header("Idempotency-Key",key()).contentType(MediaType.APPLICATION_JSON)
                .content(new byte[256*1024+1])),413);
        var invalidId=project(project)+"/chat-sessions/not-a-uuid/messages";
        check(as(owner,body(post(invalidId).header("Idempotency-Key",key()),Map.of("question","Question"))),400);
        check(as(peer,body(post(messages).header("Idempotency-Key",key()),Map.of("question","Question"))),404);

        var logger=(ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(
                "com.teamai.orchestrator.memory.ChatAnswerHandler");
        var sink=new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        sink.start();
        logger.addAppender(sink);
        try {
            var question="Как лучше восстановить базу 🧪? PRIVATE_INPUT_FIXTURE";
            var job=askText(owner,session,source,question);
            run();
            var history=completed(owner,job).get("items");
            assertEquals(2,history.size());
            assertEquals(question,history.get(0).get("content").asString());
            assertEquals("Fixture answer for "+question,history.get(1).get("content").asString());
            var line=sink.list.getFirst().getFormattedMessage();
            assertFalse(line.contains("PRIVATE_INPUT_FIXTURE"));
            assertFalse(line.contains("Verified requirements"));
            assertFalse(line.contains(owner.getId().toString()));
            var event=json.readTree(line);
            assertEquals(job.id.toString(),event.path("operationId").asString());
            assertEquals(event.path("operationId"),event.path("correlationId"));
            assertEquals("assistant_guidance_v2",event.path("promptTemplate").asString());
            assertEquals("grounded",event.path("outcome").asString());
            assertEquals("fixture-v1",event.path("model").asString());
            assertEquals(1,event.path("retrievalResultCount").asInt());
            assertEquals(5,event.path("inputTokens").asInt());
            assertEquals(2,event.path("outputTokens").asInt());
        } finally {
            logger.detachAppender(sink);
            sink.stop();
        }
    }

    @Test void assistantRateLimitDoesNotChargeReplayOrPersistRejectedQuestion() throws Exception {
        var owner=actor();
        var peer=actor();
        UUID project=create(owner);
        fixtureMember(project,peer);
        var session=session(owner,project);
        var replayKey=key();
        var original=ask(owner,session,replayKey,null);
        run();
        for (int i=1;i<8;i++) {
            ask(owner,session,key(),null);
            run();
        }
        var limited=check(as(owner,body(post(session+"/messages").header("Idempotency-Key",key()),
                Map.of("question","One more question"))),429);
        assertEquals("RATE_LIMITED",json(limited).path("code").asString());
        long seconds=Long.parseLong(limited.getHeader("Retry-After"));
        assertTrue(seconds>=1 && seconds<=60);
        assertEquals(original,ask(owner,session,replayKey,null));
        assertEquals(16,json(check(as(owner,get(session+"/messages")),200)).get("items").size());
        var other=ask(peer,session(peer,project),key(),null);
        run();
        completed(peer,other);
    }

    @Test void tenAuthenticatedClientsKeepPrivateAnswersAndOneSlowAttemptLeavesCapacity() throws Exception {
        record Client(User actor,String session,Source source) {}
        var clients=new java.util.ArrayList<Client>();
        for (int group=0;group<2;group++) {
            var owner=actor();
            UUID project=create(owner);
            var source=imported(owner,project);
            clients.add(new Client(owner,session(owner,project),source));
            for (int i=0;i<4;i++) {
                var member=actor();
                fixtureMember(project,member);
                clients.add(new Client(member,session(member,project),source));
            }
        }
        var gate=new CountDownLatch(1);
        var slowEntered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var attempts=new AtomicInteger();
        control.onAnswer=()->{
            if (attempts.getAndIncrement()!=0) return;
            slowEntered.countDown();
            try {
                assertTrue(release.await(10,TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Fixture attempt interrupted");
            }
        };
        long started=System.nanoTime();
        try (var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var submissions=new java.util.ArrayList<java.util.concurrent.Future<Submitted>>();
            for (int i=0;i<clients.size();i++) {
                var client=clients.get(i);
                String question="Fixture private question "+i;
                submissions.add(pool.submit(()->{
                    assertTrue(gate.await(5,TimeUnit.SECONDS));
                    return askText(client.actor(),client.session(),client.source(),question);
                }));
            }
            gate.countDown();
            var jobs=new java.util.ArrayList<Submitted>();
            for (var submission : submissions) jobs.add(submission.get(20,TimeUnit.SECONDS));
            long acceptance=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started);
            assertEquals("queued",operation(clients.getFirst().actor(),jobs.getFirst()).path("status").asString());
            var slow=pool.submit(()->{ run(); return true; });
            try {
                assertTrue(slowEntered.await(5,TimeUnit.SECONDS));
                assertTrue(pool.submit(()->operations.dispatchOne(UUID.randomUUID())).get(5,TimeUnit.SECONDS));
                assertFalse(slow.isDone());
            } finally {
                release.countDown();
            }
            assertTrue(slow.get(10,TimeUnit.SECONDS));
            for (int i=2;i<clients.size();i++) run();
            for (int i=0;i<clients.size();i++) {
                var client=clients.get(i);
                var history=completed(client.actor(),jobs.get(i)).path("items");
                assertEquals(2,history.size());
                assertEquals("Fixture answer for Fixture private question "+i,history.get(1).path("content").asString());
            }
            check(as(clients.get(1).actor(),get(jobs.getFirst().path())),404);
            System.out.printf("assistant_fixture_smoke users=%d accepted=%d complete=%d failed=0 limited=0 "
                            +"allAcceptedMs=%d allObservedMs=%d%n",clients.size(),jobs.size(),attempts.get(),
                    acceptance,TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
        } finally {
            release.countDown();
        }
    }

    private List<String> historyText() {
        return control.lastQuestion.history().stream().map(AiProviders.ConversationTurn::text).toList();
    }

    private Submitted askText(User owner,String session,Source source,String question) throws Exception {
        var response=check(as(owner,body(post(session+"/messages").header("Idempotency-Key",key()),
                Map.of("question",question,"sourceIds",List.of(source.id)))),202);
        return new Submitted(response.getHeader("Location"),id(json(response),"id"));
    }

    private void due(Submitted job) {
        jdbc.update("UPDATE outbox_events SET next_attempt_at=clock_timestamp() WHERE ai_operation_id=?",job.id);
    }
}

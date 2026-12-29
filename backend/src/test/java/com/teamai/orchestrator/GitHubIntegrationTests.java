package com.teamai.orchestrator;

import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.teamai.orchestrator.core.domain.User;
import com.teamai.orchestrator.github.GitHubHttpFixture;
import com.teamai.orchestrator.operations.Operations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockPart;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@Import({GitHubHttpFixture.Configuration.class,PlanningIntegrationTests.FixtureConfiguration.class})
@TestPropertySource(properties={"teamai.operations.worker-enabled=false",
        "teamai.github.webhook-secret=test-fixture-webhook",
        "teamai.github.state-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="})
class GitHubIntegrationTests extends ProjectApiTestSupport {
    @Autowired GitHubHttpFixture github;
    @Autowired Operations operations;

    record Graph(UUID project,String path,String backlog,String revision,Map<String,String> ids) {}
    record Queued(String path,String id) {}

    @BeforeEach void resetGitHubFixture() { github.reset(); }

    private String root(UUID project) { return "/api/v1/projects/"+project; }
    private String git(UUID project) { return root(project)+"/github"; }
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

    private JsonNode read(MockHttpServletResponse response) throws Exception {
        return json.readTree(response.getContentAsString());
    }

    private MockHttpServletRequestBuilder authRequest(UUID project,String intent,String repo,String installation,String tag) {
        var request=body(post(git(project)+"/authorizations"),Map.of("intent",intent,"installationId",installation,"repositoryId",repo));
        if (tag!=null) request.header("If-Match",tag);
        return request;
    }

    private String state(User owner,UUID project,String intent,String repo,String tag) throws Exception {
        var result=read(check(as(owner,authRequest(project,intent,repo,"501",tag)),200));
        return github.acceptAuthorizationUrl(result.get("authorizationUrl").asString());
    }

    private MockHttpServletRequestBuilder complete(UUID project,String tag,String key,String state,String code) {
        var path=git(project)+"/connection";
        var request=tag==null?post(path):put(path).header("If-Match",tag);
        return body(request.header("Idempotency-Key",key),Map.of("state",state,"code",code));
    }

    private String connect(User owner,UUID project) throws Exception {
        var request=complete(project,null,"connection-verified-1",state(owner,project,"connect","901",null),"ok");
        return check(as(owner,request),201).getHeader("ETag");
    }

    private Graph graph(User owner,UUID project,boolean approve) throws Exception {
        String bearer="Bearer "+tokens.issue(owner.getId());
        var file=new MockPart("file","source.txt","Fixture document and requirements".getBytes(StandardCharsets.UTF_8));
        file.getHeaders().setContentType(MediaType.TEXT_PLAIN);
        var spec=read(check(multipart(root(project)+"/specifications")
                .part(file,new MockPart("title","Specification".getBytes(StandardCharsets.UTF_8)))
                .header("Authorization",bearer),201)).get("id").asString();
        var start=check(as(owner,post(root(project)+"/specifications/"+spec+"/decompositions")
                .header("Idempotency-Key","github-fixture-decomposition")),202);
        assertTrue(operations.dispatchOne(UUID.randomUUID()));
        String path=read(check(as(owner,get(start.getHeader("Location"))),200)).get("result").asString();
        var detail=check(as(owner,get(path)),200);
        if (approve) detail=check(as(owner,body(post(path+"/reviews").header("If-Match",detail.getHeader("ETag"))
                .header("Idempotency-Key","github-fixture-approval"),Map.of("outcome","approve"))),200);
        var data=read(detail);
        Map<String,String> ids=new java.util.HashMap<>();
        data.get("tasks").forEach(task->ids.put(task.get("title").asString(),task.get("id").asString()));
        return new Graph(project,path,data.get("id").asString(),detail.getHeader("ETag"),ids);
    }

    private List<String> all(Graph graph) { return new ArrayList<>(graph.ids.values()); }

    private MockHttpServletRequestBuilder publication(Graph graph,String tag,List<String> tasks,String key) {
        return body(post(git(graph.project)+"/publications").header("If-Match",tag).header("Idempotency-Key",key),
                Map.of("backlogId",graph.backlog,"taskIds",tasks));
    }

    private Queued queue(User actor,MockHttpServletRequestBuilder request) throws Exception {
        var queued=check(as(actor,request),202);
        return new Queued(queued.getHeader("Location"),read(queued).get("id").asString());
    }

    private JsonNode run(User user,Queued queued) throws Exception {
        assertTrue(operations.dispatchOne(UUID.randomUUID()));
        return read(check(as(user,get(queued.path)),200));
    }

    private JsonNode batch(User user,Graph graph,Queued queued) throws Exception {
        return read(check(as(user,get(git(graph.project)+"/publications/"+queued.id)),200));
    }

    private Queued reconcile(User user,Graph graph,Queued queued,String key) throws Exception {
        return queue(user,body(post(git(graph.project)+"/reconciliations").header("Idempotency-Key",key),
                Map.of("publicationId",queued.id)));
    }

    @Test void ownerOauthScopesPkceActorProjectStateExpiryAndReplacement() throws Exception {
        var owner=actor();
        var member=actor();
        var outsider=actor();
        UUID project=create(owner), foreign=create(owner);
        fixtureMember(project,member);
        check(as(member,authRequest(project,"connect","901","501",null)),403);
        check(as(outsider,authRequest(project,"connect","901","501",null)),404);
        check(as(owner,get(git(project)+"/connection")),404);

        var expired=state(owner,project,"connect","901",null);
        assertEquals(1,jdbc.update("update github_authorization_attempts set expires_at=clock_timestamp()-interval '1 second' where project_id=?",project));
        check(as(owner,complete(project,null,"expired-attempt-key",expired,"ok")),400);

        var codeState=state(owner,project,"connect","901",null);
        check(as(owner,complete(foreign,null,"wrong-project-key",codeState,"ok")),400);
        check(as(member,complete(project,null,"wrong-actor-key-00",codeState,"ok")),403);
        var result=check(as(owner,complete(project,null,"connect-attempt-01",codeState,"ok")),201);
        var original=read(result);
        assertEquals("901",original.get("repositoryId").asString());
        assertEquals("\"1\"",result.getHeader("ETag"));
        assertEquals(original,read(check(as(owner,complete(project,null,"connect-attempt-01",codeState,"ok")),201)));
        assertEquals(1,github.exchanges.get());
        check(as(owner,complete(project,null,"connect-attempt-01",codeState,"different")),409);
        check(as(owner,complete(project,null,"reused-attempt-01",codeState,"ok")),400);
        assertEquals(0,jdbc.queryForObject("select count(*) from github_authorization_attempts where claimed_at is not null and verifier_ciphertext is not null",Integer.class));

        var denied=state(owner,project,"replace","902","\"1\"");
        check(as(owner,complete(project,"\"1\"","replace-attempt-01",denied,"denied")),403);
        assertEquals(original,read(check(as(member,get(git(project)+"/connection")),200)));
        var suspended=state(owner,project,"replace","902","\"1\"");
        github.suspendInstallation=true;
        check(as(owner,complete(project,"\"1\"","replace-attempt-02",suspended,"ok")),403);
        github.suspendInstallation=false;
        var permissions=state(owner,project,"replace","902","\"1\"");
        github.invalidPermissions=true;
        check(as(owner,complete(project,"\"1\"","replace-permissions",permissions,"ok")),403);
        github.invalidPermissions=false;
        var mismatched=read(check(as(owner,authRequest(project,"replace","902","502","\"1\"")),200));
        var mismatchedState=github.acceptAuthorizationUrl(mismatched.get("authorizationUrl").asString());
        check(as(owner,complete(project,"\"1\"","replace-installation",mismatchedState,"ok")),403);
        var normal=state(owner,project,"replace","902","\"1\"");
        var replaced=check(as(owner,complete(project,"\"1\"","replace-attempt-03",normal,"ok")),200);
        assertEquals("902",read(replaced).get("repositoryId").asString());
        assertEquals("\"2\"",replaced.getHeader("ETag"));
        check(as(owner,delete(git(project)+"/connection").header("If-Match","\"1\"")),412);
        check(as(owner,delete(git(project)+"/connection").header("If-Match","\"2\"")),204);
        assertEquals("disconnected",read(check(as(owner,get(git(project)+"/connection")),200)).get("status").asString());
        assertEquals(2,jdbc.queryForObject("select count(*) from github_connections where project_id=?",Integer.class,project));
    }

    @Test void registersThroughCompletePublicationAndSignedWebhookWithoutChangingTaskWorkflow() throws Exception {
        String email=UUID.randomUUID()+"@example.test";
        check(registration(body(email),csrf()),201);
        var csrf=csrf();
        var login=body(post("/api/v1/auth/login").secure(true).header("Origin",ORIGIN).cookie(csrf.cookie())
                .header("X-CSRF-Token",csrf.token()),Map.of("email",email,"password",PASSWORD));
        var loggedIn=read(check(login,200));
        var projectResponse=check(body(post("/api/v1/projects").header("Authorization","Bearer "+loggedIn.get("accessToken").asString()),
                Map.of("name","GitHub fixture","description","Integration acceptance")),201);
        UUID project=UUID.fromString(read(projectResponse).get("id").asString());
        var owner=users.findAll().getFirst();
        var member=actor();
        fixtureMember(project,member);
        var graph=graph(owner,project,true);
        connect(owner,project);

        check(as(member,publication(graph,graph.revision,List.of(graph.ids.get("sub")),"missing-parent-case")),409);
        check(as(member,publication(graph,graph.revision,List.of(UUID.randomUUID().toString()),"foreign-task-case")),404);
        var queued=queue(member,publication(graph,graph.revision,all(graph),"github-publish-all"));
        var result=run(member,queued);
        assertEquals("completed",result.get("status").asString(),result.toString());
        assertEquals(5,github.creates.get());
        var batch=batch(owner,graph,queued);
        assertEquals("complete",batch.get("status").asString(),batch.toString());
        assertEquals("complete",batch.get("backlogPublicationState").asString());
        assertEquals(5,batch.get("confirmedTaskCount").asInt());
        assertEquals(5,batch.get("confirmedRelationshipCount").asInt());
        assertTrue(github.relationshipPaths().stream().anyMatch(path->path.endsWith("/dependencies/blocked_by")));
        assertTrue(github.relationshipPaths().stream().anyMatch(path->path.endsWith("/sub_issues")));
        assertEquals(queued,queue(member,publication(graph,graph.revision,all(graph),"github-publish-all")));
        assertFalse(operations.dispatchOne(UUID.randomUUID()));
        assertEquals(5,github.creates.get());

        var mapping=batch.get("issues").get(0);
        UUID delivery=UUID.randomUUID();
        String closed=event(mapping.get("issueId").asLong(),901,501,"closed");
        byte[] raw=closed.getBytes(StandardCharsets.UTF_8);
        for (String mismatch : List.of(event(mapping.get("issueId").asLong(),902,501,"closed"),
                                       event(mapping.get("issueId").asLong(),901,502,"closed"))) {
            var bytes=mismatch.getBytes(StandardCharsets.UTF_8);
            check(webhook(UUID.randomUUID(),"issues",bytes,signature(bytes)),204);
        }
        assertEquals("open",jdbc.queryForObject("SELECT remote_state FROM github_issues WHERE github_issue_id=?",
                String.class,mapping.get("issueId").asLong()));
        var first=webhook(delivery,"issues",raw,signature(raw));
        check(first,204);
        check(webhook(delivery,"issues",raw,signature(raw)),204);
        String changed=closed.replace("closed","open");
        byte[] other=changed.getBytes(StandardCharsets.UTF_8);
        check(webhook(delivery,"issues",other,signature(other)),409);
        var page=read(check(as(owner,get(git(project)+"/issue-mappings").param("backlogId",graph.backlog)),200));
        assertEquals(5,page.get("totalElements").asInt());
        assertEquals("closed",page.get("items").get(0).get("remoteState").asString());
        assertEquals("ready",jdbc.queryForObject("select status from tasks where id=?",String.class,
                UUID.fromString(mapping.get("taskId").asString())));
        assertEquals(1,jdbc.queryForObject("select count(*) from github_webhook_deliveries where delivery_id=?",Integer.class,delivery));
        check(as(owner,delete(git(project)+"/connection").header("If-Match","\"1\"")),204);
        assertEquals(page,read(check(as(owner,get(git(project)+"/issue-mappings").param("backlogId",graph.backlog)),200)));
    }

    @Test void lostCreateReconcilesAndAmbiguousMatchNeverCreatesAgain() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        var graph=graph(owner,project,true);
        connect(owner,project);
        github.lostCreate.set(1);
        var queued=queue(owner,publication(graph,graph.revision,List.of(graph.ids.get("epic")),"github-lost-response"));
        run(owner,queued);
        assertEquals("needs_reconciliation",batch(owner,graph,queued).get("status").asString());
        assertEquals(1,github.creates.get());
        check(as(owner,delete(git(project)+"/connection").header("If-Match","\"1\"")),409);
        github.omitIssuesFromList=true;
        run(owner,reconcile(owner,graph,queued,"reconcile-github-00"));
        assertEquals("needs_reconciliation",batch(owner,graph,queued).get("status").asString());
        assertEquals(1,github.creates.get());
        github.omitIssuesFromList=false;
        github.duplicate();
        run(owner,reconcile(owner,graph,queued,"reconcile-github-01"));
        assertEquals("needs_reconciliation",batch(owner,graph,queued).get("status").asString());
        assertEquals(1,github.creates.get());
    }

    @Test void successfulRemoteCreateWithLostResponseBindsOnceAndAllowsLaterPartialCompletion() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        var graph=graph(owner,project,true);
        connect(owner,project);
        github.lostCreate.set(1);
        var queued=queue(owner,publication(graph,graph.revision,List.of(graph.ids.get("epic")),"github-lost-response"));
        run(owner,queued);
        assertEquals("needs_reconciliation",batch(owner,graph,queued).get("status").asString());
        var reconciliation=run(owner,reconcile(owner,graph,queued,"reconcile-github-01"));
        assertEquals("completed",reconciliation.get("status").asString());
        var batch=batch(owner,graph,queued);
        assertEquals("complete",batch.get("status").asString());
        assertEquals("partial",batch.get("backlogPublicationState").asString());
        assertEquals(1,github.creates.get());
        String replacement=state(owner,project,"replace","902","\"1\"");
        var blocked=read(check(as(owner,complete(project,"\"1\"","replace-incomplete",replacement,"ok")),409));
        assertEquals("PUBLICATION_INCOMPLETE",blocked.get("code").asString());
        String current=check(as(owner,get(graph.path)),200).getHeader("ETag");
        github.lostRelationship.set(1);
        var rest=queue(owner,publication(graph,current,all(graph),"github-publish-more"));
        run(owner,rest);
        assertEquals(5,github.creates.get());
        assertEquals("needs_reconciliation",batch(owner,graph,rest).get("status").asString());
        run(owner,reconcile(owner,graph,rest,"reconcile-github-02"));
        assertEquals("complete",batch(owner,graph,rest).get("backlogPublicationState").asString());
        assertEquals(5,github.creates.get());
    }

    @Test void definitiveFailureUnfreezesAndPendingPublicationRejectsConcurrentWrite() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        var graph=graph(owner,project,false);
        connect(owner,project);
        check(as(owner,publication(graph,graph.revision,List.of(graph.ids.get("epic")),"github-draft-publish")),409);
        var approved=check(as(owner,body(post(graph.path+"/reviews").header("If-Match",graph.revision)
                .header("Idempotency-Key","github-retry-approve"),Map.of("outcome","approve"))),200);
        String tag=approved.getHeader("ETag");
        var queued=queue(owner,publication(graph,tag,List.of(graph.ids.get("epic")),"github-reject-create"));
        var frozen=check(as(owner,get(graph.path)),200);
        assertEquals("pending",read(frozen).get("publicationState").asString());
        check(as(owner,publication(graph,frozen.getHeader("ETag"),List.of(graph.ids.get("epic")),"github-publish-other")),409);
        github.rejectedCreate.set(1);
        run(owner,queued);
        assertEquals("failed",batch(owner,graph,queued).get("status").asString());
        assertEquals("none",read(check(as(owner,get(graph.path)),200)).get("publicationState").asString());
        assertEquals(0,github.issueCount());
    }

    @Test void webhookBoundsSignatureParsingAndConcurrentDelivery() throws Exception {
        byte[] malformed="{".getBytes(StandardCharsets.UTF_8);
        check(webhook(UUID.randomUUID(),"issues",malformed,null),401);
        check(webhook(UUID.randomUUID(),"issues",malformed,signature(malformed)),400);
        byte[] raw="{}".getBytes(StandardCharsets.UTF_8);
        check(webhook(UUID.randomUUID(),"ping",raw,signature(malformed)),401);
        check(webhook(UUID.randomUUID(),"ping",new byte[1024*1024+1],signature(raw)),413);
        var id=UUID.randomUUID();
        var go=new CountDownLatch(1);
        try (var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->{go.await(5,TimeUnit.SECONDS);return check(webhook(id,"ping",raw,signature(raw)),204);});
            var b=pool.submit(()->{go.await(5,TimeUnit.SECONDS);return check(webhook(id,"ping",raw,signature(raw)),204);});
            go.countDown();
            assertEquals(204,a.get(10,TimeUnit.SECONDS).getStatus());
            assertEquals(204,b.get(10,TimeUnit.SECONDS).getStatus());
        }
        assertEquals(1,jdbc.queryForObject("select count(*) from github_webhook_deliveries where delivery_id=?",Integer.class,id));
        check(webhook(id,"ping",malformed,signature(malformed)),409);
    }

    @Test void expiredWorkerCannotPersistLateResultAndNewGenerationReconciles() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        var graph=graph(owner,project,true);
        connect(owner,project);
        var queued=queue(owner,publication(graph,graph.revision,List.of(graph.ids.get("epic")),"github-lease-expiry"));
        UUID id=UUID.fromString(queued.id);
        github.afterCreate=()->jdbc.update("""
                UPDATE outbox_events SET lease_until=created_at+interval '1 microsecond' WHERE github_job_id=?
                """,id);
        assertTrue(operations.dispatchOne(UUID.randomUUID()));
        assertEquals(1,github.creates.get());
        assertEquals("unknown",jdbc.queryForObject("SELECT creation_state FROM github_issues WHERE project_id=?",String.class,project));
        assertNull(jdbc.queryForObject("SELECT github_issue_id FROM github_issues WHERE project_id=?",Long.class,project));
        github.afterCreate=()->{};
        assertTrue(operations.recoverExpired());
        jdbc.update("UPDATE outbox_events SET next_attempt_at=clock_timestamp() WHERE github_job_id=?",id);
        run(owner,queued);
        assertEquals("complete",batch(owner,graph,queued).get("status").asString());
        assertEquals(1,github.creates.get());
        assertEquals(List.of("lease_expired","succeeded"),jdbc.queryForList("""
                SELECT a.outcome FROM job_attempts a JOIN outbox_events e ON a.outbox_id=e.id
                WHERE e.github_job_id=? ORDER BY generation
                """,String.class,id));
    }

    @Test void localFailureAfterRemoteCreationRetainsUnknownAndReconciles() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        var graph=graph(owner,project,true);
        connect(owner,project);
        var queued=queue(owner,publication(graph,graph.revision,List.of(graph.ids.get("epic")),"github-bind-rollback"));
        try (var connection=java.sql.DriverManager.getConnection(DATABASE.getJdbcUrl(),DATABASE.getUsername(),DATABASE.getPassword());
             var statement=connection.createStatement()) {
            statement.execute("ALTER TABLE github_issues ADD CONSTRAINT fixture_bind_rejected CHECK (github_issue_id IS NULL) NOT VALID");
            try {
                assertEquals("failed",run(owner,queued).get("status").asString());
            } finally {
                statement.execute("ALTER TABLE github_issues DROP CONSTRAINT fixture_bind_rejected");
            }
        }
        assertEquals("needs_reconciliation",batch(owner,graph,queued).get("status").asString());
        assertEquals(1,github.creates.get());
        run(owner,reconcile(owner,graph,queued,"reconcile-github-01"));
        assertEquals("complete",batch(owner,graph,queued).get("status").asString());
        assertEquals(1,github.creates.get());
    }

    @Test void membershipRevocationStopsNewRemoteMutationsButPreservesKnownCreate() throws Exception {
        var owner=actor();
        var member=actor();
        UUID project=create(owner);
        fixtureMember(project,member);
        var graph=graph(owner,project,true);
        connect(owner,project);
        var queued=queue(member,publication(graph,graph.revision,all(graph),"github-revoke-member"));
        github.afterCreate=()->jdbc.update("DELETE FROM project_members WHERE project_id=? AND user_id=?",project,member.getId());
        var result=run(owner,queued);
        assertEquals("failed",result.get("status").asString());
        assertEquals("OPERATION_ACCESS_REVOKED",result.get("error").get("code").asString());
        assertEquals(1,github.creates.get());
        assertEquals(1,batch(owner,graph,queued).get("confirmedTaskCount").asInt());
        assertEquals("partial",read(check(as(owner,get(graph.path)),200)).get("publicationState").asString());
        check(as(member,get(queued.path)),404);
    }

    @Test void concurrentReplacementAllowsOnlyOneActivation() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        connect(owner,project);
        String tag="\"1\"";
        String first=state(owner,project,"replace","902",tag);
        String second=state(owner,project,"replace","902",tag);
        var go=new CountDownLatch(1);
        try (var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->replaceRace(owner,project,tag,first,"replace-race-key-01",go));
            var b=pool.submit(()->replaceRace(owner,project,tag,second,"replace-race-key-02",go));
            go.countDown();
            assertEquals(List.of(200,412),java.util.stream.Stream.of(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS)).sorted().toList());
        }
        var result=read(check(as(owner,get(git(project)+"/connection")),200));
        assertEquals(2,result.get("revision").asInt());
        assertEquals("902",result.get("repositoryId").asString());
    }

    private int replaceRace(User owner,UUID project,String tag,String state,String key,CountDownLatch go) throws Exception {
        assertTrue(go.await(5,TimeUnit.SECONDS));
        return mvc.perform(as(owner,complete(project,tag,key,state,"ok"))).andReturn().getResponse().getStatus();
    }

    @Test void archivedProjectsAllowReadsAndAcknowledgeWithoutUpdatingMappings() throws Exception {
        var owner=actor();
        UUID project=create(owner);
        var graph=graph(owner,project,true);
        connect(owner,project);
        var queued=queue(owner,publication(graph,graph.revision,List.of(graph.ids.get("epic")),"github-archive-case"));
        run(owner,queued);
        var mapping=batch(owner,graph,queued).get("issues").get(0);
        check(as(owner,post(root(project)+"/archive")),200);
        check(as(owner,get(git(project)+"/connection")),200);
        check(as(owner,authRequest(project,"replace","902","501","\"1\"")),409);
        check(as(owner,publication(graph,graph.revision,all(graph),"github-archive-publish")),409);
        byte[] raw=event(mapping.get("issueId").asLong(),901,501,"closed").getBytes(StandardCharsets.UTF_8);
        check(webhook(UUID.randomUUID(),"issues",raw,signature(raw)),204);
        assertEquals("open",batch(owner,graph,queued).get("issues").get(0).get("remoteState").asString());
    }

    @Test void releasedPublicationKeepsItsSnapshotAfterRepublishAndStructuralEdits() throws Exception {
        var owner=actor();
        var graph=graph(owner,create(owner),true);
        connect(owner,graph.project);
        var tasks=all(graph);
        github.rejectedCreate.set(tasks.size());
        var failed=queue(owner,publication(graph,graph.revision,tasks,"history-original-key"));
        run(owner,failed);
        var snapshot=batch(owner,graph,failed);
        assertEquals("failed",snapshot.get("status").asString());
        assertEquals("none",snapshot.get("backlogPublicationState").asString());
        assertEquals(5,snapshot.get("publishableTaskCount").asInt());
        assertEquals(5,snapshot.get("requiredRelationshipCount").asInt());
        assertEquals(0,snapshot.get("confirmedTaskCount").asInt());
        assertTrue(java.util.stream.StreamSupport.stream(snapshot.get("issues").spliterator(),false)
                .anyMatch(i->i.get("taskId").asString().equals(graph.ids.get("sub"))));

        // A second no-effect run of the same revision cannot rebind the first batch.
        var current=check(as(owner,get(graph.path)),200).getHeader("ETag");
        github.rejectedCreate.set(1);
        var same=queue(owner,publication(graph,current,List.of(graph.ids.get("epic")),"history-same-revision"));
        assertEquals(snapshot,batch(owner,graph,failed));
        run(owner,same);
        assertEquals(snapshot,batch(owner,graph,failed));

        current=check(as(owner,get(graph.path)),200).getHeader("ETag");
        var removed=check(as(owner,delete(graph.path+"/tasks/"+graph.ids.get("sub")).header("If-Match",current)),200);
        assertEquals(snapshot,batch(owner,graph,failed));
        var input=json.createObjectNode().put("type","task").put("title","New standalone task")
                .put("description","Review regression").put("acceptanceCriteria","Task is observable")
                .put("priority",2).put("sortOrder",10).putNull("parentTaskId");
        var added=check(as(owner,body(post(graph.path+"/tasks").header("If-Match",removed.getHeader("ETag"))
                .header("Idempotency-Key","history-new-task-key"),input)),201);
        assertEquals(snapshot,batch(owner,graph,failed));
        var approved=check(as(owner,body(post(graph.path+"/reviews").header("If-Match",added.getHeader("ETag"))
                .header("Idempotency-Key","history-new-approval"),Map.of("outcome","approve"))),200);
        var published=queue(owner,publication(graph,approved.getHeader("ETag"),List.of(graph.ids.get("epic")),"history-new-publication"));
        run(owner,published);
        assertEquals(1,batch(owner,graph,published).get("confirmedTaskCount").asInt());
        assertEquals(snapshot,batch(owner,graph,failed));
        int creates=github.creates.get();
        run(owner,reconcile(owner,graph,failed,"history-old-reconciliation"));
        assertEquals(creates,github.creates.get());
        assertEquals(snapshot,batch(owner,graph,failed));
    }

    @Test void persistentProviderUnavailableReleasesOnlyAfterRetryBudgetExhaustion() throws Exception {
        var owner=actor();
        var graph=graph(owner,create(owner),true);
        connect(owner,graph.project);
        github.unavailableInstallation=true;
        var queued=queue(owner,publication(graph,graph.revision,List.of(graph.ids.get("epic")),"provider-outage-key"));
        setAttemptBudget(queued,2);
        var first=run(owner,queued);
        assertEquals("retry_wait",first.get("stage").asString());
        assertEquals("pending",batch(owner,graph,queued).get("backlogPublicationState").asString());
        assertFalse(operations.recoverExpired());
        jdbc.update("UPDATE outbox_events SET next_attempt_at=clock_timestamp() WHERE github_job_id=?",UUID.fromString(queued.id));
        assertEquals("RETRY_EXHAUSTED",run(owner,queued).get("error").get("code").asString());
        assertReleased(owner,graph,queued);
    }

    @Test void authorizationRevokedBeforeExecutionReleasesUnsentReservations() throws Exception {
        var owner=actor();
        var member=actor();
        var graph=graph(owner,create(owner),true);
        fixtureMember(graph.project,member);
        connect(owner,graph.project);
        var queued=queue(member,publication(graph,graph.revision,List.of(graph.ids.get("epic")),"revoked-before-start"));
        jdbc.update("DELETE FROM project_members WHERE project_id=? AND user_id=?",graph.project,member.getId());
        assertEquals("OPERATION_ACCESS_REVOKED",run(owner,queued).get("error").get("code").asString());
        assertReleased(owner,graph,queued);
    }

    @Test void interruptedSupervisorReleasesUnsentReservationsWhenLastLeaseExpires() throws Exception {
        var owner=actor();
        var graph=graph(owner,create(owner),true);
        connect(owner,graph.project);
        var queued=queue(owner,publication(graph,graph.revision,List.of(graph.ids.get("epic")),"interrupted-job-key"));
        setAttemptBudget(queued,1);
        var entered=new CountDownLatch(1);
        var unwound=new CountDownLatch(1);
        github.beforeInstallation=()->{
            entered.countDown();
            try {
                unwound.await(8,TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        var worker=new java.util.concurrent.FutureTask<>(()->operations.dispatchOne(UUID.randomUUID()));
        var supervisor=Thread.ofPlatform().start(worker);
        try {
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            supervisor.interrupt();
            assertTrue(worker.get(5,TimeUnit.SECONDS));
        } finally {
            unwound.countDown();
            supervisor.interrupt();
        }
        assertEquals("pending",batch(owner,graph,queued).get("backlogPublicationState").asString());
        expireLease(queued);
        assertTrue(operations.recoverExpired());
        assertEquals("RETRY_EXHAUSTED",read(check(as(owner,get(queued.path)),200)).get("error").get("code").asString());
        assertReleased(owner,graph,queued);
    }

    @Test void exhaustedLeaseKeepsUnknownCreateFrozenAndOnlyReconciliationBindsIt() throws Exception {
        var owner=actor();
        var graph=graph(owner,create(owner),true);
        connect(owner,graph.project);
        var queued=queue(owner,publication(graph,graph.revision,List.of(graph.ids.get("epic")),"unknown-exhausted-key"));
        setAttemptBudget(queued,1);
        github.afterCreate=()->expireLease(queued);
        run(owner,queued);
        github.afterCreate=()->{};
        assertTrue(operations.recoverExpired());
        assertFalse(operations.recoverExpired());
        var pending=batch(owner,graph,queued);
        assertEquals("needs_reconciliation",pending.get("status").asString());
        assertEquals("pending",pending.get("backlogPublicationState").asString());
        assertEquals(1,github.creates.get());
        github.omitIssuesFromList=true;
        run(owner,reconcile(owner,graph,queued,"unknown-empty-marker"));
        assertEquals("needs_reconciliation",batch(owner,graph,queued).get("status").asString());
        assertEquals(1,github.creates.get());
        github.omitIssuesFromList=false;
        run(owner,reconcile(owner,graph,queued,"unknown-found-marker"));
        assertEquals("partial",batch(owner,graph,queued).get("backlogPublicationState").asString());
        assertEquals(1,github.creates.get());
    }

    private void setAttemptBudget(Queued queued,int attempts) {
        jdbc.update("UPDATE outbox_events SET max_attempts=? WHERE github_job_id=?",attempts,UUID.fromString(queued.id));
    }

    private void expireLease(Queued queued) {
        jdbc.update("UPDATE outbox_events SET lease_until=created_at+interval '1 microsecond' WHERE github_job_id=?",
                UUID.fromString(queued.id));
    }

    private void assertReleased(User owner,Graph graph,Queued queued) throws Exception {
        var result=batch(owner,graph,queued);
        assertEquals("none",result.get("backlogPublicationState").asString());
        assertEquals("failed",result.get("status").asString());
        assertEquals("failed",result.get("issues").get(0).get("syncState").asString());
        assertEquals("GITHUB_NOT_SENT",result.get("issues").get(0).get("error").get("code").asString());
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM github_issues WHERE project_id=?",Integer.class,graph.project));
        assertEquals(0,github.creates.get());
    }

    private String event(long issue,long repo,long install,String state) {
        return """
                {"action":"%s","repository":{"id":%d},"installation":{"id":%d},
                 "issue":{"id":%d,"state":"%s","updated_at":"2026-01-02T00:00:00Z"}}
                """.formatted(state,repo,install,issue,state);
    }

    private static String signature(byte[] bytes) throws Exception {
        var mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("test-fixture-webhook".getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        return "sha256="+HexFormat.of().formatHex(mac.doFinal(bytes));
    }

    private MockHttpServletRequestBuilder webhook(UUID id,String event,byte[] body,String signature) {
        var request=post("/api/v1/webhooks/github").contentType(MediaType.APPLICATION_JSON)
                .header("X-GitHub-Delivery",id).header("X-GitHub-Event",event).content(body);
        if (signature!=null) request.header("X-Hub-Signature-256",signature);
        return request;
    }
}

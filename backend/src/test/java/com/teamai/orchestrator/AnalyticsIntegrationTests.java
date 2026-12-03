package com.teamai.orchestrator;

import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.core.domain.User;
import com.teamai.orchestrator.operations.Operations;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockPart;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(AnalyticsIntegrationTests.Fixture.class)
@TestPropertySource(properties="teamai.analytics.processor-enabled=true",inheritProperties=false)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class AnalyticsIntegrationTests extends ProjectApiTestSupport {
    @LocalServerPort int port;
    @Autowired Operations operations;
    @Autowired PlatformTransactionManager transactions;
    @Autowired org.springframework.security.oauth2.jwt.JwtEncoder encoder;

    @TestConfiguration(proxyBeanMethods=false)
    static class Fixture {
        @Bean AiProviders.DecompositionProvider decomposition() {
            return (spec,budget,usage)->{
                if (spec.text().equals("fail")) throw new AiProviders.Failure(AiProviders.Reason.REJECTED);
                usage.record(21,8);
                return new AiProviders.Result<>(new AiProviders.Decomposition(List.of(new AiProviders.Node(
                        "task","task",null,"Restore backups","Use a verified backup","All records restored",
                        1,0,List.of("Backup"))),List.of()),"test","fixture",null,null);
            };
        }
    }

    private record Window(Instant from,Instant to) {
        String query() { return "?from="+from+"&to="+to; }
    }

    @Test void aggregatesOnlyTerminalFactsAndSamplesInsideHalfOpenWindow() throws Exception {
        var owner=actor();
        var project=create(owner);
        var start=Instant.parse("2026-01-02T00:00:00Z");
        var window=new Window(start,start.plusSeconds(86400));
        var empty=snapshot(owner,project,window);
        assertEquals(0,empty.path("revision").asLong());
        assertTrue(empty.path("operationTotals").path("successRate").isNull());
        terminal(owner,project,start,"completed",10L,4,null);
        terminal(owner,project,start.plusSeconds(1),"completed",20L,null,0);
        terminal(owner,project,start.plusSeconds(2),"failed",30L,1,null);
        terminal(owner,project,start.plusSeconds(3),"failed",null,null,null);
        terminal(owner,project,window.to(),"completed",100L,100,100);
        new TransactionTemplate(transactions).executeWithoutResult(tx->{
            terminal(owner,project,start.plusSeconds(4),"completed",200L,200,200);
            tx.setRollbackOnly();
        });
        var result=awaitSnapshot(owner,project,window,5);
        var totals=result.path("operationTotals");
        assertEquals(4,totals.path("denominator").asInt());
        assertEquals(2,totals.path("completed").asInt());
        assertEquals(2,totals.path("failed").asInt());
        assertEquals(0.5,totals.path("successRate").asDouble());
        assertEquals(20,totals.path("meanDurationMs").path("value").asInt());
        assertEquals(20,totals.path("medianDurationMs").path("value").asInt());
        assertEquals(1,totals.path("meanDurationMs").path("missingCount").asInt());
        assertEquals(5,totals.path("inputTokens").path("value").asInt());
        assertEquals(2,totals.path("inputTokens").path("measuredCount").asInt());
        assertEquals(0,totals.path("outputTokens").path("value").asInt());
        assertEquals(3,totals.path("outputTokens").path("missingCount").asInt());
        assertEquals("2026-01-02",result.path("daily").get(0).path("day").asString());
        assertFalse(result.toString().contains("chat_session"));
        assertTrue(snapshot(owner,create(owner),window).path("operationTotals").path("inputTokens").path("value").isNull());
        assertEquals(400,mvc.perform(as(owner,get(path(project)+new Window(start,start).query()))).andReturn().getResponse().getStatus());
    }

    @Test void realOperationsApprovalHistoricalInvalidationAndRecoveryReachTwentySubscribers() throws Exception {
        var owner=actor();
        var project=create(owner);
        var other=create(owner);
        var from=Instant.now().minusSeconds(10);
        var main=new Window(from,from.plusSeconds(3600));
        var before=new Window(from.minusSeconds(86400),from);
        var oldCursor=project+":"+snapshot(owner,project,main).path("revision").asLong();
        var spec=upload(owner,project,"Backup specification");
        var otherSpec=upload(owner,other,"fail");
        var subscriptions=new ArrayList<Subscription>();
        var latencies=new ArrayList<Long>();
        var commitToProjection=new ArrayList<Long>();
        var projectionToReceipt=new ArrayList<Long>();
        var commitToReceipt=new ArrayList<Long>();
        try (var client=HttpClient.newHttpClient(); var readers=Executors.newVirtualThreadPerTaskExecutor()) {
          try {
            for (int i=0;i<20;i++) {
                var member=actor();
                UUID target=i<10?project:other;
                fixtureMember(target,member);
                var stream=open(client,member,target,i==0?before:main,null,200);
                subscriptions.add(stream);
                assertEquals(0,frame(readers,stream).path("revision").asLong());
            }
            var waiting=subscriptions.stream().map(s->readers.submit(s::next)).toList();
            var dbClock=Instant.now();
            var operation=produce(owner,project,spec);
            var failure=produce(owner,other,otherSpec);
            assertEquals("failed",failure.path("status").asString());
            Instant[] successTimes=commitTimes(operation.path("id").asString());
            Instant[] failureTimes=commitTimes(failure.path("id").asString());
            for (int i=0;i<waiting.size();i++) {
                var sample=waiting.get(i).get(10,TimeUnit.SECONDS);
                latencies.add(Duration.between(dbClock,sample.at()).toMillis());
                Instant[] times=i<10?successTimes:failureTimes;
                projectionToReceipt.add(Duration.between(times[1],sample.at()).toMillis());
                commitToReceipt.add(Duration.between(times[0],sample.at()).toMillis());
                var payload=json.readTree(sample.data());
                var totals=payload.path("operationTotals");
                assertEquals(i==0?0:1,totals.path("denominator").asInt());
                assertEquals(i>0 && i<10?1:0,totals.path("completed").asInt());
                assertEquals(i>=10?1:0,totals.path("failed").asInt());
                assertEquals(1,payload.path("revision").asLong());
            }
            assertTrue(Collections.max(latencies)<5000,latencies::toString);
            commitToProjection.add(Duration.between(successTimes[0],successTimes[1]).toMillis());
            commitToProjection.add(Duration.between(failureTimes[0],failureTimes[1]).toMillis());

            // Stop all listeners, commit a review, and restore one processor with no retained notification.
            var processors=context.getBeansOfType(org.springframework.context.SmartLifecycle.class);
            var processor=processors.get("analyticsProcessor");
            assertNotNull(processor);
            processor.stop();
            String backlog=operation.path("result").asString();
            var first=review(owner,backlog,"approve");
            var reviewStart=Instant.parse(first.path("approvedAt").asString());
            var historical=new Window(from,reviewStart.plusNanos(1000));
            processor.start();
            assertEquals(1,awaitSnapshot(owner,project,historical,2).path("finalReviews").path("accepted").path("count").asInt());

            try (var historicalStream=open(client,owner,project,historical,null,200)) {
            assertEquals(1,frame(readers,historicalStream).path("finalReviews").path("denominator").asInt());
            String task=first.path("tasks").get(0).path("id").asString();
            var tag=mvc.perform(as(owner,get(backlog))).andReturn().getResponse().getHeader("ETag");
            var edit=put(backlog+"/tasks/"+task).header("If-Match",tag).contentType(MediaType.APPLICATION_JSON)
                    .content("""
                      {"type":"task","title":"Updated backup procedure","description":"Use a verified backup",
                       "acceptanceCriteria":"All records restored","parentTaskId":null,"priority":1,"sortOrder":0,
                       "requirementReferences":["Backup"]}
                      """);
            var edited=mvc.perform(as(owner,edit)).andReturn().getResponse();
            assertEquals(200,edited.getStatus(),edited.getContentAsString());
            var invalidated=readers.submit(historicalStream::next).get(10,TimeUnit.SECONDS);
            assertEquals("update",invalidated.event());
            var historicalSnapshot=json.readTree(invalidated.data());
            assertEquals(3,historicalSnapshot.path("revision").asInt());
            assertEquals(0,historicalSnapshot.path("finalReviews").path("denominator").asInt());
            System.out.printf("ANALYTICS_PILOT historical_update_at=%s payload=%s%n",invalidated.at(),invalidated.data());
            }
            review(owner,backlog,"approve");
            var modified=awaitSnapshot(owner,project,main,4).path("finalReviews");
            assertEquals(1,modified.path("modified").path("count").asInt());
            assertEquals(1,modified.path("correctionsCount").path("value").asInt());
            assertTrue(modified.path("meanActiveReviewMs").path("value").isNull());
            assertEquals(0,snapshot(owner,project,historical).path("finalReviews").path("denominator").asInt());
            review(owner,backlog,"approve");
            assertEquals(4,snapshot(owner,project,main).path("revision").asInt());

            var reconnectTimes=new ArrayList<Long>();
            for(int i=0;i<4;i++) {
                long start=System.nanoTime();
                try (var replay=open(client,owner,project,main,oldCursor,200)) {
                    var raw=readers.submit(replay::next).get(10,TimeUnit.SECONDS);
                    reconnectTimes.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start));
                    assertEquals("reset",raw.event());
                    assertEquals(snapshot(owner,project,main),json.readTree(raw.data()));
                }
            }
            var restTimes=new ArrayList<Long>();
            var get=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path(project)+main.query()))
                    .header("Authorization","Bearer "+tokens.issue(owner.getId())).timeout(Duration.ofSeconds(5)).build();
            for(int i=0;i<12;i++) {
                long start=System.nanoTime();
                var response=client.send(get,HttpResponse.BodyHandlers.ofString());
                restTimes.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start));
                assertEquals(200,response.statusCode());
                assertEquals(4,json.readTree(response.body()).path("revision").asInt());
            }
            try (var ignored=open(client,owner,other,main,oldCursor,400)) { assertNotNull(ignored); }
            try (var ignored=open(client,null,project,main,null,401)) { assertNotNull(ignored); }
            var revoked=actor();
            fixtureMember(project,revoked);
            try (var stream=open(client,revoked,project,main,null,200)) {
                frame(readers,stream);
                jdbc.update("DELETE FROM project_members WHERE project_id=? AND user_id=?",project,revoked.getId());
                assertNull(readers.submit(stream::next).get(6,TimeUnit.SECONDS));
                try (var ignored=open(client,revoked,project,main,null,404)) { assertNotNull(ignored); }
            }
            metrics("preCommandToReceipt",latencies);
            metrics("commitToProjection",commitToProjection);
            metrics("projectionToReceipt",projectionToReceipt);
            metrics("commitToReceipt",commitToReceipt);
            metrics("rest",restTimes);
            metrics("reconnect",reconnectTimes);
            System.out.printf("ANALYTICS_PILOT success=%s failure=%s firstRevision=1%n",operation.path("id").asString(),failure.path("id").asString());
          } finally {
            for (var stream:subscriptions) stream.close();
          }
        }
    }

    @Test void rejectedDraftCountsAtReviewTimeWithAnExplicitDenominator() throws Exception {
        var owner=actor();
        var project=create(owner);
        var window=new Window(Instant.now().minusSeconds(10),Instant.now().plusSeconds(120));
        var op=produce(owner,project,upload(owner,project,"Backup"));
        review(owner,op.path("result").asString(),"reject");
        var reviews=awaitSnapshot(owner,project,window,2).path("finalReviews");
        assertEquals(1,reviews.path("denominator").asInt());
        assertEquals(1.0,reviews.path("rejected").path("ratio").asDouble());
        assertEquals(0.0,reviews.path("accepted").path("ratio").asDouble());
    }

    @Test void streamsEnforceConnectionCapacityAndExpireWithoutMoreEvents() throws Exception {
        var owner=actor();
        var project=create(owner);
        var now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var window=new Window(now.minusSeconds(30),now.plusSeconds(60));
        try(var client=HttpClient.newHttpClient(); var readers=Executors.newVirtualThreadPerTaskExecutor()) {
            var connections=new ArrayList<Subscription>();
            try {
                for (int i=0;i<5;i++) connections.add(open(client,owner,project,window,null,200));
                try(var ignored=open(client,owner,project,window,null,429)) { assertNotNull(ignored); }
                assertEquals(0,snapshot(owner,project,window).path("revision").asInt());
            } finally { for(var connection:connections) connection.close(); }

            var member=actor();
            fixtureMember(project,member);
            var claims=org.springframework.security.oauth2.jwt.JwtClaimsSet.builder()
                    .subject(member.getId().toString()).issuer("https://issuer.example.test").audience(List.of("team-ai-api"))
                    .issuedAt(now).expiresAt(Instant.now().plusSeconds(4)).id(key()).build();
            var header=org.springframework.security.oauth2.jwt.JwsHeader.with(
                    org.springframework.security.oauth2.jose.jws.SignatureAlgorithm.RS256).keyId("ephemeral-test").build();
            var token=encoder.encode(org.springframework.security.oauth2.jwt.JwtEncoderParameters.from(header,claims)).getTokenValue();
            try(var stream=openToken(client,token,project,window,null,200)) {
                frame(readers,stream);
                assertNull(readers.submit(stream::next).get(8,TimeUnit.SECONDS));
            }
            try(var expired=openToken(client,token,project,window,null,401)) { assertNotNull(expired); }
        }
    }

    private Instant[] commitTimes(String id) throws Exception {
        try (var connection=java.sql.DriverManager.getConnection(DATABASE.getJdbcUrl(),DATABASE.getUsername(),DATABASE.getPassword());
             var stmt=connection.prepareStatement("""
                 SELECT pg_xact_commit_timestamp(a.xmin),pg_xact_commit_timestamp(e.xmin)
                 FROM ai_operations a JOIN analytics_events e ON e.aggregate_id=a.id AND e.stream='operation'
                 WHERE a.id=? AND e.processed_at IS NOT NULL
                 """)) {
            stmt.setObject(1,UUID.fromString(id));
            long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
            do {
                try (var result=stmt.executeQuery()) {
                    if(result.next()) return new Instant[]{result.getTimestamp(1).toInstant(),result.getTimestamp(2).toInstant()};
                }
                Thread.sleep(25);
            } while (System.nanoTime()<end);
            throw new AssertionError("Missing processed event "+id);
        }
    }

    private static void metrics(String label,List<Long> values) {
        Collections.sort(values);
        System.out.printf("ANALYTICS_PILOT %s_ms samples=%d p50=%d p95=%d max=%d%n",label,values.size(),
                values.get((int)Math.ceil(values.size()*0.5)-1),values.get((int)Math.ceil(values.size()*0.95)-1),values.getLast());
    }

    private JsonNode snapshot(User user,UUID project,Window window) throws Exception {
        var exchange=mvc.perform(as(user,get(path(project)+window.query()))).andReturn();
        var response=exchange.getResponse();
        assertEquals(200,response.getStatus(),response.getContentAsString()+" "+
                (exchange.getResolvedException()==null?"":exchange.getResolvedException().getCause()));
        var modeled=com.atlassian.oai.validator.model.SimpleResponse.Builder.status(200).withBody(response.getContentAsString());
        response.getHeaderNames().forEach(name->modeled.withHeader(name,response.getHeaders(name)));
        var contract=CoreContractTests.CONTRACT.validateResponse(path(project),com.atlassian.oai.validator.model.Request.Method.GET,modeled.build());
        assertFalse(contract.hasErrors(),()->contract.getMessages().toString());
        return json.readTree(response.getContentAsString());
    }

    private JsonNode awaitSnapshot(User user,UUID project,Window window,int revision) throws Exception {
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        do {
            var data=snapshot(user,project,window);
            if (data.path("revision").asInt()>=revision) return data;
            Thread.sleep(25);
        } while (System.nanoTime()<end);
        throw new AssertionError("Projection revision "+revision+" not reached");
    }

    private String upload(User owner,UUID project,String text) throws Exception {
        var file=new MockPart("file","spec.txt",text.getBytes(StandardCharsets.UTF_8));
        file.getHeaders().setContentType(MediaType.TEXT_PLAIN);
        var response=mvc.perform(multipart("/api/v1/projects/"+project+"/specifications")
                .part(file,new MockPart("title","Backup".getBytes(StandardCharsets.UTF_8)))
                .header("Authorization","Bearer "+tokens.issue(owner.getId()))).andReturn().getResponse();
        assertEquals(201,response.getStatus(),response.getContentAsString());
        return json.readTree(response.getContentAsString()).path("id").asString();
    }

    private JsonNode produce(User owner,UUID project,String spec) throws Exception {
        var accepted=mvc.perform(as(owner,post("/api/v1/projects/"+project+"/specifications/"+spec+"/decompositions")
                .header("Idempotency-Key",key()))).andReturn().getResponse();
        assertEquals(202,accepted.getStatus(),accepted.getContentAsString());
        assertTrue(operations.dispatchOne(UUID.randomUUID()));
        return json.readTree(mvc.perform(as(owner,get(accepted.getHeader("Location")))).andReturn().getResponse().getContentAsString());
    }

    private JsonNode review(User owner,String backlog,String outcome) throws Exception {
        var tag=mvc.perform(as(owner,get(backlog))).andReturn().getResponse().getHeader("ETag");
        var response=mvc.perform(as(owner,body(post(backlog+"/reviews").header("If-Match",tag)
                .header("Idempotency-Key",key()),outcome.equals("reject")?Map.of("outcome",outcome,"reason","Disposable review reason")
                :Map.of("outcome",outcome)))).andReturn().getResponse();
        assertEquals(200,response.getStatus(),response.getContentAsString());
        return json.readTree(response.getContentAsString());
    }

    private void terminal(User actor,UUID project,Instant end,String status,Long duration,Integer input,Integer output) {
        var stamp=OffsetDateTime.ofInstant(end,ZoneOffset.UTC);
        jdbc.update("""
            INSERT INTO ai_operations(id,project_id,initiated_by,operation_type,status,created_at,started_at,finished_at,
                duration_ms,input_tokens,output_tokens,error_message)
            VALUES (?,?,?,'context_chat',?,?,?,?,?,?,?,?)
            """,UUID.randomUUID(),project,actor.getId(),status,stamp.minusSeconds(2),stamp.minusSeconds(1),stamp,
                duration,input,output,status.equals("failed")?"fixture failure":null);
    }

    private Subscription open(HttpClient client,User actor,UUID project,Window window,String last,int expected) throws Exception {
        return openToken(client,actor==null?null:tokens.issue(actor.getId()),project,window,last,expected);
    }

    private Subscription openToken(HttpClient client,String token,UUID project,Window window,String last,int expected) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path(project)+"/events"+window.query()))
                .timeout(Duration.ofSeconds(10)).header("Accept","text/event-stream, application/problem+json");
        if(token!=null) builder.header("Authorization","Bearer "+token);
        if(last!=null) builder.header("Last-Event-ID",last);
        var response=client.send(builder.build(),HttpResponse.BodyHandlers.ofInputStream());
        assertEquals(expected,response.statusCode());
        return new Subscription(response.body());
    }

    private JsonNode frame(java.util.concurrent.ExecutorService readers,Subscription stream) throws Exception {
        return json.readTree(readers.submit(stream::next).get(10,TimeUnit.SECONDS).data());
    }

    private static String key() { return UUID.randomUUID().toString(); }
    private static String path(UUID project) { return "/api/v1/projects/"+project+"/analytics"; }
    record Frame(String event,String data,Instant at) {}
    static final class Subscription implements AutoCloseable {
        private final InputStream input;
        private final BufferedReader reader;
        Subscription(InputStream input) { this.input=input; reader=new BufferedReader(new InputStreamReader(input,StandardCharsets.UTF_8)); }
        Frame next() throws Exception {
            String event="",data=null;
            for (String line;(line=reader.readLine())!=null;) {
                if (line.startsWith("event:")) event=line.substring(6).strip();
                if (line.startsWith("data:")) data=line.substring(5).strip();
                if (line.isEmpty() && data!=null) return new Frame(event,data,Instant.now());
            }
            return null;
        }
        public void close() throws Exception { input.close(); }
    }
}

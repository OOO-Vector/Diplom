package com.teamai.orchestrator.ai;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class FrozenAdaptersTests {
    private final ObjectMapper json=new ObjectMapper();
    private final AiProviders.Budget budget=()->Duration.ofSeconds(5);
    private HttpServer server;
    private URI address;

    @BeforeEach void start() throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        address=URI.create("http://127.0.0.1:"+server.getAddress().getPort());
        server.start();
    }

    @AfterEach void stop() { server.stop(0); }

    @Test void serializationMatchesSharedFrozenCases() throws Exception {
        var cases=json.readTree(Files.readAllBytes(Path.of("../ml/contracts/canonical-pairs.json")));
        for (var c : cases) {
            var a=statement(c.get("contextA").asString(),c.get("decisionA").asString());
            var b=statement(c.get("contextB").asString(),c.get("decisionB").asString());
            var pair=FrozenConflictInference.canonical(a,b);
            assertEquals(c.get("context").asString(),pair.context());
            assertEquals(c.get("expectedA").asString(),pair.embeddingA());
            assertEquals(c.get("expectedB").asString(),pair.embeddingB());
        }
    }

    @Test void embeddingResponseIsReorderedAndActualUsageIsPreserved() throws Exception {
        var captured=new AtomicReference<JsonNode>();
        var auth=new AtomicReference<String>();
        server.createContext("/embeddings",ex->{
            captured.set(json.readTree(ex.getRequestBody()));
            auth.set(ex.getRequestHeaders().getFirst("Authorization"));
            respond(ex,200,Map.of("model",AiProviders.EMBEDDING_MODEL,"usage",Map.of("prompt_tokens",21),
                    "data",List.of(Map.of("index",1,"embedding",vector(1)),Map.of("index",0,"embedding",vector(0)))));
        });
        var provider=new OpenAiEmbeddings(json,"fixture",address.resolve("/embeddings"));
        var result=provider.embedBatch(List.of("first","second"),budget);
        assertEquals(21,result.inputTokens());
        assertNull(result.outputTokens());
        assertEquals(1,result.value().get(0).vector()[0]);
        assertEquals(1,result.value().get(1).vector()[1]);
        assertEquals("Bearer fixture",auth.get());
        assertEquals(1536,captured.get().path("dimensions").asInt());
        assertEquals("second",captured.get().path("input").get(1).asString());
    }

    @Test void embeddingProviderHandlesDuplicateIndexesAndSafeHttpFailures() throws Exception {
        var status=new java.util.concurrent.atomic.AtomicInteger(200);
        server.createContext("/embedding",ex->respond(ex,status.get(),Map.of("model",AiProviders.EMBEDDING_MODEL,
                "data",List.of(Map.of("index",0,"embedding",vector(0)),Map.of("index",0,"embedding",vector(1))))));
        var adapter=new OpenAiEmbeddings(json,"fixture",address.resolve("/embedding"));
        assertEquals(AiProviders.Reason.INVALID_RESPONSE,assertThrows(AiProviders.Failure.class,
                ()->adapter.embedBatch(List.of("first","second"),budget)).reason());
        status.set(429);
        assertEquals(AiProviders.Reason.RATE_LIMITED,assertThrows(AiProviders.Failure.class,()->adapter.embed("text",budget)).reason());
        status.set(503);
        assertEquals(AiProviders.Reason.UNAVAILABLE,assertThrows(AiProviders.Failure.class,()->adapter.embed("text",budget)).reason());
        assertEquals(AiProviders.Reason.UNAVAILABLE,assertThrows(AiProviders.Failure.class,
                ()->new OpenAiEmbeddings(json,"",address.resolve("/embedding")).embed("text",budget)).reason());
    }

    @Test void privateAdapterSendsTheCanonicalPairAndAcceptsOnlyTheExactArtifactAndThreshold() throws Exception {
        var expected=new AtomicReference<>(FrozenModel.IDENTITY);
        server.createContext("/ready",ex->respond(ex,200,expected.get()));
        var captured=new AtomicReference<JsonNode>();
        var auth=new AtomicReference<String>();
        var threshold=new AtomicReference<>(FrozenModel.THRESHOLD);
        server.createContext("/predict",ex->{
            captured.set(json.readTree(ex.getRequestBody()));
            auth.set(ex.getRequestHeaders().getFirst("Authorization"));
            respond(ex,200,Map.of("model",expected.get(),"predictedClass","conflict","score",FrozenModel.THRESHOLD,
                    "threshold",threshold.get()));
        });
        var texts=new ArrayList<String>();
        AiProviders.BatchEmbeddingProvider embeddings=(items,b)->{
            texts.addAll(items);
            return new AiProviders.Result<>(List.of(new AiProviders.Embedding(vector(0)),new AiProviders.Embedding(vector(1))),
                    "fixture",AiProviders.EMBEDDING_MODEL,29,null);
        };
        var adapter=new FrozenConflictInference(Optional.of(embeddings),json,address);
        var pair=new AiProviders.DecisionPair(FrozenModel.IDENTITY,statement("Current policy"," Approved "),
                statement("Planned policy","\r\nProposed\u00a0"));
        adapter.checkReady(budget);
        var actualInput=new ArrayList<Integer>();
        AiProviders.TokenUsage usage=(input,output)->{
            actualInput.add(input);
            assertNull(output);
        };
        var prediction=adapter.predict(pair,budget,usage);
        assertEquals(List.of(29),actualInput);
        assertEquals("conflict",prediction.predictedClass());
        assertNull(auth.get());
        assertEquals("Approved",captured.get().get("decisionA").asString());
        assertEquals("Proposed",captured.get().get("decisionB").asString());
        assertEquals("Current policy\n\nPlanned policy",captured.get().get("projectContext").asString());
        assertEquals(1,captured.get().get("vectorA").get(0).asInt());
        assertEquals(1,captured.get().get("vectorB").get(1).asInt());
        assertEquals(List.of("Project context: Current policy\n\nPlanned policy\nDecision: Approved",
                "Project context: Current policy\n\nPlanned policy\nDecision: Proposed"),texts);
        threshold.set(0.5);
        assertEquals(AiProviders.Reason.INVALID_RESPONSE,assertThrows(AiProviders.Failure.class,
                ()->adapter.predict(pair,budget,usage)).reason());
        assertEquals(List.of(29,29),actualInput);
        expected.set(new AiProviders.ModelIdentity(FrozenModel.IDENTITY.modelName(),FrozenModel.IDENTITY.modelVersion(),"mlp",
                FrozenModel.IDENTITY.artifactSha256(),"pair-6145-v1",AiProviders.EMBEDDING_MODEL,1536));
        assertEquals(AiProviders.Reason.INVALID_RESPONSE,assertThrows(AiProviders.Failure.class,
                ()->adapter.checkReady(budget)).reason());
    }

    @Test void remainingDeadlineAndMalformedResponsesNeverProduceASuccessfulPrediction() throws Exception {
        server.createContext("/ready",ex->{
            try {
                TimeUnit.MILLISECONDS.sleep(500);
                respond(ex,200,FrozenModel.IDENTITY);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally { ex.close(); }
        });
        server.createContext("/bad",ex->{
            ex.sendResponseHeaders(200,1);
            try (var body=ex.getResponseBody()) { body.write('{'); }
        });
        var adapter=new FrozenConflictInference(Optional.empty(),json,address);
        assertEquals(AiProviders.Reason.TIMEOUT,assertThrows(AiProviders.Failure.class,
                ()->adapter.checkReady(()->Duration.ofMillis(70))).reason());
        assertEquals(AiProviders.Reason.INVALID_RESPONSE,assertThrows(AiProviders.Failure.class,
                ()->new OpenAiEmbeddings(json,"fixture",address.resolve("/bad")).embed("text",budget)).reason());
    }

    private static AiProviders.DecisionStatement statement(String context,String decision) {
        return new AiProviders.DecisionStatement(UUID.randomUUID(),"ignored title",context,decision,"ignored rationale",null);
    }

    private static float[] vector(int position) {
        float[] v=new float[1536];
        v[position]=1;
        return v;
    }

    private void respond(HttpExchange exchange,int status,Object payload) throws IOException {
        byte[] body=json.writeValueAsBytes(payload);
        exchange.getResponseHeaders().set("Content-Type","application/json");
        exchange.sendResponseHeaders(status,body.length);
        try (var output=exchange.getResponseBody()) { output.write(body); }
    }
}

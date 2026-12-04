package com.teamai.orchestrator.ai;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static com.teamai.orchestrator.ai.AiProviders.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class EmbeddingAndInferencePolicyTests {
    private static final URI ENDPOINT = URI.create("https://fixture.example.test");
    private static final Budget BUDGET = () -> Duration.ofSeconds(10);
    private final HttpClient transport = mock(HttpClient.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final BatchEmbeddingProvider embeddings = mock(BatchEmbeddingProvider.class);
    private final TokenUsage usage = mock(TokenUsage.class);
    private OpenAiEmbeddings adapter;
    private FrozenConflictInference inference;
    private final DecisionStatement existing = statement("  Campus scheduling\r\nConstraints  ", "Lock rooms");
    private final DecisionStatement proposed = statement("Campus scheduling\nConstraints", "Allow overlaps");

    @BeforeEach void stubTransport() {
        var builder = mock(HttpClient.Builder.class, RETURNS_SELF);
        when(builder.build()).thenReturn(transport);
        try (var factory = mockStatic(HttpClient.class)) {
            factory.when(HttpClient::newBuilder).thenReturn(builder);
            adapter = new OpenAiEmbeddings(json, "fixture", ENDPOINT);
            inference = new FrozenConflictInference(Optional.of(embeddings), json, ENDPOINT);
        }
    }

    @Test void reordersProviderEmbeddingsAndKeepsMissingUsageUnknown() throws Exception {
        reply(batch(1, 0));
        var result = adapter.embedBatch(List.of("first", "second"), BUDGET);
        assertThat(result.value()).extracting(embedding -> embedding.vector()[0]).containsExactly(1f, 2f);
        assertThat(result.model()).isEqualTo(EMBEDDING_MODEL);
        assertThat(result.inputTokens()).isNull();
        assertThat(result.outputTokens()).isNull();
    }

    @Test void measuredZeroIsPreservedButDuplicateIndicesAndNegativeUsageAreRejected() throws Exception {
        var data = batch(0, 1);
        data.putObject("usage").put("prompt_tokens", 0);
        reply(data);
        assertThat(adapter.embedBatch(List.of("first", "second"), BUDGET).inputTokens()).isZero();

        data.withObjectProperty("usage").put("prompt_tokens", -1);
        reply(data);
        assertReason(Reason.INVALID_RESPONSE, () -> adapter.embedBatch(List.of("first", "second"), BUDGET));
        reply(batch(1, 1));
        assertReason(Reason.INVALID_RESPONSE, () -> adapter.embedBatch(List.of("first", "second"), BUDGET));
    }

    @Test void blankAndOversizedBatchesNeverInvokeProvider() {
        assertReason(Reason.REJECTED, () -> adapter.embedBatch(List.of(" \t"), BUDGET));
        assertReason(Reason.REJECTED, () -> adapter.embedBatch(java.util.Collections.nCopies(33, "text"), BUDGET));
        verifyNoInteractions(transport);
    }

    @Test void exactFrozenModelReadinessAndPredictionUseCanonicalBatchAndSingleUsageRecord() throws Exception {
        reply(json.valueToTree(inference.model()));
        inference.checkReady(BUDGET);
        var encoded = encodedPair();
        reply(prediction(0.9, FrozenModel.THRESHOLD, "conflict"));

        var result = inference.predict(new DecisionPair(inference.model(), existing, proposed), BUDGET, usage);
        assertThat(result).isEqualTo(new Prediction(inference.model(), "conflict", 0.9, FrozenModel.THRESHOLD));
        verify(embeddings).embedBatch(eq(List.of("Project context: Campus scheduling\nConstraints\nDecision: Lock rooms",
                "Project context: Campus scheduling\nConstraints\nDecision: Allow overlaps")), same(BUDGET));
        verify(usage).record(encoded);
        verifyNoMoreInteractions(usage);
        verify(transport).sendAsync(argThat((HttpRequest request) -> request.uri().getPath().equals("/predict")
                && request.method().equals("POST")), any(HttpResponse.BodyHandler.class));
    }

    @ParameterizedTest
    @CsvSource({"0.90,0.2,conflict", "0.90,0.0,no_conflict", "1.01,0.0,conflict", "-0.01,0.0,no_conflict"})
    void invalidScoreThresholdOrLabelCannotBeUsedForApproval(double score, double threshold, String label) throws Exception {
        var encoded = encodedPair();
        reply(prediction(score, threshold == 0 ? FrozenModel.THRESHOLD : threshold, label));
        assertReason(Reason.INVALID_RESPONSE,
                () -> inference.predict(new DecisionPair(inference.model(), existing, proposed), BUDGET, usage));
        verify(usage).record(encoded);
    }

    @Test void changedArtifactCannotPassReadiness() {
        ObjectNode other = json.valueToTree(inference.model());
        other.put("artifactSha256", "different");
        reply(other);
        assertReason(Reason.INVALID_RESPONSE, () -> inference.checkReady(BUDGET));
        verifyNoInteractions(embeddings);
    }

    private Result<List<Embedding>> encodedPair() throws Exception {
        var vector = new float[EMBEDDING_DIMENSIONS];
        vector[0] = 1;
        var encoded = new Result<>(List.of(new Embedding(vector), new Embedding(vector)), "fixture", EMBEDDING_MODEL, 55, null);
        when(embeddings.embedBatch(anyList(), same(BUDGET))).thenReturn(encoded);
        return encoded;
    }

    private ObjectNode batch(int first, int second) {
        var result = json.createObjectNode().put("model", EMBEDDING_MODEL);
        var data = result.putArray("data");
        for (int index : new int[]{first, second}) {
            var vector = data.addObject().put("index", index).putArray("embedding");
            vector.add(index + 1);
            for (int i = 1; i < EMBEDDING_DIMENSIONS; i++) vector.add(0);
        }
        return result;
    }

    private ObjectNode prediction(double score, double threshold, String label) {
        var result = json.createObjectNode().put("score", score).put("threshold", threshold).put("predictedClass", label);
        result.set("model", json.valueToTree(inference.model()));
        return result;
    }

    private static DecisionStatement statement(String context, String rationale) {
        return new DecisionStatement(UUID.randomUUID(), "ADR", context, rationale, "Consistency", null);
    }

    @SuppressWarnings("unchecked")
    private void reply(tools.jackson.databind.JsonNode body) {
        HttpResponse<byte[]> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn(json.writeValueAsBytes(body));
        when(transport.sendAsync(any(), any(HttpResponse.BodyHandler.class)))
                .thenReturn(CompletableFuture.completedFuture(response));
    }

    private static void assertReason(Reason reason, org.assertj.core.api.ThrowableAssert.ThrowingCallable operation) {
        assertThatThrownBy(operation).isInstanceOfSatisfying(Failure.class, failure -> assertThat(failure.reason()).isEqualTo(reason));
    }
}

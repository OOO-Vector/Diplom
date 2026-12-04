package com.teamai.orchestrator.ai;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ResponsesDecodingTests {
    private static final String MODEL = "fixture-model";
    private static final Duration DEADLINE = Duration.ofSeconds(4);
    private final HttpClient transport = mock(HttpClient.class);
    private final AiProviders.TokenUsage usage = mock(AiProviders.TokenUsage.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final OpenAiResponses.Template template = new OpenAiResponses.Template("booking", "Produce structured output",
            json.readTree("{\"type\":\"object\"}"));
    private final OpenAiResponses.Limits limits = new OpenAiResponses.Limits(4096, 256, DEADLINE);
    private OpenAiResponses responses;

    @BeforeEach void stubTransport() {
        var builder = mock(HttpClient.Builder.class, RETURNS_SELF);
        when(builder.build()).thenReturn(transport);
        try (var factory = mockStatic(HttpClient.class)) {
            factory.when(HttpClient::newBuilder).thenReturn(builder);
            responses = new OpenAiResponses(URI.create("https://provider.example.test"), "fixture", MODEL, "");
        }
    }

    @Test void completedResponseAcceptsDatedAliasAndReportsUsageExactlyOnce() throws Exception {
        reply(200, output("fixture-model-2026-01-02", textPart("{\"status\":\"accepted\"}")));
        var generated = generate();

        assertThat(generated.payload().path("status").asString()).isEqualTo("accepted");
        assertThat(generated.model()).isEqualTo("fixture-model-2026-01-02");
        assertThat(generated.inputTokens()).isEqualTo(11);
        assertThat(generated.outputTokens()).isZero();
        verify(usage).record(11, 0);
        verify(usage).identify("openai", generated.model());
        verifyNoMoreInteractions(usage);
        verify(transport).sendAsync(argThat((HttpRequest request) -> request.method().equals("POST")
                && request.uri().getHost().equals("provider.example.test")), any(HttpResponse.BodyHandler.class));
    }

    @Test void smartCampusFixtureAcceptsAllNineExplicitRequirementsAndRecordsUsageOnce() throws Exception {
        var specification = new AiProviders.Specification(UUID.randomUUID(), 1, "SmartCampus",
                SmartCampusFixture.read("smartcampus.txt"));
        reply(200, output(MODEL, textPart(SmartCampusFixture.read("smartcampus-response.json")), 320, 1540));
        var result = GenerativeDecomposition.generate(responses, OpenAiResponses.Template.load("decomposition_v1"),
                new OpenAiResponses.Limits(830_000, 20_000, DEADLINE), specification, () -> DEADLINE, usage);

        var ids = List.of("AUTH-01", "RESOURCE-01", "BOOK-01", "APPROVAL-01", "NOTICE-01", "ANALYTICS-01",
                "DATA-01", "DEPLOY-01", "TEST-01");
        assertThat(result.value().tasks().stream().filter(task -> task.type().equals("task"))
                .flatMap(task -> task.requirementReferences().stream())).containsAll(ids);
        assertThat(result.value().tasks()).hasSize(12);
        assertThat(result.value().dependencies()).hasSize(8);
        verify(usage).record(320, 1540);
        verify(usage).identify("openai", MODEL);
        verifyNoMoreInteractions(usage);
    }

    @ParameterizedTest
    @CsvSource({"server_error,UNAVAILABLE", "service_unavailable,UNAVAILABLE", "rate_limit_exceeded,RATE_LIMITED",
            "timeout,TIMEOUT", "invalid_prompt,REJECTED", "context_length_exceeded,REJECTED",
            "content_policy_violation,REJECTED", "unknown,INVALID_RESPONSE"})
    void failedResponsesRetainAvailableUsage(String code, AiProviders.Reason reason) {
        reply(200, """
                {"status":"failed","model":"fixture-model","usage":{"input_tokens":11},"error":{"code":"%s"}}
                """.formatted(code));
        expect(reason);
        verify(usage).record(11, null);
        verify(usage).identify("openai", MODEL);
    }

    @Test void incompleteAndRefusedResponsesCannotUsePartialPayload() {
        reply(200, """
                {"status":"incomplete","model":"fixture-model","usage":{"input_tokens":11,"output_tokens":64},
                 "incomplete_details":{"reason":"max_output_tokens"}}
                """);
        expect(AiProviders.Reason.REJECTED);
        verify(usage).record(11, 64);
        reply(200, output(MODEL, "{\"type\":\"refusal\",\"refusal\":\"fixture\"}"));
        expect(AiProviders.Reason.REJECTED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"field\":1,\"field\":2}", "{bad", "{\"a\":2} {}", "[]"})
    void rejectsMalformedAmbiguousOrNonObjectStructuredOutput(String payload) {
        reply(200, output(MODEL, textPart(payload)));
        expect(AiProviders.Reason.INVALID_RESPONSE);
        verify(usage).record(11, 0);
    }

    @Test void unrelatedModelAndMultipleMessagesCannotBeAccepted() {
        reply(200, output("fixture-model-other", textPart("{\"a\":1}")));
        expect(AiProviders.Reason.INVALID_RESPONSE);
        verify(usage, never()).identify(any(), any());
        reply(200, output(MODEL, textPart("{}") + "," + textPart("{}")));
        expect(AiProviders.Reason.INVALID_RESPONSE);
    }

    @Test void rateLimitedHttpResponseKeepsUnknownUsageDirectionsDistinct() {
        reply(429, """
                {"model":"fixture-model","usage":{"input_tokens":-1,"output_tokens":0}}
                """);
        expect(AiProviders.Reason.RATE_LIMITED);
        verify(usage).record(null, 0);
    }

    @Test void configuredInputAndDeadlineBudgetsRejectBeforeNetwork() {
        assertThatThrownBy(() -> responses.generate(template, limits, Map.of("payload", "🧪".repeat(1500)),
                () -> DEADLINE, usage)).isInstanceOfSatisfying(AiProviders.Failure.class,
                failure -> assertThat(failure.reason()).isEqualTo(AiProviders.Reason.REJECTED));
        assertThatThrownBy(() -> responses.generate(template, limits, Map.of(), () -> Duration.ZERO, usage))
                .isInstanceOfSatisfying(AiProviders.Failure.class,
                        failure -> assertThat(failure.reason()).isEqualTo(AiProviders.Reason.TIMEOUT));
        verifyNoInteractions(transport, usage);
    }

    private OpenAiResponses.Generated generate() throws AiProviders.Failure {
        return responses.generate(template, limits, Map.of("specification", "Reserve a room"), () -> DEADLINE, usage);
    }

    private void expect(AiProviders.Reason reason) {
        assertThatThrownBy(this::generate).isInstanceOfSatisfying(AiProviders.Failure.class,
                failure -> assertThat(failure.reason()).isEqualTo(reason));
    }

    private String textPart(String payload) {
        return json.writeValueAsString(Map.of("type", "output_text", "text", payload));
    }

    private static String output(String model, String parts) {
        return output(model, parts, 11, 0);
    }

    private static String output(String model, String parts, int inputTokens, int outputTokens) {
        return """
                {"status":"completed","model":"%s","usage":{"input_tokens":%d,"output_tokens":%d},
                 "output":[{"type":"reasoning"},{"type":"message","role":"assistant","status":"completed","content":[%s]}]}
                """.formatted(model, inputTokens, outputTokens, parts);
    }

    @SuppressWarnings("unchecked")
    private void reply(int status, String body) {
        HttpResponse<byte[]> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body.getBytes(StandardCharsets.UTF_8));
        when(transport.sendAsync(any(), any(HttpResponse.BodyHandler.class)))
                .thenReturn(CompletableFuture.completedFuture(response));
    }
}

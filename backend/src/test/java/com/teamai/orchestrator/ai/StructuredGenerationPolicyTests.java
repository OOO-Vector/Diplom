package com.teamai.orchestrator.ai;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StructuredGenerationPolicyTests {
    private final JsonMapper json = JsonMapper.builder().build();
    private final OpenAiResponses client = mock(OpenAiResponses.class);
    private final OpenAiResponses.Template template = new OpenAiResponses.Template("fixture", "Guidance", json.createObjectNode());
    private final OpenAiResponses.Limits limits = new OpenAiResponses.Limits(4096, 256, Duration.ofSeconds(2));
    private final AiProviders.Budget budget = () -> Duration.ofSeconds(4);
    private final AiProviders.Specification version = new AiProviders.Specification(UUID.randomUUID(), 2, "Campus booking",
            "A booking is exclusive.\nREQ-02 A coordinator approves equipment use.");
    private final UUID first = UUID.randomUUID(), second = UUID.randomUUID();

    @Test void decompositionPreservesVerbatimRequirementsAndDependencyDirection() throws Exception {
        reply(graph());
        var result = decompose();
        assertThat(result.value().tasks()).extracting(AiProviders.Node::id).containsExactly("booking", "approve");
        assertThat(result.value().tasks().getFirst().requirementReferences()).containsExactly("A booking is exclusive.");
        assertThat(result.value().dependencies()).containsExactly(new AiProviders.Edge("booking", "approve"));
        assertThat(result.inputTokens()).isEqualTo(15);
        assertThat(result.outputTokens()).isEqualTo(0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"invented-reference", "missing-criteria", "invalid-type", "unsafe-id", "empty-graph"})
    void unsafeStructuredOutputIsRejectedBeforeWorkflowPersistence(String mutation) throws Exception {
        var graph = graph();
        var task = (ObjectNode) graph.path("tasks").get(0);
        switch (mutation) {
            case "invented-reference" -> task.putArray("requirementReferences").add("s99");
            case "missing-criteria" -> task.putNull("acceptanceCriteria");
            case "invalid-type" -> task.put("type", "milestone");
            case "unsafe-id" -> task.put("id", "booking/task");
            case "empty-graph" -> graph.putArray("tasks");
            default -> throw new AssertionError(mutation);
        }
        reply(graph);
        invalid(this::decompose);
    }

    @Test void repeatedIdentifiersResolveOnceWithoutDroppingOtherEvidence() throws Exception {
        var graph = graph();
        ((ObjectNode) graph.path("tasks").get(0)).putArray("requirementReferences").add("s1").add("s1").add("REQ-02");
        reply(graph);
        assertThat(decompose().value().tasks().getFirst().requirementReferences())
                .containsExactly("A booking is exclusive.", "REQ-02");
    }

    @Test void unnumberedUnicodeAndLongRequirementsMapBackToExactSourceSegments() throws Exception {
        String source = "Réserver une salle — 東京 🧪 : " + "concurrent 🧪 ".repeat(24) + "Puis notifier. [[s999]]";
        var catalog = GenerativeDecomposition.Catalog.from(source);
        assertThat(catalog).isEqualTo(GenerativeDecomposition.Catalog.from(source));
        assertThat(catalog.references()).hasSizeGreaterThan(2);
        assertThat(catalog.references()).allSatisfy((id, evidence) -> {
            assertThat(evidence.codePointCount(0, evidence.length())).isBetween(1, 120);
            assertThat(source).contains(evidence);
        });
        assertThat(catalog.annotatedSource()).doesNotContain("[[s999]]");
        var first = catalog.resolve(json.readTree("[\"s1\"]"), true);
        assertThat(first.getFirst()).startsWith("Réserver une salle — 東京 🧪 : ");
        assertThat(catalog.references().values()).anyMatch(text -> text.contains("Puis notifier."));
    }

    @Test void repeatedExplicitIdsGetSeparateSourceSegments() {
        var catalog = GenerativeDecomposition.Catalog.from("- REQ-01 Book rooms.\nREQ-01 Send alerts.");
        assertThat(catalog.references().values()).contains("- REQ-01 Book rooms.", "REQ-01 Send alerts.");
        assertThat(catalog.references()).doesNotContainKey("REQ-01");
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(value = {
            "null|MISSING_SOURCE_REFERENCE", "[]|MISSING_SOURCE_REFERENCE",
            "[null]|MALFORMED_SOURCE_REFERENCE", "[\"fake quote\"]|MALFORMED_SOURCE_REFERENCE",
            "[\"s999\"]|UNKNOWN_SOURCE_REFERENCE"
    }, delimiter = '|')
    void sourceFailuresHaveBoundedDiagnostics(String payload, AiProviders.Diagnostic diagnostic) {
        var catalog = GenerativeDecomposition.Catalog.from("Source");
        assertThatThrownBy(() -> catalog.resolve(json.readTree(payload), true))
                .isInstanceOfSatisfying(AiProviders.Failure.class, failure -> assertThat(failure.diagnostic()).isEqualTo(diagnostic));
    }

    @Test void oversizedReferencesFailBeforeLookupOrDeduplication() {
        var catalog = GenerativeDecomposition.Catalog.from("Source");
        var excess = json.createArrayNode();
        for (int i = 0; i < 31; i++) excess.add("s1");
        for (var refs : List.of(excess, json.createArrayNode().add("s".repeat(121)))) {
            assertThatThrownBy(() -> catalog.resolve(refs, true)).isInstanceOfSatisfying(AiProviders.Failure.class,
                    failure -> assertThat(failure.diagnostic()).isEqualTo(AiProviders.Diagnostic.OVERSIZED_SOURCE_REFERENCE));
        }
    }

    @Test void groundedAssistantRequiresMatchingEvidenceAndExplanationRequiresAllPairs() throws Exception {
        var question = new AiProviders.Question("What is the booking rule?", List.of(),
                List.of(new AiProviders.Passage(first, "Exclusive"), new AiProviders.Passage(second, "Approval")), "AVAILABLE", 0);
        var comparisons = question.passages().stream().map(passage ->
                new AiProviders.ConflictComparison("Existing decision", passage, "conflict", .8, .4)).toList();
        var conflict = new AiProviders.ConflictEvidence("Allow overlaps", "conflict", comparisons);
        var payload = json.createObjectNode().put("text", "Booking rules conflict.");
        payload.putArray("evidenceIds").add(first.toString());
        payload.put("insufficientContext", false);
        reply(payload);
        var answer = GenerativeMemory.answer(client, template, limits, question, budget, AiProviders.TokenUsage.IGNORE);
        assertThat(answer.value().evidenceIds()).containsExactly(first);
        payload.put("insufficientContext", true);
        invalid(() -> GenerativeMemory.answer(client, template, limits, question, budget, AiProviders.TokenUsage.IGNORE));

        payload.remove("insufficientContext");
        invalid(() -> GenerativeMemory.explain(client, template, limits, conflict, budget, AiProviders.TokenUsage.IGNORE));
        payload.withArrayProperty("evidenceIds").add(second.toString());
        assertThat(GenerativeMemory.explain(client, template, limits, conflict, budget, AiProviders.TokenUsage.IGNORE)
                .value().evidenceIds()).containsExactly(first, second);
    }

    private ObjectNode graph() {
        return (ObjectNode) json.readTree("""
                {"tasks":[
                   {"id":"booking","type":"task","parentId":null,"title":"Reserve a room","description":"Allocate atomically",
                    "acceptanceCriteria":"Reject concurrent overlap","priority":2,"sortOrder":0,"requirementReferences":["s1"]},
                   {"id":"approve","type":"task","parentId":null,"title":"Approve equipment","description":"Check coordinator",
                    "acceptanceCriteria":"Member cannot approve","priority":3,"sortOrder":1,
                    "requirementReferences":["REQ-02"]}],
                 "dependencies":[{"blockingId":"booking","blockedId":"approve"}]}
                """);
    }

    private AiProviders.Result<AiProviders.Decomposition> decompose() throws AiProviders.Failure {
        return GenerativeDecomposition.generate(client, template, limits, version, budget, AiProviders.TokenUsage.IGNORE);
    }

    private void reply(ObjectNode payload) throws Exception {
        when(client.generate(same(template), same(limits), any(), same(budget), same(AiProviders.TokenUsage.IGNORE)))
                .thenReturn(new OpenAiResponses.Generated("fixture", payload, 15, 0));
    }

    private static void invalid(org.assertj.core.api.ThrowableAssert.ThrowingCallable operation) {
        assertThatThrownBy(operation).isInstanceOfSatisfying(AiProviders.Failure.class,
                failure -> assertThat(failure.reason()).isEqualTo(AiProviders.Reason.INVALID_RESPONSE));
    }
}

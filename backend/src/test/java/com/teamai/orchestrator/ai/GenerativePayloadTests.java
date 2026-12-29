package com.teamai.orchestrator.ai;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class GenerativePayloadTests {
    private final JsonMapper json = JsonMapper.builder().build();

    @Test void enforcesExactShapeAndIntegerBoundsWithoutCoercion() throws Exception {
        var accepted = json.readTree("{\"priority\":5,\"description\":null}");
        GenerativePayload.exact(accepted, "priority", "description");
        assertEquals(5, GenerativePayload.integer(accepted.get("priority"), 1, 5));
        assertNull(GenerativePayload.nullableText(accepted.get("description"), 8));
        assertInvalid(() -> GenerativePayload.exact(accepted, "priority", "unexpected"));
        assertInvalid(() -> GenerativePayload.exact(accepted, "priority"));
        for (String invalid : List.of("\"3\"", "3.0", "6", "0", "2147483648"))
            assertInvalid(() -> GenerativePayload.integer(json.readTree(invalid), 1, 5));
    }

    @Test void measuresUnicodeCodePointsAndRejectsBlankOrUnstorableText() throws Exception {
        assertEquals("🧪", GenerativePayload.text(json.readTree("\"🧪\""), 1));
        for (String invalid : List.of("\"\"", "\"   \"", "\"a🧪\"", "\"\\u0000\"", "42"))
            assertInvalid(() -> GenerativePayload.text(json.readTree(invalid), 1));
    }

    @Test void acceptsOnlyUniqueSuppliedCitationsAndKeepsResponseOrder() throws Exception {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        var passages = List.of(new AiProviders.Passage(a, "first"), new AiProviders.Passage(b, "second"));
        assertEquals(List.of(b, a), GenerativePayload.citations(json.valueToTree(List.of(b, a)), passages));
        assertInvalid(() -> GenerativePayload.citations(json.valueToTree(List.of(a, a)), passages));
        assertInvalid(() -> GenerativePayload.citations(json.valueToTree(List.of(UUID.randomUUID())), passages));
        assertInvalid(() -> GenerativePayload.citations(json.valueToTree(List.of(a, a, a, a, a, a)), passages));
    }

    @Test void routesMixedIntentsToNeutralTemplateAndRecognizesBothLanguages() {
        assertEquals(AssistantScenario.DECISIONS, AssistantScenario.select("Сравни принятые решения"));
        assertEquals(AssistantScenario.GUIDANCE, AssistantScenario.select("How should we restore the backup?"));
        assertEquals(AssistantScenario.KNOWLEDGE, AssistantScenario.select("Compare the ADRs and recommend a choice"));
        assertEquals(AssistantScenario.KNOWLEDGE, AssistantScenario.select("Where is the specification?"));
    }

    private static void assertInvalid(org.junit.jupiter.api.function.Executable action) {
        assertEquals(AiProviders.Reason.INVALID_RESPONSE, assertThrows(AiProviders.Failure.class, action).reason());
    }
}

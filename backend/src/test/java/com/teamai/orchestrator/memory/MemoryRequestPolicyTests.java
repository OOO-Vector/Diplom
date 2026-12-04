package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.infrastructure.security.ApiProblems;
import com.teamai.orchestrator.operations.OperationView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class MemoryRequestPolicyTests {
    private static final String KEY = "memory-fixture-command";
    private final UUID project = UUID.randomUUID(), source = UUID.randomUUID(), version = UUID.randomUUID(), chunk = UUID.randomUUID();
    private final JsonMapper json = JsonMapper.builder().build();
    private final Knowledge knowledge = mock(Knowledge.class);
    private final Decisions decisions = mock(Decisions.class);
    private final PrivateChats chat = mock(PrivateChats.class);
    private final ApiProblems problems = mock(ApiProblems.class);
    private final MemoryController memory = new MemoryController(knowledge, decisions, json, problems);
    private final ChatController chats = new ChatController(chat, json, problems);

    @Test void proposalKeepsOrderedPinnedCitationsAndReturnsNoStoreLocation() throws Exception {
        var cite = "{\"sourceId\":\"%s\",\"sourceVersionId\":\"%s\",\"chunkId\":\"%s\"}".formatted(source, version, chunk);
        var path = "/api/v1/projects/" + project + "/decisions/created";
        var proposal = new Decisions.Proposal("Capacity", "Campus", "One booking per slot", "Avoid conflicts", null,
                List.of(new Decisions.Reference(source, version, chunk)));
        when(decisions.create(project, KEY, proposal)).thenReturn(new MemoryCommands.Response(json.createObjectNode(), path));

        var response = memory.createDecision(project, KEY, request(proposal(cite)));
        assertThat(response.getStatusCode().value()).isEqualTo(201);
        assertThat(response.getHeaders().getLocation()).hasToString(path);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertBad(() -> memory.createDecision(project, KEY, request(proposal(cite + "," + cite))));
        verify(decisions).create(project, KEY, proposal);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"title\":\"Policy\",\"text\":\"a\",\"text\":\"b\"}",
            "{\"title\":\"Policy\",\"text\":\" \"}", "[]", "{\"title\":\"Policy\",\"text\":\"x\",\"projectId\":\"other\"}"})
    void rejectsDuplicateFieldMassAssignmentAndBlankEvidence(String body) {
        assertBad(() -> memory.createSource(project, KEY, request(body)));
        verifyNoInteractions(knowledge);
    }

    @Test void rejectsMalformedUtf8AndBoundedPayloadOverflowBeforeDispatch() {
        var invalid = new MockHttpServletRequest();
        invalid.setContent(new byte[]{(byte) 0xc3, (byte) 0x28});
        assertBad(() -> memory.createSource(project, KEY, invalid));
        var oversized = new MockHttpServletRequest();
        oversized.setContent(new byte[1024 * 1024 + 1]);
        assertThatThrownBy(() -> memory.createSource(project, KEY, oversized)).isInstanceOfSatisfying(CoreException.class,
                failure -> assertThat(failure.status()).isEqualTo(413));
        verifyNoInteractions(knowledge);
    }

    @Test void chatNormalizesSourceSetForIdempotencyAndRejectsDuplicateSources() throws Exception {
        var owner = UUID.randomUUID();
        var operation = UUID.randomUUID();
        var other = UUID.randomUUID();
        var job = mock(OperationView.class);
        when(job.id()).thenReturn(operation);
        var sorted = java.util.stream.Stream.of(source, other).sorted().toList();
        when(chat.ask(project, owner, KEY, new PrivateChats.Question("How?", sorted))).thenReturn(job);

        var payload = "{\"question\":\"How?\",\"sourceIds\":[\"%s\",\"%s\"]}";
        var response = chats.ask(project, owner, KEY, request(payload.formatted(sorted.getLast(), sorted.getFirst())));
        assertThat(response.getStatusCode().value()).isEqualTo(202);
        assertThat(response.getHeaders().getLocation().getPath()).endsWith("/operations/" + operation);
        assertBad(() -> chats.ask(project, owner, KEY, request(payload.formatted(source, source))));
        assertBad(() -> chats.ask(project, owner, KEY, request(payload.formatted(source, "1-1-1-1-1"))));
        verify(chat).ask(project, owner, KEY, new PrivateChats.Question("How?", sorted));
    }

    private static String proposal(String refs) {
        return """
                {"title":"Capacity","context":"Campus","decision":"One booking per slot","rationale":"Avoid conflicts",
                 "consequences":null,"sourceReferences":[%s]}
                """.formatted(refs);
    }

    private static MockHttpServletRequest request(String json) {
        var request = new MockHttpServletRequest();
        request.setContent(json.getBytes(StandardCharsets.UTF_8));
        return request;
    }

    private static void assertBad(org.assertj.core.api.ThrowableAssert.ThrowingCallable operation) {
        assertThatThrownBy(operation).isInstanceOfSatisfying(CoreException.class, failure -> assertThat(failure.status()).isEqualTo(400));
    }
}

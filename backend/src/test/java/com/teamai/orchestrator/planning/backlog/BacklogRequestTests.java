package com.teamai.orchestrator.planning.backlog;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.infrastructure.security.ApiProblems;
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

class BacklogRequestTests {
    private static final String MATCH = "\"6\"", KEY = "booking-command-id";
    private static final String TASK = """
            {"type":"task","title":"Reserve a room","description":"Prevent overlaps","acceptanceCriteria":"Concurrent booking is rejected",
             "parentTaskId":null,"priority":3,"sortOrder":1,"requirementReferences":["FR-BOOK-001"]}
            """;
    private final UUID project = UUID.randomUUID(), backlog = UUID.randomUUID(), task = UUID.randomUUID(), blocker = UUID.randomUUID();
    private final Backlogs business = mock(Backlogs.class);
    private final BacklogController controller = new BacklogController(business, mock(ApiProblems.class), JsonMapper.builder().build());

    @Test void taskCreationPassesValidatedInputAndReturnsRevisionAndLocation() throws Exception {
        var path = "/api/v1/projects/" + project + "/backlogs/" + backlog + "/tasks/" + task;
        var structure = new BacklogGraph.Structure("task", "Reserve a room", "Prevent overlaps",
                "Concurrent booking is rejected", null, 3, 1, List.of("FR-BOOK-001"));
        when(business.createTask(project, backlog, MATCH, KEY, structure))
                .thenReturn(new Backlogs.Response(structure, 7, 201, path));

        var response = controller.createTask(project, backlog, MATCH, KEY, request(TASK));
        assertThat(response.getStatusCode().value()).isEqualTo(201);
        assertThat(response.getHeaders().getETag()).isEqualTo("\"7\"");
        assertThat(response.getHeaders().getLocation()).hasToString(path);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"priority\":3,\"priority\":4}", "{}", "[]", "{broken",
            "{\"type\":\"task\",\"title\":\"a\",\"description\":null,\"acceptanceCriteria\":null,\"parentTaskId\":null,\"priority\":1.5,\"sortOrder\":0}",
            "{\"type\":\"task\",\"title\":\"a\",\"description\":null,\"acceptanceCriteria\":null,\"parentTaskId\":null,\"priority\":2,\"sortOrder\":0,\"status\":\"approved\"}"})
    void malformedOrServerOwnedFieldsDoNotReachBusinessLogic(String body) {
        assertInvalid(() -> controller.createTask(project, backlog, MATCH, KEY, request(body)));
        verifyNoInteractions(business);
    }

    @Test void dependencyDirectionIsPreservedAndShortUuidIsRejected() throws Exception {
        var edges = List.of(new BacklogGraph.Edge(blocker, task));
        when(business.replaceEdges(project, backlog, MATCH, edges)).thenReturn(new Backlogs.Response(edges, 8, 200, null));
        var body = "{\"dependencies\":[{\"blockingTaskId\":\"%s\",\"blockedTaskId\":\"%s\"}]}";
        assertThat(controller.dependencies(project, backlog, MATCH, request(body.formatted(blocker, task))).getBody()).isEqualTo(edges);
        assertInvalid(() -> controller.dependencies(project, backlog, MATCH, request(body.formatted("1-1-1-1-1", task))));
        verify(business).replaceEdges(project, backlog, MATCH, edges);
    }

    @Test void rejectingBacklogRequiresReasonAndCallerCannotSetInternalState() {
        assertInvalid(() -> controller.review(project, backlog, MATCH, KEY, request("{\"outcome\":\"reject\"}")));
        assertInvalid(() -> controller.transition(project, backlog, task, MATCH, request("{\"status\":\"draft\"}")));
        assertInvalid(() -> controller.deleteTask(project, backlog, task, MATCH, request("{}")));
        verifyNoInteractions(business);
    }

    private static MockHttpServletRequest request(String json) {
        var request = new MockHttpServletRequest();
        request.setContent(json.getBytes(StandardCharsets.UTF_8));
        return request;
    }

    private static void assertInvalid(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(CoreException.class,
                failure -> assertThat(failure.status()).isEqualTo(400));
    }
}

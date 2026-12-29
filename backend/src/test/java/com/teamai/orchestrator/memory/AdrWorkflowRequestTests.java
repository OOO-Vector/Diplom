package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.core.api.PageResponse;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.infrastructure.security.ApiProblems;
import com.teamai.orchestrator.operations.OperationHandler.Conflict;
import com.teamai.orchestrator.operations.OperationView;
import com.teamai.orchestrator.operations.Operations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.Mockito.*;

class AdrWorkflowRequestTests {
    private static final String MATCH = "\"6\"", KEY = "fixture-review-command";
    private final UUID project = UUID.randomUUID(), check = UUID.randomUUID();
    private final Conflict proposal = new Conflict(UUID.randomUUID(), UUID.randomUUID());
    private final Operations operations = mock(Operations.class);
    private final ConflictRecords conflicts = mock(ConflictRecords.class);
    private final AdrReviews reviews = mock(AdrReviews.class);
    private final MemoryAccess access = mock(MemoryAccess.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final MemoryCommands commands = new MemoryCommands(mock(JdbcTemplate.class), json);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final DecisionWorkflowController controller = new DecisionWorkflowController(operations, conflicts, reviews, access,
            commands, mock(ApiProblems.class), json, transactions);

    @Test void approvalPassesExplicitAcknowledgementAndReturnsNewRevision() throws Exception {
        var input = new AdrReviews.Input("approve", "Done", check, true, "Reviewed score");
        when(reviews.review(project, proposal, MATCH, KEY, input)).thenReturn(new AdrReviews.Result(
                json.readTree("{\"status\":\"accepted\"}"), 7));
        var response = controller.review(project, proposal.decisionId(), proposal.versionId(), KEY, MATCH, request("""
                {"outcome":"approve","reason":"Done","conflictCheckId":"%s",
                 "acknowledgeInsufficientContext":true,"overrideJustification":"Reviewed score"}
                """.formatted(check)));
        assertThat(response.getHeaders().getETag()).isEqualTo("\"7\"");
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"outcome\":\"accept\"}", "{\"outcome\":\"approve\",\"acknowledgeInsufficientContext\":\"true\"}",
            "{\"outcome\":\"approve\",\"overrideJustification\":\"   \"}", "{\"outcome\":\"approve\",\"modelId\":\"wrong\"}"})
    void invalidReviewNeverReachesApprovalPolicy(String body) {
        assertThatThrownBy(() -> controller.review(project, proposal.decisionId(), proposal.versionId(), KEY, MATCH, request(body)))
                .isInstanceOfSatisfying(CoreException.class, failure -> assertThat(failure.status()).isEqualTo(400));
        verifyNoInteractions(reviews);
    }

    @Test void startingConflictCheckValidatesVersionBeforeKeyedSubmission() throws Exception {
        var operation = mock(OperationView.class);
        UUID id = UUID.randomUUID();
        when(operation.id()).thenReturn(id);
        when(operations.submit(eq(project), eq(proposal), eq(proposal.versionId()), eq(KEY), aryEq(commands.digest(proposal))))
                .thenReturn(operation);
        var response = controller.start(project, proposal.decisionId(), proposal.versionId(), KEY, request(""));
        assertThat(response.getStatusCode().value()).isEqualTo(202);
        assertThat(response.getHeaders().getLocation().getPath()).endsWith("/operations/" + id);
        var order = inOrder(access, conflicts, operations);
        order.verify(access).check(project, false);
        order.verify(conflicts).statement(project, proposal);
        order.verify(operations).submit(eq(project), eq(proposal), eq(proposal.versionId()), eq(KEY), any(byte[].class));
    }

    @Test void paginatedChecksReadThroughScopedSnapshot() {
        when(transactions.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        var page = PageResponse.<ConflictRecords.Check>of(List.of(), 1, 10, 0);
        when(conflicts.list(project, proposal, 1, 10)).thenReturn(page);
        assertThat(controller.checks(project, proposal.decisionId(), proposal.versionId(), 1, 10).getBody()).isSameAs(page);
        verify(transactions).commit(any());
        verify(access).check(project, false);
        verify(conflicts).statement(project, proposal);
    }

    private static MockHttpServletRequest request(String body) {
        var request = new MockHttpServletRequest();
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        return request;
    }
}

package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.core.application.ProjectAccess;
import com.teamai.orchestrator.operations.OperationHandler.Conflict;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AdrReviewPolicyTests {
    private static final String MATCH = "\"5\"", KEY = "fixture-review-key";
    private final UUID project = UUID.randomUUID(), actor = UUID.randomUUID(), check = UUID.randomUUID();
    private final Conflict proposal = new Conflict(UUID.randomUUID(), UUID.randomUUID());
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ProjectAccess access = mock(ProjectAccess.class);
    private final MemoryAccess member = mock(MemoryAccess.class);
    private final MemoryCommands commands = mock(MemoryCommands.class);
    private final Decisions decisions = mock(Decisions.class);
    private final ConflictRecords conflicts = mock(ConflictRecords.class);
    private final AiProviders.ConflictInferenceProvider inference = mock(AiProviders.ConflictInferenceProvider.class);
    private final AdrReviews reviews = new AdrReviews(db, access, member, commands, decisions, conflicts, Optional.of(inference));
    private final ConflictRecords.ModelBinding active = new ConflictRecords.ModelBinding(UUID.randomUUID(), 9);
    private final AdrReviews.Input approval = new AdrReviews.Input("approve", "Reviewed evidence", check, true, null);

    @BeforeEach void setup() {
        when(member.check(project, true)).thenReturn(actor);
    }

    @Test void nonOwnerNeverChecksModelOrAppliesReview() {
        when(access.owner(project, actor)).thenThrow(CoreException.forbidden());
        assertProblem(approval, 403, "FORBIDDEN");
        verifyNoInteractions(db, commands, inference, conflicts);
    }

    @Test void replayReturnsRecordedRevisionWithoutRerunningCurrentModelCheck() {
        var snapshot = JsonMapper.builder().build().readTree("{\"body\":{\"status\":\"accepted\"},\"revision\":6}");
        when(commands.replay(any())).thenReturn(Optional.of(new MemoryCommands.Response(snapshot, "/reviews/earlier")));
        var result = reviews.review(project, proposal, MATCH, KEY, approval);
        assertThat(result.revision()).isEqualTo(6);
        assertThat(result.body().path("status").asString()).isEqualTo("accepted");
        verifyNoInteractions(db, inference, conflicts, decisions);
    }

    @Test void approvalFailsClosedWhenConfiguredModelIsNotActive() {
        when(conflicts.activeModel(any())).thenReturn(Optional.empty());
        assertProblem(approval, 409, "STALE_CONFLICT_CHECK");
        verifyNoInteractions(db, decisions);
    }

    @ParameterizedTest
    @CsvSource({"true,409,STALE_CONFLICT_CHECK", "false,404,NOT_FOUND"})
    void oldModelAndForeignCheckAreDistinguishedWithoutApplyingApproval(boolean exists, int status, String code) {
        when(conflicts.activeModel(any())).thenReturn(Optional.of(active));
        when(db.queryForObject(contains("AND model_id=?"), eq(Boolean.class),
                eq(project), eq(proposal.decisionId()), eq(proposal.versionId()), eq(check), eq(active.id()))).thenReturn(false);
        when(db.queryForObject(contains("AND id=?"), eq(Boolean.class),
                eq(project), eq(proposal.decisionId()), eq(proposal.versionId()), eq(check))).thenReturn(exists);
        assertProblem(approval, status, code);
        verify(decisions, never()).getVersion(any(), any(), any());
        verify(db, never()).queryForObject(startsWith("SELECT apply_managed_adr_review"), eq(String.class), any(Object[].class));
    }

    @ParameterizedTest
    @CsvSource({"NOT_FOUND,404", "FORBIDDEN,403", "PROJECT_ARCHIVED,409", "STALE_REVISION,412",
            "OVERRIDE_REQUIRED,422", "ACKNOWLEDGEMENT_REQUIRED,422", "REVIEW_REASON_REQUIRED,422", "LOCKED,409"})
    void databaseReviewPolicyFailsWithoutPersistingReplay(String code, int status) {
        var rejection = new AdrReviews.Input("reject", "Insufficient information", null, false, null);
        apply(rejection, code);
        assertProblem(rejection, status, code);
        verify(commands, never()).remember(any(), any(), anyString(), any());
    }

    @Test void successfulReviewReturnsPersistedVersionAndIncrementsRevision() {
        when(conflicts.activeModel(any())).thenReturn(Optional.of(active));
        when(db.queryForObject(contains("AND model_id=?"), eq(Boolean.class),
                eq(project), eq(proposal.decisionId()), eq(proposal.versionId()), eq(check), eq(active.id()))).thenReturn(true);
        apply(approval, "APPLIED");
        var json = JsonMapper.builder().build();
        var accepted = new Decisions.Version(proposal.versionId(), proposal.decisionId(), 1, "Booking", "Concurrent requests",
                "Lock the resource", "Preserve exclusivity", null, java.util.List.of(), "accepted", null, actor, null, actor);
        when(decisions.getVersion(project, proposal.decisionId(), proposal.versionId())).thenReturn(accepted);
        when(commands.remember(any(), any(), contains(proposal.versionId().toString()), eq(proposal.versionId())))
                .thenAnswer(call -> new MemoryCommands.Response(json.valueToTree(call.getArgument(1)), call.getArgument(2)));

        var result = reviews.review(project, proposal, MATCH, KEY, approval);
        assertThat(result.revision()).isEqualTo(6);
        assertThat(result.body().path("status").asString()).isEqualTo("accepted");
    }

    private void apply(AdrReviews.Input action, String result) {
        when(db.queryForObject(startsWith("SELECT apply_managed_adr_review"), eq(String.class),
                eq(project), eq(proposal.decisionId()), eq(proposal.versionId()), eq(actor), eq(5), any(UUID.class),
                eq(action.outcome()), eq(action.conflictCheckId()), eq(action.reason()), eq(action.overrideJustification()),
                eq(action.acknowledgeInsufficientContext()))).thenReturn(result);
    }

    private void assertProblem(AdrReviews.Input action, int status, String code) {
        assertThatThrownBy(() -> reviews.review(project, proposal, MATCH, KEY, action)).isInstanceOfSatisfying(CoreException.class,
                failure -> {
                    assertThat(failure.status()).isEqualTo(status);
                    assertThat(failure.code()).isEqualTo(code);
                });
    }
}

package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.JdbcRows;
import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.ai.FrozenModel;
import com.teamai.orchestrator.operations.OperationHandler.Conflict;
import com.teamai.orchestrator.operations.OperationHandler.Deadline;
import com.teamai.orchestrator.operations.OperationView;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.json.JsonMapper;

import java.sql.ResultSet;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConflictEvidenceLedgerTests {
    private final UUID project = UUID.randomUUID(), model = UUID.randomUUID(), operation = UUID.randomUUID(),
            reviewedVersion = UUID.randomUUID(), reviewedDecision = UUID.randomUUID();
    private final Conflict proposal = new Conflict(UUID.randomUUID(), UUID.randomUUID());
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final ConflictRecords records = new ConflictRecords(db, json);
    private final ContextEngine.Passage passage = new ContextEngine.Passage(UUID.randomUUID(), UUID.randomUUID(),
            UUID.randomUUID(), "No double booking is allowed", 5, .15, "decision");
    private final AiProviders.DecisionStatement statement = new AiProviders.DecisionStatement(reviewedVersion,
            "Existing", "Scheduling", "Exclusive reservation", "Concurrency", null);
    private final ConflictRecords.Pair pair = new ConflictRecords.Pair(new ConflictRecords.Statement(reviewedDecision, "accepted", statement),
            passage, new AiProviders.Prediction(FrozenModel.IDENTITY, "conflict", .8, FrozenModel.THRESHOLD));

    @Test void activeModelBindsRegistryRevisionOnlyWhenFullFrozenIdentityIsCompatible() throws Exception {
        var other = new AiProviders.ModelIdentity("other", "v1", "mlp", "different", FrozenModel.IDENTITY.featureSchemaVersion(),
                AiProviders.EMBEDDING_MODEL, AiProviders.EMBEDDING_DIMENSIONS);
        assertThat(records.activeModel(other)).isEmpty();
        verifyNoInteractions(db);

        var row = mock(ResultSet.class);
        when(row.getObject("id", UUID.class)).thenReturn(model);
        when(row.getLong("configuration_revision")).thenReturn(7L);
        JdbcRows.query(db, "SELECT id,configuration_revision FROM ml_models", row);
        assertThat(records.activeModel(FrozenModel.IDENTITY)).contains(new ConflictRecords.ModelBinding(model, 7));
        verify(db).query(contains("conflict_model_identity(m)=?"), any(RowMapper.class), eq(FrozenModel.IDENTITY.modelName()),
                eq(FrozenModel.IDENTITY.modelVersion()), eq(json.writeValueAsString(FrozenModel.IDENTITY)), eq(true),
                eq(FrozenModel.NLI_REVISION), eq(Double.toString(FrozenModel.THRESHOLD)));
    }

    @Test void explanationFailureIsDurableAlongsideClassificationAndExactEvidence() {
        var errorId = UUID.randomUUID();
        var error = new OperationView.Error("OPERATION_TIMEOUT", "Could not explain", true, errorId);
        UUID id = records.save(project, proposal, operation, 9L, new ConflictRecords.ModelBinding(model, 7), FrozenModel.IDENTITY,
                "conflict", new ConflictRecords.Explanation("failed", null, error), List.of(pair));
        verify(db).update(contains("INSERT INTO conflict_checks"), eq(id), eq(project), eq(proposal.decisionId()),
                eq(proposal.versionId()), eq(operation), eq(9L), eq(model), eq(7L),
                eq(json.writeValueAsString(FrozenModel.IDENTITY)), eq("conflict"), eq("failed"), isNull(),
                eq("OPERATION_TIMEOUT"), eq(true), eq(errorId));
        verify(db).update(contains("INSERT INTO conflict_evidence"), any(UUID.class), eq(project), eq(id), eq(reviewedDecision),
                eq(reviewedVersion), eq(passage.excerpt()), eq(passage.sourceId()), eq(passage.sourceVersionId()), eq(passage.chunkId()));
        verify(db).update(contains("INSERT INTO ml_predictions"), any(UUID.class), eq(project), eq(id), eq(reviewedDecision),
                eq(reviewedVersion), eq(model), eq("conflict"), eq(.8), eq(FrozenModel.THRESHOLD));
    }

    @Test void historicalReadKeepsEvidenceWhileMarkingClassificationStale() throws Exception {
        var id = UUID.randomUUID();
        var check = mock(ResultSet.class);
        when(check.getObject("id", UUID.class)).thenReturn(id);
        when(check.getObject("project_id", UUID.class)).thenReturn(project);
        when(check.getString("result")).thenReturn("conflict");
        when(check.getString("explanation_status")).thenReturn("failed");
        when(check.getString("explanation_error_code")).thenReturn("OPERATION_TIMEOUT");
        when(check.getBoolean("explanation_error_retryable")).thenReturn(true);
        var evidence = mock(ResultSet.class);
        when(evidence.getObject("source_id", UUID.class)).thenReturn(passage.sourceId());
        when(evidence.getObject("source_version_id", UUID.class)).thenReturn(passage.sourceVersionId());
        when(evidence.getObject("chunk_id", UUID.class)).thenReturn(passage.chunkId());
        when(evidence.getString("model_identity")).thenReturn(json.writeValueAsString(FrozenModel.IDENTITY));
        when(evidence.getObject("model_id", UUID.class)).thenReturn(model);
        when(evidence.getString("prediction")).thenReturn("conflict");
        when(evidence.getObject("confidence_score", Double.class)).thenReturn(.8);
        JdbcRows.query(db, "managed_conflict_current(c) AS current", check);
        JdbcRows.query(db, "FROM conflict_evidence e JOIN conflict_checks", evidence);

        var old = records.read(project, proposal, id);
        assertThat(old.freshness()).isEqualTo("stale");
        assertThat(old.result()).isEqualTo("conflict");
        assertThat(old.explanationError().retryable()).isTrue();
        assertThat(old.evidence()).singleElement().satisfies(item -> {
            assertThat(item.modelVersion()).isEqualTo(FrozenModel.IDENTITY.modelVersion());
            assertThat(item.modelId()).isEqualTo(model);
            assertThat(item.citation().href()).endsWith("/versions/" + passage.sourceVersionId() + "?chunkId=" + passage.chunkId());
        });
    }

    @Test void explanationUsesOnlySuppliedCitationAndReturnsExplicitTimeoutWhenBudgetIsReserved() throws Exception {
        var provider = mock(AiProviders.ConflictExplanationProvider.class);
        var explanations = new ConflictExplanations(Optional.of(provider), 2000);
        var usage = mock(AiProviders.TokenUsage.class);
        try {
            var expired = explanations.explain(statement, "conflict", List.of(pair), deadline(Duration.ZERO), usage);
            assertThat(expired.error().code()).isEqualTo("OPERATION_TIMEOUT");
            verifyNoInteractions(provider);
            when(provider.explain(any(), any(), same(usage))).thenAnswer(call -> {
                AiProviders.ConflictEvidence evidence = call.getArgument(0);
                assertThat(evidence.evidence()).extracting(AiProviders.Passage::id).containsExactly(passage.chunkId());
                assertThat(evidence.comparisons().getFirst().score()).isEqualTo(.8);
                return new AiProviders.Result<>(new AiProviders.Explanation("The reservation policy conflicts",
                        List.of(passage.chunkId())), "fixture", "model", null, null);
            });

            var explained = explanations.explain(statement, "conflict", List.of(pair), deadline(Duration.ofSeconds(5)), usage);
            assertThat(explained.status()).isEqualTo("available");
            assertThat(explained.text()).contains("policy conflicts");
        } finally {
            explanations.shutdown();
        }
    }

    private static Deadline deadline(Duration duration) {
        return new Deadline(System.nanoTime() + duration.toNanos());
    }
}

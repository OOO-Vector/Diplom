package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.operations.OperationHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.teamai.orchestrator.memory.ContextEngine.EvidenceStatus.*;
import static com.teamai.orchestrator.operations.OperationHandler.FailureCode.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConflictDecisionTests {
    private final UUID project = UUID.randomUUID(), actor = UUID.randomUUID(), version = UUID.randomUUID();
    private final OperationHandler.Conflict input = new OperationHandler.Conflict(UUID.randomUUID(), version);
    private final AiProviders.ModelIdentity model = new AiProviders.ModelIdentity("model", "v1", "MLP",
            "fixture-artifact", "fixture-schema", AiProviders.EMBEDDING_MODEL, AiProviders.EMBEDDING_DIMENSIONS);
    private final ConflictRecords records = mock(ConflictRecords.class);
    private final ContextEngine context = mock(ContextEngine.class);
    private final AiProviders.ConflictInferenceProvider inference = mock(AiProviders.ConflictInferenceProvider.class);
    private final ConflictExplanations explanations = mock(ConflictExplanations.class);
    private final KnowledgeTokens tokens = mock(KnowledgeTokens.class);
    private final ConflictCheckHandler handler = new ConflictCheckHandler(records, context, tokens,
            Optional.of(mock(AiProviders.EmbeddingProvider.class)), Optional.of(inference), explanations);
    private final OperationHandler.Work work = new OperationHandler.Work(UUID.randomUUID(), project, actor, input,
            1, new OperationHandler.Deadline(System.nanoTime() + Duration.ofSeconds(30).toNanos()), new OperationHandler.Usage());
    private final AiProviders.DecisionStatement proposed = new AiProviders.DecisionStatement(version, "Change", "Context",
            "Switch storage", "Rationale", null);
    private final ConflictRecords.ModelBinding binding = new ConflictRecords.ModelBinding(UUID.randomUUID(), 1);
    private final ContextEngine.Passage passage = new ContextEngine.Passage(UUID.randomUUID(), UUID.randomUUID(),
            UUID.randomUUID(), "Approved storage", 2, 0.1, "decision");

    @BeforeEach void setup() {
        when(records.statement(project, input)).thenReturn(new ConflictRecords.Statement(input.decisionId(), "proposed", proposed));
        when(inference.model()).thenReturn(model);
        when(records.activeModel(model)).thenReturn(Optional.of(binding));
        when(tokens.retrievalQuery(anyString())).thenReturn("storage");
    }

    @Test void emptyEvidenceProducesInsufficientContextAndDefersWritesToSettlement() throws Exception {
        evidence(EMPTY, List.of());
        var saved = UUID.randomUUID();
        when(records.save(project, input, work.id(), 0, binding, model, "insufficient_context", null, List.of())).thenReturn(saved);
        var result = handler.execute(work);
        verify(inference, never()).predict(any(), any(), any());
        verify(records, never()).save(any(), any(), any(), anyLong(), any(), any(), any(), any(), any());
        assertEquals(saved, result.writer().persist());
    }

    @Test void partialEvidenceCannotBePersistedAsAnAbsenceOfConflict() {
        evidence(INSUFFICIENT_CONTEXT, List.of());
        assertFailure(INDEX_NOT_READY);
    }

    @Test void changedApprovedGenerationDiscardsRetrievedEvidenceBeforeInference() throws Exception {
        evidence(AVAILABLE, List.of(passage));
        when(records.approvedGeneration(project)).thenReturn(7L, 8L);
        assertFailure(CONFLICT_CONTEXT_CHANGED);
        verify(inference, never()).predict(any(), any(), any());
    }

    @Test void inconsistentProviderClassificationCannotAuthorizeAnAdr() throws Exception {
        evidence(AVAILABLE, List.of(passage));
        when(records.citedDecision(project, passage)).thenReturn(new ConflictRecords.Statement(UUID.randomUUID(), "approved", proposed));
        when(inference.predict(any(), any(), any())).thenReturn(new AiProviders.Prediction(model, "no_conflict", 0.8, 0.4));
        assertFailure(INVALID_PROVIDER_RESPONSE);
    }

    private void evidence(ContextEngine.EvidenceStatus status, List<ContextEngine.Passage> passages) {
        when(context.retrieve(any(), any(), same(work.usage()))).thenReturn(new ContextEngine.ContextPackage(
                passages, status, status == INSUFFICIENT_CONTEXT ? 1 : 0, AiProviders.EMBEDDING_MODEL, AiProviders.EMBEDDING_DIMENSIONS));
    }

    private void assertFailure(OperationHandler.FailureCode code) {
        assertEquals(code, assertThrows(OperationHandler.ClassifiedFailure.class, () -> handler.execute(work)).code());
        verifyNoInteractions(explanations);
        verify(records, never()).save(any(), any(), any(), anyLong(), any(), any(), any(), any(), any());
    }
}

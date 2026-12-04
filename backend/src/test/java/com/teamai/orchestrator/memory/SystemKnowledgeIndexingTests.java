package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.operations.OperationHandler.Indexing;
import com.teamai.orchestrator.operations.Operations;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SystemKnowledgeIndexingTests {
    private final KnowledgeStore store = mock(KnowledgeStore.class);
    private final Operations operations = mock(Operations.class);
    private final IndexKnowledge handler = mock(IndexKnowledge.class);

    @Test void providerUnavailableAndDisabledPollDoNotClaimAnyWork() {
        new SystemKnowledgeIndexing(store, operations, handler, false, 8).poll();
        verifyNoInteractions(handler, store, operations);
        assertThat(new SystemKnowledgeIndexing(store, operations, handler, true, 8).enqueuePending()).isZero();
        verifyNoInteractions(store, operations);
    }

    @Test void changedAuthorizationCapacityAndDuplicateAdmissionDoNotStarveNextCandidate() {
        var candidates = java.util.stream.IntStream.range(0, 5).mapToObj(index -> candidate()).toList();
        when(handler.available()).thenReturn(true);
        when(store.pendingSystemIndexes(8, 16)).thenReturn(candidates);
        admit(candidates.get(0)).thenThrow(CoreException.forbidden());
        admit(candidates.get(1)).thenThrow(new CoreException(429, "RATE_LIMITED", "capacity"));
        admit(candidates.get(2)).thenThrow(MemoryAccess.conflict("INVALID_STATE"));
        admit(candidates.get(3)).thenReturn(false);
        admit(candidates.get(4)).thenReturn(true);

        assertThat(new SystemKnowledgeIndexing(store, operations, handler, true, 8).enqueuePending()).isOne();
        candidates.forEach(c -> verify(operations).enqueueSystemIndex(c.project(), c.owner(), new Indexing(c.source(), c.version())));
    }

    @Test void unknownDatabaseErrorDoesNotBecomeAZeroResult() {
        var candidate = candidate();
        when(handler.available()).thenReturn(true);
        when(store.pendingSystemIndexes(8, 16)).thenReturn(List.of(candidate));
        admit(candidate).thenThrow(new CoreException(500, "INTERNAL_ERROR", "fixture"));
        assertThatThrownBy(() -> new SystemKnowledgeIndexing(store, operations, handler, true, 8).enqueuePending())
                .isInstanceOfSatisfying(CoreException.class, failure -> assertThat(failure.status()).isEqualTo(500));
    }

    private org.mockito.stubbing.OngoingStubbing<Boolean> admit(KnowledgeStore.PendingIndex c) {
        return when(operations.enqueueSystemIndex(c.project(), c.owner(), new Indexing(c.source(), c.version())));
    }

    private static KnowledgeStore.PendingIndex candidate() {
        return new KnowledgeStore.PendingIndex(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
    }
}

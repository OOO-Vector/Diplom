package com.teamai.orchestrator.planning.backlog;

import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.operations.OperationHandler.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DecompositionHandlerTests {
    private final BacklogStore store = mock(BacklogStore.class);
    private final AiProviders.DecompositionProvider provider = mock(AiProviders.DecompositionProvider.class);
    private final DecompositionHandler handler = new DecompositionHandler(store, Optional.of(provider));
    private final UUID project = UUID.randomUUID(), spec = UUID.randomUUID();
    private final Work work = new Work(UUID.randomUUID(), project, UUID.randomUUID(), new Decomposition(spec), 1,
            new Deadline(System.nanoTime() + Duration.ofSeconds(15).toNanos()), new Usage());
    private final AiProviders.Specification version = new AiProviders.Specification(spec, 3, "Campus room reservations",
            "A booking is exclusive. A coordinator approves equipment use.");

    @BeforeEach void findSpecification() {
        when(store.specification(project, spec)).thenReturn(Optional.of(version));
    }

    @Test void validGraphPersistsOnlyWhenFencedSettlementInvokesWriter() throws Exception {
        var resultId = UUID.randomUUID();
        when(provider.generate(same(version), any(), same(work.usage())))
                .thenReturn(new AiProviders.Result<>(new AiProviders.Decomposition(List.of(
                        node("epic", "epic", null), node("story", "story", "epic"),
                        node("reserve", "task", "story"), node("approve", "task", "story")),
                        List.of(new AiProviders.Edge("reserve", "approve"))), "fixture", "model", 12, 14));
        when(store.install(eq(project), eq(spec), eq(work.id()), any())).thenAnswer(call -> {
            BacklogGraph graph = call.getArgument(3);
            var prerequisite = graph.task(graph.dependencies().getFirst().blockingTaskId());
            var dependent = graph.task(graph.dependencies().getFirst().blockedTaskId());
            assertThat(prerequisite.structure().title()).isEqualTo("reserve");
            assertThat(dependent.structure().title()).isEqualTo("approve");
            assertThat(graph.tasks()).extracting(BacklogGraph.Task::status).containsOnly("draft");
            return resultId;
        });
        var result = handler.execute(work);
        verify(store, never()).install(any(), any(), any(), any());
        assertThat(result.provider()).isEqualTo("fixture");
        assertThat(result.writer().persist()).isEqualTo(resultId);
    }

    @Test void foreignVersionNeverInvokesProvider() {
        when(store.specification(project, spec)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> handler.execute(work)).isInstanceOfSatisfying(CoreException.class,
                failure -> assertThat(failure.status()).isEqualTo(404));
        verifyNoInteractions(provider);
    }

    @Test void unknownParentNeverPersistsPartialGraph() throws Exception {
        when(provider.generate(any(), any(), any())).thenReturn(new AiProviders.Result<>(
                new AiProviders.Decomposition(List.of(node("reserve", "task", "unknown")), List.of()), "fixture", "model", 3, 5));
        assertFailure(FailureCode.INVALID_PROVIDER_RESPONSE);
    }

    @ParameterizedTest
    @CsvSource({"UNAVAILABLE,PROVIDER_UNAVAILABLE", "RATE_LIMITED,PROVIDER_RATE_LIMITED",
            "TIMEOUT,OPERATION_TIMEOUT", "INVALID_RESPONSE,INVALID_PROVIDER_RESPONSE", "REJECTED,PROVIDER_REJECTED"})
    void providerFailureDoesNotAllocateVersion(AiProviders.Reason reason, FailureCode expected) throws Exception {
        when(provider.generate(any(), any(), any())).thenThrow(new AiProviders.Failure(reason));
        assertFailure(expected);
    }

    private void assertFailure(FailureCode expected) {
        assertThatThrownBy(() -> handler.execute(work)).isInstanceOfSatisfying(ClassifiedFailure.class,
                failure -> assertThat(failure.code()).isEqualTo(expected));
        verify(store, never()).install(any(), any(), any(), any());
    }

    private static AiProviders.Node node(String id, String type, String parent) {
        return new AiProviders.Node(id, type, parent, id, "Description of " + id, "Verify behavior", 2, 0, List.of("FR-BOOK-001"));
    }
}

package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.operations.OperationHandler.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class IndexKnowledgeTests {
    private final KnowledgeStore store = mock(KnowledgeStore.class);
    private final KnowledgeTokens tokens = mock(KnowledgeTokens.class);
    private final UUID project = UUID.randomUUID(), source = UUID.randomUUID(), version = UUID.randomUUID();
    private final Work work = new Work(UUID.randomUUID(), project, UUID.randomUUID(), new Indexing(source, version), 1,
            new Deadline(System.nanoTime() + Duration.ofSeconds(10).toNanos()), new Usage());

    @BeforeEach void indexableVersion() {
        when(store.indexable(project, source, version)).thenReturn(true);
        when(store.stored(project, source, version)).thenReturn(new KnowledgeStore.Stored(null, "booking documentation"));
    }

    @Test void batchesBoundedInputsAndDefersAtomicActivationUntilSettlement() throws Exception {
        var chunks = IntStream.range(0, 33).mapToObj(i -> "Policy " + i).toList();
        when(tokens.chunks("booking documentation")).thenReturn(chunks.stream().map(text -> new KnowledgeTokens.Chunk(text, 2)).toList());
        var requests = new ArrayList<List<String>>();
        AiProviders.BatchEmbeddingProvider provider = (texts, budget) -> {
            budget.check();
            requests.add(texts);
            return new AiProviders.Result<>(Collections.nCopies(texts.size(), embedding()), "fixture",
                    AiProviders.EMBEDDING_MODEL, texts.size() * 2, texts.size() == 32 ? 0 : null);
        };
        when(store.activate(eq(project), eq(source), eq(version), eq(work.id()), anyList())).thenAnswer(call -> {
            List<KnowledgeStore.Indexed> index = call.getArgument(4);
            assertThat(index).extracting(KnowledgeStore.Indexed::text).containsExactlyElementsOf(chunks);
            assertThat(index).allSatisfy(entry -> {
                assertThat(entry.tokens()).isEqualTo(2);
                assertThat(entry.vector().literal()).startsWith("[0.6, 0.8, 0.0");
            });
            return version;
        });

        var result = handler(provider).execute(work);
        assertThat(requests).containsExactly(chunks.subList(0, 32), chunks.subList(32, 33));
        assertThat(result.inputTokens()).isEqualTo(66);
        assertThat(result.outputTokens()).isNull();
        verify(store, never()).activate(any(), any(), any(), any(), anyList());
        assertThat(result.writer().persist()).isEqualTo(version);
        verify(store).activate(eq(project), eq(source), eq(version), eq(work.id()), anyList());
    }

    @Test void ineligibleVersionNeverInvokesEmbedding() {
        when(store.indexable(project, source, version)).thenReturn(false);
        var provider = mock(AiProviders.EmbeddingProvider.class);
        assertThatThrownBy(() -> handler(provider).execute(work)).isInstanceOfSatisfying(CoreException.class,
                error -> assertThat(error.code()).isEqualTo("INVALID_STATE"));
        verifyNoInteractions(provider);
    }

    @ParameterizedTest
    @CsvSource({"UNAVAILABLE,PROVIDER_UNAVAILABLE", "RATE_LIMITED,PROVIDER_RATE_LIMITED",
            "TIMEOUT,OPERATION_TIMEOUT", "INVALID_RESPONSE,INVALID_PROVIDER_RESPONSE", "REJECTED,PROVIDER_REJECTED"})
    void classifiesProvidersWithoutActivatingIncompleteGeneration(AiProviders.Reason reason, FailureCode expected) {
        oneChunk();
        assertFailure(handler((text, budget) -> { throw new AiProviders.Failure(reason); }), expected);
    }

    @Test void rejectsMismatchedModelAndNegativeUsageForSingleEmbedding() {
        oneChunk();
        assertFailure(handler((text, budget) -> new AiProviders.Result<>(embedding(), "fixture", "wrong-model", 2, 0)),
                FailureCode.INVALID_PROVIDER_RESPONSE);
        assertFailure(handler((text, budget) -> new AiProviders.Result<>(embedding(), "fixture",
                AiProviders.EMBEDDING_MODEL, -1, 0)), FailureCode.INVALID_PROVIDER_RESPONSE);
    }

    @Test void rejectsTruncatedBatch() {
        oneChunk();
        AiProviders.BatchEmbeddingProvider provider = (texts, budget) ->
                new AiProviders.Result<>(List.of(), "fixture", AiProviders.EMBEDDING_MODEL, 2, 0);
        assertFailure(handler(provider), FailureCode.INVALID_PROVIDER_RESPONSE);
    }

    private void oneChunk() {
        when(tokens.chunks("booking documentation")).thenReturn(List.of(new KnowledgeTokens.Chunk("Policy", 2)));
    }

    private void assertFailure(IndexKnowledge handler, FailureCode expected) {
        assertThatThrownBy(() -> handler.execute(work)).isInstanceOfSatisfying(ClassifiedFailure.class,
                error -> assertThat(error.code()).isEqualTo(expected));
        verify(store, never()).activate(any(), any(), any(), any(), anyList());
    }

    private IndexKnowledge handler(AiProviders.EmbeddingProvider provider) {
        return new IndexKnowledge(store, tokens, Optional.of(provider));
    }

    private static AiProviders.Embedding embedding() {
        float[] vector = new float[AiProviders.EMBEDDING_DIMENSIONS];
        vector[0] = 3;
        vector[1] = 4;
        return new AiProviders.Embedding(vector);
    }
}

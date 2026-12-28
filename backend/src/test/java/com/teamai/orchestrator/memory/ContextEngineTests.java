package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.core.application.CoreException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.sql.ResultSet;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.teamai.orchestrator.memory.ContextEngine.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ContextEngineTests {
    private final UUID project = UUID.randomUUID(), actor = UUID.randomUUID(), source = UUID.randomUUID();
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final AiProviders.EmbeddingProvider provider = mock(AiProviders.EmbeddingProvider.class);
    private final AiProviders.TokenUsage usage = mock(AiProviders.TokenUsage.class);
    private final KnowledgeTokens tokens = mock(KnowledgeTokens.class);
    private final ContextEngine engine = new ContextEngine(db, transactions, tokens, Optional.of(provider));

    @BeforeEach void authorize() {
        when(transactions.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
    }

    @Test void foreignProjectIsConcealedBeforePromptReachesProvider() {
        assertThatThrownBy(() -> retrieve(Purpose.PROJECT)).isInstanceOfSatisfying(CoreException.class,
                failure -> assertThat(failure.status()).isEqualTo(404));
        verifyNoInteractions(provider, usage);
    }

    @Test void oversizeQueryNeverReachesDatabase() {
        when(tokens.count("booking")).thenReturn(513);
        assertThatThrownBy(() -> retrieve(Purpose.PROJECT)).isInstanceOfSatisfying(CoreException.class,
                failure -> assertThat(failure.status()).isEqualTo(400));
        verifyNoInteractions(db, provider);
    }

    @Test void genuinelyEmptyProjectDoesNotUseEmbeddingBudget() {
        scopes(new int[]{0, 0, 0});
        var result = retrieve(Purpose.PROJECT);
        assertThat(result.evidenceStatus()).isEqualTo(EvidenceStatus.EMPTY);
        assertThat(result.passages()).isEmpty();
        verifyNoInteractions(provider, usage);
    }

    @ParameterizedTest
    @CsvSource({"PROJECT,AVAILABLE", "ASSISTANT,INSUFFICIENT_CONTEXT"})
    void partialIndexPreservesMissingCountAndRespectsTokenBudget(Purpose purpose, EvidenceStatus expected) throws Exception {
        scopes(new int[]{3, 1, 3});
        embedding();
        var fitting = passage("Room booking policy", 2, 0.2);
        ranking(passage("Too large", 5, 0.1), fitting, passage("Over remaining budget", 2, 0.3));
        var result = retrieve(purpose);
        assertThat(result.evidenceStatus()).isEqualTo(expected);
        assertThat(result.missingVersions()).isOne();
        assertThat(result.passages()).containsExactly(fitting);
        assertThat(result.embeddingDimensions()).isEqualTo(AiProviders.EMBEDDING_DIMENSIONS);
        verify(usage).record(any(AiProviders.Result.class));
        verify(transactions, times(2)).commit(any());
    }

    @ParameterizedTest
    @CsvSource({"CONFLICT,4,1,2,INDEX_NOT_READY", "PROJECT,4,4,0,INDEX_NOT_READY",
            "PROJECT,10001,1,2,CANDIDATE_BUDGET_EXCEEDED", "ASSISTANT,4,1,11,CANDIDATE_BUDGET_EXCEEDED"})
    void strictEvidenceAndCandidateLimitsStopBeforeEmbedding(Purpose purpose, int count, int missing, int candidates,
                                                              FailureReason reason) {
        scopes(new int[]{count, missing, candidates});
        assertReason(purpose, reason);
        verifyNoInteractions(provider, usage);
    }

    @Test void rankingRechecksEvidenceAfterEmbeddingAndFailsClosed() throws Exception {
        scopes(new int[]{1, 0, 1}, new int[]{2, 1, 1});
        embedding();
        assertReason(Purpose.CONFLICT, FailureReason.INDEX_NOT_READY);
        verify(usage).record(any(AiProviders.Result.class));
        verify(transactions).rollback(any());
    }

    @Test void invalidDistanceCannotBeReturnedAsEvidence() throws Exception {
        scopes(new int[]{1, 0, 1});
        embedding();
        ranking(passage("Corrupt distance", 1, Double.NaN));
        assertReason(Purpose.PROJECT, FailureReason.INVALID_EMBEDDING);
    }

    @ParameterizedTest
    @CsvSource({"UNAVAILABLE,UNAVAILABLE", "TIMEOUT,TIMEOUT", "RATE_LIMITED,RATE_LIMITED",
            "INVALID_RESPONSE,INVALID_EMBEDDING", "REJECTED,PROVIDER_REJECTED"})
    void providerFailuresKeepDistinctEvidenceStatus(AiProviders.Reason providerReason, FailureReason reason) throws Exception {
        scopes(new int[]{1, 0, 1});
        when(provider.embed(eq("booking"), any())).thenThrow(new AiProviders.Failure(providerReason));
        assertReason(Purpose.PROJECT, reason);
        verifyNoInteractions(usage);
    }

    private ContextPackage retrieve(Purpose purpose) {
        return engine.retrieve(new ContextQuery(project, actor, purpose, Set.of(source), "booking",
                new RetrievalBudget(3, 3, 10)), () -> Duration.ofSeconds(10), usage);
    }

    private void assertReason(Purpose purpose, FailureReason reason) {
        assertThatThrownBy(() -> retrieve(purpose)).isInstanceOfSatisfying(RetrievalFailure.class,
                failure -> assertThat(failure.reason()).isEqualTo(reason));
    }

    private void embedding() throws Exception {
        var vector = new float[AiProviders.EMBEDDING_DIMENSIONS];
        vector[0] = 1;
        when(provider.embed(eq("booking"), any())).thenReturn(new AiProviders.Result<>(
                new AiProviders.Embedding(vector), "fixture", AiProviders.EMBEDDING_MODEL, 2, null));
    }

    private void scopes(int[] initial, int[]... changes) {
        when(db.queryForObject(contains("SELECT EXISTS"), eq(Boolean.class), eq(project), eq(actor))).thenReturn(true);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        when(db.queryForObject(contains("version_count"), any(RowMapper.class), any(Object[].class))).thenAnswer(call -> {
            int index = calls.getAndIncrement();
            int[] values = index == 0 || changes.length == 0 ? initial : changes[index - 1];
            var row = mock(ResultSet.class);
            when(row.getInt(1)).thenReturn(values[0]);
            when(row.getInt(2)).thenReturn(values[1]);
            when(row.getInt(3)).thenReturn(values[2]);
            return call.<RowMapper<?>>getArgument(1).mapRow(row, 0);
        });
    }

    private void ranking(Passage... rows) {
        doReturn(List.of(rows)).when(db).query(contains("AS distance"), any(RowMapper.class), any(Object[].class));
    }

    private Passage passage(String text, int tokenCount, double distance) {
        return new Passage(source, UUID.randomUUID(), UUID.randomUUID(), text, tokenCount, distance, "decision");
    }
}

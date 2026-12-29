package com.teamai.orchestrator.operations;

import com.teamai.orchestrator.operations.OperationHandler.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class OperationStorePolicyTests {
    private final UUID event = UUID.randomUUID(), id = UUID.randomUUID(), project = UUID.randomUUID(), worker = UUID.randomUUID();
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final OperationStore store = new OperationStore(db, mock(OperationTelemetry.class), new SimpleMeterRegistry());
    private final Usage.Counts usage = new Usage.Counts(17, null, "fixture", "model");

    @Test void expiredWorkerCannotPersistResultOrTokens() {
        var writer = mock(ResultWriter.class);
        settle("processed", null, 0, 3, 0);

        assertThat(store.succeed(claim(3, false), new Result(writer, null, null), usage)).isFalse();
        verifyNoInteractions(writer);
        verify(db, never()).update(contains("UPDATE ai_operations"), any(Object[].class));
    }

    @Test void onlyFencedSettlementPersistsResultOnceAndDoesNotConvertMissingUsageToZero() {
        var writer = mock(ResultWriter.class);
        var resultId = UUID.randomUUID();
        when(writer.persist()).thenReturn(resultId);
        settle("processed", null, 0, 3, 1);

        assertThat(store.succeed(claim(3, false), new Result(writer, null, null), usage)).isTrue();
        var order = inOrder(db, writer);
        order.verify(db).update(contains("lease_until>clock_timestamp()"), eq("processed"),
                isNull(), eq("processed"), eq(0), eq(event), eq(worker), eq(3L));
        order.verify(writer).persist();
        order.verify(db).update(contains("UPDATE job_attempts"), eq("succeeded"), isNull(), eq(event), eq(3L));
        order.verify(db).update(contains("input_tokens=coalesce"), eq(17), eq(17), isNull(), isNull(),
                eq("fixture"), eq("model"), eq(id));
        order.verify(db).update(contains("UPDATE ai_operations SET status='completed'"), eq(resultId), eq(id));
    }

    @Test void githubSettlementDoesNotWriteAiMetadata() {
        var resultId = UUID.randomUUID();
        settle("processed", null, 0, 1, 1);
        assertThat(store.succeed(claim(1, true), new Result(() -> resultId, null, null), usage)).isTrue();
        verify(db).update(contains("UPDATE github_jobs SET status='completed'"), eq(resultId), eq(id));
        verify(db, never()).update(contains("input_tokens=coalesce"), any(Object[].class));
    }

    @ParameterizedTest
    @CsvSource({"2,true,retry,pending,PROVIDER_UNAVAILABLE,8", "3,true,failed,failed,RETRY_EXHAUSTED,0",
            "2,false,failed,failed,PROVIDER_UNAVAILABLE,0"})
    void retryBudgetAndLastProviderFailureAreBothPreserved(long generation, boolean transientFailure, String outcome,
                                                          String state, String code, int scheduledDelay) {
        settle(state, code, scheduledDelay, generation, 1);
        assertThat(store.failure(claim(generation, false), "PROVIDER_UNAVAILABLE", transientFailure, 3, 8, usage))
                .isEqualTo(outcome);
        verify(db).update(contains("UPDATE job_attempts"), eq(outcome.equals("retry") ? "retryable_failure" : "terminal_failure"),
                eq("PROVIDER_UNAVAILABLE"), eq(event), eq(generation));
        if (outcome.equals("retry")) {
            verify(db).update(contains("SET stage='retry_wait'"), eq(id));
        } else {
            verify(db).update(contains("UPDATE ai_operations SET status='failed'"), eq(code), eq(code), eq(transientFailure),
                    any(UUID.class), eq(id));
        }
    }

    @Test void claimClosesExpiredAttemptBeforeIssuingNextGeneration() throws Exception {
        var row = outbox(2, false, false);
        when(db.query(contains("FOR UPDATE OF e SKIP LOCKED"), any(RowMapper.class))).thenAnswer(call ->
                List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)));
        assertThat(store.claim(Set.of(Kind.context_indexing, Kind.task_decomposition), worker, 120))
                .contains(claim(3, false));

        var order = inOrder(db);
        order.verify(db).update(contains("UPDATE job_attempts"), eq("lease_expired"), eq("LEASE_EXPIRED"), eq(event), eq(2L));
        order.verify(db).update(contains("claim_generation=claim_generation+1"), eq(worker), eq(120), eq(event));
        order.verify(db).update(contains("INSERT INTO job_attempts"), eq(event), eq(3L), eq(worker));
        order.verify(db).update(contains("UPDATE ai_operations SET status='running'"), eq(id));
    }

    @Test void exhaustedGithubClaimNeverStartsAnotherAttempt() throws Exception {
        var row = outbox(4, true, true);
        when(db.query(contains("FOR UPDATE OF e SKIP LOCKED"), any(RowMapper.class))).thenAnswer(call ->
                List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)));
        assertThat(store.claim(Set.of(Kind.github_publication), worker, 120)).contains(
                new OperationStore.Claim(event, id, project, worker, 4, true, true));
        verify(db).update(contains("UPDATE github_jobs SET status='failed'"), eq("RETRY_EXHAUSTED"), eq(true),
                any(UUID.class), eq(id));
        verify(db, never()).update(contains("INSERT INTO job_attempts"), any(Object[].class));
    }

    @ParameterizedTest
    @CsvSource({"false,pending,LEASE_EXPIRED,32", "true,failed,RETRY_EXHAUSTED,0"})
    void recoveryCapsBackoffAndOnlyFailsWhenExhausted(boolean exhausted, String state, String code, int delay) throws Exception {
        var row = outbox(8, exhausted, true);
        when(db.query(contains("ORDER BY lease_until,id LIMIT 1 FOR UPDATE SKIP LOCKED"), any(RowMapper.class)))
                .thenAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)));
        assertThat(store.recoverExpired()).isTrue();
        verify(db).update(contains("next_attempt_at=clock_timestamp()+?"), eq(state), eq(code), eq(delay), eq(event));
        if (exhausted) {
            verify(db).update(contains("UPDATE github_jobs SET status='failed'"), eq("RETRY_EXHAUSTED"),
                    eq(true), any(UUID.class), eq(id));
        } else {
            verify(db).update(contains("UPDATE github_jobs SET stage='retry_wait'"), eq(id));
        }
    }

    private ResultSet outbox(long generation, boolean exhausted, boolean github) throws Exception {
        var row = mock(ResultSet.class);
        when(row.getObject("id", UUID.class)).thenReturn(event);
        when(row.getObject("job_id", UUID.class)).thenReturn(id);
        when(row.getObject("project_id", UUID.class)).thenReturn(project);
        when(row.getLong("claim_generation")).thenReturn(generation);
        when(row.getBoolean("exhausted")).thenReturn(exhausted);
        when(row.getBoolean("github")).thenReturn(github);
        return row;
    }

    private OperationStore.Claim claim(long generation, boolean github) {
        return new OperationStore.Claim(event, id, project, worker, generation, false, github);
    }

    private void settle(String state, String code, int delay, long generation, int count) {
        when(db.update(contains("lease_until>clock_timestamp()"), eq(state), eq(code),
                eq(state), eq(delay), eq(event), eq(worker), eq(generation))).thenReturn(count);
    }
}

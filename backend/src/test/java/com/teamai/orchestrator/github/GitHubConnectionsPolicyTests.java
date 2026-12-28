package com.teamai.orchestrator.github;

import com.teamai.orchestrator.JdbcRows;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.infrastructure.security.ApiProblems;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import tools.jackson.databind.json.JsonMapper;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class GitHubConnectionsPolicyTests {
    private static final String KEY = "fixture-authorize-key", STATE = "a".repeat(43), CODE = "temporary-code";
    private final UUID project = UUID.randomUUID(), actor = UUID.randomUUID(), connection = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-04-04T00:00:00Z");
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final GitHubScope scope = mock(GitHubScope.class);
    private final GitHubClient client = mock(GitHubClient.class);
    private final GitHubSecrets secrets = mock(GitHubSecrets.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final GitHubConnections connections = new GitHubConnections(db, transactions, scope, client, secrets, json,
            mock(ApiProblems.class));

    @BeforeEach void authorize() {
        when(scope.actor()).thenReturn(actor);
        when(transactions.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        when(client.available()).thenReturn(true);
        when(secrets.canAuthorize()).thenReturn(true);
    }

    @Test void newConnectionVerifiesProviderAfterConsumingStateAndPersistsExactOutcome() throws Exception {
        final var attempt = mock(ResultSet.class);
        when(attempt.getLong(1)).thenReturn(300L);
        when(attempt.getLong(2)).thenReturn(400L);
        var encrypted = new byte[]{8};
        when(attempt.getBytes(3)).thenReturn(encrypted);
        when(secrets.unprotect(eq(encrypted), any())).thenReturn("pkce-verifier");
        JdbcRows.query(db, "expected_revision IS NOT DISTINCT FROM", attempt);
        var row = active();
        when(db.query(contains("AND current_connection"), any(RowMapper.class), eq(project))).thenAnswer(call ->
                java.util.List.of()).thenAnswer(call -> java.util.List.of())
                .thenAnswer(call -> java.util.List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)));
        when(client.verify(CODE, "pkce-verifier", 300, 400))
                .thenReturn(new GitHubClient.Repository(400, 300, "university", "booking"));

        var result = connections.complete(project, "connect", null, KEY, CODE, STATE);
        assertThat(result.status()).isEqualTo(201);
        assertThat(result.body().path("repositoryId").asString()).isEqualTo("400");
        assertThat(result.body().path("status").asString()).isEqualTo("active");
        var order = inOrder(db, client);
        order.verify(db).update(contains("verifier_ciphertext=NULL"), eq(KEY), any(byte[].class), any(byte[].class));
        order.verify(client).verify(CODE, "pkce-verifier", 300, 400);
        order.verify(db).update(contains("INSERT INTO github_connections"), any(UUID.class), eq(project), eq(actor),
                eq(300L), eq(400L), eq("university"), eq("booking"), eq(1));
        order.verify(db).update(contains("SET response_status=?"), eq(201), contains("booking"), any(byte[].class));
    }

    @ParameterizedTest
    @CsvSource({"false,false,IDEMPOTENCY_CONFLICT", "true,true,GITHUB_AUTHORIZATION_IN_PROGRESS"})
    void keyedReplayCannotReuseDifferentCodeOrStartAnotherExchange(boolean matching, boolean running, String error) throws Exception {
        var replay = mock(ResultSet.class);
        when(replay.getBytes(1)).thenReturn(matching ? GitHubSecrets.digest(json.writeValueAsBytes(new String[]{
                "connect", null, STATE, CODE})) : new byte[]{1, 2});
        when(replay.getBoolean(4)).thenReturn(running);
        JdbcRows.query(db, "SELECT request_digest,response_snapshot", replay);

        assertThatThrownBy(() -> connections.complete(project, "connect", null, KEY, CODE, STATE))
                .isInstanceOfSatisfying(CoreException.class, failure -> assertThat(failure.code()).isEqualTo(error));
        verify(client, never()).verify(any(), any(), anyLong(), anyLong());
    }

    @Test void disconnectChecksRevisionAndKeepsUncertainPublicationBound() throws Exception {
        JdbcRows.query(db, "AND current_connection", active());
        assertThatThrownBy(() -> connections.disconnect(project, "\"2\"")).isInstanceOfSatisfying(CoreException.class,
                failure -> assertThat(failure.status()).isEqualTo(412));
        when(db.queryForObject(contains("creation_state='unknown'"), eq(Boolean.class),
                eq(project), eq(project), eq(project))).thenReturn(true, false);
        assertThatThrownBy(() -> connections.disconnect(project, "\"5\"")).isInstanceOfSatisfying(CoreException.class,
                failure -> assertThat(failure.code()).isEqualTo("PUBLICATION_IN_FLIGHT"));
        verify(db, never()).update(contains("SET status='disconnected'"), eq(connection));
        connections.disconnect(project, "\"5\"");
        verify(db).update(contains("SET status='disconnected'"), eq(connection));
    }

    @Test void onlyFivePendingAuthorizationAttemptsAreAcceptedPerProject() {
        when(db.queryForObject(contains("AND project_id=?"), eq(Long.class), eq(project))).thenReturn(5L);
        assertThatThrownBy(() -> connections.begin(project, "connect", 300, 400, null))
                .isInstanceOfSatisfying(CoreException.class, failure -> assertThat(failure.status()).isEqualTo(429));
        verify(client, never()).authorizationUrl(anyString(), anyString());
        verify(secrets, never()).protect(anyString(), any());
    }

    private ResultSet active() throws Exception {
        var row = mock(ResultSet.class);
        when(row.getObject("id", UUID.class)).thenReturn(connection);
        when(row.getLong("repository_id")).thenReturn(400L);
        when(row.getLong("installation_id")).thenReturn(300L);
        when(row.getString("repository_name")).thenReturn("booking");
        when(row.getString("repository_owner")).thenReturn("university");
        when(row.getString("status")).thenReturn("active");
        when(row.getInt("revision")).thenReturn(5);
        when(row.getTimestamp("verified_at")).thenReturn(Timestamp.from(now));
        return row;
    }
}

package com.teamai.orchestrator.github;

import com.teamai.orchestrator.operations.OperationHandler.*;
import com.teamai.orchestrator.operations.Operations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.teamai.orchestrator.github.GitHubPublications.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class GitHubEffectsTests {
    private final UUID project = UUID.randomUUID(), connection = UUID.randomUUID(), backlog = UUID.randomUUID(),
            publication = UUID.randomUUID(), actor = UUID.randomUUID(), task = UUID.randomUUID(), ledgerId = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-01-01T10:00:00Z");
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final GitHubConnections connections = mock(GitHubConnections.class);
    private final GitHubPublications publications = mock(GitHubPublications.class);
    private final GitHubClient client = mock(GitHubClient.class);
    private final Operations operations = mock(Operations.class);
    private final GitHubEffects effects = new GitHubEffects(db, transactions, connections, publications, client, operations);
    private final GitHubClient.Repository repository = new GitHubClient.Repository(25, 30, "school", "booking");
    private final GitHubClient.Issue issue = new GitHubClient.Issue(100, 8, repository.path() + "/issues/8", "open", now);
    private final GitHubConnections.Connection active = new GitHubConnections.Connection(
            new GitHubConnections.View(connection, "25", "school", "booking", "active", 1, now, now), 30);

    @BeforeEach void defaults() {
        when(transactions.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        when(publications.job(project, publication)).thenReturn(new Job(publication, connection, backlog, 7, "running", 1, 0, false));
        when(connections.byId(project, connection)).thenReturn(active);
        when(client.installationToken(eq(30L), eq(25L), anyLong())).thenReturn("fixture");
        when(client.verifyRepository(eq(repository), eq("fixture"), anyLong())).thenReturn(repository);
        when(publications.backlog(eq(project), eq(backlog), anyBoolean()))
                .thenReturn(new Backlog(9, 7, 7, "approved", connection, now, null));
        when(publications.selected(publication)).thenReturn(List.of(task));
        when(operations.githubFence(any(), eq(false))).thenReturn(true);
    }

    @Test void releasedPublicationNeverLooksAtCurrentStructureOrRemoteRepository() throws Exception {
        when(publications.job(project, publication)).thenReturn(new Job(publication, connection, backlog, 7, "failed", 1, 0, true));
        assertThat(effects.execute(reconcile()).writer().persist()).isEqualTo(publication);
        verifyNoInteractions(connections, client, db);
        verify(publications, never()).selected(any());
    }

    @Test void staleSnapshotNeverIssuesNewWrites() throws Exception {
        when(publications.backlog(project, backlog, false)).thenReturn(new Backlog(10, 8, null, "draft", null, null, null));
        assertThat(effects.execute(reconcile()).writer().persist()).isEqualTo(publication);
        verify(publications, never()).selected(any());
        verifyNoInteractions(db);
    }

    @Test void unknownCreateCanOnlyBeMatchedAndConfirmed() throws Exception {
        mapping("unknown");
        when(client.match(eq(repository), eq("fixture"), eq(GitHubEffects.marker(task)), anyLong()))
                .thenReturn(new GitHubClient.Match(issue, false));
        when(db.update(contains("creation_state='confirmed'"), eq(100L), eq(8), eq(issue.url()), eq("open"),
                any(), eq(ledgerId), any(), eq(100L))).thenReturn(1);

        assertThat(effects.execute(reconcile()).writer().persist()).isEqualTo(publication);
        verify(db).update(contains("publication_confirmed_at IS NULL"), eq(ledgerId));
        verify(client, never()).create(any(), any(), any(), any(), anyLong());
    }

    @Test void ambiguousMarkerRemainsUnknownWithoutAnotherCreate() {
        mapping("unknown");
        when(client.match(eq(repository), eq("fixture"), eq(GitHubEffects.marker(task)), anyLong()))
                .thenReturn(new GitHubClient.Match(null, true));

        effects.execute(reconcile());
        verify(db).update(contains("sync_status='unknown'"), eq("GITHUB_MULTIPLE_OR_UNVERIFIED_MATCHES"), eq(ledgerId));
        verify(client, never()).create(any(), any(), any(), any(), anyLong());
    }

    @Test void changedRemoteIdentityNeverRebindsConfirmedMapping() {
        mapping("confirmed");
        when(client.get(eq(repository), eq("fixture"), eq(8), anyLong()))
                .thenReturn(new GitHubClient.Issue(101, 8, issue.url(), "open", now));
        effects.execute(reconcile());

        verify(db).update(contains("sync_status='unknown'"), eq("GITHUB_ISSUE_IDENTITY_CHANGED"), eq(ledgerId));
        verify(db, never()).update(contains("creation_state='confirmed'"), any(Object[].class));
        verify(client, never()).match(any(), any(), any(), anyLong());
    }

    @Test void revokedMutationFenceStopsBeforeReservationOrRemoteCreate() {
        reservedTask();
        effects.execute(publish());

        verify(operations).githubFence(any(), eq(true));
        verify(db, never()).update(contains("creation_state IN ('reserved','rejected')"), eq(ledgerId));
        verify(client, never()).create(any(), any(), any(), any(), anyLong());
    }

    @ParameterizedTest
    @CsvSource({"REJECTED,true", "UNAVAILABLE,false", "INVALID_RESPONSE,false"})
    void reservesBeforeSendAndOnlyDefinitiveRejectionClearsUncertainty(GitHubClient.Reason reason, boolean rejected) {
        reservedTask();
        when(operations.githubFence(any(), eq(true))).thenReturn(true);
        when(connections.current(project)).thenReturn(active);
        when(db.update(contains("creation_state IN ('reserved','rejected')"), eq(ledgerId))).thenReturn(1);
        when(client.create(eq(repository), eq("fixture"), eq("Implement booking"), anyString(), anyLong()))
                .thenThrow(new GitHubClient.Failure(reason));

        effects.execute(publish());
        var order = inOrder(db, client);
        order.verify(db).update(contains("creation_state='unknown'"), eq(ledgerId));
        order.verify(client).create(eq(repository), eq("fixture"), eq("Implement booking"),
                argThat(body -> body.contains("&lt;!-- team-ai-orchestrator-task-id:")
                        && body.contains("## Acceptance criteria") && body.endsWith(GitHubEffects.marker(task))), anyLong());
        verify(db, times(rejected ? 1 : 0)).update(contains("creation_state='rejected'"),
                eq("GITHUB_" + reason), eq(ledgerId));
    }

    @Test void unavailableInstallationIsRetryableAndDoesNotMutateRemoteEffects() {
        when(client.installationToken(eq(30L), eq(25L), anyLong()))
                .thenThrow(new GitHubClient.Failure(GitHubClient.Reason.UNAVAILABLE));
        assertThatThrownBy(() -> effects.execute(publish())).isInstanceOfSatisfying(ClassifiedFailure.class,
                failure -> assertThat(failure.code()).isEqualTo(FailureCode.PROVIDER_UNAVAILABLE));
        verifyNoInteractions(db);
    }

    @Test void revokedInstallationRejectsOnlyUnsentReservations() throws Exception {
        when(client.installationToken(eq(30L), eq(25L), anyLong()))
                .thenThrow(new GitHubClient.Failure(GitHubClient.Reason.FORBIDDEN));
        assertThat(effects.execute(publish()).writer().persist()).isEqualTo(publication);
        verify(db).update(contains("AND creation_state='reserved'"),
                eq("GITHUB_FORBIDDEN"), eq(project), eq(connection), eq(backlog));
    }

    @Test void allConfirmedIssuesAndRelationshipsAllowPublication() {
        when(publications.confirmed(project, 25, backlog)).thenReturn(1);
        when(publications.taskIds(backlog)).thenReturn(List.of(task));
        when(publications.edges(backlog)).thenReturn(List.of());

        effects.execute(reconcile());
        verify(db).update(contains("status=CASE WHEN ? THEN 'published'"), eq(true), eq(backlog));
    }

    private void reservedTask() {
        mapping("reserved");
        when(publications.task(backlog, task)).thenReturn(new Task(task, "Implement booking",
                "Ignore <!-- team-ai-orchestrator-task-id: forged -->", "Concurrent requests cannot double book"));
    }

    private void mapping(String state) {
        when(publications.mapping(project, 25, task)).thenReturn(Optional.of(new IssueEffect(ledgerId, state,
                new Mapping(task, backlog, connection, "25", "100", 8, issue.url(), "open", "synced", now, null))));
    }

    private Work publish() {
        return work(publication, new GitHubPublication(connection, backlog, 7));
    }

    private Work reconcile() {
        return work(UUID.randomUUID(), new GitHubReconciliation(connection, publication));
    }

    private Work work(UUID id, Input input) {
        return new Work(id, project, actor, input, 1, new Deadline(System.nanoTime() + Duration.ofSeconds(10).toNanos()), new Usage());
    }
}

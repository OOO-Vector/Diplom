package com.teamai.orchestrator.github;

import com.teamai.orchestrator.JdbcRows;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.operations.OperationHandler.GitHubPublication;
import com.teamai.orchestrator.operations.OperationView;
import com.teamai.orchestrator.operations.Operations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.json.JsonMapper;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class GitHubPublicationSnapshotTests {
    private static final String KEY = "fixture-publication-key";
    private final UUID project = UUID.randomUUID(), id = UUID.randomUUID(), connection = UUID.randomUUID(),
            backlog = UUID.randomUUID(), prerequisite = UUID.randomUUID(), task = UUID.randomUUID(), actor = UUID.randomUUID();
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final GitHubConnections connections = mock(GitHubConnections.class);
    private final GitHubScope scope = mock(GitHubScope.class);
    private final Operations operations = mock(Operations.class);
    private final GitHubPublications publications = new GitHubPublications(db, scope, connections, operations, JsonMapper.builder().build());
    private final GitHubConnections.Connection active = new GitHubConnections.Connection(new GitHubConnections.View(connection,
            "123", "campus", "reserve", "active", 1, Instant.EPOCH, Instant.EPOCH), 12);

    @BeforeEach void authorize() {
        when(scope.actor()).thenReturn(actor);
        when(connections.current(project)).thenReturn(active);
        when(connections.byId(project, connection)).thenReturn(active);
    }

    @Test void releasedPublicationUsesStoredCountsIdentitiesAndErrorsAfterNewRevision() throws Exception {
        JdbcRows.query(db, "operation_type='github_publication'", job(true, "failed"));
        JdbcRows.query(db, "FROM backlogs WHERE project_id=? AND id=?", backlog(9, null, "draft"));
        JdbcRows.query(db, "SELECT task_id FROM github_publication_items", indexedId(task));
        JdbcRows.query(db, "SELECT * FROM github_relationship_effects", link("synced"));
        when(db.queryForObject(contains("SELECT error_code"), eq(String.class), eq(id), eq(task))).thenReturn("GITHUB_NOT_SENT");

        var history = publications.read(project, id);
        assertThat(history.structureRevision()).isEqualTo(4);
        assertThat(history.status()).isEqualTo("failed");
        assertThat(history.backlogPublicationState()).isEqualTo("none");
        assertThat(history.publishableTaskCount()).isEqualTo(5);
        assertThat(history.requiredRelationshipCount()).isEqualTo(3);
        assertThat(history.confirmedTaskCount()).isZero();
        assertThat(history.issues()).singleElement().satisfies(item -> {
            assertThat(item.taskId()).isEqualTo(task);
            assertThat(item.issueId()).isNull();
            assertThat(item.error().code()).isEqualTo("GITHUB_NOT_SENT");
        });
        assertThat(history.relationships()).singleElement().satisfies(edge -> {
            assertThat(edge.fromTaskId()).isEqualTo(prerequisite);
            assertThat(edge.syncState()).isEqualTo("failed");
        });
        verify(db, never()).query(contains("FROM tasks WHERE backlog_id=?"), any(RowMapper.class), any(Object[].class));
        verify(db, never()).query(contains("c.repository_id=? AND i.task_id=?"), any(RowMapper.class), any(Object[].class));
    }

    @Test void uncertainMappingPreservesPendingBacklogAndNeedsReconciliation() throws Exception {
        JdbcRows.query(db, "operation_type='github_publication'", job(false, "completed"));
        JdbcRows.query(db, "FROM backlogs WHERE project_id=? AND id=?", backlog(4, connection, "approved"));
        JdbcRows.query(db, "SELECT task_id FROM github_publication_items", indexedId(task));
        var row = mock(ResultSet.class);
        when(row.getObject("task_id", UUID.class)).thenReturn(task);
        when(row.getString("creation_state")).thenReturn("unknown");
        when(row.getString("sync_status")).thenReturn("unknown");
        when(row.getString("last_error")).thenReturn("GITHUB_CREATION_UNKNOWN");
        JdbcRows.query(db, "c.repository_id=? AND i.task_id=?", row);
        when(db.queryForObject(contains("count(DISTINCT i.task_id)"), eq(Integer.class), eq(project), eq(123L), eq(backlog)))
                .thenReturn(0);
        when(db.queryForObject(contains("AND sync_status='synced'"), eq(Integer.class), eq(connection), eq(backlog), eq(4)))
                .thenReturn(0);

        var history = publications.read(project, id);
        assertThat(history.status()).isEqualTo("needs_reconciliation");
        assertThat(history.backlogPublicationState()).isEqualTo("pending");
        assertThat(history.issues()).singleElement().satisfies(item -> assertThat(item.error().code()).isEqualTo("GITHUB_CREATION_UNKNOWN"));
    }

    @Test void publicationSnapshotsEntireGraphAndOnlyCreatesSelectedReservations() throws Exception {
        approval();
        var accepted = mock(OperationView.class);
        when(accepted.id()).thenReturn(id);
        when(operations.submitGitHub(eq(project), eq(new GitHubPublication(connection, backlog, 4)), eq(backlog),
                eq(KEY), any(byte[].class))).thenReturn(accepted);

        assertThat(publications.publish(project, backlog, List.of(task, prerequisite), "\"7\"", KEY)).isSameAs(accepted);
        verify(db).update(contains("publishable_task_count=?"), eq(2), eq(1), eq(id));
        verify(db).update(contains("publication_frozen_at=clock_timestamp()"), eq(connection), eq(backlog), eq(7));
        verify(db).update(contains("INSERT INTO github_publication_items"), eq(project), eq(id), eq(task));
        verify(db).update(contains("INSERT INTO github_issues"), any(UUID.class), eq(project), eq(connection), eq(backlog), eq(task));
        verify(db).update(contains("INSERT INTO github_relationship_effects"), eq(project), eq(connection), eq(backlog),
                eq(4), eq("blocked_by"), eq(prerequisite), eq(task));
    }

    @Test void selectedTaskRequiresUnselectedRelationshipTargetToBeConfirmed() throws Exception {
        approval();
        assertThatThrownBy(() -> publications.publish(project, backlog, List.of(task), "\"7\"", KEY))
                .isInstanceOfSatisfying(CoreException.class, failure -> assertThat(failure.code()).isEqualTo("RELATIONSHIP_TARGET_MISSING"));
        verify(operations, never()).submitGitHub(any(), any(), any(), anyString(), any());
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    private void approval() throws Exception {
        JdbcRows.query(db, "FROM backlogs WHERE project_id=? AND id=?", backlog(4, null, "approved"));
        JdbcRows.query(db, "SELECT id FROM tasks WHERE backlog_id=?", indexedId(task), indexedId(prerequisite));
        var edge = mock(ResultSet.class);
        when(edge.getString(1)).thenReturn("blocked_by");
        when(edge.getObject(2, UUID.class)).thenReturn(prerequisite);
        when(edge.getObject(3, UUID.class)).thenReturn(task);
        JdbcRows.query(db, "UNION ALL SELECT 'blocked_by'", edge);
    }

    private ResultSet job(boolean released, String status) throws Exception {
        var row = indexedId(id);
        when(row.getObject(2, UUID.class)).thenReturn(connection);
        when(row.getObject(3, UUID.class)).thenReturn(backlog);
        when(row.getInt(4)).thenReturn(4);
        when(row.getString(5)).thenReturn(status);
        when(row.getInt(6)).thenReturn(5);
        when(row.getInt(7)).thenReturn(3);
        when(row.getBoolean(8)).thenReturn(released);
        return row;
    }

    private ResultSet backlog(int structure, UUID frozenConnection, String status) throws Exception {
        var row = mock(ResultSet.class);
        when(row.getInt(1)).thenReturn(7);
        when(row.getInt(2)).thenReturn(structure);
        when(row.getObject(3, Integer.class)).thenReturn(status.equals("approved") ? structure : null);
        when(row.getString(4)).thenReturn(status);
        when(row.getObject(5, UUID.class)).thenReturn(frozenConnection);
        when(row.getTimestamp("publication_frozen_at")).thenReturn(frozenConnection == null ? null : Timestamp.from(Instant.EPOCH));
        return row;
    }

    private ResultSet link(String state) throws Exception {
        var row = mock(ResultSet.class);
        when(row.getString("kind")).thenReturn("blocked_by");
        when(row.getObject("from_task_id", UUID.class)).thenReturn(prerequisite);
        when(row.getObject("to_task_id", UUID.class)).thenReturn(task);
        when(row.getString("sync_status")).thenReturn(state);
        return row;
    }

    private ResultSet indexedId(UUID value) throws Exception {
        var row = mock(ResultSet.class);
        when(row.getObject(1, UUID.class)).thenReturn(value);
        return row;
    }
}

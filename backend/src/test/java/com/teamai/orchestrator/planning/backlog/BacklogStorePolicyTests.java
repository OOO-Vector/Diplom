package com.teamai.orchestrator.planning.backlog;

import com.teamai.orchestrator.JdbcRows;
import com.teamai.orchestrator.core.application.CoreException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.teamai.orchestrator.planning.backlog.BacklogGraph.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.Mockito.*;

class BacklogStorePolicyTests {
    private final UUID project = UUID.randomUUID(), spec = UUID.randomUUID(), id = UUID.randomUUID(),
            operation = UUID.randomUUID(), actor = UUID.randomUUID(), main = UUID.randomUUID(), followup = UUID.randomUUID();
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final BacklogStore store = new BacklogStore(db, json);
    private final String srs = "FR-BOOK-001";

    @Test void generatedGraphKeepsOriginalBaselineDependenciesAndOutOfOrderParentIdentity() throws Exception {
        var root = new Task(main, new Structure("task", "Main", "Exclusive reservation", "Blocking is enforced", null, 2, 1, List.of(srs)), "draft");
        var child = new Task(followup, new Structure("task", "Child", "Notify user", "Delivery is logged", main, 2, 0, List.of(srs)), "draft");
        var graph = new BacklogGraph(List.of(child, root), List.of(new Edge(main, followup)));

        var created = store.install(project, spec, operation, graph);
        var order = inOrder(db);
        order.verify(db).update(contains("INSERT INTO backlogs"), eq(created), eq(project), eq(spec), eq(operation), eq(spec));
        order.verify(db).execute("SET CONSTRAINTS fk_task_parent_same_backlog DEFERRED");
        order.verify(db).update(contains("INSERT INTO tasks"), eq(followup), eq(created), eq("task"), eq("Child"), eq("Notify user"),
                eq("Delivery is logged"), eq(main), eq(2), eq(0), aryEq(new String[]{srs}), eq("draft"));
        order.verify(db).update(contains("INSERT INTO task_dependencies"), eq(created), eq(main), eq(followup));
        var taskJson = org.mockito.ArgumentCaptor.forClass(String.class);
        var edgeJson = org.mockito.ArgumentCaptor.forClass(String.class);
        order.verify(db).update(contains("INSERT INTO backlog_generated_baselines"), eq(created), eq(project), taskJson.capture(), edgeJson.capture());

        var stored = mock(ResultSet.class);
        when(stored.getString("tasks")).thenReturn(taskJson.getValue());
        when(stored.getString("dependencies")).thenReturn(edgeJson.getValue());
        JdbcRows.query(db, "FROM backlog_generated_baselines", stored);
        assertThat(store.baseline(project, created).orElseThrow().correctionsAgainst(graph)).isZero();
    }

    @ParameterizedTest
    @CsvSource({"published,false,false,complete", "approved,true,true,partial", "approved,false,true,pending", "draft,false,false,none"})
    void summarizesFrozenAndPublishedBacklogsUsingPersistedState(String state, boolean confirmed, boolean frozen, String expected) throws Exception {
        var row = mock(ResultSet.class);
        when(row.getString("status")).thenReturn(state);
        when(row.getObject("id", UUID.class)).thenReturn(id);
        when(row.getTimestamp("publication_confirmed_at")).thenReturn(confirmed ? Timestamp.from(Instant.EPOCH) : null);
        when(row.getTimestamp("publication_frozen_at")).thenReturn(frozen ? Timestamp.from(Instant.EPOCH) : null);
        JdbcRows.query(db, "FROM backlogs WHERE project_id=? AND id=?", row);

        assertThat(store.get(project, id, true).publicationState()).isEqualTo(expected);
        verify(db).query(endsWith(" FOR UPDATE"), any(org.springframework.jdbc.core.RowMapper.class), eq(project), eq(id));
    }

    @Test void staleStructureAndWorkflowAreRejectedWithoutHistoryWrites() {
        var current = current();
        assertThatThrownBy(() -> store.structuralRevision(current)).isInstanceOfSatisfying(CoreException.class,
                failure -> assertThat(failure.status()).isEqualTo(412));
        assertThatThrownBy(() -> store.workflowRevision(current)).isInstanceOfSatisfying(CoreException.class,
                failure -> assertThat(failure.status()).isEqualTo(412));
        verify(db, never()).update(contains("INSERT INTO backlog_task_status_history"), any(Object[].class));
    }

    @Test void reviewWritesActorAndStructureAndTransitionPreservesOldState() {
        var current = current();
        when(db.update(contains("approved_structure_revision=structure_revision"), eq(actor), eq(id), eq(11))).thenReturn(1);
        store.reviewRevision(current, actor, true);
        store.recordReview(project, current, actor, "modified", "Added concurrent booking coverage", 2);
        store.transition(project, current, actor, new Task(main, null, "in_review"), "done");
        verify(db).update(contains("INSERT INTO backlog_review_history"), eq(project), eq(id), eq(actor), eq(11), eq(4),
                eq("modified"), eq("Added concurrent booking coverage"), eq(2), eq(Timestamp.from(Instant.EPOCH)));
        verify(db).update(contains("INSERT INTO backlog_task_status_history"), eq(project), eq(id), eq(main), eq(actor), eq(11),
                eq(4), eq("in_review"), eq("done"));
    }

    private BacklogStore.Summary current() {
        return new BacklogStore.Summary(id, spec, 1, 11, 4, 4, Instant.EPOCH, actor, Instant.EPOCH, operation, "approved", "none");
    }
}

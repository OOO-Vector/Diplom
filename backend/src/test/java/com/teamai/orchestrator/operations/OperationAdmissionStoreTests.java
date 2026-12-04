package com.teamai.orchestrator.operations;

import com.teamai.orchestrator.JdbcRows;
import com.teamai.orchestrator.operations.OperationHandler.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class OperationAdmissionStoreTests {
    private static final UUID TARGET = UUID.randomUUID(), AUXILIARY = UUID.randomUUID();
    private final UUID project = UUID.randomUUID(), actor = UUID.randomUUID(), operation = UUID.randomUUID();
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final OperationTelemetry telemetry = mock(OperationTelemetry.class);
    private final OperationStore store = new OperationStore(db, telemetry, new SimpleMeterRegistry());

    @ParameterizedTest
    @MethodSource("aiInputs")
    void queuedAiInputUsesOnlyItsOwnTargetAndSharesOutboxIdentity(Input input) {
        UUID spec = input instanceof Decomposition ? TARGET : null;
        UUID question = input instanceof Chat ? TARGET : null;
        UUID decision = input instanceof Conflict ? AUXILIARY : null;
        UUID version = input instanceof Conflict ? TARGET : null;
        UUID source = input instanceof Indexing ? AUXILIARY : null;
        UUID sourceVersion = input instanceof Indexing ? TARGET : null;
        var retry = UUID.randomUUID();
        store.enqueue(operation, project, actor, input, retry, 3);

        var order = inOrder(db, telemetry);
        var event = org.mockito.ArgumentCaptor.forClass(UUID.class);
        order.verify(db).update(contains("INSERT INTO ai_operations"), eq(operation), eq(project), eq(actor),
                eq(input.kind().name()), eq(spec), eq(question), eq(decision), eq(version), eq(source), eq(sourceVersion), eq(retry));
        order.verify(db).update(contains("'ai.operation.ready'"), event.capture(), eq(project), eq(operation),
                event.capture(), eq(operation), eq(3));
        assertThat(event.getAllValues()).containsOnly(event.getValue());
        order.verify(telemetry).submitted(operation, input.kind());

        when(db.queryForObject(contains("coalesce(specification_id,question_message_id,decision_version_id,source_version_id)=?"),
                eq(Boolean.class), eq(project), eq(input.kind().name()), eq(TARGET))).thenReturn(true);
        assertThat(store.alreadyActive(project, input)).isTrue();
    }

    @ParameterizedTest
    @MethodSource("aiInputs")
    void restoredOperationKeepsTypedInputAndRoutesToItsOwnResult(Input input) throws Exception {
        var row = mock(ResultSet.class);
        when(row.getObject("id", UUID.class)).thenReturn(operation);
        when(row.getObject("project_id", UUID.class)).thenReturn(project);
        when(row.getObject("initiated_by", UUID.class)).thenReturn(actor);
        when(row.getString("operation_type")).thenReturn(input.kind().name());
        String targetColumn = switch (input) {
            case Decomposition ignored -> "specification_id";
            case Chat ignored -> "question_message_id";
            case Conflict ignored -> "decision_version_id";
            case Indexing ignored -> "source_version_id";
            default -> throw new AssertionError(input);
        };
        when(row.getObject(targetColumn, UUID.class)).thenReturn(TARGET);
        when(row.getObject("source_id", UUID.class)).thenReturn(AUXILIARY);
        when(row.getObject("decision_id", UUID.class)).thenReturn(AUXILIARY);
        when(row.getObject("session_id", UUID.class)).thenReturn(AUXILIARY);
        when(row.getObject("result_id", UUID.class)).thenReturn(operation);
        JdbcRows.query(db, "SELECT a.*, coalesce", row);

        var restored = store.ai(project, operation).orElseThrow();
        assertThat(restored.input()).isEqualTo(input);
        String result = switch (input) {
            case Decomposition ignored -> "/backlogs/" + operation;
            case Chat ignored -> "/chat-sessions/" + AUXILIARY + "/messages";
            case Conflict ignored -> "/decisions/" + AUXILIARY + "/versions/" + TARGET + "/conflict-checks/" + operation;
            case Indexing ignored -> "/knowledge-sources/" + AUXILIARY + "/versions/" + operation;
            default -> throw new AssertionError(input);
        };
        assertThat(restored.view().result()).isEqualTo("/api/v1/projects/" + project + result);
    }

    @Test void githubReconciliationKeepsPublicationLinkWithoutAllocatingAiQuota() {
        var input = new GitHubReconciliation(AUXILIARY, TARGET);
        store.enqueueGitHub(operation, project, actor, input, 3);
        verify(db).update(contains("INSERT INTO github_jobs"), eq(operation), eq(project), eq(actor),
                eq(input.kind().name()), eq(AUXILIARY), isNull(), isNull(), eq(TARGET));
        verify(db).update(contains("'github.job.ready'"), any(UUID.class), eq(project), eq(operation), any(UUID.class), eq(operation), eq(3));
        verify(db, never()).update(contains("INSERT INTO ai_operations"), any(Object[].class));
        verify(telemetry).submitted(operation, input.kind());
    }

    @Test void projectLockPrecedesMembershipSnapshotAndSystemAdmissionSkipsContendedProjects() throws Exception {
        assertThat(store.authorizedForWork(project, actor)).isFalse();
        verify(db, never()).queryForObject(contains("JOIN project_members"), eq(Boolean.class), eq(project), eq(actor));
        assertThat(store.tryLockSystemIndexAdmission(project)).isFalse();
        verify(db, never()).queryForObject(contains("pg_try_advisory_xact_lock"), eq(Boolean.class), anyLong());

        var row = mock(ResultSet.class);
        when(row.getObject("id", UUID.class)).thenReturn(project);
        JdbcRows.query(db, "FOR SHARE", row);
        JdbcRows.query(db, "FOR UPDATE SKIP LOCKED", row);
        when(db.queryForObject(contains("JOIN project_members"), eq(Boolean.class), eq(project), eq(actor)))
                .thenReturn(false, true);
        when(db.queryForObject(contains("pg_try_advisory_xact_lock"), eq(Boolean.class), anyLong()))
                .thenReturn(true);
        assertThat(store.authorizedForWork(project, actor)).isFalse();
        assertThat(store.authorizedForWork(project, actor)).isTrue();
        assertThat(store.tryLockSystemIndexAdmission(project)).isTrue();
        verify(db, times(3)).query(contains("FOR SHARE"), any(RowMapper.class), eq(project));
        verify(db, times(2)).queryForObject(contains("JOIN project_members"), eq(Boolean.class), eq(project), eq(actor));
    }

    private static Stream<Input> aiInputs() {
        return Stream.of(new Decomposition(TARGET), new Chat(TARGET), new Conflict(AUXILIARY, TARGET), new Indexing(AUXILIARY, TARGET));
    }
}

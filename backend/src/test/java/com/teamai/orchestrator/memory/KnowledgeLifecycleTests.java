package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.JdbcRows;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.operations.OperationHandler.Indexing;
import com.teamai.orchestrator.operations.Operations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ParameterizedPreparedStatementSetter;
import tools.jackson.databind.json.JsonMapper;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.Mockito.*;

class KnowledgeLifecycleTests {
    private static final String KEY = "fixture-knowledge-key";
    private final UUID project = UUID.randomUUID(), actor = UUID.randomUUID(), source = UUID.randomUUID(),
            version = UUID.randomUUID(), operation = UUID.randomUUID();
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final KnowledgeStore store = new KnowledgeStore(db);
    private final Operations operations = mock(Operations.class);
    private final MemoryAccess access = mock(MemoryAccess.class);
    private final IndexKnowledge handler = mock(IndexKnowledge.class);
    private final MemoryCommands commands = new MemoryCommands(db, JsonMapper.builder().build());
    private final Knowledge knowledge = new Knowledge(store, access, commands, operations, handler);
    private final Knowledge.Document document = new Knowledge.Document("Booking policy", "Bookings need approval.");

    @BeforeEach void authorize() {
        when(access.check(project, true)).thenReturn(actor);
    }

    @ParameterizedTest
    @CsvSource({"running,false,processing", "queued,false,pending", "failed,true,failed",
            "completed,false,failed", "completed,true,indexed"})
    void exposesVersionStatusBasedOnOperationAndActiveGeneration(String state, boolean active, String expected) throws Exception {
        var row = source("task");
        var task = UUID.randomUUID();
        when(row.getString("operation_status")).thenReturn(state);
        when(row.getObject("active_generation_id")).thenReturn(active ? operation : null);
        when(row.getObject("operation_id", UUID.class)).thenReturn(operation);
        when(row.getObject("task_id", UUID.class)).thenReturn(task);
        when(row.getObject("task_revision", Integer.class)).thenReturn(7);
        JdbcRows.query(db, "WHERE s.project_id=? AND s.id=?", row);

        var result = knowledge.get(project, source);
        assertThat(result.latestVersion().indexStatus()).isEqualTo(expected);
        assertThat(result.latestVersion().indexOperationId()).isEqualTo(operation);
        assertThat(result.latestVersion().provenance()).containsExactlyInAnyOrderEntriesOf(Map.of("taskId", task, "taskRevision", 7));
        verify(access).check(project, false);
    }

    @Test void newManualVersionSubmitsExactlyThatVersionForIndexing() throws Exception {
        JdbcRows.query(db, "WHERE s.project_id=? AND s.id=?", source("manual"));
        when(handler.available()).thenReturn(true);

        UUID next = knowledge.appendManual(project, source, version, document);
        assertThat(next).isNotEqualTo(version);
        verify(db).update(contains("INSERT INTO knowledge_source_versions"), eq(next), eq(project), eq(source),
                eq(document.title()), eq(document.text()), eq(actor), eq(source));
        verify(operations).submit(eq(project), eq(new Indexing(source, next)), eq(next), eq("auto-" + next),
                aryEq(commands.digest(List.of(source, next))));
    }

    @Test void onlyCurrentManualVersionCanBeAppended() throws Exception {
        JdbcRows.query(db, "WHERE s.project_id=? AND s.id=?", source("manual"));
        assertThatThrownBy(() -> knowledge.appendManual(project, source, UUID.randomUUID(), document))
                .isInstanceOfSatisfying(CoreException.class, failure -> assertThat(failure.status()).isEqualTo(412));
        JdbcRows.query(db, "WHERE s.project_id=? AND s.id=?", source("decision"));
        assertThatThrownBy(() -> knowledge.appendManual(project, source, version, document))
                .isInstanceOfSatisfying(CoreException.class, failure -> assertThat(failure.code()).isEqualTo("INVALID_STATE"));
        verify(db, never()).update(anyString(), any(Object[].class));
        verifyNoInteractions(operations);
    }

    @Test void explicitIndexingVerifiesVersionIdentityBeforeSubmission() throws Exception {
        assertThatThrownBy(() -> knowledge.index(project, source, version, KEY)).isInstanceOfSatisfying(CoreException.class,
                failure -> assertThat(failure.status()).isEqualTo(404));
        verifyNoInteractions(operations);
        JdbcRows.query(db, "WHERE v.project_id=? AND v.source_id=? AND v.id=?", source("manual"));

        knowledge.index(project, source, version, KEY);
        verify(operations).submit(eq(project), eq(new Indexing(source, version)), eq(version), eq(KEY),
                aryEq(commands.digest(List.of(source, version))));
    }

    @Test void activationChecksEligibilityAndOnlySwitchesGenerationAfterWritingChunks() throws Exception {
        var chunk = new KnowledgeStore.Indexed("Exclusive booking", 2, new KnowledgeStore.AiVector("[1.0,0.0]"));
        when(db.queryForObject(contains("SELECT EXISTS"), eq(Boolean.class), eq(project), eq(source), eq(version)))
                .thenReturn(false, true);
        assertThatThrownBy(() -> store.activate(project, source, version, operation, List.of(chunk)))
                .isInstanceOfSatisfying(CoreException.class, failure -> assertThat(failure.code()).isEqualTo("INVALID_STATE"));
        verify(db, never()).update(anyString(), any(Object[].class));
        var statement = mock(PreparedStatement.class);
        when(db.batchUpdate(contains("INSERT INTO knowledge_chunks"), eq(List.of(0)), eq(32),
                any(ParameterizedPreparedStatementSetter.class))).thenAnswer(call -> {
            call.<ParameterizedPreparedStatementSetter<Integer>>getArgument(3).setValues(statement, 0);
            return new int[][]{{1}};
        });

        assertThat(store.activate(project, source, version, operation, List.of(chunk))).isEqualTo(version);
        var order = inOrder(db, statement);
        order.verify(db).update(contains("INSERT INTO knowledge_index_generations"),
                eq(operation), eq(project), eq(source), eq(version), eq(1));
        order.verify(statement).setObject(5, operation);
        order.verify(statement).setInt(6, 0);
        order.verify(statement).setString(7, chunk.text());
        order.verify(statement).setString(9, chunk.vector().literal());
        order.verify(db).update(contains("SET active_generation_id=?"), eq(operation), eq(project), eq(source), eq(version));
    }

    private ResultSet source(String type) throws Exception {
        var row = mock(ResultSet.class);
        when(row.getObject("id", UUID.class)).thenReturn(version);
        when(row.getObject("source_id", UUID.class)).thenReturn(source);
        when(row.getString("source_type")).thenReturn(type);
        when(row.getString("title")).thenReturn(document.title());
        when(row.getString("content")).thenReturn(document.text());
        when(row.getInt("version")).thenReturn(1);
        when(row.getTimestamp("created_at")).thenReturn(Timestamp.from(Instant.EPOCH));
        return row;
    }
}

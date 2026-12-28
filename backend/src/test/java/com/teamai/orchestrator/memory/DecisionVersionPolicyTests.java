package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.JdbcRows;
import com.teamai.orchestrator.core.application.CoreException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.sql.ResultSet;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DecisionVersionPolicyTests {
    private static final String KEY = "fixture-version-command";
    private final UUID project = UUID.randomUUID(), actor = UUID.randomUUID(), decision = UUID.randomUUID(),
            source = UUID.randomUUID(), sourceVersion = UUID.randomUUID(), chunk = UUID.randomUUID();
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final MemoryAccess access = mock(MemoryAccess.class);
    private final MemoryCommands commands = new MemoryCommands(db, json);
    private final KnowledgeStore knowledge = mock(KnowledgeStore.class);
    private final Decisions decisions = new Decisions(db, knowledge, access, commands, json);
    private final Decisions.Reference reference = new Decisions.Reference(source, sourceVersion, chunk);
    private final Decisions.Proposal proposal = new Decisions.Proposal("Capacity", "Campus", "Exclusive reservation",
            "Avoid overlap", null, List.of(reference));

    @Test void appendPinsCitedSourceAndStoresNewVersionWithScopedCommandSnapshot() throws Exception {
        when(access.check(project, true)).thenReturn(actor);
        summary(5);
        var row = mock(ResultSet.class);
        when(row.getObject("decision_id", UUID.class)).thenReturn(decision);
        when(row.getInt("version")).thenReturn(3);
        when(row.getString("version_status")).thenReturn("proposed");
        when(row.getString("references_json")).thenReturn(json.writeValueAsString(List.of(reference)));
        JdbcRows.query(db, "WHERE v.project_id=? AND v.decision_id=? AND v.id=?", row);
        when(db.update(contains("UPDATE architectural_decisions SET title=?"), eq(proposal.title()), eq(project), eq(decision), eq(5)))
                .thenReturn(1);

        var response = decisions.append(project, decision, "\"5\"", KEY, proposal);
        var id = UUID.fromString(response.location().substring(response.location().lastIndexOf('/') + 1));
        assertThat(response.body().path("version").asInt()).isEqualTo(3);
        assertThat(response.body().path("sourceReferences").get(0).path("chunkId").asString()).isEqualTo(chunk.toString());

        var order = inOrder(knowledge, db);
        order.verify(knowledge).stored(project, source, sourceVersion);
        order.verify(knowledge).fragment(project, source, sourceVersion, chunk);
        order.verify(db).update(contains("INSERT INTO decision_versions"), eq(id), eq(project), eq(decision), eq(proposal.title()),
                eq(proposal.context()), eq(proposal.decision()), eq(proposal.rationale()), isNull(), eq(actor), eq(1), eq(decision));
        order.verify(db).update(contains("INSERT INTO adr_proposal_sources"), eq(project), eq(decision), eq(id),
                eq(0), eq(source), eq(sourceVersion), eq(chunk));
        order.verify(db).update(contains("INSERT INTO job_idempotency"), eq(project), eq(actor), eq("create_decision_version"),
                eq("decision"), eq(decision), eq(KEY), any(byte[].class), eq(201), eq(response.location()), eq(id), contains("proposed"));
    }

    @Test void staleRevisionAndLostCompareAndSetProtectVersionHistory() throws Exception {
        when(access.check(project, true)).thenReturn(actor);
        summary(6);
        assertStale();
        verify(db, never()).update(contains("UPDATE architectural_decisions"), any(Object[].class));
        summary(5);
        assertStale();
        verifyNoInteractions(knowledge);
        verify(db, never()).update(contains("INSERT INTO decision_versions"), any(Object[].class));
    }

    @Test void exactReplayReturnsPriorSnapshotAndChangedProposalGetsConflict() throws Exception {
        when(access.check(project, true)).thenReturn(actor);
        var stored = mock(ResultSet.class);
        when(stored.getBytes(1)).thenReturn(commands.digest(List.of(5, proposal)));
        when(stored.getString(2)).thenReturn("{\"version\":2}");
        when(stored.getString(3)).thenReturn("/historical/version");
        JdbcRows.query(db, "SELECT request_digest,response_snapshot,response_location", stored);
        assertThat(decisions.append(project, decision, "\"5\"", KEY, proposal).location()).isEqualTo("/historical/version");
        assertThatThrownBy(() -> decisions.append(project, decision, "\"6\"", KEY, proposal))
                .isInstanceOfSatisfying(CoreException.class, failure -> assertThat(failure.code()).isEqualTo("IDEMPOTENCY_CONFLICT"));
        verifyNoInteractions(knowledge);
    }

    private void assertStale() {
        assertThatThrownBy(() -> decisions.append(project, decision, "\"5\"", KEY, proposal))
                .isInstanceOfSatisfying(CoreException.class, failure -> assertThat(failure.status()).isEqualTo(412));
    }

    private void summary(int revision) throws Exception {
        var row = mock(ResultSet.class);
        when(row.getObject("id", UUID.class)).thenReturn(decision);
        when(row.getInt("revision")).thenReturn(revision);
        JdbcRows.query(db, "FOR UPDATE OF d", row);
    }
}

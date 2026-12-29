package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.JdbcRows;
import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.operations.OperationHandler.Chat;
import com.teamai.orchestrator.operations.OperationView;
import com.teamai.orchestrator.operations.Operations;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.databind.json.JsonMapper;

import java.sql.ResultSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.Mockito.*;

class PrivateChatWorkflowTests {
    private static final String KEY = "fixture-private-chat";
    private final UUID project = UUID.randomUUID(), actor = UUID.randomUUID(), session = UUID.randomUUID(),
            message = UUID.randomUUID(), source = UUID.randomUUID();
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ChatRecords records = new ChatRecords(db);
    private final Operations operations = mock(Operations.class);
    private final MemoryCommands commands = new MemoryCommands(db, JsonMapper.builder().build());
    private final MemoryAccess access = mock(MemoryAccess.class);
    private final PrivateChats chats = new PrivateChats(access, records, operations, commands);
    private final PrivateChats.Question question = new PrivateChats.Question("How do I reserve equipment?", List.of(source));

    @Test void anotherMemberCannotInspectOrSubmitToPrivateSession() {
        when(access.check(project, false)).thenReturn(actor);
        assertThatThrownBy(() -> chats.ask(project, session, KEY, question)).isInstanceOfSatisfying(CoreException.class,
                failure -> assertThat(failure.status()).isEqualTo(404));
        verify(db).query(contains("WHERE project_id=? AND created_by=? AND id=?"), any(RowMapper.class),
                eq(project), eq(actor), eq(session));
        verifyNoInteractions(operations);
    }

    @Test void persistedReplayReturnsOriginalOperationWithoutCreatingQuestion() throws Exception {
        owned();
        var original = mock(OperationView.class);
        when(operations.chatReplay(eq(project), eq(session), eq(KEY), aryEq(commands.digest(question))))
                .thenReturn(Optional.of(original));

        assertThat(chats.ask(project, session, KEY, question)).isSameAs(original);
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @Test void activeAnswerAndUnavailableSourceBothProtectQuestionHistory() throws Exception {
        owned();
        when(db.queryForObject(contains("q.session_id=?"), eq(Boolean.class), eq(project), eq(session))).thenReturn(true, false);
        assertProblem("CHAT_ANSWER_PENDING");
        assertProblem("SOURCE_SCOPE_INVALID");
        verify(db, never()).update(anyString(), any(Object[].class));
        verify(operations, never()).submit(any(), any(), any(), any(), any());
    }

    @Test void requestedSourceVersionIsScopedAndSubmittedQuestionMatchesInsertedIdentity() throws Exception {
        owned();
        when(db.queryForObject(contains("s.project_id=? AND s.id=?"), eq(Boolean.class), eq(project), eq(source))).thenReturn(true);
        var returned = mock(OperationView.class);
        var chatInput = org.mockito.ArgumentCaptor.forClass(Chat.class);
        when(operations.submit(eq(project), chatInput.capture(), eq(session), eq(KEY), aryEq(commands.digest(question))))
                .thenReturn(returned);
        assertThat(chats.ask(project, session, KEY, question)).isSameAs(returned);
        var order = inOrder(db, operations);
        order.verify(db).update(contains("INSERT INTO chat_messages"), eq(chatInput.getValue().questionId()), eq(project),
                eq(session), eq(actor), eq(question.text()), eq("{" + source + "}"));
        order.verify(operations).submit(eq(project), eq(chatInput.getValue()), eq(session), eq(KEY), any(byte[].class));
    }

    @Test void historicalRetryReadsOnlyTurnsBeforeOriginalQuestionAndKeepsCitationOrder() throws Exception {
        var old = new ChatRecords.Question(message, session, 6, "Original question", Set.of(source));
        var prior = mock(ResultSet.class);
        when(prior.getString("sender")).thenReturn("user");
        when(prior.getString("text")).thenReturn("Earlier turn");
        JdbcRows.query(db, "SELECT sender,text FROM turns", prior);
        assertThat(records.history(project, old)).containsExactly(new AiProviders.ConversationTurn("user", "Earlier turn"));
        verify(db).query(contains("sequence<?"), any(RowMapper.class), eq(project), eq(session), eq(6),
                eq(project), eq(session), eq(6));

        var operation = UUID.randomUUID();
        var passage = new ContextEngine.Passage(source, UUID.randomUUID(), UUID.randomUUID(), "Leave enough setup time", 4, .2, "manual");
        var answer = records.answer(project, old, operation, "Allow setup time", "grounded", List.of(passage));
        verify(db).update(contains("reply_to_message_id"), eq(answer), eq(project), eq(session), eq("Allow setup time"),
                eq(message), eq(operation), eq("grounded"));
        verify(db).update(contains("INSERT INTO chat_message_sources"), eq(project), eq(answer), eq(source),
                eq(passage.sourceVersionId()), eq(passage.chunkId()), eq(1));
    }

    private void owned() throws Exception {
        when(access.check(project, false)).thenReturn(actor);
        when(access.check(project, true)).thenReturn(actor);
        var row = mock(ResultSet.class);
        when(row.getObject("id", UUID.class)).thenReturn(session);
        JdbcRows.query(db, "SELECT * FROM chat_sessions WHERE project_id=? AND created_by=? AND id=?", row);
    }

    private void assertProblem(String code) {
        assertThatThrownBy(() -> chats.ask(project, session, KEY, question))
                .isInstanceOfSatisfying(CoreException.class, problem -> assertThat(problem.code()).isEqualTo(code));
    }
}

package com.teamai.orchestrator.memory;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.core.api.PageResponse;
import com.teamai.orchestrator.core.application.ProjectService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.teamai.orchestrator.memory.KnowledgeStore.time;
import static com.teamai.orchestrator.memory.KnowledgeStore.uuid;

@Repository
class ChatRecords {
    private final JdbcTemplate db;
    ChatRecords(JdbcTemplate db) { this.db=db; }

    record Session(UUID id,String title,Instant createdAt,Instant updatedAt) {}
    record Question(UUID id,UUID session,int sequence,String text,Set<UUID> sourceIds) {}
    record Message(UUID id,int sequence,Instant createdAt,String sender,String content,UUID replyToMessageId,UUID operationId,
                   @JsonInclude(JsonInclude.Include.NON_NULL) String answerStatus,List<WorkflowEvidence.Citation> citations) {}

    Session create(UUID project,UUID actor,String title) {
        UUID id=UUID.randomUUID();
        db.update("INSERT INTO chat_sessions(id,project_id,created_by,title) VALUES (?,?,?,?)",id,project,actor,title);
        return session(project,actor,id);
    }

    Session session(UUID project,UUID actor,UUID session) {
        return db.query("SELECT * FROM chat_sessions WHERE project_id=? AND created_by=? AND id=?",
                (r,n)->session(r),project,actor,session).stream().findFirst().orElseThrow(MemoryAccess::missing);
    }

    PageResponse<Session> sessions(UUID project,UUID actor,int page,int size) {
        long offset=ProjectService.page(page,size).getOffset();
        String scope=" WHERE project_id=? AND created_by=?";
        long count=db.queryForObject("SELECT count(*) FROM chat_sessions"+scope,Long.class,project,actor);
        var items=db.query("SELECT * FROM chat_sessions"+scope+" ORDER BY updated_at DESC,id DESC LIMIT ? OFFSET ?",
                (r,n)->session(r),project,actor,size,offset);
        return PageResponse.of(items,page,size,count);
    }

    UUID addQuestion(UUID project,UUID actor,UUID session,String text,List<UUID> sources) {
        UUID id=UUID.randomUUID();
        String array=sources.stream().map(UUID::toString).collect(Collectors.joining(",","{","}"));
        db.update("""
                INSERT INTO chat_messages(id,project_id,session_id,sender,author_id,content,source_ids)
                VALUES (?,?,?,'user',?,?,?::uuid[])
                """,id,project,session,actor,text,array);
        touch(project,session);
        return id;
    }

    Question question(UUID project,UUID actor,UUID question) {
        return db.query("""
                SELECT q.id,q.session_id,q.sequence,q.content,q.source_ids
                FROM chat_messages q JOIN chat_sessions s ON s.id=q.session_id AND s.project_id=q.project_id
                WHERE q.project_id=? AND q.id=? AND s.created_by=? AND q.sender='user' AND q.author_id=? AND q.source_ids IS NOT NULL
                """,(r,n)->new Question(uuid(r,"id"),uuid(r,"session_id"),r.getInt("sequence"),r.getString("content"),
                Arrays.stream((Object[])r.getArray("source_ids").getArray()).map(value->UUID.fromString(value.toString()))
                    .collect(Collectors.toUnmodifiableSet())),project,question,actor,actor).stream().findFirst()
                .orElseThrow(MemoryAccess::missing);
    }

    boolean activeAnswer(UUID project,UUID session) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM ai_operations a JOIN chat_messages q
                    ON q.project_id=a.project_id AND q.id=a.question_message_id
                    WHERE a.project_id=? AND q.session_id=? AND a.operation_type='context_chat'
                      AND a.status IN ('queued','running'))
                """,Boolean.class,project,session));
    }

    boolean alreadyAnswered(UUID project,UUID question) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM chat_messages WHERE project_id=? AND reply_to_message_id=?)
                """,Boolean.class,project,question));
    }

    boolean currentScope(UUID project,Set<UUID> requested) {
        for (UUID source : requested) {
            if (!Boolean.TRUE.equals(db.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM knowledge_sources s JOIN knowledge_source_versions v
                        ON v.project_id=s.project_id AND v.source_id=s.id WHERE s.project_id=? AND s.id=? AND %s)
                    """.formatted(KnowledgeStore.ELIGIBLE),Boolean.class,project,source))) return false;
        }
        return true;
    }

    List<AiProviders.ConversationTurn> history(UUID project,Question question) {
        return db.query("""
                WITH prior AS (
                    SELECT id,sequence,left(content,1000) AS text FROM chat_messages
                    WHERE project_id=? AND session_id=? AND sequence<? AND sender='user'
                    ORDER BY sequence DESC LIMIT 3
                ), turns AS (
                    SELECT 'user' AS sender,prior.text,prior.sequence,0 AS part FROM prior
                    UNION ALL
                    SELECT 'assistant',left(a.content,1000),prior.sequence,1
                    FROM prior JOIN chat_messages a ON a.reply_to_message_id=prior.id
                    WHERE a.project_id=? AND a.session_id=? AND a.sequence<?
                )
                SELECT sender,text FROM turns ORDER BY sequence,part
                """,(r,n)->new AiProviders.ConversationTurn(r.getString("sender"),r.getString("text")),
                project,question.session,question.sequence,project,question.session,question.sequence);
    }

    UUID answer(UUID project,Question question,UUID operation,String text,String status,List<ContextEngine.Passage> citations) {
        UUID answer=UUID.randomUUID();
        db.update("""
                INSERT INTO chat_messages(id,project_id,session_id,sender,content,reply_to_message_id,ai_operation_id,answer_status)
                VALUES (?,?,?,'assistant',?,?,?,?)
                """,answer,project,question.session,text,question.id,operation,status);
        for (int i=0; i<citations.size(); i++) {
            var citation=citations.get(i);
            db.update("""
                    INSERT INTO chat_message_sources(project_id,message_id,source_id,source_version_id,chunk_id,citation_order)
                    VALUES (?,?,?,?,?,?)
                    """,project,answer,citation.sourceId(),citation.sourceVersionId(),citation.chunkId(),i+1);
        }
        touch(project,question.session);
        return answer;
    }

    PageResponse<Message> messages(UUID project,UUID session,int page,int size) {
        long offset=ProjectService.page(page,size).getOffset();
        String scope=" WHERE q.project_id=? AND q.session_id=?";
        long count=db.queryForObject("SELECT count(*) FROM chat_messages q"+scope,Long.class,project,session);
        var messages=db.query("""
                SELECT q.*,coalesce(q.ai_operation_id,(SELECT a.id FROM ai_operations a
                    WHERE a.project_id=q.project_id AND a.question_message_id=q.id AND a.stage IS NOT NULL
                    ORDER BY a.created_at DESC,a.id DESC LIMIT 1)) displayed_operation_id FROM chat_messages q
                """+scope+" ORDER BY sequence LIMIT ? OFFSET ?",(r,n)->new Message(uuid(r,"id"),r.getInt("sequence"),
                time(r,"created_at"),r.getString("sender"),r.getString("content"),uuid(r,"reply_to_message_id"),
                uuid(r,"displayed_operation_id"),r.getString("answer_status"),citations(project,uuid(r,"id"))),
                project,session,size,offset);
        return PageResponse.of(messages,page,size,count);
    }

    private List<WorkflowEvidence.Citation> citations(UUID project,UUID message) {
        return db.query("""
                SELECT r.*,v.title,c.content FROM chat_message_sources r JOIN knowledge_source_versions v
                    ON v.project_id=r.project_id AND v.source_id=r.source_id AND v.id=r.source_version_id
                JOIN knowledge_chunks c ON c.project_id=r.project_id AND c.source_id=r.source_id AND c.source_version_id=v.id AND c.id=r.chunk_id
                WHERE r.project_id=? AND r.message_id=? ORDER BY r.citation_order
                """,(r,n)->WorkflowEvidence.Citation.of(project,uuid(r,"source_id"),uuid(r,"source_version_id"),
                uuid(r,"chunk_id"),r.getString("title"),r.getString("content")),project,message);
    }

    private void touch(UUID project,UUID session) {
        db.update("UPDATE chat_sessions SET updated_at=clock_timestamp() WHERE project_id=? AND id=?",project,session);
    }

    private static Session session(ResultSet row) throws SQLException {
        return new Session(uuid(row,"id"),row.getString("title"),time(row,"created_at"),time(row,"updated_at"));
    }
}

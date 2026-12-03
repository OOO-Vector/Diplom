package com.teamai.orchestrator.schema;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;

import static com.teamai.orchestrator.schema.RefreshSessionSchemaTests.*;
import static org.junit.jupiter.api.Assertions.*;

class ConflictChatSchemaTests {
    private static PostgreSQLContainer database;
    private static final UUID PROJECT=UUID.randomUUID(), DECISION=UUID.randomUUID(), VERSION=UUID.randomUUID();
    private static final UUID CHAT=UUID.randomUUID(), FIRST=UUID.randomUUID(), SECOND=UUID.randomUUID(), CHECK=UUID.randomUUID();
    private static String owner,other,history;

    @BeforeAll static void upgrade() throws Exception {
        database=container();
        database.start();
        migrate(database,20);
        try (var conn=admin(database)) {
            conn.setAutoCommit(false);
            owner=createUser(conn);
            other=createUser(conn);
            sql(conn,"""
                    INSERT INTO projects(id,name,created_by,status,created_at,updated_at)
                    VALUES ('%1$s','Legacy project','%2$s','active',now(),now());
                    INSERT INTO project_members(project_id,user_id,role,joined_at) VALUES ('%1$s','%2$s','owner',now());
                    INSERT INTO chat_sessions(id,project_id,created_by,title) VALUES ('%6$s','%1$s','%2$s','Legacy private');
                    INSERT INTO chat_messages(id,project_id,session_id,sender,author_id,content,created_at)
                    VALUES ('%8$s','%1$s','%6$s','user','%2$s','Later question',TIMESTAMPTZ '2022-01-02'),
                           ('%7$s','%1$s','%6$s','user','%2$s','Earlier question',TIMESTAMPTZ '2022-01-01');
                    INSERT INTO architectural_decisions(id,project_id,decision_key,title,created_by)
                    VALUES ('%3$s','%1$s','ADR-0001','Original','%2$s');
                    INSERT INTO decision_versions(id,decision_id,version,context_text,decision_text,created_by)
                    VALUES ('%4$s','%3$s',1,'Prior context','Prior decision','%2$s');
                    UPDATE decision_versions SET version_status='accepted' WHERE id='%4$s';
                    UPDATE architectural_decisions SET current_approved_version_id='%4$s' WHERE id='%3$s';
                    INSERT INTO conflict_checks(id,project_id,proposed_decision_id,proposed_version_id,result,explanation)
                    VALUES ('%5$s','%1$s','%3$s','%4$s','insufficient_context','Old explanation');
                    """.formatted(PROJECT,owner,DECISION,VERSION,CHECK,CHAT,FIRST,SECOND));
            conn.commit();
            history=checksum(conn);
        }
        migrate(database,null);
        migrate(database,null);
    }

    @AfterAll static void shutdown() { if (database!=null) database.close(); }

    @Test void populatedUpgradeKeepsOldChecksMessagesAndChecksums() throws Exception {
        try (var conn=admin(database)) {
            assertEquals(history,checksum(conn));
            assertEquals("22",scalar(conn,"SELECT count(*) FROM databasechangelog"));
            assertEquals("44",scalar(conn,tableCount()));
            assertEquals("1",scalar(conn,"SELECT generation FROM approved_decision_generations WHERE project_id='"+PROJECT+"'"));
            assertEquals("1",scalar(conn,"SELECT sequence FROM chat_messages WHERE id='"+FIRST+"'"));
            assertEquals("2",scalar(conn,"SELECT sequence FROM chat_messages WHERE id='"+SECOND+"'"));
            assertEquals("Old explanation",scalar(conn,"SELECT explanation FROM conflict_checks WHERE id='"+CHECK+"'"));
            assertEquals("false",scalar(conn,"SELECT managed_conflict_current(c)::text FROM conflict_checks c WHERE id='"+CHECK+"'"));
        }
    }

    @Test void databaseProtectsPrivateSessionScopeAndSingleOutstandingOperation() throws Exception {
        try (var conn=app()) {
            String question="""
                    INSERT INTO chat_messages(id,project_id,session_id,sender,author_id,content,source_ids)
                    VALUES ('%s','%s','%s','user','%s','Question','{}')
                    """;
            rejected(conn,"23514",null,question.formatted(UUID.randomUUID(),PROJECT,CHAT,other));
            UUID a=UUID.randomUUID(),b=UUID.randomUUID();
            sql(conn,question.formatted(a,PROJECT,CHAT,owner));
            sql(conn,question.formatted(b,PROJECT,CHAT,owner));
            assertEquals("3",scalar(conn,"SELECT sequence FROM chat_messages WHERE id='"+a+"'"));
            UUID operation=UUID.randomUUID();
            String enqueue="""
                    INSERT INTO ai_operations(id,project_id,initiated_by,operation_type,stage,question_message_id)
                    VALUES ('%s','%s','%s','context_chat','queued','%s')
                    """;
            rejected(conn,"23503","fk_chat_operation_author",enqueue.formatted(operation,PROJECT,other,a));
            sql(conn,enqueue.formatted(operation,PROJECT,owner,a));
            rejected(conn,"23505","ux_chat_single_outstanding",enqueue.formatted(UUID.randomUUID(),PROJECT,owner,b));
            rejected(conn,"23503","fk_chat_answer_operation","""
                    INSERT INTO chat_messages(id,project_id,session_id,sender,content,answer_status,reply_to_message_id,ai_operation_id)
                    VALUES (gen_random_uuid(),'%s','%s','assistant','No verified evidence','insufficient_context','%s','%s')
                    """.formatted(PROJECT,CHAT,b,operation));
            rejected(conn,"42501",null,"UPDATE chat_messages SET content='amended' WHERE id='"+a+"'");
            conn.rollback();
        }
    }

    @Test void runtimeCannotEditGenerationPhaseOrModelRegistryDirectly() throws Exception {
        try (var conn=app()) {
            rejected(conn,"42501",null,"UPDATE approved_decision_generations SET generation=generation+1");
            rejected(conn,"42501",null,"UPDATE decision_versions SET version_status='accepted' WHERE id='"+VERSION+"'");
            rejected(conn,"42501",null,"UPDATE ml_models SET is_active=false");
            rejected(conn,"42501",null,"DELETE FROM conflict_checks WHERE id='"+CHECK+"'");
            conn.rollback();
        }
    }

    private static Connection app() throws SQLException {
        var conn=DriverManager.getConnection(database.getJdbcUrl(),"team_ai_app",APP_PASSWORD);
        conn.setAutoCommit(false);
        return conn;
    }

    private static String checksum(Connection conn) throws SQLException {
        return scalar(conn,"SELECT string_agg(id||':'||filename||':'||md5sum,chr(10) ORDER BY orderexecuted)"
                +" FROM databasechangelog WHERE orderexecuted<=20");
    }
}

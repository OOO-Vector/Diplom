package com.teamai.orchestrator.schema;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.nio.file.Files;
import java.nio.file.Path;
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
    private static final UUID OLD_PROJECT=UUID.randomUUID(), OLD_DECISION=UUID.randomUUID(), OLD_VERSION=UUID.randomUUID();
    private static final UUID OLD_JOB=UUID.randomUUID(), OLD_CHECK=UUID.randomUUID(), MODEL=UUID.randomUUID(), DATASET=UUID.randomUUID();
    private static String owner,other,history,preRevisionHistory;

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
            history=checksum(conn,20);
        }
        migrate(database,2);
        try (var conn=admin(database)) {
            conn.setAutoCommit(false);
            sql(conn,"""
                    INSERT INTO projects(id,name,created_by,status,created_at,updated_at)
                    VALUES ('%1$s','Pre-revision project','%2$s','active',now(),now());
                    INSERT INTO project_members(project_id,user_id,role,joined_at) VALUES ('%1$s','%2$s','owner',now());
                    INSERT INTO architectural_decisions(id,project_id,decision_key,title,created_by)
                    VALUES ('%3$s','%1$s','ADR-0001','Original proposal','%2$s');
                    INSERT INTO decision_versions(id,decision_id,version,context_text,decision_text,created_by)
                    VALUES ('%4$s','%3$s',1,'Prior context','Prior decision','%2$s');
                    INSERT INTO ml_datasets(id,name,version,origin,content_sha256)
                    VALUES ('%8$s','Original dataset','v1','synthetic',repeat('a',64));
                    INSERT INTO ml_models(id,dataset_id,name,version,model_type,algorithm,artifact_uri,
                        artifact_sha256,training_config,trained_at,is_active)
                    VALUES ('%7$s','%8$s','Original classifier','v1','classifier','mlp','fixture',repeat('b',64),
                        '{"featureSchemaVersion":"pair-6145-v1","embeddingModel":"text-embedding-3-small","embeddingDimensions":1536}',now(),true);
                    INSERT INTO ai_operations(id,project_id,initiated_by,operation_type,status,decision_id,decision_version_id,stage,started_at)
                    VALUES ('%5$s','%1$s','%2$s','conflict_check','running','%3$s','%4$s','running',now());
                    INSERT INTO conflict_checks(id,project_id,proposed_decision_id,proposed_version_id,ai_operation_id,
                        approved_generation,model_id,model_identity,result,explanation_status)
                    SELECT '%6$s','%1$s','%3$s','%4$s','%5$s',0,'%7$s',conflict_model_identity(m),'insufficient_context','not_applicable'
                    FROM ml_models m WHERE m.id='%7$s';
                    UPDATE ai_operations SET status='completed',stage='complete',result_id='%6$s',finished_at=now() WHERE id='%5$s';
                    """.formatted(OLD_PROJECT,owner,OLD_DECISION,OLD_VERSION,OLD_JOB,OLD_CHECK,MODEL,DATASET));
            conn.commit();
            assertEquals("true",scalar(conn,"SELECT managed_conflict_current(c)::text FROM conflict_checks c WHERE id='"+OLD_CHECK+"'"));
            preRevisionHistory=checksum(conn,22);
        }
        migrate(database,null);
        migrate(database,null);
    }

    @AfterAll static void shutdown() { if (database!=null) database.close(); }

    @Test void populatedUpgradeKeepsOldChecksMessagesAndChecksums() throws Exception {
        try (var conn=admin(database)) {
            assertEquals(history,checksum(conn,20));
            assertEquals("25",scalar(conn,"SELECT count(*) FROM databasechangelog"));
            assertEquals("48",scalar(conn,tableCount()));
            assertEquals("1",scalar(conn,"SELECT generation FROM approved_decision_generations WHERE project_id='"+PROJECT+"'"));
            assertEquals("1",scalar(conn,"SELECT sequence FROM chat_messages WHERE id='"+FIRST+"'"));
            assertEquals("2",scalar(conn,"SELECT sequence FROM chat_messages WHERE id='"+SECOND+"'"));
            assertEquals("Old explanation",scalar(conn,"SELECT explanation FROM conflict_checks WHERE id='"+CHECK+"'"));
            assertEquals("false",scalar(conn,"SELECT managed_conflict_current(c)::text FROM conflict_checks c WHERE id='"+CHECK+"'"));
        }
    }

    @Test void migrationRetainsSettledPreRevisionEvidenceWithoutGrantingFreshness() throws Exception {
        try (var conn=app()) {
            assertEquals("false",scalar(conn,"SELECT managed_conflict_current(c)::text FROM conflict_checks c WHERE id='"+OLD_CHECK+"'"));
            assertNull(scalar(conn,"SELECT model_configuration_revision FROM conflict_checks WHERE id='"+OLD_CHECK+"'"));
            assertEquals("b".repeat(64),scalar(conn,"SELECT model_identity->>'artifactSha256' FROM conflict_checks WHERE id='"+OLD_CHECK+"'"));
            assertEquals("STALE_CONFLICT_CHECK",scalar(conn,"""
                    SELECT apply_managed_adr_review('%s','%s','%s','%s',1,gen_random_uuid(),'approve','%s',NULL,NULL,true)
                    """.formatted(OLD_PROJECT,OLD_DECISION,OLD_VERSION,owner,OLD_CHECK)));
            conn.rollback();
        }
        try (var conn=admin(database)) {
            assertEquals(preRevisionHistory,checksum(conn,22));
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

    @Test void exp15RegistrationRequiresVerifiedBundleAndIsIdempotent() throws Exception {
        String bundle="94b0c1ae6b4d3105c496b8911156b5193ba39b367f3e20d85cd84059ce68a16a";
        String script=Files.readString(Path.of("../ml/register-exp15.sql"))
                .lines().filter(line->!line.startsWith("\\set")).collect(java.util.stream.Collectors.joining("\n"));
        try (var conn=admin(database)) {
            assertThrows(SQLException.class,()->sql(conn,script.replace(":'ready_bundle'","'wrong-bundle'")));
            sql(conn,"ROLLBACK");
            String activation=script.replace(":'ready_bundle'","'"+bundle+"'");
            sql(conn,activation);
            sql(conn,activation);
            assertEquals("1",scalar(conn,"SELECT count(*) FROM ml_models WHERE is_active AND version='2cf3734af56d1ce76156'"));
            assertEquals("1",scalar(conn,"SELECT configuration_revision FROM ml_models WHERE version='2cf3734af56d1ce76156'"));
            assertEquals(bundle,scalar(conn,"""
                    SELECT conflict_model_identity(m)->>'bundleSha256' FROM ml_models m WHERE version='2cf3734af56d1ce76156'
                    """));
        }
    }

    private static Connection app() throws SQLException {
        var conn=DriverManager.getConnection(database.getJdbcUrl(),"team_ai_app",APP_PASSWORD);
        conn.setAutoCommit(false);
        return conn;
    }

    private static String checksum(Connection conn,int changes) throws SQLException {
        return scalar(conn,"SELECT string_agg(id||':'||filename||':'||md5sum,chr(10) ORDER BY orderexecuted)"
                +" FROM databasechangelog WHERE orderexecuted<="+changes);
    }
}

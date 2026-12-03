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

class MemorySchemaTests {
    private static PostgreSQLContainer database;
    private static final UUID PROJECT=UUID.randomUUID(), FOREIGN=UUID.randomUUID(), SPEC=UUID.randomUUID();
    private static final UUID DECISION=UUID.randomUUID(), FIRST=UUID.randomUUID(), SECOND=UUID.randomUUID();
    private static final UUID OTHER_DECISION=UUID.randomUUID(), FOREIGN_VERSION=UUID.randomUUID();
    private static final UUID BACKLOG=UUID.randomUUID(), TASK=UUID.randomUUID();
    private static String owner, originalHistory;

    @BeforeAll static void upgrade() throws Exception {
        database=container();
        database.start();
        migrate(database,18);
        try (var conn=admin(database)) {
            conn.setAutoCommit(false);
            owner=createUser(conn);
            for (UUID project : java.util.List.of(PROJECT,FOREIGN)) sql(conn,"""
                    INSERT INTO projects(id,name,created_by,status,created_at,updated_at)
                    VALUES ('%1$s','Project','%2$s','active',now(),now());
                    INSERT INTO project_members(project_id,user_id,role,joined_at) VALUES ('%1$s','%2$s','owner',now())
                    """.formatted(project,owner));
            sql(conn,"""
                    INSERT INTO specifications(id,project_id,uploaded_by,title,content,version)
                    VALUES ('%1$s','%2$s','%3$s','Spec','Stored before upgrade',1);
                    INSERT INTO backlogs(id,project_id,specification_id,version) VALUES ('%4$s','%2$s','%1$s',1);
                    INSERT INTO tasks(id,backlog_id,task_type,title,description,acceptance_criteria)
                    VALUES ('%5$s','%4$s','task','Historical task','Known text','Check');
                    INSERT INTO architectural_decisions(id,project_id,decision_key,title,status,created_by)
                    VALUES ('%6$s','%2$s','ADR-0001','Original decision','accepted','%3$s'),
                           ('%9$s','%11$s','ADR-0001','Foreign decision','proposed','%3$s');
                    INSERT INTO decision_versions(id,decision_id,version,context_text,decision_text,created_by)
                    VALUES ('%7$s','%6$s',1,'Original context','Version one','%3$s'),
                           ('%8$s','%6$s',2,'Second context','Version two','%3$s'),
                           ('%10$s','%9$s',1,'Foreign context','Foreign version','%3$s');
                    """.formatted(SPEC,PROJECT,owner,BACKLOG,TASK,DECISION,FIRST,SECOND,OTHER_DECISION,FOREIGN_VERSION,FOREIGN));
            conn.commit();
            originalHistory=history18(conn);
        }
        migrate(database,null);
        migrate(database,null);
    }

    @AfterAll static void close() { if (database!=null) database.close(); }

    @Test void populatedUpgradePreservesChecksumsAndCapturesOnlyKnownProvenance() throws Exception {
        try (var conn=admin(database)) {
            assertEquals(originalHistory,history18(conn));
            assertEquals("24",scalar(conn,"SELECT count(*) FROM databasechangelog"));
            assertEquals("44",scalar(conn,tableCount()));
            assertNull(scalar(conn,"SELECT current_approved_version_id FROM architectural_decisions WHERE id='"+DECISION+"'"));
            assertNull(scalar(conn,"SELECT reviewed_at FROM decision_versions WHERE id='"+FIRST+"'"));
            assertEquals("0",scalar(conn,"SELECT count(*) FROM adr_version_reviews"));
            assertEquals("Stored before upgrade",scalar(conn,"""
                    SELECT v.content FROM knowledge_source_versions v JOIN knowledge_sources s ON s.id=v.source_id
                    WHERE s.specification_id='%s'
                    """.formatted(SPEC)));
            assertEquals("1",scalar(conn,"""
                    SELECT v.task_revision FROM knowledge_source_versions v JOIN knowledge_sources s ON s.id=v.source_id
                    WHERE s.task_id='%s' AND v.task_snapshot->>'title'='Historical task'
                    """.formatted(TASK)));
        }
    }

    @Test void projectVersionScopeAndAtMostOneAcceptedVersionAreEnforced() throws Exception {
        try (var conn=admin(database)) {
            conn.setAutoCommit(false);
            rejected(conn,"23505","uq_decision_project_key","""
                    INSERT INTO architectural_decisions(id,project_id,decision_key,title,created_by)
                    VALUES (gen_random_uuid(),'%s','ADR-0001','Duplicate key','%s')
                    """.formatted(PROJECT,owner));
            rejected(conn,"23514",null,"UPDATE decision_versions SET decision_text='Replacement' WHERE id='"+FIRST+"'");
            rejected(conn,"23503","fk_adr_version_scope","""
                   INSERT INTO decision_versions(id,project_id,decision_id,version,title,context_text,decision_text,created_by)
                   VALUES (gen_random_uuid(),'%s','%s',3,'Wrong project','Context','Text','%s')
                   """.formatted(FOREIGN,DECISION,owner));
            rejected(conn,"23505","uq_decision_version","""
                   INSERT INTO decision_versions(id,decision_id,version,context_text,decision_text,created_by)
                   VALUES (gen_random_uuid(),'%s',1,'Context','Text','%s')
                   """.formatted(DECISION,owner));
            sql(conn,"UPDATE decision_versions SET version_status='accepted' WHERE id='"+FIRST+"'");
            rejected(conn,"23505","ux_adr_accepted_version","UPDATE decision_versions SET version_status='accepted' WHERE id='"+SECOND+"'");
            sql(conn,"UPDATE architectural_decisions SET current_approved_version_id='"+FIRST+"' WHERE id='"+DECISION+"'");
            sql(conn,"SET CONSTRAINTS ALL IMMEDIATE");
            rejected(conn,"23503","fk_adr_approved_version","UPDATE architectural_decisions SET current_approved_version_id='"
                    +FOREIGN_VERSION+"' WHERE id='"+DECISION+"'");
            rejected(conn,"23514",null,"UPDATE architectural_decisions SET current_approved_version_id=NULL WHERE id='"+DECISION+"'");
            conn.rollback();
        }
    }

    @Test void reviewIsVersionScopedAndApplicationRoleCannotApproveOrMutateHistory() throws Exception {
        try (var conn=app()) {
            rejected(conn,"42501",null,"UPDATE decision_versions SET version_status='accepted' WHERE id='"+FIRST+"'");
            rejected(conn,"42501",null,"UPDATE architectural_decisions SET current_approved_version_id='"+FIRST+"' WHERE id='"+DECISION+"'");
            rejected(conn,"42501",null,"DELETE FROM knowledge_source_versions");
            String source=scalar(conn,"SELECT id FROM knowledge_sources WHERE specification_id='"+SPEC+"'");
            String version=scalar(conn,"SELECT id FROM knowledge_source_versions WHERE source_id='"+source+"'");
            rejected(conn,"23514",null,"""
                    INSERT INTO adr_proposal_sources(project_id,decision_id,decision_version_id,position,source_id,source_version_id)
                    VALUES ('%s','%s','%s',0,'%s','%s')
                    """.formatted(PROJECT,DECISION,FIRST,source,version));
            conn.rollback();
        }
        try (var conn=admin(database)) {
            conn.setAutoCommit(false);
            String insert="""
                    INSERT INTO adr_version_reviews(id,project_id,decision_id,decision_version_id,reviewer_id,outcome)
                    VALUES (gen_random_uuid(),'%s','%s','%s','%s','%s')
                    """;
            rejected(conn,"23503",null,insert.formatted(PROJECT,DECISION,FOREIGN_VERSION,owner,"reject"));
            rejected(conn,"23514",null,insert.formatted(PROJECT,DECISION,FIRST,owner,"approve"));
            sql(conn,insert.formatted(PROJECT,DECISION,FIRST,owner,"reject"));
            conn.rollback();
        }
    }

    @Test void generationMustBeCompleteCompatibleAndNonzeroBeforeActivation() throws Exception {
        try (var conn=app()) {
            String source=scalar(conn,"SELECT id FROM knowledge_sources WHERE specification_id='"+SPEC+"'");
            String version=scalar(conn,"SELECT id FROM knowledge_source_versions WHERE source_id='"+source+"'");
            UUID job=UUID.randomUUID();
            sql(conn,"""
                    INSERT INTO ai_operations(id,project_id,initiated_by,operation_type,stage,source_id,source_version_id)
                    VALUES ('%s','%s','%s','context_indexing','queued','%s','%s')
                    """.formatted(job,PROJECT,owner,source,version));
            String generate="""
                    INSERT INTO knowledge_index_generations(id,project_id,source_id,source_version_id,embedding_model,dimensions,chunk_count)
                    VALUES ('%s','%s','%s','%s','%s',%d,1)
                    """;
            rejected(conn,"23514",null,generate.formatted(job,PROJECT,source,version,"different-model",1536));
            rejected(conn,"23514",null,generate.formatted(job,PROJECT,source,version,"text-embedding-3-small",3));
            sql(conn,generate.formatted(job,PROJECT,source,version,"text-embedding-3-small",1536));
            String activate="UPDATE knowledge_source_versions SET active_generation_id='"+job+"' WHERE id='"+version+"'";
            rejected(conn,"23514",null,activate);
            String chunk="""
                    INSERT INTO knowledge_chunks(id,project_id,source_id,source_version_id,generation_id,chunk_index,
                        content,token_count,embedding,embedding_model)
                    VALUES (gen_random_uuid(),'%s','%s','%s','%s',0,'Original excerpt',2,'%s'::vector,'text-embedding-3-small')
                    """;
            rejected(conn,"23514","ck_managed_chunk",chunk.formatted(PROJECT,source,version,job,"[1,0,0]"));
            rejected(conn,"22000",null,chunk.formatted(PROJECT,source,version,job,"[NaN"+",0".repeat(1535)+"]"));
            rejected(conn,"23514","ck_managed_chunk",chunk.formatted(PROJECT,source,version,job,"[0"+",0".repeat(1535)+"]"));
            sql(conn,chunk.formatted(PROJECT,source,version,job,"[1"+",0".repeat(1535)+"]"));
            sql(conn,activate);
            rejected(conn,"23514",null,chunk.replace(",0,'Original excerpt'",",1,'Unexpected excerpt'")
                    .formatted(PROJECT,source,version,job,"[1"+",0".repeat(1535)+"]"));
            assertEquals(job.toString(),scalar(conn,"SELECT active_generation_id::text FROM knowledge_source_versions WHERE id='"+version+"'"));
            rejected(conn,"42501",null,"UPDATE knowledge_chunks SET content='Changed' WHERE generation_id='"+job+"'");
            conn.rollback();
        }
    }

    private static Connection app() throws SQLException {
        var connection=DriverManager.getConnection(database.getJdbcUrl(),"team_ai_app",APP_PASSWORD);
        connection.setAutoCommit(false);
        return connection;
    }

    private static String history18(Connection connection) throws SQLException {
        return scalar(connection,"""
                SELECT string_agg(id||':'||filename||':'||md5sum||':'||exectype,chr(10) ORDER BY orderexecuted)
                FROM databasechangelog WHERE orderexecuted<=18
                """);
    }
}

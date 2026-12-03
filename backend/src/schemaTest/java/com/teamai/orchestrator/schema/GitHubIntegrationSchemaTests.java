package com.teamai.orchestrator.schema;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.UUID;

import static com.teamai.orchestrator.schema.RefreshSessionSchemaTests.*;
import static org.junit.jupiter.api.Assertions.*;

class GitHubIntegrationSchemaTests {
    private static PostgreSQLContainer database;
    private static final UUID PROJECT=UUID.randomUUID();
    private static final UUID BACKLOG=UUID.randomUUID();
    private static final UUID TASK=UUID.randomUUID();
    private static final UUID CONNECTION=UUID.randomUUID();
    private static final UUID HISTORICAL_JOB=UUID.randomUUID();
    private static String owner;
    private static String snapshot;
    private static String snapshot17;

    @BeforeAll static void upgrade() throws Exception {
        database=container();
        database.start();
        migrate(database,16);
        try (var connection=admin(database)) {
            connection.setAutoCommit(false);
            owner=createUser(connection);
            UUID spec=UUID.randomUUID();
            sql(connection,"""
                    INSERT INTO projects(id,name,created_by,status,created_at,updated_at) VALUES ('%1$s','Project','%2$s','active',now(),now());
                    INSERT INTO project_members(project_id,user_id,role,joined_at) VALUES ('%1$s','%2$s','owner',now());
                    INSERT INTO specifications(id,project_id,uploaded_by,title,content,version)
                       VALUES ('%3$s','%1$s','%2$s','Specification','Fixture text',1);
                    INSERT INTO backlogs(id,project_id,specification_id,version) VALUES ('%4$s','%1$s','%3$s',1);
                    INSERT INTO tasks(id,backlog_id,task_type,title,description,acceptance_criteria)
                       VALUES ('%5$s','%4$s','task','Task','Description','Acceptance');
                    INSERT INTO github_connections(id,project_id,connected_by,installation_id,repository_id,repository_owner,repository_name)
                       VALUES ('%6$s','%1$s','%2$s',501,901,'example','demo');
                    INSERT INTO github_issues(id,project_id,connection_id,backlog_id,task_id,github_issue_id,
                        github_issue_number,github_issue_url,sync_status)
                       VALUES ('%7$s','%1$s','%6$s','%4$s','%5$s',1101,1,'https://github.com/example/demo/issues/1','synced');
                    """.formatted(PROJECT,owner,spec,BACKLOG,TASK,CONNECTION,UUID.randomUUID()));
            connection.commit();
            snapshot=history(connection,16);
        }
        migrate(database,1);
        try (var connection=admin(database)) {
            snapshot17=history(connection,17);
            sql(connection,"""
                    INSERT INTO github_jobs(id,project_id,initiated_by,operation_type,connection_id,
                        backlog_id,structure_revision,status,stage,started_at,finished_at,error_code,error_retryable,error_correlation_id)
                    VALUES ('%1$s','%2$s','%3$s','github_publication','%4$s','%5$s',1,'failed','failed',
                        now(),now(),'RETRY_EXHAUSTED',true,gen_random_uuid());
                    INSERT INTO github_publication_items(project_id,publication_id,task_id,error_code)
                    VALUES ('%2$s','%1$s','%6$s','GITHUB_NOT_SENT')
                    """.formatted(HISTORICAL_JOB,PROJECT,owner,CONNECTION,BACKLOG,TASK));
        }
        migrate(database,null);
        migrate(database,null);
    }

    @AfterAll static void close() { if (database!=null) database.close(); }

    @Test void preservesPopulatedUpgradeWithoutFabricatingVerifiedCredentialsOrState() throws Exception {
        try (var c=admin(database)) {
            assertEquals(snapshot,history(c,16));
            assertEquals(snapshot17,history(c,17));
            assertEquals("24",scalar(c,"SELECT count(*) FROM databasechangelog"));
            assertEquals("44",scalar(c,tableCount()));
            assertEquals("901:1101:confirmed:unknown",scalar(c,"""
                    SELECT repository_id||':'||github_issue_id||':'||creation_state||':'||remote_state
                    FROM github_issues WHERE project_id='%s'
                    """.formatted(PROJECT)));
            assertEquals("true:1:true",scalar(c,"""
                    SELECT current_connection::text||':'||revision||':'||(verified_at IS NULL)::text
                    FROM github_connections WHERE id='%s'
                    """.formatted(CONNECTION)));
        }
    }

    @Test void publicationSnapshotSurvivesUpgradeAndCannotBeRebound() throws Exception {
        try (var c=appConnection()) {
            String where=" WHERE id='"+HISTORICAL_JOB+"'";
            assertEquals("1:0:true",scalar(c,"SELECT publishable_task_count||':'||required_relationship_count||':'||(publication_released_at IS NOT NULL)::text FROM github_jobs"+where));
            rejected(c,"23514",null,"UPDATE github_jobs SET publishable_task_count=2"+where);
            rejected(c,"23514",null,"UPDATE github_jobs SET publication_released_at=NULL"+where);
            c.rollback();
        }
    }

    @Test void protectsCurrentConnectionHistoryAndRepositoryWideIssueReservation() throws Exception {
        try (var c=appConnection()) {
            UUID next=UUID.randomUUID();
            rejected(c,"23505","uq_github_connection_project",createConnection(next,502));
            rejected(c,"23514",null,"UPDATE github_connections SET repository_id=999 WHERE id='"+CONNECTION+"'");
            sql(c,"UPDATE github_connections SET current_connection=false,status='disconnected' WHERE id='"+CONNECTION+"'");
            sql(c,createConnection(next,502));
            rejected(c,"23505","uq_github_repository_task","""
                    INSERT INTO github_issues(id,project_id,connection_id,backlog_id,task_id)
                    VALUES ('%s','%s','%s','%s','%s')
                    """.formatted(UUID.randomUUID(),PROJECT,next,BACKLOG,TASK));
            assertEquals(CONNECTION.toString(),scalar(c,"SELECT connection_id::text FROM github_issues WHERE project_id='"+PROJECT+"'"));
            c.rollback();
        }
    }

    @Test void restrictsLedgerWritesAndSidestepsCrossBacklogReferences() throws Exception {
        try (var c=appConnection()) {
            UUID job=UUID.randomUUID();
            sql(c,"""
                    INSERT INTO github_jobs(id,project_id,initiated_by,operation_type,connection_id,backlog_id,structure_revision)
                    VALUES ('%s','%s','%s','github_publication','%s','%s',1)
                    """.formatted(job,PROJECT,owner,CONNECTION,BACKLOG));
            String selected="INSERT INTO github_publication_items(project_id,publication_id,task_id) VALUES ('%s','%s','%s')";
            rejected(c,"23503",null,selected.formatted(PROJECT,job,UUID.randomUUID()));
            sql(c,selected.formatted(PROJECT,job,TASK));
            rejected(c,"42501",null,"UPDATE github_publication_items SET task_id=gen_random_uuid()");
            UUID event=UUID.randomUUID();
            String receipt="INSERT INTO github_webhook_deliveries(delivery_id,event_name,content_digest) VALUES ('%s','issues',%s)"
                    .formatted(event,hash());
            sql(c,receipt);
            rejected(c,"23505",null,receipt);
            rejected(c,"42501",null,"DELETE FROM github_webhook_deliveries WHERE delivery_id='"+event+"'");
            c.rollback();
        }
    }

    private static Connection appConnection() throws Exception {
        var c=DriverManager.getConnection(database.getJdbcUrl(),"team_ai_app",APP_PASSWORD);
        c.setAutoCommit(false);
        return c;
    }

    private static String createConnection(UUID id,long installation) {
        return """
                INSERT INTO github_connections(id,project_id,connected_by,installation_id,repository_id,repository_owner,repository_name)
                VALUES ('%s','%s','%s',%d,901,'example','demo')
                """.formatted(id,PROJECT,owner,installation);
    }

    private static String history(Connection c,int limit) throws Exception {
        return scalar(c,"""
                SELECT string_agg(id||':'||author||':'||filename||':'||md5sum||':'||exectype,chr(10) ORDER BY orderexecuted)
                FROM databasechangelog WHERE orderexecuted<=%d
                """.formatted(limit));
    }
}

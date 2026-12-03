package com.teamai.orchestrator.schema;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.teamai.orchestrator.schema.RefreshSessionSchemaTests.*;
import static org.junit.jupiter.api.Assertions.*;

class BacklogSchemaTests {
    private static PostgreSQLContainer db;
    private static String history;
    private static String historyBeforePlanningEvents;
    private static String legacy;
    private static String existingManagedBacklog;
    record Graph(String project, String actor, String spec, String operation, String backlog) {}

    @BeforeAll static void upgrade() throws Exception {
        db = container();
        db.start();
        migrate(db, 14);
        try (var c = admin(db)) {
            c.setAutoCommit(false);
            Graph g = fixture(c);
            legacy = g.backlog();
            // The baseline has no recorded reviewer or generated original graph.
            sql(c, """
                INSERT INTO backlogs(id,project_id,specification_id,version,status,approved_at)
                VALUES ('%s','%s','%s',1,'approved',now())
                """.formatted(legacy,g.project,g.spec));
            c.commit();
            history = history(c, 14);
        }
        migrate(db, 1);
        try (var c = connect()) {
            var managed = valid(c);
            existingManagedBacklog = managed.backlog();
            sql(c,approve(managed,1));
            c.commit();
        }
        try (var c = admin(db)) {
            historyBeforePlanningEvents = history(c, 15);
            assertEquals("15",scalar(c,"SELECT count(*) FROM databasechangelog"));
        }
        migrate(db, null);
        migrate(db, null);
    }

    @AfterAll static void stop() { if (db != null) db.close(); }

    private static Connection connect() throws SQLException {
        var c = DriverManager.getConnection(db.getJdbcUrl(),"team_ai_app",APP_PASSWORD);
        c.setAutoCommit(false);
        return c;
    }

    private static String random() { return UUID.randomUUID().toString(); }
    private static String history(Connection c, int applied) throws SQLException {
        return scalar(c, """
            SELECT string_agg(id||':'||filename||':'||author||':'||md5sum||':'||exectype,chr(10) ORDER BY orderexecuted)
            FROM databasechangelog WHERE orderexecuted<=%d
            """.formatted(applied));
    }

    private static Graph fixture(Connection c) throws SQLException {
        var g = new Graph(random(),createUser(c),random(),random(),random());
        sql(c, """
            INSERT INTO projects(id,name,created_by,status,created_at,updated_at)
            VALUES ('%1$s','Graph','%2$s','active',now(),now());
            INSERT INTO project_members(project_id,user_id,role,joined_at) VALUES ('%1$s','%2$s','owner',now());
            INSERT INTO specifications(id,project_id,uploaded_by,version,title,content)
            VALUES ('%3$s','%1$s','%2$s',1,'Spec','Fixture');
            INSERT INTO ai_operations(id,project_id,initiated_by,operation_type,specification_id,stage)
            VALUES ('%4$s','%1$s','%2$s','task_decomposition','%3$s','queued')
            """.formatted(g.project,g.actor,g.spec,g.operation));
        return g;
    }

    private static String insert(Graph g) {
        return """
            INSERT INTO backlogs(id,project_id,specification_id,origin_operation_id,version)
            VALUES ('%s','%s','%s','%s',1)
            """.formatted(g.backlog,g.project,g.spec,g.operation);
    }

    private static void baseline(Connection c, Graph g, String root) throws SQLException {
        sql(c, """
            INSERT INTO backlog_generated_baselines(backlog_id,project_id,tasks,dependencies)
            VALUES ('%s','%s',jsonb_build_array(jsonb_build_object('id','%s','type','epic')),'[]')
            """.formatted(g.backlog,g.project,root));
    }

    private static String task(Connection c, Graph g, String type, String parent) throws SQLException {
        String id = random();
        sql(c, """
            INSERT INTO tasks(id,backlog_id,task_type,parent_task_id,title,description,acceptance_criteria)
            VALUES ('%s','%s','%s',%s,'Title','Description','Acceptance')
            """.formatted(id,g.backlog,type,parent == null ? "NULL" : "'"+parent+"'"));
        return id;
    }

    private static Graph valid(Connection c) throws SQLException {
        var g = fixture(c);
        sql(c,insert(g));
        baseline(c,g,task(c,g,"epic",null));
        return g;
    }

    private static String approve(Graph g, int revision) {
        return """
            UPDATE backlogs SET status='approved',approved_at=now(),approved_by='%s',
              revision=revision+1,approved_structure_revision=%d WHERE id='%s'
            """.formatted(g.actor,revision,g.backlog);
    }

    @Test void upgradesExistingApprovedBacklogWithoutInventingApproval() throws Exception {
        try (var c = admin(db)) {
            assertEquals(history,history(c, 14));
            assertEquals(historyBeforePlanningEvents,history(c, 15));
            assertEquals("0",scalar(c,"SELECT count(*) FROM backlog_review_history WHERE backlog_id='"+legacy+"'"));
            assertEquals("0",scalar(c,"SELECT count(*) FROM backlog_task_status_history WHERE backlog_id='"+legacy+"'"));
            assertEquals("approved:1:1",scalar(c,"SELECT status||':'||revision||':'||structure_revision FROM backlogs WHERE id='"+legacy+"'"));
            assertNull(scalar(c,"SELECT approved_by FROM backlogs WHERE id='"+legacy+"'"));
            assertEquals("approved:2:1",scalar(c,"SELECT status||':'||revision||':'||structure_revision FROM backlogs WHERE id='"+existingManagedBacklog+"'"));
            assertEquals("0",scalar(c,"SELECT count(*) FROM v_effective_backlog_reviews WHERE backlog_id='"+existingManagedBacklog+"'"));
            assertEquals("23",scalar(c,"SELECT count(*) FROM databasechangelog"));
        }
    }

    @Test void reviewAndTaskHistoryRejectWrongScopeRevisionAndChanges() throws Exception {
        try (var c = connect()) {
            var graph = valid(c);
            var foreign = valid(c);
            String member = createUser(c);
            sql(c,"INSERT INTO project_members(project_id,user_id,role,joined_at) VALUES ('"+graph.project+"','"+member+"','member',now())");
            sql(c,approve(graph,1));
            String review = """
                INSERT INTO backlog_review_history(project_id,backlog_id,actor_id,revision,structure_revision,outcome,
                    corrections_count,recorded_at)
                SELECT '%s',id,'%s',%d,1,'accepted',%d,approved_at FROM backlogs WHERE id='%s'
                """;
            rejected(c,"23514",null,review.formatted(foreign.project,graph.actor,2,0,graph.backlog));
            rejected(c,"23514",null,review.formatted(graph.project,member,2,0,graph.backlog));
            rejected(c,"23514",null,review.formatted(graph.project,graph.actor,1,0,graph.backlog));
            rejected(c,"23514","ck_review_history_outcome",review.formatted(graph.project,graph.actor,2,1,graph.backlog));
            sql(c,review.formatted(graph.project,graph.actor,2,0,graph.backlog));
            rejected(c,"23505","uq_review_history_revision",review.formatted(graph.project,graph.actor,2,0,graph.backlog));
            assertEquals("accepted:0",scalar(c,"SELECT outcome||':'||corrections_count FROM v_effective_backlog_reviews WHERE backlog_id='"+graph.backlog+"'"));
            assertNull(scalar(c,"SELECT active_review_duration_ms FROM v_effective_backlog_reviews WHERE backlog_id='"+graph.backlog+"'"));
            rejected(c,"42501",null,"DELETE FROM backlog_review_history WHERE backlog_id='"+graph.backlog+"'");
            rejected(c,"42501",null,"UPDATE backlog_review_history SET outcome='modified' WHERE backlog_id='"+graph.backlog+"'");

            String task = scalar(c,"SELECT id FROM tasks WHERE backlog_id='"+graph.backlog+"'");
            String event = """
                INSERT INTO backlog_task_status_history(project_id,backlog_id,task_id,actor_id,revision,
                    structure_revision,previous_status,next_status)
                VALUES ('%s','%s','%s','%s',2,1,'%s','ready')
                """;
            rejected(c,"23514",null,event.formatted(graph.project,graph.backlog,task,graph.actor,"draft"));
            sql(c,"UPDATE tasks SET status='ready' WHERE id='"+task+"'");
            rejected(c,"23514","ck_task_status_history_transition",
                    event.formatted(graph.project,graph.backlog,task,graph.actor,"done"));
            sql(c,event.formatted(graph.project,graph.backlog,task,graph.actor,"draft"));
            rejected(c,"42501",null,"DELETE FROM backlog_task_status_history WHERE task_id='"+task+"'");
            c.commit();
        }
    }

    @Test void requiresBaselineAndRejectsCrossProjectOrigin() throws Exception {
        try (var c = connect()) {
            var g = fixture(c);
            var another = fixture(c);
            var invalid = new Graph(g.project,g.actor,g.spec,another.operation,g.backlog);
            rejected(c,"23503","fk_backlog_origin_operation",insert(invalid));
            sql(c,insert(g));
            assertEquals("23503",assertThrows(SQLException.class,c::commit).getSQLState());
            c.rollback();
            assertEquals("0",scalar(c,"SELECT count(*) FROM backlogs WHERE id='"+g.backlog+"'"));
        }
    }

    @Test void exactApprovalAndPublicationFreezeAreAtomic() throws Exception {
        try (var c = connect()) {
            var g = valid(c);
            c.commit();
            rejected(c,"23514","ck_backlog_review_revision",approve(g,2));
            sql(c,approve(g,1));
            sql(c,"UPDATE backlogs SET revision=revision+1,publication_frozen_at=now(),publication_confirmed_at=now() WHERE id='"+g.backlog+"'");
            rejected(c,"23514",null,"UPDATE backlogs SET revision=revision+1,publication_frozen_at=NULL,publication_confirmed_at=NULL WHERE id='"+g.backlog+"'");
            rejected(c,"23514",null,"UPDATE tasks SET title='Edited' WHERE backlog_id='"+g.backlog+"'");
            rejected(c,"42501",null,"UPDATE backlog_generated_baselines SET tasks='[]' WHERE backlog_id='"+g.backlog+"'");
            sql(c,"UPDATE tasks SET status='ready' WHERE backlog_id='"+g.backlog+"'");
            c.rollback();
            assertEquals("draft",scalar(c,"SELECT status FROM backlogs WHERE id='"+g.backlog+"'"));
        }
    }

    @Test void structuralEditInvalidatesApprovalOnlyWithNewStructureRevision() throws Exception {
        try (var c = connect()) {
            var g = valid(c);
            c.commit();
            sql(c,approve(g,1));
            c.commit();
            String invalidate = "UPDATE backlogs SET status='draft', approved_at=NULL,approved_by=NULL,"
                +"approved_structure_revision=NULL, revision=revision+1";
            String select = " WHERE id='"+g.backlog+"'";
            rejected(c,"23514",null,invalidate+select);
            sql(c,invalidate+", structure_revision=structure_revision+1"+select);
            sql(c,"UPDATE tasks SET title='Edited' WHERE backlog_id='"+g.backlog+"'");
            c.commit();
            assertEquals("draft:2",scalar(c,"SELECT status||':'||structure_revision FROM backlogs"+select));
        }
    }

    @Test void rejectingAHierarchyCycleRollsBackGraphAndApproval() throws Exception {
        try (var c = connect()) {
            var g = valid(c);
            String a = task(c,g,"task",null), b = task(c,g,"task",a);
            c.commit();
            sql(c,"UPDATE tasks SET parent_task_id='"+b+"' WHERE id='"+a+"'");
            sql(c,approve(g,1));
            var error = assertThrows(SQLException.class,c::commit);
            assertEquals("23514",error.getSQLState());
            c.rollback();
            assertEquals("draft",scalar(c,"SELECT status FROM backlogs WHERE id='"+g.backlog+"'"));
            assertNull(scalar(c,"SELECT parent_task_id FROM tasks WHERE id='"+a+"'"));
        }
    }

    @Test void migration010StillRejectsDependencyCyclesForManagedBacklog() throws Exception {
        try (var c = connect()) {
            var g = valid(c);
            String a = task(c,g,"task",null), b = task(c,g,"task",null);
            c.commit();
            sql(c, """
                INSERT INTO task_dependencies(backlog_id,blocking_task_id,blocked_task_id)
                VALUES ('%1$s','%2$s','%3$s'),('%1$s','%3$s','%2$s')
                """.formatted(g.backlog,a,b));
            var error = assertThrows(org.postgresql.util.PSQLException.class,c::commit);
            assertEquals("ck_task_dependencies_acyclic",error.getServerErrorMessage().getConstraint());
            c.rollback();
        }
    }

    @Test void concurrentRevisionChecksDoNotOverwriteNewGraph() throws Exception {
        try (var first = connect(); var observer = connect(); var executor = Executors.newSingleThreadExecutor()) {
            var g = valid(first);
            first.commit();
            String cas = "UPDATE backlogs SET revision=revision+1,structure_revision=structure_revision+1 WHERE id='"
                    +g.backlog+"' AND revision=1";
            try (var s = first.createStatement()) { assertEquals(1,s.executeUpdate(cas)); }
            sql(first,"UPDATE tasks SET title='Winner' WHERE backlog_id='"+g.backlog+"'");
            var pid = new java.util.concurrent.CompletableFuture<Integer>();
            var competing = executor.submit(() -> {
                try (var second = connect(); var s = second.createStatement()) {
                    pid.complete(Integer.parseInt(scalar(second,"SELECT pg_backend_pid()")));
                    var updated = s.executeUpdate(cas);
                    if (updated != 0) sql(second,"UPDATE tasks SET title='Lost update' WHERE backlog_id='"+g.backlog+"'");
                    second.commit();
                    return updated;
                }
            });
            try {
                int backend = pid.get(5,TimeUnit.SECONDS);
                long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                boolean waiting = false;
                while (System.nanoTime()<deadline && !waiting) {
                    waiting = "t".equals(scalar(observer,"SELECT cardinality(pg_blocking_pids("+backend+"))>0"));
                }
                assertTrue(waiting,"Independent writer did not reach the row lock");
                first.commit();
                assertEquals(0,competing.get(5,TimeUnit.SECONDS));
                assertEquals("Winner",scalar(observer,"SELECT title FROM tasks WHERE backlog_id='"+g.backlog+"'"));
            } finally { first.rollback(); }
        }
    }
}

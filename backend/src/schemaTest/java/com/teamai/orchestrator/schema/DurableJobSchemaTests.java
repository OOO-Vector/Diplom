package com.teamai.orchestrator.schema;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static com.teamai.orchestrator.schema.RefreshSessionSchemaTests.*;
import static org.junit.jupiter.api.Assertions.*;

class DurableJobSchemaTests {
    private static PostgreSQLContainer database;
    private static String baselineHistory;
    private static String legacyRows;
    private static String legacySession;
    private static final String CREATED = "2026-01-01 00:00:00+00";
    private static final String EXPIRED = "2026-01-02 00:00:00+00";

    record Input(String project, String actor, String specification) {}
    record Job(Input input, String operation, String event) {}

    @BeforeAll static void upgradePopulated013() throws Exception {
        database = container();
        database.start();
        migrate(database, 13);
        try (var c = admin(database)) {
            c.setAutoCommit(false);
            Input input = fixture(c);
            sql(c, """
                INSERT INTO ai_operations(id, project_id, initiated_by, operation_type)
                VALUES ('%s','%s','%s','task_decomposition');
                INSERT INTO outbox_events(id, project_id, event_type, aggregate_type, aggregate_id, payload, status)
                VALUES ('%s','%s','legacy.fixture','legacy','%s',%s,'processing')
                """.formatted(uuid(), input.project, input.actor, uuid(), input.project,
                    input.project, envelope()));
            legacySession = session(c, family(c, input.actor));
            c.commit();
            baselineHistory = fullHistory(c);
            legacyRows = legacyRows(c);
        }
        migrate(database, null);
        migrate(database, null);
    }

    @AfterAll static void stopContainer() {
        if (database != null) database.close();
    }

    private static String uuid() { return UUID.randomUUID().toString(); }

    private static Connection appConnection() throws SQLException {
        var c = DriverManager.getConnection(database.getJdbcUrl(), "team_ai_app", APP_PASSWORD);
        c.setAutoCommit(false);
        return c;
    }

    private static String fullHistory(Connection c) throws SQLException {
        return scalar(c, """
            SELECT string_agg(id || ':' || author || ':' || filename || ':' || md5sum || ':' || exectype,
                   chr(10) ORDER BY orderexecuted) FROM databasechangelog WHERE orderexecuted <= 13
            """);
    }

    private static String legacyRows(Connection c) throws SQLException {
        return scalar(c, """
            SELECT jsonb_build_array(
                (SELECT jsonb_agg(to_jsonb(a) - ARRAY['specification_id','question_message_id','decision_id',
                 'decision_version_id','source_id','source_version_id','result_id','stage','retry_of','error_code',
                 'error_retryable','error_correlation_id','chat_session_id'] ORDER BY id) FROM ai_operations a WHERE to_jsonb(a)->>'stage' IS NULL),
                (SELECT jsonb_agg(to_jsonb(e) - ARRAY['ai_operation_id','github_job_id','claim_owner','lease_until',
                 'claim_generation','max_attempts','failure_code'] ORDER BY id)
                 FROM outbox_events e WHERE event_type='legacy.fixture')
            )::text
            """);
    }

    private static Input fixture(Connection c) throws SQLException {
        var input = new Input(uuid(), createUser(c), uuid());
        sql(c, """
            INSERT INTO projects(id,name,created_by,status,created_at,updated_at)
            VALUES ('%1$s','DB-OPS fixture','%2$s','active',now(),now());
            INSERT INTO project_members(project_id,user_id,role,joined_at) VALUES ('%1$s','%2$s','owner',now());
            INSERT INTO specifications(id,project_id,uploaded_by,version,title,content)
            VALUES ('%3$s','%1$s','%2$s',1,'Durable fixture','Example specification')
            """.formatted(input.project, input.actor, input.specification));
        return input;
    }

    private static String envelope() {
        return "'{\"event_id\":\"fixture\",\"schema_version\":1,\"occurred_at\":\"2026-01-01T00:00:00Z\",\"data\":{}}'";
    }

    private static Job draft(Input input) { return new Job(input, uuid(), uuid()); }

    private static void insertJob(Connection c, Job job, int maxAttempts) throws SQLException {
        Input input = job.input;
        sql(c, """
            INSERT INTO ai_operations(id,project_id,initiated_by,operation_type,specification_id,stage,created_at)
            VALUES ('%1$s','%2$s','%3$s','task_decomposition','%4$s','queued','%5$s');
            INSERT INTO outbox_events(id,project_id,event_type,aggregate_type,aggregate_id,payload,
                    created_at,next_attempt_at,ai_operation_id,max_attempts)
            VALUES ('%6$s','%2$s','job.ready','ai_operation','%1$s',%7$s,'%5$s','%5$s','%1$s',%8$d)
            """.formatted(job.operation, input.project, input.actor, input.specification,
                CREATED, job.event, envelope(), maxAttempts));
    }

    private static String reserve(Job job, String key, String digestByte) {
        return """
            INSERT INTO job_idempotency(project_id, actor_id, operation_type, target_type, target_id,
                idempotency_key, request_digest, response_status, response_location, response_ref,
                ai_operation_id, created_at, expires_at)
            VALUES ('%1$s','%2$s','task_decomposition','specification','%3$s','%4$s',
                decode(repeat('%5$s',32),'hex'),202,'/api/v1/projects/%1$s/operations/%6$s',
                '%6$s','%6$s','%7$s','%8$s')
            ON CONFLICT DO NOTHING
            """.formatted(job.input.project, job.input.actor, job.input.specification, key,
                digestByte, job.operation, CREATED, EXPIRED);
    }

    private static int update(Connection c, String statement) throws SQLException {
        try (var s = c.createStatement()) { return s.executeUpdate(statement); }
    }

    private static String count(Connection c, String table, String column, String id) throws SQLException {
        return scalar(c, "SELECT count(*) FROM " + table + " WHERE " + column + "='" + id + "'");
    }

    @Test void upgradePreservesPopulatedHistoryAndUnleasedLegacyRows() throws Exception {
        try (var c = admin(database)) {
            assertEquals(baselineHistory, fullHistory(c));
            assertEquals(legacyRows, legacyRows(c));
            assertEquals("0",scalar(c,"SELECT count(*) FROM ai_operations WHERE stage IS NULL AND chat_session_id IS NOT NULL"));
            assertEquals("1", count(c, "refresh_sessions", "id", legacySession));
            assertEquals("22", scalar(c, "SELECT count(*) FROM databasechangelog"));
            assertEquals("44", scalar(c, tableCount()));
            assertEquals("014-durable-jobs", scalar(c, "SELECT id FROM databasechangelog WHERE orderexecuted=14"));
            assertEquals("1", scalar(c, """
                SELECT count(*) FROM outbox_events WHERE event_type='legacy.fixture'
                AND max_attempts IS NULL AND claim_generation=0 AND status='processing'
                """));
        }
    }

    @Test void validSubmissionAndRollbackAreAtomicAndRecoverySeesCommittedState() throws Exception {
        Job accepted;
        Job aborted;
        try (var submit = appConnection(); var observer = appConnection()) {
            var input = fixture(submit);
            submit.commit();
            accepted = draft(input);
            assertEquals(1, update(submit, reserve(accepted, "accept-key-00001", "ab")));
            insertJob(submit, accepted, 3);
            assertEquals("0", count(observer, "ai_operations", "id", accepted.operation));
            submit.commit();
            assertEquals("1", count(observer, "outbox_events", "id", accepted.event));

            aborted = draft(fixture(submit));
            assertEquals(1, update(submit, reserve(aborted, "abort-key-000001", "ab")));
            insertJob(submit, aborted, 3);
            submit.rollback();
        }
        // A new connection simulates a worker coming back after process restart.
        try (var restarted = appConnection()) {
            assertEquals("queued", scalar(restarted, "SELECT status FROM ai_operations WHERE id='" + accepted.operation + "'"));
            assertEquals("1", count(restarted, "job_idempotency", "response_ref", accepted.operation));
            assertEquals("0", count(restarted, "ai_operations", "id", aborted.operation));
            assertEquals("0", count(restarted, "outbox_events", "id", aborted.event));
            assertEquals("0", count(restarted, "job_idempotency", "response_ref", aborted.operation));
            assertNotNull(claim(restarted, accepted, uuid()));
            restarted.rollback();
        }
    }

    @Test void scopedIdempotencyUsesKeyAndIndependentActorTargetAndProject() throws Exception {
        try (var c = appConnection()) {
            var first = draft(fixture(c));
            String key = "scope-key-000001";
            assertEquals(1, update(c, reserve(first, key, "ab")));
            insertJob(c, first, 3);
            assertEquals(0, update(c, reserve(draft(first.input), key, "cd")));
            assertEquals("ab".repeat(32), scalar(c, "SELECT encode(request_digest,'hex') FROM job_idempotency WHERE response_ref='" + first.operation + "'"));
            assertEquals(1, update(c, reserve(draft(fixture(c)), key, "ab")));
            var secondActor = createUser(c);
            sql(c, "INSERT INTO project_members(project_id,user_id,role,joined_at) VALUES ('" + first.input.project + "','" + secondActor + "','member',now())");
            assertEquals(1, update(c, reserve(draft(new Input(first.input.project, secondActor, first.input.specification)), key, "ab")));
            assertEquals(1, update(c, reserve(draft(new Input(first.input.project, first.input.actor, uuid())), key, "ab")));
            c.rollback();
        }
    }

    @Test void concurrentDuplicateCannotCreateASecondAcceptedJob() throws Exception {
        try (var first = appConnection(); var observer = appConnection();
             var executor = Executors.newSingleThreadExecutor()) {
            var accepted = draft(fixture(first));
            first.commit();
            var competing = draft(accepted.input);
            String key = "parallel-key-001";
            assertEquals(1, update(first, reserve(accepted, key, "ab")));
            insertJob(first, accepted, 3);
            var pid = new AtomicInteger();
            var ready = new CountDownLatch(1);
            var competitor = executor.submit(() -> {
                try (var second = appConnection()) {
                    pid.set(Integer.parseInt(scalar(second, "SELECT pg_backend_pid()")));
                    ready.countDown();
                    int result = update(second, reserve(competing, key, "ab"));
                    if (result == 1) insertJob(second, competing, 3);
                    second.commit();
                    return result;
                }
            });
            try {
                assertTrue(ready.await(5, TimeUnit.SECONDS));
                awaitBlocked(observer, pid.get());
                first.commit();
                assertEquals(0, competitor.get(5, TimeUnit.SECONDS));
            } finally { first.rollback(); }
            assertEquals("0", count(observer, "ai_operations", "id", competing.operation));
            assertEquals("1", count(observer, "outbox_events", "id", accepted.event));
            assertEquals("1", count(observer, "job_idempotency", "response_ref", accepted.operation));
        }
    }

    private static void awaitBlocked(Connection observer, int pid) throws Exception {
        long end = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < end) {
            if ("t".equals(scalar(observer, "SELECT cardinality(pg_blocking_pids(" + pid + ")) > 0"))) return;
        }
        fail("No overlapping unique-key wait observed");
    }

    // One claim transaction. An expired final attempt is handled by the exhaustion path.
    private static Long claim(Connection c, Job job, String worker) throws SQLException {
        try (var s = c.createStatement(); var rows = s.executeQuery("""
            WITH candidate AS (
                SELECT id FROM outbox_events
                WHERE id='%1$s' AND max_attempts IS NOT NULL AND retry_count < max_attempts
                  AND ((status='pending' AND next_attempt_at <= clock_timestamp())
                    OR (status='processing' AND lease_until <= clock_timestamp()))
                FOR UPDATE SKIP LOCKED
            )
            UPDATE outbox_events e SET status='processing', claim_owner='%2$s',
                lease_until=clock_timestamp()+interval '2 minutes',
                claim_generation=claim_generation+1, retry_count=retry_count+1
            FROM candidate WHERE e.id=candidate.id RETURNING e.claim_generation
            """.formatted(job.event, worker))) {
            if (!rows.next()) return null;
            long generation = rows.getLong(1);
            sql(c, """
                UPDATE job_attempts SET outcome='lease_expired',finished_at=clock_timestamp(),failure_code='LEASE_EXPIRED'
                WHERE outbox_id='%1$s' AND generation=%2$d-1 AND outcome='running';
                INSERT INTO job_attempts(outbox_id,generation,worker_id,started_at)
                VALUES ('%1$s',%2$d,'%3$s',clock_timestamp());
                UPDATE ai_operations SET status='running', stage='execute', started_at=coalesce(started_at,clock_timestamp())
                WHERE id='%4$s'
                """.formatted(job.event, generation, worker, job.operation));
            return generation;
        }
    }

    private static int complete(Connection c, Job job, String worker, long generation) throws SQLException {
        int changed = update(c, """
            UPDATE outbox_events SET status='processed',claim_owner=NULL,lease_until=NULL,processed_at=clock_timestamp()
            WHERE id='%s' AND status='processing' AND claim_owner='%s' AND claim_generation=%d
              AND lease_until > clock_timestamp()
            """.formatted(job.event, worker, generation));
        if (changed == 1) {
            sql(c, """
                UPDATE job_attempts SET outcome='succeeded',finished_at=clock_timestamp()
                  WHERE outbox_id='%1$s' AND generation=%2$d AND outcome='running';
                UPDATE ai_operations SET status='completed',stage='complete',finished_at=clock_timestamp(),result_id='%3$s'
                  WHERE id='%4$s'
                """.formatted(job.event, generation, uuid(), job.operation));
        }
        return changed;
    }

    @Test void deferredReplayForeignKeyPreventsOrphanAndWrongActorAtCommit() throws Exception {
        try (var c = appConnection()) {
            var input = fixture(c);
            var job = draft(input);
            assertEquals(1, update(c, reserve(job, "orphan-key-00001", "ab")));
            var orphan = assertThrows(SQLException.class, c::commit);
            assertEquals("23503", orphan.getSQLState());
            c.rollback();
            assertEquals("0", count(c, "job_idempotency", "response_ref", job.operation));

            job = draft(fixture(c));
            insertJob(c, job, 2);
            var wrongActor = createUser(c);
            var foreignRef = new Job(new Input(job.input.project, wrongActor, job.input.specification),
                job.operation, job.event);
            assertEquals(1, update(c, reserve(foreignRef, "actor-key-000001", "ab")));
            var foreign = assertThrows(SQLException.class, c::commit);
            assertEquals("23503", foreign.getSQLState());
            c.rollback();
            assertEquals("0", count(c, "outbox_events", "id", job.event));
        }
    }

    @Test void pendingEventCanOnlyBeClaimedByOneOfTwoIndependentTransactions() throws Exception {
        try (var first = appConnection(); var second = appConnection()) {
            var job = draft(fixture(first));
            insertJob(first, job, 3);
            first.commit();
            assertEquals(1L, claim(first, job, uuid()));
            assertNull(claim(second, job, uuid())); // First transaction still holds its lock.
            first.commit();
            assertNull(claim(second, job, uuid())); // Committed live lease is ineligible as well.
            assertEquals("1", count(second, "job_attempts", "outbox_id", job.event));
        }
    }

    @Test void expiredLeaseReclaimAdvancesGenerationAndFencesPreviousWorker() throws Exception {
        var oldWorker = uuid();
        Job job;
        try (var first = appConnection()) {
            job = draft(fixture(first));
            insertJob(first, job, 3);
            assertEquals(1L, claim(first, job, oldWorker));
            first.commit();
        }
        try (var restarted = appConnection(); var stale = appConnection()) {
            // Deterministically model a passed lease deadline without waiting two minutes.
            assertEquals(1, update(restarted, "UPDATE outbox_events SET lease_until='" + EXPIRED + "' WHERE id='" + job.event + "'"));
            restarted.commit();
            assertEquals(0, complete(stale, job, oldWorker, 1));
            stale.commit();
            String worker = uuid();
            assertEquals(2L, claim(restarted, job, worker));
            restarted.commit();
            assertEquals(0, complete(stale, job, oldWorker, 1));
            assertEquals(0, complete(stale, job, worker, 1)); // Token matters even with the current owner.
            stale.commit();
            assertEquals(1, complete(restarted, job, worker, 2));
            restarted.commit();
            assertEquals("lease_expired,succeeded", scalar(stale,
                "SELECT string_agg(outcome,',' ORDER BY generation) FROM job_attempts WHERE outbox_id='" + job.event + "'"));
            assertEquals("completed", scalar(stale, "SELECT status FROM ai_operations WHERE id='" + job.operation + "'"));
        }
    }

    @Test void temporaryFailureCanRetryButExhaustedWorkIsTerminal() throws Exception {
        try (var c = appConnection()) {
            var job = draft(fixture(c));
            insertJob(c, job, 2);
            var worker = uuid();
            assertEquals(1L, claim(c, job, worker));
            assertEquals(1, settleFailure(c, job, worker, 1));
            assertEquals("pending", scalar(c, "SELECT status FROM outbox_events WHERE id='" + job.event + "'"));
            assertEquals(2L, claim(c, job, worker));
            assertEquals(1, settleFailure(c, job, worker, 2));
            c.commit();
            assertNull(claim(c, job, uuid()));
            assertEquals("failed:RETRY_EXHAUSTED", scalar(c, "SELECT status||':'||failure_code FROM outbox_events WHERE id='" + job.event + "'"));
            assertEquals("retryable_failure,terminal_failure", scalar(c,
                "SELECT string_agg(outcome,',' ORDER BY generation) FROM job_attempts WHERE outbox_id='" + job.event + "'"));
        }
    }

    private static int settleFailure(Connection c, Job job, String worker, long generation) throws SQLException {
        int changed = update(c, """
            UPDATE outbox_events
            SET status=CASE WHEN retry_count=max_attempts THEN 'failed' ELSE 'pending' END,
                failure_code=CASE WHEN retry_count=max_attempts THEN 'RETRY_EXHAUSTED' ELSE 'PROVIDER_UNAVAILABLE' END,
                claim_owner=NULL,lease_until=NULL,next_attempt_at=clock_timestamp()
            WHERE id='%s' AND status='processing' AND claim_owner='%s'
              AND claim_generation=%d AND lease_until > clock_timestamp()
            """.formatted(job.event, worker, generation));
        if (changed == 1) {
            sql(c, """
                UPDATE job_attempts a SET finished_at=clock_timestamp(),failure_code=e.failure_code,
                    outcome=CASE WHEN e.status='failed' THEN 'terminal_failure' ELSE 'retryable_failure' END
                FROM outbox_events e WHERE a.outbox_id=e.id AND e.id='%1$s' AND a.generation=%2$d AND a.outcome='running';
                UPDATE ai_operations SET status='failed',stage='failed',finished_at=clock_timestamp(),
                    error_message='RETRY_EXHAUSTED',error_code='RETRY_EXHAUSTED',error_retryable=TRUE,error_correlation_id='%3$s'
                WHERE id='%4$s' AND EXISTS (SELECT 1 FROM outbox_events WHERE id='%1$s' AND status='failed')
                """.formatted(job.event, generation, uuid(), job.operation));
        }
        return changed;
    }

    @Test void workerLossOnFinalAttemptCanBeExhaustedWithoutReclaiming() throws Exception {
        try (var first = appConnection(); var reaper = appConnection()) {
            var job = draft(fixture(first));
            insertJob(first, job, 1);
            String owner = uuid();
            assertEquals(1L, claim(first, job, owner));
            update(first, "UPDATE outbox_events SET lease_until='" + EXPIRED + "' WHERE id='" + job.event + "'");
            first.commit();
            assertNull(claim(reaper, job, uuid()));
            assertEquals(1, update(reaper, """
                UPDATE outbox_events SET status='failed', claim_owner=NULL, lease_until=NULL, failure_code='RETRY_EXHAUSTED'
                WHERE id='%s' AND status='processing' AND lease_until <= clock_timestamp()
                  AND retry_count=max_attempts AND claim_generation=1
                """.formatted(job.event)));
            sql(reaper, """
                UPDATE job_attempts SET outcome='lease_expired',finished_at=clock_timestamp(),failure_code='LEASE_EXPIRED'
                WHERE outbox_id='%1$s' AND generation=1 AND outcome='running';
                UPDATE ai_operations SET status='failed',stage='failed',finished_at=clock_timestamp(),
                    error_message='RETRY_EXHAUSTED',error_code='RETRY_EXHAUSTED',error_retryable=TRUE,error_correlation_id='%2$s'
                WHERE id='%3$s'
                """.formatted(job.event, uuid(), job.operation));
            reaper.commit();
            assertEquals(0, complete(first, job, owner, 1));
            assertEquals("failed", scalar(first, "SELECT status FROM ai_operations WHERE id='" + job.operation + "'"));
        }
    }

    @Test void expiredIdempotencyCannotBeDeletedUntilJobIsTerminal() throws Exception {
        try (var c = appConnection()) {
            var job = draft(fixture(c));
            assertEquals(1, update(c, reserve(job, "retain-key-00001", "ab")));
            insertJob(c, job, 1);
            String delete = "DELETE FROM job_idempotency WHERE response_ref='" + job.operation + "'";
            rejected(c, "23514", null, delete);
            var worker = uuid();
            assertEquals(1L, claim(c, job, worker));
            rejected(c, "23514", null, delete);
            assertEquals(1, complete(c, job, worker, 1));
            assertEquals(1, update(c, delete));
            c.rollback();
        }
    }

    @Test void constraintsRejectForeignInputsOutboxLinksAndInconsistentState() throws Exception {
        try (var c = appConnection()) {
            var own = fixture(c);
            var foreign = fixture(c);
            var job = draft(own);
            insertJob(c, job, 2);
            String ai = "UPDATE ai_operations SET ";
            String onlyJob = " WHERE id='" + job.operation + "'";
            rejected(c, "23503", "fk_ai_job_spec", ai + "specification_id='" + foreign.specification + "'" + onlyJob);
            rejected(c, "23514", "ck_ai_job_input", ai + "specification_id=NULL" + onlyJob);
            rejected(c, "23514", "ck_ai_job_output", ai + "result_id='" + uuid() + "'" + onlyJob);
            rejected(c, "23514", "ck_ai_job_retry_not_self", ai + "retry_of=id" + onlyJob);
            rejected(c, "23503", "fk_outbox_ai_operation",
                "UPDATE outbox_events SET project_id='" + foreign.project + "' WHERE id='" + job.event + "'");
            rejected(c, "23514", "ck_outbox_job_binding",
                "UPDATE outbox_events SET status='processing' WHERE id='" + job.event + "'");
            rejected(c, "23505", "ux_ai_job_active_input", """
                INSERT INTO ai_operations(id,project_id,initiated_by,operation_type,specification_id,stage)
                VALUES ('%s','%s','%s','task_decomposition','%s','queued')
                """.formatted(uuid(), own.project, own.actor, own.specification));
            c.rollback();
        }
    }

    @Test void githubJobsAreSeparateAndApplicationCannotRewriteOrTruncateNewRecords() throws Exception {
        try (var c = appConnection()) {
            var own = fixture(c);
            var other = fixture(c);
            String connection = uuid(), job = uuid();
            sql(c, """
                INSERT INTO github_connections(id,project_id,connected_by,installation_id,repository_id,repository_owner,repository_name)
                VALUES ('%1$s','%2$s','%3$s',1,2,'example','fixture');
                INSERT INTO github_jobs(id,project_id,initiated_by,operation_type,connection_id)
                VALUES ('%4$s','%2$s','%3$s','github_reconciliation','%1$s')
                """.formatted(connection, own.project, own.actor, job));
            assertEquals("0", count(c, "ai_operations", "id", job));
            assertEquals("1", count(c, "github_jobs", "id", job));
            rejected(c, "23503", "fk_github_job_connection", """
                INSERT INTO github_jobs(id,project_id,initiated_by,operation_type,connection_id)
                VALUES ('%s','%s','%s','github_reconciliation','%s')
                """.formatted(uuid(), other.project, other.actor, connection));
            rejected(c, "42501", null, "UPDATE github_jobs SET connection_id=connection_id");
            rejected(c, "42501", null, "DELETE FROM github_jobs");
            rejected(c, "42501", null, "UPDATE job_idempotency SET request_digest=request_digest");
            rejected(c, "42501", null, "TRUNCATE job_attempts");
            rejected(c, "42501", null, "CREATE TABLE public.db_ops_forbidden(id integer)");
            rejected(c, "42501", null, "SELECT * FROM databasechangelog");
            c.rollback();
        }
    }
}

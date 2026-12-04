package com.teamai.orchestrator.operations;

import com.teamai.orchestrator.operations.OperationHandler.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Repository
class OperationStore {
    private final JdbcTemplate db;
    private final OperationTelemetry telemetry;

    OperationStore(JdbcTemplate db, OperationTelemetry telemetry, io.micrometer.core.instrument.MeterRegistry metrics) {
        this.db = db;
        this.telemetry = telemetry;
        io.micrometer.core.instrument.Gauge.builder("teamai.operations.unfinished", this, store -> store.unfinished(null))
                .register(metrics);
    }

    record Job(UUID id, UUID project, UUID actor, Input input, OperationView view) {}
    record Reservation(UUID operation, byte[] digest) {}
    record Claim(UUID event, UUID job, UUID project, UUID owner, long generation, boolean exhausted, boolean github) {}

    private static UUID uuid(ResultSet r, String field) throws SQLException { return r.getObject(field, UUID.class); }
    private static Instant instant(ResultSet r, String field) throws SQLException {
        var time = r.getTimestamp(field);
        return time == null ? null : time.toInstant();
    }
    static String path(UUID project, UUID operation) {
        return "/api/v1/projects/" + project + "/operations/" + operation;
    }

    private static Input input(ResultSet r, Kind kind) throws SQLException {
        return switch (kind) {
            case task_decomposition -> new Decomposition(uuid(r, "specification_id"));
            case context_chat -> new Chat(uuid(r, "question_message_id"));
            case conflict_check -> new Conflict(uuid(r, "decision_id"), uuid(r, "decision_version_id"));
            case context_indexing -> new Indexing(uuid(r, "source_id"), uuid(r, "source_version_id"));
            case github_publication -> new GitHubPublication(uuid(r,"connection_id"),uuid(r,"backlog_id"),r.getInt("structure_revision"));
            case github_reconciliation -> new GitHubReconciliation(uuid(r,"connection_id"),uuid(r,"publication_job_id"));
        };
    }

    private static String result(UUID project, Input input, UUID id, UUID session) {
        if (id == null) return null;
        String root = "/api/v1/projects/" + project;
        return switch (input) {
            case Decomposition ignored -> root + "/backlogs/" + id;
            case Chat ignored -> session == null ? null : root + "/chat-sessions/" + session + "/messages";
            case Conflict c -> root + "/decisions/" + c.decisionId() + "/versions/" + c.versionId() + "/conflict-checks/" + id;
            case Indexing i -> root + "/knowledge-sources/" + i.sourceId() + "/versions/" + id;
            case GitHubPublication ignored -> root + "/github/publications/" + id;
            case GitHubReconciliation r -> root + (r.publicationId()==null ? "/github/issue-mappings" : "/github/publications/"+id);
        };
    }

    private static OperationView.Error error(ResultSet r) throws SQLException {
        var code = r.getString("error_code");
        return code == null ? null : new OperationView.Error(code, "Operation failed",
                r.getBoolean("error_retryable"), uuid(r, "error_correlation_id"));
    }

    private static final RowMapper<Job> AI = (r, n) -> {
        var id = uuid(r, "id");
        var project = uuid(r, "project_id");
        var actor = uuid(r, "initiated_by");
        String type = r.getString("operation_type");
        var input = input(r, Kind.valueOf(type));
        return new Job(id, project, actor, input, new OperationView(id, project, type, r.getString("status"),
                r.getString("stage"), r.getInt("attempt"), instant(r, "created_at"), instant(r, "started_at"),
                instant(r, "finished_at"), r.getObject("duration_ms", Long.class), r.getObject("input_tokens", Integer.class),
                r.getObject("output_tokens", Integer.class), r.getString("provider"), r.getString("model_name"),
                uuid(r, "retry_of"), result(project, input, uuid(r, "result_id"), uuid(r, "session_id")), error(r)));
    };

    Optional<Job> ai(UUID project, UUID id) {
        return db.query("""
            SELECT a.*, coalesce(e.retry_count,0) attempt, q.session_id FROM ai_operations a
            LEFT JOIN outbox_events e ON e.ai_operation_id=a.id
            LEFT JOIN chat_messages q ON q.project_id=a.project_id AND q.id=a.question_message_id
            WHERE a.project_id=? AND a.id=? AND a.stage IS NOT NULL
            """, AI, project, id).stream().findFirst();
    }

    Optional<OperationView> github(UUID project, UUID id) {
        return db.query("""
            SELECT g.*, coalesce(e.retry_count,0) attempt FROM github_jobs g
            LEFT JOIN outbox_events e ON e.github_job_id=g.id WHERE g.project_id=? AND g.id=?
            """, (r, n) -> {
            String type = r.getString("operation_type");
            UUID result = uuid(r, "result_id");
            String root = "/api/v1/projects/" + project + "/github";
            return new OperationView(id, project, type, r.getString("status"), r.getString("stage"), r.getInt("attempt"),
                    instant(r, "created_at"), instant(r, "started_at"), instant(r, "finished_at"),
                    null, null, null, null, null, null,
                    result == null ? null : root + ("github_publication".equals(type) || uuid(r, "publication_job_id") != null
                            ? "/publications/" + result : "/issue-mappings"), error(r));
        }, project, id).stream().findFirst();
    }

    Optional<Job> githubJob(UUID project, UUID id) {
        return db.query("SELECT * FROM github_jobs WHERE project_id=? AND id=?",
                (r,n)->new Job(id,project,uuid(r,"initiated_by"),input(r,Kind.valueOf(r.getString("operation_type"))),null),
                project,id).stream().findFirst();
    }

    boolean ownsGitHub(UUID job,long generation) {
        return !db.query("""
            SELECT id FROM outbox_events WHERE github_job_id=? AND status='processing'
               AND claim_generation=? AND lease_until>clock_timestamp() FOR UPDATE
            """,(r,n)->uuid(r,"id"),job,generation).isEmpty();
    }

    boolean chatOwner(UUID project, UUID actor, Chat input) {
        return Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS (SELECT 1 FROM chat_messages q JOIN chat_sessions s
                ON s.project_id=q.project_id AND s.id=q.session_id
                WHERE q.project_id=? AND q.id=? AND s.created_by=? AND q.sender='user' AND q.author_id=?)
            """, Boolean.class, project, input.questionId(), actor, actor));
    }

    boolean authorizedForWork(UUID project, UUID actor) {
        // Acquire the project lock in a separate statement: a membership snapshot taken before
        // waiting for Core's project lock could still see a just-removed member.
        if (db.query("SELECT id FROM projects WHERE id=? FOR SHARE", (r,n)->uuid(r,"id"), project).isEmpty()) return false;
        return Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS (SELECT 1 FROM projects p JOIN project_members m ON m.project_id=p.id
             JOIN users u ON u.id=m.user_id WHERE p.id=? AND m.user_id=? AND u.is_active AND p.status='active')
            """, Boolean.class, project, actor));
    }

    Optional<Reservation> reservation(UUID project, UUID actor, Kind kind, String targetType, UUID target, String key) {
        return db.query("""
            SELECT response_ref, request_digest FROM job_idempotency WHERE project_id=? AND actor_id=?
            AND operation_type=? AND target_type=? AND target_id=? AND idempotency_key=?
            """, (r,n)->new Reservation(uuid(r,"response_ref"),r.getBytes("request_digest")),
                project, actor, kind.name(), targetType, target, key).stream().findFirst();
    }

    boolean reserve(UUID project, UUID actor, Kind kind, String targetType, UUID target, String key, byte[] digest, UUID id) {
        return db.update("""
            INSERT INTO job_idempotency(project_id,actor_id,operation_type,target_type,target_id,idempotency_key,
                request_digest,response_status,response_location,response_ref,ai_operation_id,github_job_id,expires_at)
            VALUES (?,?,?,?,?,?,?,202,?,?,?,?,now()+interval '24 hours') ON CONFLICT DO NOTHING
            """, project, actor, kind.name(), targetType, target, key, digest, path(project,id), id, kind.github()?null:id, kind.github()?id:null) == 1;
    }

    private static final long CAPACITY_LOCK=480142301;

    void lockCapacity() { db.query("SELECT pg_advisory_xact_lock(?)",rs->{},CAPACITY_LOCK); }

    boolean tryLockSystemIndexAdmission(UUID project) {
        if (db.query("SELECT id FROM projects WHERE id=? FOR UPDATE SKIP LOCKED",(r,n)->uuid(r,"id"),project).isEmpty())
            return false;
        return Boolean.TRUE.equals(db.queryForObject("SELECT pg_try_advisory_xact_lock(?)",Boolean.class,CAPACITY_LOCK));
    }

    long aiAdmissions() {
        return db.queryForObject("SELECT count(*) FROM ai_operations", Long.class);
    }

    long unfinished(UUID project) {
        return db.queryForObject("""
            SELECT (SELECT count(*) FROM ai_operations WHERE stage IS NOT NULL AND status IN ('queued','running')
                    AND (cast(? AS uuid) IS NULL OR project_id=?))
                 + (SELECT count(*) FROM github_jobs WHERE status IN ('queued','running')
                    AND (cast(? AS uuid) IS NULL OR project_id=?))
            """, Long.class, project, project, project, project);
    }

    void enqueue(UUID id, UUID project, UUID actor, Input input, UUID retryOf, int maxAttempts) {
        UUID spec = input instanceof Decomposition d ? d.specificationId() : null;
        UUID question = input instanceof Chat c ? c.questionId() : null;
        UUID decision = input instanceof Conflict c ? c.decisionId() : null;
        UUID proposal = input instanceof Conflict c ? c.versionId() : null;
        UUID source = input instanceof Indexing i ? i.sourceId() : null;
        UUID version = input instanceof Indexing i ? i.versionId() : null;
        db.update("""
            INSERT INTO ai_operations(id,project_id,initiated_by,operation_type,stage,specification_id,
              question_message_id,decision_id,decision_version_id,source_id,source_version_id,retry_of)
            VALUES (?,?,?,?,'queued',?,?,?,?,?,?,?)
            """, id, project, actor, input.kind().name(), spec, question, decision, proposal, source, version, retryOf);
        var event = UUID.randomUUID();
        db.update("""
            INSERT INTO outbox_events(id,project_id,event_type,aggregate_type,aggregate_id,
                payload,ai_operation_id,max_attempts)
            VALUES (?,?,'ai.operation.ready','ai_operation',?,
                jsonb_build_object('event_id',?::text,'schema_version',1,'occurred_at',now(),'data','{}'::jsonb),?,?)
            """, event, project, id, event, id, maxAttempts);
        telemetry.submitted(id, input.kind());
    }

    void enqueueGitHub(UUID id,UUID project,UUID actor,Input input,int maxAttempts) {
        var publication=input instanceof GitHubPublication p?p:null;
        var reconciliation=input instanceof GitHubReconciliation r?r:null;
        UUID connection=publication!=null?publication.connectionId():reconciliation.connectionId();
        db.update("""
            INSERT INTO github_jobs(id,project_id,initiated_by,operation_type,connection_id,
                backlog_id,structure_revision,publication_job_id)
            VALUES (?,?,?,?,?,?,?,?)
            """,id,project,actor,input.kind().name(),connection,publication==null?null:publication.backlogId(),
                publication==null?null:publication.structureRevision(),reconciliation==null?null:reconciliation.publicationId());
        var event=UUID.randomUUID();
        db.update("""
            INSERT INTO outbox_events(id,project_id,event_type,aggregate_type,aggregate_id,
                payload,github_job_id,max_attempts)
            VALUES (?,?,'github.job.ready','github_job',?,
                jsonb_build_object('event_id',?::text,'schema_version',1,'occurred_at',now(),'data','{}'::jsonb),?,?)
            """,event,project,id,event,id,maxAttempts);
        telemetry.submitted(id, input.kind());
    }

    boolean activeGitHub(UUID project,Input input) {
        if (input instanceof GitHubPublication publication) return Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM github_jobs WHERE project_id=? AND connection_id=? AND backlog_id=?
                AND operation_type='github_publication' AND status IN ('queued','running'))
            """,Boolean.class,project,publication.connectionId(),publication.backlogId()));
        var reconciliation=(GitHubReconciliation)input;
        return Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM github_jobs WHERE project_id=? AND connection_id=?
                AND publication_job_id IS NOT DISTINCT FROM cast(? AS uuid)
                AND operation_type='github_reconciliation' AND status IN ('queued','running'))
            """,Boolean.class,project,reconciliation.connectionId(),reconciliation.publicationId()));
    }

    boolean indexPreviouslyQueued(UUID project,Indexing input) {
        return Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM ai_operations WHERE project_id=? AND source_version_id=?
                AND operation_type='context_indexing' AND stage IS NOT NULL)
            """,Boolean.class,project,input.versionId()));
    }

    boolean alreadyActive(UUID project, Input input) {
        UUID exact = switch (input) {
            case Decomposition d -> d.specificationId();
            case Chat c -> c.questionId();
            case Conflict c -> c.versionId();
            case Indexing i -> i.versionId();
            case GitHubPublication p -> p.backlogId();
            case GitHubReconciliation r -> r.publicationId();
        };
        return Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS (SELECT 1 FROM ai_operations WHERE project_id=? AND operation_type=?
              AND stage IS NOT NULL AND status IN ('queued','running')
              AND coalesce(specification_id,question_message_id,decision_version_id,source_version_id)=?)
            """, Boolean.class, project, input.kind().name(), exact));
    }

    Optional<Claim> claim(Set<Kind> kinds, UUID owner, int leaseSeconds) {
        if (kinds.isEmpty()) return Optional.empty();
        // Value list comes exclusively from the closed enum.
        String types = String.join(",", kinds.stream().sorted().map(k -> "'" + k.name() + "'").toList());
        List<Claim> picked = db.query("""
            SELECT e.id, coalesce(e.ai_operation_id,e.github_job_id) job_id, e.github_job_id IS NOT NULL github,
                e.project_id, e.claim_generation, e.retry_count=e.max_attempts exhausted
            FROM outbox_events e LEFT JOIN ai_operations a ON a.id=e.ai_operation_id
            LEFT JOIN github_jobs g ON g.id=e.github_job_id
            WHERE e.max_attempts IS NOT NULL AND coalesce(a.stage,g.stage) IS NOT NULL
              AND coalesce(a.status,g.status) IN ('queued','running')
              AND coalesce(a.operation_type,g.operation_type) IN (%s)
              AND ((e.status='pending' AND e.next_attempt_at<=clock_timestamp())
                   OR (e.status='processing' AND e.lease_until<=clock_timestamp()))
            ORDER BY CASE WHEN e.status='pending' THEN e.next_attempt_at ELSE e.lease_until END,e.id
            LIMIT 1 FOR UPDATE OF e SKIP LOCKED
            """.formatted(types), (r,n)->new Claim(uuid(r,"id"),uuid(r,"job_id"),uuid(r,"project_id"),
                owner,r.getLong("claim_generation"),r.getBoolean("exhausted"),r.getBoolean("github")));
        if (picked.isEmpty()) return Optional.empty();
        var c = picked.getFirst();
        if (c.generation() > 0) endAttempt(c.event(), c.generation(), "lease_expired", "LEASE_EXPIRED");
        if (c.exhausted()) {
            db.update("""
                UPDATE outbox_events SET status='failed',claim_owner=NULL,lease_until=NULL,failure_code='RETRY_EXHAUSTED'
                WHERE id=?
                """, c.event());
            failJob(c.job(), "RETRY_EXHAUSTED", true,c.github());
            return Optional.of(c);
        }
        db.update("""
            UPDATE outbox_events SET status='processing',claim_owner=?,lease_until=clock_timestamp()+?*interval '1 second',
              claim_generation=claim_generation+1,retry_count=retry_count+1 WHERE id=?
            """, owner, leaseSeconds, c.event());
        db.update("""
            INSERT INTO job_attempts(outbox_id,generation,worker_id,started_at) VALUES (?,?,?,clock_timestamp())
            """, c.event(), c.generation()+1, owner);
        db.update("""
            UPDATE %s SET status='running',stage='execute',started_at=coalesce(started_at,clock_timestamp()) WHERE id=?
            """.formatted(jobTable(c.github())), c.job());
        return Optional.of(new Claim(c.event(),c.job(),c.project(),owner,c.generation()+1,false,c.github()));
    }

    boolean recoverExpired() {
        var expired = db.query("""
            SELECT id,coalesce(ai_operation_id,github_job_id) job_id,github_job_id IS NOT NULL github,
                claim_generation,retry_count=max_attempts exhausted
            FROM outbox_events WHERE (ai_operation_id IS NOT NULL OR github_job_id IS NOT NULL) AND max_attempts IS NOT NULL
              AND status='processing' AND lease_until<=clock_timestamp()
            ORDER BY lease_until,id LIMIT 1 FOR UPDATE SKIP LOCKED
            """, (r,n)->new Expired(uuid(r,"id"),uuid(r,"job_id"),r.getLong("claim_generation"),
                r.getBoolean("exhausted"),r.getBoolean("github"))).stream().findFirst();
        if (expired.isEmpty()) return false;
        var event = expired.get();
        endAttempt(event.id(),event.generation(),"lease_expired","LEASE_EXPIRED");
        String state = event.exhausted() ? "failed" : "pending";
        String code = event.exhausted() ? "RETRY_EXHAUSTED" : "LEASE_EXPIRED";
        db.update("""
            UPDATE outbox_events SET status=?,failure_code=?,claim_owner=NULL,lease_until=NULL,
              next_attempt_at=clock_timestamp()+?*interval '1 second' WHERE id=?
            """,state,code,event.exhausted() ? 0 : retryDelay(event.generation()),event.id());
        if (event.exhausted()) failJob(event.job(),code,true,event.github());
        else db.update("UPDATE " + jobTable(event.github()) + " SET stage='retry_wait' WHERE id=?",event.job());
        return true;
    }

    private record Expired(UUID id, UUID job, long generation, boolean exhausted, boolean github) {}

    static int retryDelay(long generation) { return 1 << (int)Math.min(generation-1, 5); }

    boolean owns(Claim c) {
        return Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS (SELECT 1 FROM outbox_events WHERE id=? AND status='processing'
               AND claim_owner=? AND claim_generation=? AND lease_until>clock_timestamp())
            """, Boolean.class, c.event(), c.owner(), c.generation()));
    }

    boolean succeed(Claim c, Result result, OperationHandler.Usage.Counts usage) {
        if (!settle(c, "processed", null, 0)) return false;
        UUID id = java.util.Objects.requireNonNull(result.writer().persist());
        endAttempt(c.event(), c.generation(), "succeeded", null);
        if (c.github()) {
            db.update("""
                UPDATE github_jobs SET status='completed',stage='complete',result_id=?,finished_at=clock_timestamp()
                WHERE id=?
                """,id,c.job());
            return true;
        }
        addUsage(c, usage);
        db.update("""
            UPDATE ai_operations SET status='completed',stage='complete',result_id=?,finished_at=clock_timestamp(),
              duration_ms=greatest(0,extract(epoch from (clock_timestamp()-started_at))*1000)::bigint WHERE id=?
            """, id,c.job());
        return true;
    }

    String failure(Claim c, String code, boolean transientFailure, int maxAttempts, int delay,
                 OperationHandler.Usage.Counts usage) {
        return failure(c, code, transientFailure, false, maxAttempts, delay, usage, UUID.randomUUID());
    }

    String failure(Claim c, String code, boolean transientFailure, boolean explicitRecovery, int maxAttempts, int delay,
                   OperationHandler.Usage.Counts usage, UUID correlation) {
        boolean retry = transientFailure && c.generation() < maxAttempts;
        String failure = transientFailure && !retry ? "RETRY_EXHAUSTED" : code;
        if (!settle(c, retry ? "pending" : "failed", failure, retry ? delay : 0)) return null;
        endAttempt(c.event(), c.generation(), retry ? "retryable_failure" : "terminal_failure", code);
        if (!c.github()) addUsage(c, usage);
        if (retry) db.update("UPDATE " + jobTable(c.github()) + " SET stage='retry_wait' WHERE id=?",c.job());
        else failJob(c.job(), failure, transientFailure || explicitRecovery, c.github(), correlation);
        return retry ? "retry" : "failed";
    }

    void consumeDecompositionRetry(UUID original) {
        db.update("UPDATE ai_operations SET error_retryable=false WHERE id=?", original);
    }

    private void addUsage(Claim c, OperationHandler.Usage.Counts usage) {
        if (usage == null || usage.input() == null && usage.output() == null && usage.provider() == null) return;
        db.update("""
            UPDATE ai_operations SET input_tokens=coalesce(input_tokens+?,input_tokens,?),
              output_tokens=coalesce(output_tokens+?,output_tokens,?),provider=coalesce(?,provider),
              model_name=coalesce(?,model_name) WHERE id=?
            """,usage.input(),usage.input(),usage.output(),usage.output(),usage.provider(),usage.model(),c.job());
    }

    int budget(Claim c) {
        return db.queryForObject("SELECT max_attempts FROM outbox_events WHERE id=?", Integer.class, c.event());
    }

    private boolean settle(Claim c, String state, String code, int delay) {
        return db.update("""
            UPDATE outbox_events SET status=?,failure_code=?,claim_owner=NULL,lease_until=NULL,
                processed_at=CASE WHEN ?='processed' THEN clock_timestamp() ELSE NULL END,
                next_attempt_at=clock_timestamp()+?*interval '1 second'
            WHERE id=? AND status='processing' AND claim_owner=? AND claim_generation=?
                AND lease_until>clock_timestamp()
            """, state, code, state, delay, c.event(), c.owner(), c.generation()) == 1;
    }

    private void endAttempt(UUID event, long generation, String outcome, String code) {
        db.update("""
            UPDATE job_attempts SET outcome=?,failure_code=?,finished_at=clock_timestamp()
            WHERE outbox_id=? AND generation=? AND outcome='running'
            """, outcome, code, event, generation);
    }

    private static String jobTable(boolean github) { return github?"github_jobs":"ai_operations"; }

    private void failJob(UUID job, String code, boolean retryable,boolean github) {
        failJob(job, code, retryable, github, UUID.randomUUID());
    }

    private void failJob(UUID job, String code, boolean retryable,boolean github, UUID correlation) {
        if (github) {
            db.update("""
                UPDATE github_jobs SET status='failed',stage='failed',error_code=?,error_retryable=?,
                    error_correlation_id=?,finished_at=clock_timestamp() WHERE id=?
                """,code,retryable,correlation,job);
            return;
        }
        db.update("""
            UPDATE ai_operations SET status='failed',stage='failed',error_message=?,error_code=?,
                error_retryable=?,error_correlation_id=?,finished_at=clock_timestamp(),
                duration_ms=greatest(0,extract(epoch from (clock_timestamp()-started_at))*1000)::bigint WHERE id=?
            """,code,code,retryable,correlation,job);
    }
}

package com.teamai.orchestrator.planning.backlog;

import com.teamai.orchestrator.ai.AiProviders.Specification;
import com.teamai.orchestrator.planning.backlog.BacklogGraph.Edge;
import com.teamai.orchestrator.planning.backlog.BacklogGraph.Structure;
import com.teamai.orchestrator.planning.backlog.BacklogGraph.Task;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
class BacklogStore {
    private static final String FILTER = " WHERE project_id=? AND (cast(? AS uuid) IS NULL OR specification_id=?)";
    private final JdbcTemplate db;
    private final ObjectMapper json;

    BacklogStore(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    record Summary(UUID id, UUID specificationId, int version, int revision, int structureRevision,
                   Integer approvedStructureRevision, Instant approvedAt, UUID approvedBy, Instant createdAt,
                   UUID originOperationId, String status, String publicationState) {}

    record Review(String outcome, int structureRevision, Instant reviewedAt, Integer correctionsCount, Long activeReviewDurationMs) {}
    record Replay(byte[] digest, JsonNode body, int httpStatus, String location) {}

    private static UUID uuid(ResultSet r, String field) throws SQLException { return r.getObject(field, UUID.class); }
    private static Instant instant(ResultSet r, String field) throws SQLException {
        var time = r.getTimestamp(field);
        return time == null ? null : time.toInstant();
    }

    private static final RowMapper<Summary> SUMMARY = (r,n) -> {
        String status = r.getString("status");
        String publication = status.equals("published") ? "complete" :
                r.getTimestamp("publication_confirmed_at") != null ? "partial" :
                r.getTimestamp("publication_frozen_at") != null ? "pending" : "none";
        return new Summary(uuid(r,"id"),uuid(r,"specification_id"),r.getInt("version"),r.getInt("revision"),
                r.getInt("structure_revision"),r.getObject("approved_structure_revision",Integer.class),
                instant(r,"approved_at"),uuid(r,"approved_by"),instant(r,"created_at"),uuid(r,"origin_operation_id"),status,publication);
    };

    void requireSpecification(UUID project, UUID id) {
        boolean exists = Boolean.TRUE.equals(db.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM specifications WHERE project_id=? AND id=?)",Boolean.class,project,id));
        if (!exists) throw BacklogGraph.missing();
    }

    Optional<Specification> specification(UUID project, UUID id) {
        return db.query("""
            SELECT id,version,title,content FROM specifications WHERE project_id=? AND id=?
            """, (r,n)->new Specification(uuid(r,"id"),r.getInt("version"),r.getString("title"),r.getString("content")),
                project,id).stream().findFirst();
    }

    Summary get(UUID project, UUID id, boolean lock) {
        return db.query("SELECT * FROM backlogs WHERE project_id=? AND id=?" + (lock ? " FOR UPDATE" : ""),
                SUMMARY,project,id).stream().findFirst().orElseThrow(BacklogGraph::missing);
    }

    List<Summary> list(UUID project, UUID spec, int limit, long offset) {
        return db.query("SELECT * FROM backlogs" + FILTER + " ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",
                SUMMARY,project,spec,spec,limit,offset);
    }

    long count(UUID project, UUID spec) {
        return db.queryForObject("SELECT count(*) FROM backlogs" + FILTER,Long.class,project,spec,spec);
    }

    BacklogGraph graph(UUID id) {
        var tasks = db.query("""
            SELECT * FROM tasks WHERE backlog_id=? ORDER BY sort_order,id
            """, (r,n)->new Task(uuid(r,"id"),new Structure(r.getString("task_type"),r.getString("title"),r.getString("description"),
                r.getString("acceptance_criteria"),uuid(r,"parent_task_id"),r.getInt("priority"),r.getInt("sort_order"),
                Arrays.asList((String[])r.getArray("requirement_references").getArray())),r.getString("status")),id);
        var edges = db.query("""
            SELECT * FROM task_dependencies WHERE backlog_id=? ORDER BY blocking_task_id,blocked_task_id
            """, (r,n)->new Edge(uuid(r,"blocking_task_id"),uuid(r,"blocked_task_id")),id);
        return new BacklogGraph(tasks,edges);
    }

    Optional<BacklogGraph> baseline(UUID project, UUID id) {
        return db.query("""
            SELECT tasks,dependencies FROM backlog_generated_baselines WHERE project_id=? AND backlog_id=?
            """,(r,n)->new BacklogGraph(json.readValue(r.getString("tasks"),new TypeReference<List<Task>>() {}),
                json.readValue(r.getString("dependencies"),new TypeReference<List<Edge>>() {})),project,id).stream().findFirst();
    }

    UUID install(UUID project, UUID spec, UUID operation, BacklogGraph graph) {
        UUID id = UUID.randomUUID();
        // OPS-01 takes the project lock in settlement before invoking the writer.
        db.update("""
            INSERT INTO backlogs(id,project_id,specification_id,version,origin_operation_id)
            SELECT ?,?,?,coalesce(max(version),0)+1,? FROM backlogs WHERE specification_id=?
            """,id,project,spec,operation,spec);
        // Provider output order need not be topological. The verified graph is checked at commit.
        db.execute("SET CONSTRAINTS fk_task_parent_same_backlog DEFERRED");
        graph.tasks().forEach(task -> insertTask(id,task));
        graph.dependencies().forEach(edge -> insertEdge(id,edge));
        db.update("""
            INSERT INTO backlog_generated_baselines(backlog_id,project_id,tasks,dependencies)
            VALUES (?,?,?::jsonb,?::jsonb)
            """,id,project,json.writeValueAsString(graph.tasks()),json.writeValueAsString(graph.dependencies()));
        return id;
    }

    void insertTask(UUID backlog, Task task) {
        var s = task.structure();
        db.update("""
            INSERT INTO tasks(id,backlog_id,task_type,title,description,acceptance_criteria,parent_task_id,
                priority,sort_order,requirement_references,status) VALUES (?,?,?,?,?,?,?,?,?,?,?)
            """,task.id(),backlog,s.type(),s.title(),s.description(),s.acceptanceCriteria(),s.parentTaskId(),
                s.priority(),s.sortOrder(),s.requirementReferences().toArray(String[]::new),task.status());
    }

    void replaceTask(UUID backlog, Task task) {
        var s = task.structure();
        db.update("""
            UPDATE tasks SET task_type=?,title=?,description=?,acceptance_criteria=?,parent_task_id=?,
                priority=?,sort_order=?,requirement_references=?,updated_at=clock_timestamp()
            WHERE backlog_id=? AND id=?
            """,s.type(),s.title(),s.description(),s.acceptanceCriteria(),s.parentTaskId(),
                s.priority(),s.sortOrder(),s.requirementReferences().toArray(String[]::new),backlog,task.id());
    }

    void deleteTask(UUID backlog, UUID task) {
        db.update("DELETE FROM tasks WHERE backlog_id=? AND id=?",backlog,task);
    }

    void replaceEdges(UUID backlog, List<Edge> edges) {
        db.update("DELETE FROM task_dependencies WHERE backlog_id=?",backlog);
        edges.forEach(edge -> insertEdge(backlog,edge));
    }

    private void insertEdge(UUID backlog, Edge edge) {
        db.update("INSERT INTO task_dependencies(backlog_id,blocking_task_id,blocked_task_id) VALUES (?,?,?)",
                backlog,edge.blockingTaskId(),edge.blockedTaskId());
    }

    void structuralRevision(Summary current) {
        requireUpdate(db.update("""
            UPDATE backlogs SET revision=revision+1,structure_revision=structure_revision+1,
              status='draft',approved_at=NULL,approved_by=NULL,approved_structure_revision=NULL
            WHERE id=? AND revision=?
            """,current.id(),current.revision()));
    }

    void workflowRevision(Summary current) {
        requireUpdate(db.update("UPDATE backlogs SET revision=revision+1 WHERE id=? AND revision=?",
                current.id(),current.revision()));
    }

    void reviewRevision(Summary current, UUID owner, boolean approve) {
        requireUpdate(approve ? db.update("""
            UPDATE backlogs SET revision=revision+1,status='approved',approved_at=clock_timestamp(),
              approved_by=?,approved_structure_revision=structure_revision WHERE id=? AND revision=?
            """,owner,current.id(),current.revision()) : db.update("""
            UPDATE backlogs SET revision=revision+1,status='rejected',approved_at=NULL,approved_by=NULL,
              approved_structure_revision=NULL WHERE id=? AND revision=?
            """,current.id(),current.revision()));
    }

    private static void requireUpdate(int count) {
        if (count != 1) throw Backlogs.stale();
    }

    void recordReview(UUID project, Summary current, UUID actor, String outcome, String reason, Integer corrections) {
        db.update("""
            INSERT INTO backlog_review_history(project_id,backlog_id,actor_id,revision,structure_revision,
              outcome,reason,corrections_count,recorded_at)
            VALUES (?,?,?,?,?,?,?,?,coalesce(?,clock_timestamp()))
            """,project,current.id(),actor,current.revision(),current.structureRevision(),
                outcome,reason,corrections,current.approvedAt() == null ? null : java.sql.Timestamp.from(current.approvedAt()));
    }

    Review effectiveReview(UUID project, UUID id) {
        return db.query("""
            SELECT * FROM v_effective_backlog_reviews WHERE project_id=? AND backlog_id=?
            """,(r,n)->new Review(r.getString("outcome"),r.getInt("structure_revision"),instant(r,"recorded_at"),
                r.getObject("corrections_count",Integer.class),r.getObject("active_review_duration_ms",Long.class)),
                project,id).stream().findFirst().orElse(null);
    }

    void transition(UUID project, Summary current, UUID actor, Task task, String next) {
        db.update("UPDATE tasks SET status=?,updated_at=clock_timestamp() WHERE backlog_id=? AND id=?",
                next,current.id(),task.id());
        db.update("""
            INSERT INTO backlog_task_status_history(project_id,backlog_id,task_id,actor_id,revision,
              structure_revision,previous_status,next_status) VALUES (?,?,?,?,?,?,?,?)
            """,project,current.id(),task.id(),actor,current.revision(),current.structureRevision(),task.status(),next);
    }

    Optional<Replay> replay(UUID project, UUID actor, UUID backlog, String action, String key) {
        return db.query("""
            SELECT request_digest,response_snapshot,response_status,response_location FROM job_idempotency
            WHERE project_id=? AND actor_id=? AND target_id=? AND operation_type=? AND target_type='backlog'
                AND idempotency_key=?
            """,(r,n)->new Replay(r.getBytes("request_digest"),json.readTree(r.getString("response_snapshot")),
                r.getInt("response_status"),r.getString("response_location")),project,actor,backlog,action,key).stream().findFirst();
    }

    void remember(UUID project, UUID actor, UUID backlog, String action, String key, byte[] digest,
                  JsonNode response, int status, String location) {
        db.update("""
            INSERT INTO job_idempotency(project_id,actor_id,target_id,operation_type,target_type,idempotency_key,
                request_digest,response_snapshot,response_status,response_location,response_ref,expires_at)
            VALUES (?,?,?,?,'backlog',?,?,?::jsonb,?,?,?,now()+interval '24 hours')
            """,project,actor,backlog,action,key,digest,json.writeValueAsString(response),status,location,backlog);
    }
}

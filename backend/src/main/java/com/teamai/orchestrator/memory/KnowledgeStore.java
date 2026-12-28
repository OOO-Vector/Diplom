package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.core.api.PageResponse;
import com.teamai.orchestrator.core.application.ProjectService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
class KnowledgeStore {
    private static final String DESCRIBE = """
            SELECT v.*,s.source_type,s.specification_id,s.task_id,s.backlog_id,s.decision_id AS origin_decision,
                   j.id operation_id,j.status operation_status,g.embedding_model,g.dimensions
            FROM knowledge_sources s JOIN knowledge_source_versions v ON v.source_id=s.id AND v.project_id=s.project_id
            LEFT JOIN LATERAL (
                SELECT id,status FROM ai_operations a WHERE a.project_id=v.project_id AND a.source_id=v.source_id
                    AND a.source_version_id=v.id AND a.operation_type='context_indexing' AND a.stage IS NOT NULL
                ORDER BY a.created_at DESC,a.id DESC LIMIT 1
            ) j ON TRUE
            LEFT JOIN knowledge_index_generations g ON g.id=v.active_generation_id
            """;

    // Active task snapshots follow structural writes; the task FK cannot be retained after deletion.
    static final String ELIGIBLE = """
            s.retired_at IS NULL AND s.source_type IN ('specification','manual','task','decision')
            AND ((s.source_type <> 'decision' AND v.version=(SELECT max(x.version) FROM knowledge_source_versions x WHERE x.source_id=s.id))
              OR (s.source_type='decision' AND EXISTS (
                 SELECT 1 FROM architectural_decisions d JOIN decision_versions dv
                     ON dv.project_id=d.project_id AND dv.decision_id=d.id AND dv.id=d.current_approved_version_id
                 WHERE d.project_id=v.project_id AND d.id=s.decision_id AND dv.id=v.decision_version_id
                       AND dv.version_status='accepted')))
            """;
    private static final String LATEST =
            " AND v.version=(SELECT max(x.version) FROM knowledge_source_versions x WHERE x.source_id=s.id)";

    private final JdbcTemplate db;
    KnowledgeStore(JdbcTemplate db) { this.db=db; }

    record Version(UUID id,UUID sourceId,int version,String title,Instant createdAt,UUID createdBy,String sourceType,
                   String indexStatus,UUID indexOperationId,String embeddingModel,Integer embeddingDimensions,
                   Map<String,Object> provenance) {}
    record Source(UUID id,String sourceType,Version latestVersion) {}
    record Fragment(UUID id,int index,String text) {}
    record Stored(Version version,String text) {}
    record Indexed(String text,int tokens,AiVector vector) {}
    record AiVector(String literal) {}

    record PendingIndex(UUID project,UUID owner,UUID source,UUID version) {}

    @Transactional(readOnly=true,timeout=5)
    List<PendingIndex> pendingSystemIndexes(int projectLimit,int limit) {
        return db.query("""
            WITH unfinished AS (
                SELECT project_id,count(*) AS jobs FROM (
                    SELECT project_id FROM ai_operations WHERE stage IS NOT NULL AND status IN ('queued','running')
                    UNION ALL
                    SELECT project_id FROM github_jobs WHERE status IN ('queued','running')
                ) jobs GROUP BY project_id
            ), next_per_project AS (
                SELECT DISTINCT ON (v.project_id) v.project_id,m.user_id owner_id,v.source_id,v.id,v.created_at
                FROM knowledge_source_versions v JOIN knowledge_sources s ON s.id=v.source_id AND s.project_id=v.project_id
                JOIN projects p ON p.id=v.project_id AND p.status='active'
                JOIN project_members m ON m.project_id=v.project_id AND m.role='owner'
                JOIN users u ON u.id=m.user_id AND u.is_active
                LEFT JOIN unfinished jobs ON jobs.project_id=v.project_id
                WHERE v.active_generation_id IS NULL AND s.source_type IN ('specification','task','decision')
                    AND coalesce(jobs.jobs,0) < ? AND %s
                    AND NOT EXISTS (SELECT 1 FROM ai_operations a WHERE a.source_version_id=v.id AND a.project_id=v.project_id
                        AND a.operation_type='context_indexing' AND a.stage IS NOT NULL)
                ORDER BY v.project_id,v.created_at,v.id
            )
            SELECT * FROM next_per_project ORDER BY created_at,id LIMIT ?
            """.formatted(ELIGIBLE),(r,n)->new PendingIndex(uuid(r,"project_id"),uuid(r,"owner_id"),
                uuid(r,"source_id"),uuid(r,"id")),projectLimit,limit);
    }

    PageResponse<Source> sources(UUID project,String type,int page,int size) {
        long offset=ProjectService.page(page,size).getOffset();
        String conditions=" WHERE s.project_id=? AND s.retired_at IS NULL AND (cast(? AS text) IS NULL OR s.source_type=?)"+LATEST;
        long total=db.queryForObject("""
            SELECT count(*) FROM knowledge_sources s JOIN knowledge_source_versions v ON v.source_id=s.id
            """+conditions,Long.class,project,type,type);
        var items=db.query(DESCRIBE+conditions+" ORDER BY v.created_at DESC,s.id DESC LIMIT ? OFFSET ?",
                (r,n)->source(r),project,type,type,size,offset);
        return PageResponse.of(items,page,size,total);
    }

    Source source(UUID project,UUID id) {
        return db.query(DESCRIBE+" WHERE s.project_id=? AND s.id=?"+LATEST,(r,n)->source(r),project,id)
                .stream().findFirst().orElseThrow(MemoryAccess::missing);
    }

    PageResponse<Version> versions(UUID project,UUID source,int page,int size) {
        long offset=ProjectService.page(page,size).getOffset();
        source(project,source);
        long total=db.queryForObject("SELECT count(*) FROM knowledge_source_versions WHERE project_id=? AND source_id=?",
                Long.class,project,source);
        return PageResponse.of(db.query(DESCRIBE+" WHERE v.project_id=? AND v.source_id=? ORDER BY v.version DESC LIMIT ? OFFSET ?",
                (r,n)->version(r),project,source,size,offset),page,size,total);
    }

    Stored stored(UUID project,UUID source,UUID version) {
        return db.query(DESCRIBE+" WHERE v.project_id=? AND v.source_id=? AND v.id=?",
                (r,n)->new Stored(version(r),r.getString("content")),project,source,version)
                .stream().findFirst().orElseThrow(MemoryAccess::missing);
    }

    Fragment fragment(UUID project,UUID source,UUID version,UUID chunk) {
        return db.query("""
                SELECT id,chunk_index,content FROM knowledge_chunks WHERE project_id=? AND source_id=? AND source_version_id=? AND id=?
                """,(r,n)->new Fragment(uuid(r,"id"),r.getInt("chunk_index"),r.getString("content")),project,source,version,chunk)
                .stream().findFirst().orElseThrow(MemoryAccess::missing);
    }

    boolean indexable(UUID project,UUID source,UUID version) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM knowledge_sources s JOIN knowledge_source_versions v ON v.source_id=s.id
                    WHERE v.project_id=? AND s.id=? AND v.id=? AND %s)
                """.formatted(ELIGIBLE),Boolean.class,project,source,version));
    }

    UUID manual(UUID project,UUID actor,UUID source,String title,String content) {
        UUID id=UUID.randomUUID();
        db.update("""
            INSERT INTO knowledge_source_versions(id,project_id,source_id,version,title,content,created_by)
            SELECT ?,?,?,coalesce(max(version),0)+1,?,?,? FROM knowledge_source_versions WHERE source_id=?
            """,id,project,source,title,content,actor,source);
        return id;
    }

    void createManual(UUID project,UUID source,String title) {
        db.update("INSERT INTO knowledge_sources(id,project_id,source_type,title) VALUES (?,?,'manual',?)",source,project,title);
    }

    UUID activate(UUID project,UUID source,UUID version,UUID operation,List<Indexed> chunks) {
        if (!indexable(project,source,version)) throw MemoryAccess.conflict("INVALID_STATE");
        db.update("""
                INSERT INTO knowledge_index_generations(id,project_id,source_id,source_version_id,embedding_model,dimensions,chunk_count)
                VALUES (?,?,?,?,'text-embedding-3-small',1536,?)
                """,operation,project,source,version,chunks.size());
        db.batchUpdate("""
                INSERT INTO knowledge_chunks(id,project_id,source_id,source_version_id,generation_id,chunk_index,
                    content,token_count,embedding,embedding_model)
                VALUES (?,?,?,?,?,?,?,?,?::vector,'text-embedding-3-small')
                """,java.util.stream.IntStream.range(0,chunks.size()).boxed().toList(),32,(statement,position)->{
            var chunk=chunks.get(position);
            statement.setObject(1,UUID.randomUUID());
            statement.setObject(2,project);
            statement.setObject(3,source);
            statement.setObject(4,version);
            statement.setObject(5,operation);
            statement.setInt(6,position);
            statement.setString(7,chunk.text);
            statement.setInt(8,chunk.tokens);
            statement.setString(9,chunk.vector.literal);
        });
        db.update("UPDATE knowledge_source_versions SET active_generation_id=? WHERE project_id=? AND source_id=? AND id=?",
                operation,project,source,version);
        return version;
    }

    private static Source source(ResultSet row) throws SQLException {
        var version=version(row);
        return new Source(version.sourceId,version.sourceType,version);
    }

    private static Version version(ResultSet row) throws SQLException {
        Map<String,Object> provenance=new LinkedHashMap<>();
        put(provenance,"specificationId",uuid(row,"specification_id"));
        put(provenance,"taskId",uuid(row,"task_id"));
        put(provenance,"backlogId",uuid(row,"backlog_id"));
        put(provenance,"taskRevision",row.getObject("task_revision",Integer.class));
        put(provenance,"decisionId",uuid(row,"origin_decision"));
        put(provenance,"decisionVersionId",uuid(row,"decision_version_id"));
        String status=java.util.Objects.requireNonNullElse(row.getString("operation_status"),"queued");
        String state=switch (status) {
            case "running" -> "processing";
            case "failed" -> "failed";
            case "completed" -> row.getObject("active_generation_id")==null?"failed":"indexed";
            default -> "pending";
        };
        return new Version(uuid(row,"id"),uuid(row,"source_id"),row.getInt("version"),row.getString("title"),
                time(row,"created_at"),uuid(row,"created_by"),row.getString("source_type"),state,uuid(row,"operation_id"),
                row.getString("embedding_model"),row.getObject("dimensions",Integer.class),Map.copyOf(provenance));
    }

    private static void put(Map<String,Object> payload,String key,Object value) { if (value!=null) payload.put(key,value); }
    static UUID uuid(ResultSet row,String name) throws SQLException { return row.getObject(name,UUID.class); }
    static Instant time(ResultSet row,String name) throws SQLException {
        var value=row.getTimestamp(name);
        return value==null?null:value.toInstant();
    }
}

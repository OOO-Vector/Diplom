package com.teamai.orchestrator.memory;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.teamai.orchestrator.core.api.PageResponse;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.core.application.ProjectService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static com.teamai.orchestrator.memory.KnowledgeStore.time;
import static com.teamai.orchestrator.memory.KnowledgeStore.uuid;

@Service
@Transactional(isolation=Isolation.REPEATABLE_READ,readOnly=true)
class Decisions {
    private static final String SUMMARY="""
            SELECT d.*,(SELECT v.id FROM decision_versions v WHERE v.decision_id=d.id ORDER BY v.version DESC LIMIT 1) latest
            FROM architectural_decisions d
            """;
    private static final String VERSION="""
            SELECT v.*,coalesce((SELECT jsonb_agg(jsonb_strip_nulls(jsonb_build_object(
                    'sourceId',s.source_id,'sourceVersionId',s.source_version_id,'chunkId',s.chunk_id)) ORDER BY s.position)
                FROM adr_proposal_sources s WHERE s.decision_version_id=v.id),'[]'::jsonb) references_json
            FROM decision_versions v
            """;
    private final JdbcTemplate db;
    private final KnowledgeStore knowledge;
    private final MemoryAccess access;
    private final MemoryCommands commands;
    private final ObjectMapper json;

    Decisions(JdbcTemplate db,KnowledgeStore knowledge,MemoryAccess access,MemoryCommands commands,ObjectMapper json) {
        this.db=db; this.knowledge=knowledge; this.access=access; this.commands=commands; this.json=json;
    }

    record Summary(UUID id,String decisionKey,String title,int revision,UUID currentApprovedVersionId,UUID latestVersionId,Instant updatedAt) {}
    record Reference(UUID sourceId,UUID sourceVersionId,@JsonInclude(JsonInclude.Include.NON_NULL) UUID chunkId) {}
    record Proposal(String title,String context,String decision,String rationale,String consequences,List<Reference> sourceReferences) {}
    record Version(UUID id,UUID decisionId,int version,String title,String context,String decision,String rationale,String consequences,
                   List<Reference> sourceReferences,String status,Instant createdAt,UUID createdBy,Instant reviewedAt,UUID reviewedBy) {}

    @Transactional
    public MemoryCommands.Response create(UUID project,String key,Proposal input) {
        UUID actor=access.check(project,true);
        var command=commands.key(project,actor,"create_decision",project,key,input);
        var replay=commands.replay(command);
        if (replay.isPresent()) return replay.get();
        UUID id=UUID.randomUUID();
        long next=db.queryForObject("""
                SELECT coalesce(max(substring(decision_key from 5)::bigint),0)+1 FROM architectural_decisions
                WHERE project_id=? AND decision_key ~ '^ADR-[0-9]{1,18}$'
                """,Long.class,project);
        db.update("INSERT INTO architectural_decisions(id,project_id,decision_key,title,created_by) VALUES (?,?,?,?,?)",
                id,project,String.format(Locale.ROOT,"ADR-%04d",next),input.title,actor);
        return persist(project,id,actor,input,command);
    }

    @Transactional
    public MemoryCommands.Response append(UUID project,UUID decision,String match,String key,Proposal input) {
        UUID actor=access.check(project,true);
        int expected=MemoryCommands.revision(match);
        var command=commands.key(project,actor,"create_decision_version",decision,key,List.of(expected,input));
        var replay=commands.replay(command);
        if (replay.isPresent()) return replay.get();
        var summary=summary(project,decision,true);
        if (summary.revision!=expected) throw new CoreException(412,"STALE_REVISION","Decision revision changed");
        int changed=db.update("""
                UPDATE architectural_decisions SET title=?,revision=revision+1,updated_at=clock_timestamp()
                WHERE project_id=? AND id=? AND revision=?
                """,input.title,project,decision,expected);
        if (changed!=1) throw new CoreException(412,"STALE_REVISION","Decision revision changed");
        return persist(project,decision,actor,input,command);
    }

    private MemoryCommands.Response persist(UUID project,UUID decision,UUID actor,Proposal input,MemoryCommands.Key command) {
        for (var reference : input.sourceReferences) {
            knowledge.stored(project,reference.sourceId,reference.sourceVersionId);
            if (reference.chunkId!=null) knowledge.fragment(project,reference.sourceId,reference.sourceVersionId,reference.chunkId);
        }
        UUID newVersion=UUID.randomUUID();
        db.update("""
                INSERT INTO decision_versions(id,project_id,decision_id,version,title,context_text,decision_text,
                     rationale,consequences,created_by,proposal_source_count)
                SELECT ?,?,?,coalesce(max(version),0)+1,?,?,?,?,?,?,? FROM decision_versions WHERE decision_id=?
                """,newVersion,project,decision,input.title,input.context,input.decision,input.rationale,input.consequences,actor,input.sourceReferences.size(),decision);
        for (int i=0;i<input.sourceReferences.size();i++) {
            var ref=input.sourceReferences.get(i);
            db.update("""
                    INSERT INTO adr_proposal_sources(project_id,decision_id,decision_version_id,position,source_id,source_version_id,chunk_id)
                    VALUES (?,?,?,?,?,?,?)
                    """,project,decision,newVersion,i,ref.sourceId,ref.sourceVersionId,ref.chunkId);
        }
        String path="/api/v1/projects/"+project+"/decisions/"+decision+"/versions/"+newVersion;
        return commands.remember(command,version(project,decision,newVersion),path,newVersion);
    }

    public PageResponse<Summary> list(UUID project,boolean current,int page,int size) {
        access.check(project,false);
        long offset=ProjectService.page(page,size).getOffset();
        String conditions=" WHERE d.project_id=? AND (NOT ? OR d.current_approved_version_id IS NOT NULL)";
        long total=db.queryForObject("SELECT count(*) FROM architectural_decisions d"+conditions,Long.class,project,current);
        return PageResponse.of(db.query(SUMMARY+conditions+" ORDER BY d.updated_at DESC,d.id DESC LIMIT ? OFFSET ?",
                (r,n)->summary(r),project,current,size,offset),page,size,total);
    }

    public Summary get(UUID project,UUID decision) {
        access.check(project,false);
        return summary(project,decision,false);
    }

    public PageResponse<Version> versions(UUID project,UUID decision,int page,int size) {
        access.check(project,false);
        summary(project,decision,false);
        long offset=ProjectService.page(page,size).getOffset();
        long total=db.queryForObject("SELECT count(*) FROM decision_versions WHERE decision_id=? AND project_id=?",Long.class,decision,project);
        return PageResponse.of(db.query(VERSION+" WHERE v.project_id=? AND v.decision_id=? ORDER BY v.version DESC LIMIT ? OFFSET ?",
                (r,n)->version(r),project,decision,size,offset),page,size,total);
    }

    public Version getVersion(UUID project,UUID decision,UUID version) {
        access.check(project,false);
        return version(project,decision,version);
    }

    private Version version(UUID project,UUID decision,UUID version) {
        return db.query(VERSION+" WHERE v.project_id=? AND v.decision_id=? AND v.id=?",(r,n)->version(r),
                project,decision,version).stream().findFirst().orElseThrow(MemoryAccess::missing);
    }

    private Summary summary(UUID project,UUID decision,boolean lock) {
        return db.query(SUMMARY+" WHERE d.project_id=? AND d.id=?"+(lock?" FOR UPDATE OF d":""),
                (r,n)->summary(r),project,decision).stream().findFirst().orElseThrow(MemoryAccess::missing);
    }

    private static Summary summary(ResultSet row) throws SQLException {
        return new Summary(uuid(row,"id"),row.getString("decision_key"),row.getString("title"),row.getInt("revision"),
                uuid(row,"current_approved_version_id"),uuid(row,"latest"),time(row,"updated_at"));
    }

    private Version version(ResultSet row) throws SQLException {
        return new Version(uuid(row,"id"),uuid(row,"decision_id"),row.getInt("version"),row.getString("title"),
                row.getString("context_text"),row.getString("decision_text"),row.getString("rationale"),
                row.getString("consequences"),
                json.readValue(row.getString("references_json"),new tools.jackson.core.type.TypeReference<List<Reference>>() {}),
                row.getString("version_status"),time(row,"created_at"),uuid(row,"created_by"),
                time(row,"reviewed_at"),uuid(row,"reviewed_by"));
    }
}

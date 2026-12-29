package com.teamai.orchestrator.github;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.teamai.orchestrator.core.api.PageResponse;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.core.application.ProjectService;
import com.teamai.orchestrator.operations.OperationHandler;
import com.teamai.orchestrator.operations.OperationView;
import com.teamai.orchestrator.operations.Operations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import static com.teamai.orchestrator.github.GitHubConnections.instant;
import static com.teamai.orchestrator.github.GitHubScope.*;

@Service
class GitHubPublications {
    private static final String MAPPING = """
            SELECT i.* FROM github_issues i JOIN github_connections c
                ON c.project_id=i.project_id AND c.id=i.connection_id
            """;
    private final JdbcTemplate db;
    private final GitHubScope scope;
    private final GitHubConnections connections;
    private final Operations operations;
    private final ObjectMapper json;

    GitHubPublications(JdbcTemplate db,GitHubScope scope,GitHubConnections connections,Operations operations,ObjectMapper json) {
        this.db=db;
        this.scope=scope;
        this.connections=connections;
        this.operations=operations;
        this.json=json;
    }

    record Backlog(int revision,int structure,Integer approved,String status,UUID connection,Instant frozen,Instant confirmed) {}
    record Job(UUID id,UUID connection,UUID backlog,int structure,String status,int taskCount,int relationshipCount,boolean released) {}
    record Task(UUID id,String title,String description,String acceptanceCriteria) {}
    record Edge(String kind,UUID from,UUID to) {}
    record Relationship(String kind,UUID fromTaskId,UUID toTaskId,String syncState,
                        @JsonInclude(JsonInclude.Include.NON_NULL) OperationView.Error error) {}
    record Mapping(UUID taskId,UUID backlogId,UUID connectionId,String repositoryId,String issueId,Integer issueNumber,
                   String issueUrl,String remoteState,String syncState,Instant lastSyncedAt,
                   @JsonInclude(JsonInclude.Include.NON_NULL) OperationView.Error error) {}
    record IssueEffect(UUID id,String state,Mapping mapping) {
        boolean confirmed() { return state.equals("confirmed"); }
        GitHubClient.Issue issue() {
            return new GitHubClient.Issue(Long.parseLong(mapping.issueId),mapping.issueNumber,mapping.issueUrl,
                    mapping.remoteState,mapping.lastSyncedAt);
        }
    }
    record Publication(UUID id,UUID operationId,UUID backlogId,int structureRevision,String status,
                       List<Mapping> issues,List<Relationship> relationships,String backlogPublicationState,
                       int publishableTaskCount,int confirmedTaskCount,int requiredRelationshipCount,int confirmedRelationshipCount) {}

    @Transactional
    public OperationView publish(UUID project,UUID id,List<UUID> taskIds,String match,String key) {
        scope.check(project,scope.actor(),true,false);
        int expected=revision(match);
        if (taskIds.isEmpty() || taskIds.size()>100 || new HashSet<>(taskIds).size()!=taskIds.size()) throw CoreException.invalid();
        var tasks=taskIds.stream().sorted().toList();
        var digest=GitHubSecrets.digest(json.writeValueAsBytes(List.of(id,expected,tasks)));
        var replay=operations.githubReplay(project,OperationHandler.Kind.github_publication,id,key,digest);
        if (replay.isPresent()) return replay.get();

        var backlog=backlog(project,id,true);
        expect(backlog.revision,expected);
        if (!List.of("approved","published").contains(backlog.status) || backlog.approved==null || backlog.approved!=backlog.structure)
            throw conflict("BACKLOG_NOT_APPROVED");
        var conn=active(project);
        UUID connection=conn.view().id();
        if (backlog.frozen!=null && !connection.equals(backlog.connection)) throw conflict("CONNECTION_INACTIVE");
        long repository=conn.repository().id();
        var all=taskIds(id);
        if (!all.containsAll(tasks)) throw missing();
        if (activeJob(project,connection)) throw conflict("PUBLICATION_IN_FLIGHT");

        var edges=edges(id);
        var selected=new HashSet<>(tasks);
        for (var edge : edges) {
            if (selected.contains(edge.to) && !selected.contains(edge.from)
                    && mapping(project,repository,edge.from).filter(IssueEffect::confirmed).isEmpty())
                throw conflict("RELATIONSHIP_TARGET_MISSING");
        }

        var operation=operations.submitGitHub(project,new OperationHandler.GitHubPublication(connection,id,backlog.structure),id,key,digest);
        db.update("""
                UPDATE github_jobs SET publishable_task_count=?,required_relationship_count=? WHERE id=?
                """,all.size(),edges.size(),operation.id());
        if (backlog.frozen==null) db.update("""
                UPDATE backlogs SET publication_frozen_at=clock_timestamp(),publication_connection_id=?,revision=revision+1
                WHERE id=? AND revision=?
                """,connection,id,expected);
        for (UUID task : tasks) {
            db.update("INSERT INTO github_publication_items(project_id,publication_id,task_id) VALUES (?,?,?)",project,operation.id(),task);
            if (mapping(project,repository,task).isEmpty()) db.update("""
                INSERT INTO github_issues(id,project_id,connection_id,backlog_id,task_id) VALUES (?,?,?,?,?)
                """,UUID.randomUUID(),project,connection,id,task);
        }
        for (var edge : edges) {
            db.update("""
                INSERT INTO github_relationship_effects(project_id,connection_id,backlog_id,structure_revision,
                    kind,from_task_id,to_task_id) VALUES (?,?,?,?,?,?,?) ON CONFLICT DO NOTHING
                """,project,connection,id,backlog.structure,edge.kind,edge.from,edge.to);
        }
        return operation;
    }

    @Transactional
    public OperationView reconcile(UUID project,UUID publication,String key) {
        scope.check(project,scope.actor(),true,false);
        UUID target=publication==null?project:publication;
        var digest=GitHubSecrets.digest("github_reconciliation:"+target);
        var replay=operations.githubReplay(project,OperationHandler.Kind.github_reconciliation,target,key,digest);
        if (replay.isPresent()) return replay.get();
        var conn=connections.current(project);
        if (conn==null || !conn.verifiedActive()) throw conflict("INVALID_STATE");
        if (publication!=null && !job(project,publication).connection.equals(conn.view().id()))
            throw conflict("INVALID_STATE");
        if (activeJob(project,conn.view().id())) throw conflict("INVALID_STATE");
        return operations.submitGitHub(project,new OperationHandler.GitHubReconciliation(conn.view().id(),publication),target,key,digest);
    }

    @Transactional(isolation=Isolation.REPEATABLE_READ,readOnly=true)
    public Publication read(UUID project,UUID id) {
        scope.check(project,scope.actor(),false,false);
        var job=job(project,id);
        var connection=connections.byId(project,job.connection);
        long repository=connection.repository().id();
        var backlog=backlog(project,job.backlog,false);
        var ids=selected(id);
        var items=ids.stream().map(task->(job.released?java.util.Optional.<IssueEffect>empty():mapping(project,repository,task)).map(IssueEffect::mapping)
                .orElseGet(()->new Mapping(task,job.backlog,job.connection,Long.toString(repository),null,null,null,"unknown",
                        job.status.equals("queued")||job.status.equals("running")?"pending":"failed",null,removedError(id,task)))).toList();
        var links=relationships(job).stream().filter(e->ids.contains(e.toTaskId))
                .map(e->job.released?new Relationship(e.kind,e.fromTaskId,e.toTaskId,"failed",error("GITHUB_NOT_SENT",e.toTaskId)):e)
                .toList();
        boolean running=job.status.equals("queued")||job.status.equals("running");
        boolean unknown=items.stream().anyMatch(i->i.syncState.equals("unknown")) || links.stream().anyMatch(e->e.syncState.equals("unknown"));
        long synchronizedIssues=items.stream().filter(i->i.issueId!=null).count();
        long synchronizedLinks=links.stream().filter(e->e.syncState.equals("synced")).count();
        String status=job.released?"failed":running?"pending":unknown?"needs_reconciliation":
                synchronizedIssues==items.size() && synchronizedLinks==links.size()?"complete":synchronizedIssues==0?"failed":"partial";
        int issues=job.released?0:confirmed(project,repository,job.backlog);
        int relationships=job.released?0:confirmedLinks(job);
        String overall=!job.released && job.structure==backlog.structure && job.connection.equals(backlog.connection)?
                (backlog.status.equals("published")?"complete":backlog.confirmed!=null?"partial":"pending"):"none";
        return new Publication(id,id,job.backlog,job.structure,status,items,links,overall,job.taskCount,issues,
                job.relationshipCount,relationships);
    }

    @Transactional(isolation=Isolation.REPEATABLE_READ,readOnly=true)
    public PageResponse<Mapping> mappings(UUID project,UUID backlog,int page,int size) {
        scope.check(project,scope.actor(),false,false);
        long offset=ProjectService.page(page,size).getOffset();
        String filter=" WHERE i.project_id=? AND (cast(? AS uuid) IS NULL OR i.backlog_id=?)";
        long total=db.queryForObject("SELECT count(*) FROM github_issues i"+filter,Long.class,project,backlog,backlog);
        var items=offset>=total?List.<Mapping>of():db.query(MAPPING+filter+" ORDER BY i.task_id,i.connection_id LIMIT ? OFFSET ?",
                (r,n)->effect(r).mapping,project,backlog,backlog,size,offset);
        return PageResponse.of(items,page,size,total);
    }

    GitHubConnections.Connection active(UUID project) {
        var connection=connections.current(project);
        if (connection==null || !connection.verifiedActive()) throw conflict("CONNECTION_INACTIVE");
        return connection;
    }

    boolean activeJob(UUID project,UUID connection) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM github_jobs WHERE project_id=? AND connection_id=? AND status IN ('queued','running'))
                """,Boolean.class,project,connection));
    }

    Backlog backlog(UUID project,UUID id,boolean lock) {
        return db.query("""
                SELECT revision,structure_revision,approved_structure_revision,status,publication_connection_id,
                       publication_frozen_at,publication_confirmed_at
                FROM backlogs WHERE project_id=? AND id=?
                """+(lock?" FOR UPDATE":""),(r,n)->new Backlog(r.getInt(1),r.getInt(2),r.getObject(3,Integer.class),
                r.getString(4),r.getObject(5,UUID.class),instant(r,"publication_frozen_at"),instant(r,"publication_confirmed_at")),
                project,id).stream().findFirst().orElseThrow(GitHubScope::missing);
    }

    Job job(UUID project,UUID id) {
        return db.query("""
                SELECT id,connection_id,backlog_id,structure_revision,status,coalesce(publishable_task_count,1),
                    coalesce(required_relationship_count,0),publication_released_at IS NOT NULL
                FROM github_jobs
                WHERE project_id=? AND id=? AND operation_type='github_publication'
                """,(r,n)->new Job(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class),
                r.getInt(4),r.getString(5),r.getInt(6),r.getInt(7),r.getBoolean(8)),project,id).stream().findFirst().orElseThrow(GitHubScope::missing);
    }

    List<UUID> selected(UUID publication) {
        return db.query("SELECT task_id FROM github_publication_items WHERE publication_id=? ORDER BY task_id",
                (r,n)->r.getObject(1,UUID.class),publication);
    }

    private OperationView.Error removedError(UUID publication,UUID task) {
        return error(db.queryForObject("SELECT error_code FROM github_publication_items WHERE publication_id=? AND task_id=?",
                String.class,publication,task),task);
    }

    List<UUID> taskIds(UUID backlog) {
        return db.query("SELECT id FROM tasks WHERE backlog_id=? ORDER BY id",(r,n)->r.getObject(1,UUID.class),backlog);
    }

    Task task(UUID backlog,UUID id) {
        return db.query("SELECT id,title,description,acceptance_criteria FROM tasks WHERE backlog_id=? AND id=?",
                (r,n)->new Task(r.getObject(1,UUID.class),r.getString(2),r.getString(3),r.getString(4)),backlog,id)
                .stream().findFirst().orElseThrow(GitHubScope::missing);
    }

    List<Edge> edges(UUID backlog) {
        return db.query("""
                SELECT 'sub_issue',parent_task_id from_id,id to_id FROM tasks WHERE backlog_id=? AND parent_task_id IS NOT NULL
                UNION ALL SELECT 'blocked_by',blocking_task_id,blocked_task_id FROM task_dependencies WHERE backlog_id=?
                ORDER BY 1,2,3
                """,(r,n)->new Edge(r.getString(1),r.getObject(2,UUID.class),r.getObject(3,UUID.class)),backlog,backlog);
    }

    java.util.Optional<IssueEffect> mapping(UUID project,long repository,UUID task) {
        return db.query(MAPPING+"""
                WHERE i.project_id=? AND c.repository_id=? AND i.task_id=?
                ORDER BY (i.creation_state='confirmed') DESC,i.created_at DESC LIMIT 1
                """,(r,n)->effect(r),project,repository,task).stream().findFirst();
    }

    List<IssueEffect> reconcileMappings(UUID project,long repo) {
        return db.query(MAPPING+"""
                WHERE i.project_id=? AND c.repository_id=?
                ORDER BY i.last_synced_at NULLS FIRST,i.id LIMIT 100
                """,(r,n)->effect(r),project,repo);
    }

    List<Relationship> relationships(Job job) {
        return db.query("""
                SELECT * FROM github_relationship_effects
                WHERE connection_id=? AND backlog_id=? AND structure_revision=? ORDER BY kind,from_task_id,to_task_id
                """,(r,n)->new Relationship(r.getString("kind"),r.getObject("from_task_id",UUID.class),
                r.getObject("to_task_id",UUID.class),r.getString("sync_status"),error(r.getString("error_code"),
                r.getObject("to_task_id",UUID.class))),job.connection,job.backlog,job.structure);
    }

    int confirmed(UUID project,long repository,UUID backlog) {
        return db.queryForObject("""
                SELECT count(DISTINCT i.task_id) FROM github_issues i JOIN github_connections c ON c.id=i.connection_id
                WHERE i.project_id=? AND c.repository_id=? AND i.backlog_id=? AND i.creation_state='confirmed'
                """,Integer.class,project,repository,backlog);
    }

    int confirmedLinks(Job job) {
        return db.queryForObject("""
                SELECT count(*) FROM github_relationship_effects WHERE connection_id=? AND backlog_id=?
                   AND structure_revision=? AND sync_status='synced'
                """,Integer.class,job.connection,job.backlog,job.structure);
    }

    private static IssueEffect effect(ResultSet r) throws SQLException {
        UUID id=r.getObject("id",UUID.class);
        Long issue=r.getObject("github_issue_id",Long.class);
        return new IssueEffect(id,r.getString("creation_state"),new Mapping(r.getObject("task_id",UUID.class),
                r.getObject("backlog_id",UUID.class),r.getObject("connection_id",UUID.class),Long.toString(r.getLong("repository_id")),
                issue==null?null:Long.toString(issue),r.getObject("github_issue_number",Integer.class),r.getString("github_issue_url"),
                r.getString("remote_state"),r.getString("sync_status"),instant(r,"last_synced_at"),error(r.getString("last_error"),id)));
    }

    private static OperationView.Error error(String code,UUID correlation) {
        return code==null || !code.matches("GITHUB_[A-Z_]{1,60}")?null:
                new OperationView.Error(code,"GitHub synchronization is incomplete",true,correlation);
    }
}

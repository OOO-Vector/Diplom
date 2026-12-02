package com.teamai.orchestrator.github;

import com.teamai.orchestrator.operations.OperationHandler;
import com.teamai.orchestrator.operations.OperationHandler.Work;
import com.teamai.orchestrator.operations.Operations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.util.LinkedHashSet;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static com.teamai.orchestrator.github.GitHubPublications.*;

@Service
class GitHubEffects {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final GitHubConnections connections;
    private final GitHubPublications publications;
    private final GitHubClient client;
    private final Operations operations;

    GitHubEffects(JdbcTemplate db,PlatformTransactionManager manager,GitHubConnections connections,
                  GitHubPublications publications,GitHubClient client,Operations operations) {
        this.db=db;
        tx=new TransactionTemplate(manager);
        this.connections=connections;
        this.publications=publications;
        this.client=client;
        this.operations=operations;
    }

    OperationHandler.Result execute(Work work) {
        UUID connectionId=work.input() instanceof OperationHandler.GitHubPublication p?p.connectionId():
                ((OperationHandler.GitHubReconciliation)work.input()).connectionId();
        var binding=connections.byId(work.project(),connectionId).repository();
        long deadline=System.nanoTime()+work.deadline().remaining().toNanos();
        final String token;
        final GitHubClient.Repository repository;
        try {
            token=client.installationToken(binding.installation(),binding.id(),deadline);
            repository=client.verifyRepository(binding,token,deadline);
        } catch (GitHubClient.Failure e) {
            if (e.definitiveRejection()) {
                var job=publication(work);
                if (job!=null) {
                    factual(work,()->failUnsent(work,job,binding.id(),"GITHUB_"+e.reason.name()));
                    return new OperationHandler.Result(job::id,null,null);
                }
            }
            throw new OperationHandler.ClassifiedFailure(e.reason==GitHubClient.Reason.RATE_LIMITED?
                    OperationHandler.FailureCode.PROVIDER_RATE_LIMITED:OperationHandler.FailureCode.PROVIDER_UNAVAILABLE);
        }

        Job job=publication(work);
        if (job!=null) {
            var backlog=publications.backlog(work.project(),job.backlog(),false);
            if (job.structure()!=backlog.structure() || !job.connection().equals(backlog.connection())) {
                // A proven no-effect batch released its structure. A later reconciliation cannot publish it.
                return new OperationHandler.Result(job::id,null,null);
            }
            boolean firstPublication=work.input() instanceof OperationHandler.GitHubPublication;
            for (UUID task : publications.selected(job.id())) {
                if (pastDeadline(deadline)) break;
                var effect=publications.mapping(work.project(),repository.id(),task).orElse(null);
                if (effect==null) continue;
                if (effect.state().equals("unknown") || effect.confirmed()) refresh(work,repository,token,effect,deadline);
                else if (firstPublication || effect.state().equals("rejected") || effect.state().equals("reserved"))
                    create(work,job,repository,token,effect,deadline);
            }
            links(work,job,repository,token,deadline);
            factual(work,()->updateBacklog(work,job,repository.id()));
            return new OperationHandler.Result(job::id,null,null);
        }

        // Oldest local mappings first so repeated bounded sweeps advance across a large repository.
        var touched=new LinkedHashSet<UUID>();
        for (var effect : publications.reconcileMappings(work.project(),repository.id())) {
            if (pastDeadline(deadline)) break;
            if (effect.confirmed() || effect.state().equals("unknown")) refresh(work,repository,token,effect,deadline);
            else factual(work,()->touch(effect.id()));
            touched.add(effect.mapping().backlogId());
        }
        for (UUID backlogId : touched) {
            if (pastDeadline(deadline)) break;
            var backlog=publications.backlog(work.project(),backlogId,false);
            if (!connectionId.equals(backlog.connection())) continue;
            var snapshot=new Job(work.id(),connectionId,backlogId,backlog.structure(),"running");
            links(work,snapshot,repository,token,deadline);
            factual(work,()->updateBacklog(work,snapshot,repository.id()));
        }
        return new OperationHandler.Result(work::id,null,null);
    }

    private Job publication(Work work) {
        UUID id=work.input() instanceof OperationHandler.GitHubPublication?work.id():
                ((OperationHandler.GitHubReconciliation)work.input()).publicationId();
        return id==null?null:publications.job(work.project(),id);
    }

    private void create(Work work,Job job,GitHubClient.Repository repo,String token,IssueEffect effect,long deadline) {
        var task=publications.task(job.backlog(),effect.mapping().taskId());
        String marker=marker(task.id());
        String description=task.description()==null?"":task.description();
        String criteria=task.acceptanceCriteria()==null?"":"\n\n## Acceptance criteria\n\n"+task.acceptanceCriteria();
        String body=(description+criteria).replace("<!-- team-ai-orchestrator-task-id:", "&lt;!-- team-ai-orchestrator-task-id:")
                +"\n\n"+marker;
        boolean reserved=mutation(work,job,()->db.update("""
                UPDATE github_issues SET creation_state='unknown',sync_status='unknown',
                    last_error='GITHUB_CREATION_UNKNOWN',updated_at=clock_timestamp()
                WHERE id=? AND creation_state IN ('reserved','rejected')
                """,effect.id())==1);
        if (!reserved) return;

        try {
            var issue=client.create(repo,token,task.title(),body,deadline);
            factual(work,()->bind(effect.id(),issue));
        } catch (GitHubClient.Failure e) {
            if (e.definitiveRejection()) factual(work,()->setRejected(effect.id(),"GITHUB_"+e.reason.name()));
        }
    }

    private void refresh(Work work,GitHubClient.Repository repo,String token,IssueEffect effect,long deadline) {
        if (effect.confirmed()) {
            try {
                var remote=client.get(repo,token,effect.mapping().issueNumber(),deadline);
                if (!Long.toString(remote.id()).equals(effect.mapping().issueId())) {
                    factual(work,()->markIssueSyncUnknown(effect.id(),"GITHUB_ISSUE_IDENTITY_CHANGED"));
                    return;
                }
                factual(work,()->bind(effect.id(),remote));
            } catch (GitHubClient.Failure e) {
                factual(work,()->markIssueSyncUnknown(effect.id(),"GITHUB_"+e.reason.name()));
            }
            return;
        }

        try {
            var found=client.match(repo,token,marker(effect.mapping().taskId()),deadline);
            if (found.issue()!=null && !found.ambiguous()) factual(work,()->bind(effect.id(),found.issue()));
            else factual(work,()->markIssueSyncUnknown(effect.id(),
                    found.ambiguous()?"GITHUB_MULTIPLE_OR_UNVERIFIED_MATCHES":"GITHUB_CREATION_UNKNOWN"));
        } catch (GitHubClient.Failure e) {
            factual(work,()->markIssueSyncUnknown(effect.id(),"GITHUB_"+e.reason.name()));
        }
    }

    private void links(Work work,Job job,GitHubClient.Repository repo,String token,long deadline) {
        for (var edge : publications.relationships(job)) {
            if (pastDeadline(deadline)) return;
            if (edge.syncState().equals("synced") && work.input() instanceof OperationHandler.GitHubPublication) continue;
            var from=publications.mapping(work.project(),repo.id(),edge.fromTaskId()).filter(IssueEffect::confirmed);
            var to=publications.mapping(work.project(),repo.id(),edge.toTaskId()).filter(IssueEffect::confirmed);
            if (from.isEmpty() || to.isEmpty() || from.get().mapping().syncState().equals("unknown")
                    || to.get().mapping().syncState().equals("unknown")) continue;
            var fromIssue=from.get().issue();
            var toIssue=to.get().issue();
            try {
                if (client.hasRelationship(repo,token,edge.kind(),fromIssue,toIssue,deadline)) {
                    factual(work,()->relationship(job,edge,"synced",null));
                    continue;
                }
                if (!mutation(work,job,()->relationship(job,edge,"unknown","GITHUB_RELATIONSHIP_UNKNOWN"))) continue;
                client.link(repo,token,edge.kind(),fromIssue,toIssue,deadline);
                if (client.hasRelationship(repo,token,edge.kind(),fromIssue,toIssue,deadline))
                    factual(work,()->relationship(job,edge,"synced",null));
            } catch (GitHubClient.Failure e) {
                // Even a rejected POST can mean the relationship already exists. Reconcile via GET.
                factual(work,()->relationship(job,edge,"unknown","GITHUB_"+e.reason.name()));
            }
        }
    }

    private boolean mutation(Work work,Job job,BooleanSupplier reserve) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            lockProject(work.project());
            if (!operations.githubFence(work,true)) return false;
            var connection=connections.current(work.project());
            if (connection==null || !connection.verifiedActive() || !connection.view().id().equals(job.connection())) return false;
            var backlog=publications.backlog(work.project(),job.backlog(),true);
            if (backlog.structure()!=job.structure() || !job.connection().equals(backlog.connection())) return false;
            return reserve.getAsBoolean();
        }));
    }

    private void factual(Work work,Runnable change) {
        tx.executeWithoutResult(status -> {
            lockProject(work.project());
            if (operations.githubFence(work,false)) change.run();
        });
    }

    private void lockProject(UUID id) {
        db.query("SELECT id FROM projects WHERE id=? FOR UPDATE",(r,n)->r.getObject(1,UUID.class),id);
    }

    private void bind(UUID id,GitHubClient.Issue issue) {
        int updated=db.update("""
                UPDATE github_issues SET creation_state='confirmed',github_issue_id=?,github_issue_number=?,
                   github_issue_url=?,remote_state=?,remote_updated_at=?,sync_status='synced',last_error=NULL,
                   last_synced_at=clock_timestamp(),updated_at=clock_timestamp()
                WHERE id=? AND (remote_updated_at IS NULL OR remote_updated_at<=?) AND
                   (creation_state='unknown' OR (creation_state='confirmed' AND github_issue_id=?))
                """,issue.id(),issue.number(),issue.url(),issue.state(),Timestamp.from(issue.updatedAt()),id,
                Timestamp.from(issue.updatedAt()),issue.id());
        if (updated>0) db.update("""
                UPDATE backlogs b SET publication_confirmed_at=clock_timestamp(),revision=b.revision+1
                FROM github_issues i, github_connections c
                WHERE i.id=? AND b.id=i.backlog_id AND b.project_id=i.project_id
                    AND c.id=b.publication_connection_id AND c.repository_id=i.repository_id
                    AND b.publication_confirmed_at IS NULL
                """,id);
    }


    private void markIssueSyncUnknown(UUID id,String code) {
        db.update("""
                UPDATE github_issues SET sync_status='unknown',remote_state='unknown',last_error=?,
                   last_synced_at=clock_timestamp(),updated_at=clock_timestamp() WHERE id=?
                """,code,id);
    }

    private void touch(UUID id) {
        db.update("UPDATE github_issues SET last_synced_at=clock_timestamp(),updated_at=clock_timestamp() WHERE id=?",id);
    }

    private void setRejected(UUID id,String code) {
        db.update("""
                UPDATE github_issues SET creation_state='rejected',sync_status='failed',last_error=?,
                   last_synced_at=clock_timestamp(),updated_at=clock_timestamp() WHERE id=? AND creation_state='unknown'
                """,code,id);
    }

    private boolean relationship(Job job,Relationship edge,String state,String error) {
        return db.update("""
                UPDATE github_relationship_effects SET sync_status=?,error_code=?,updated_at=clock_timestamp()
                WHERE connection_id=? AND backlog_id=? AND structure_revision=? AND kind=? AND from_task_id=? AND to_task_id=?
                """,state,error,job.connection(),job.backlog(),job.structure(),edge.kind(),edge.fromTaskId(),edge.toTaskId())==1;
    }

    private void failUnsent(Work work,Job job,long repository,String code) {
        var backlog=publications.backlog(work.project(),job.backlog(),true);
        if (!job.connection().equals(backlog.connection()) || job.structure()!=backlog.structure()) return;
        db.update("""
                UPDATE github_issues SET creation_state='rejected',sync_status='failed',last_error=?,updated_at=clock_timestamp()
                WHERE project_id=? AND connection_id=? AND backlog_id=? AND creation_state='reserved'
                """,code,work.project(),job.connection(),job.backlog());
        updateBacklog(work,job,repository);
    }

    private void updateBacklog(Work work,Job job,long repository) {
        var backlog=publications.backlog(work.project(),job.backlog(),true);
        if (!job.connection().equals(backlog.connection()) || job.structure()!=backlog.structure()) return;
        int confirmed=publications.confirmed(work.project(),repository,job.backlog());
        boolean complete=confirmed>0 && confirmed==publications.taskIds(job.backlog()).size()
                && publications.confirmedLinks(job)==publications.edges(job.backlog()).size();
        if (confirmed>0 && (backlog.confirmed()==null || complete && !backlog.status().equals("published"))) {
            db.update("""
                    UPDATE backlogs SET publication_confirmed_at=coalesce(publication_confirmed_at,clock_timestamp()),
                        status=CASE WHEN ? THEN 'published' ELSE status END,revision=revision+1 WHERE id=?
                    """,complete,job.backlog());
            return;
        }
        if (confirmed!=0 || backlog.confirmed()!=null) return;
        boolean uncertain=Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM github_issues i JOIN github_connections c ON c.id=i.connection_id
                    WHERE i.project_id=? AND i.backlog_id=? AND c.repository_id=? AND i.creation_state='unknown')
                    OR EXISTS(SELECT 1 FROM github_relationship_effects WHERE backlog_id=? AND connection_id=?
                        AND structure_revision=? AND sync_status IN ('unknown','synced'))
                """,Boolean.class,work.project(),job.backlog(),repository,job.backlog(),job.connection(),job.structure()));
        if (uncertain) return;

        // Only rows known never to have led to an Issue can be removed from the live mapping table.
        db.update("""
                UPDATE github_publication_items p SET error_code=coalesce(i.last_error,'GITHUB_NOT_SENT')
                FROM github_issues i WHERE p.publication_id=? AND p.task_id=i.task_id AND i.connection_id=?
                    AND i.creation_state IN ('reserved','rejected')
                """,job.id(),job.connection());
        db.update("""
                DELETE FROM github_issues WHERE project_id=? AND connection_id=? AND backlog_id=?
                    AND creation_state IN ('reserved','rejected')
                """,work.project(),job.connection(),job.backlog());
        db.update("""
                UPDATE backlogs SET publication_frozen_at=NULL,publication_connection_id=NULL,revision=revision+1 WHERE id=?
                """,job.backlog());
    }

    private static boolean pastDeadline(long deadline) {
        return Thread.currentThread().isInterrupted() || System.nanoTime()>=deadline;
    }

    static String marker(UUID task) { return "<!-- team-ai-orchestrator-task-id: "+task+" -->"; }
}

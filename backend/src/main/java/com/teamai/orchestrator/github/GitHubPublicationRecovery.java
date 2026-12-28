package com.teamai.orchestrator.github;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/** Releases a terminal publication only when the durable ledger proves no remote effects. */
@Service
public class GitHubPublicationRecovery {
    private static final String CANDIDATE = """
            FROM backlogs b JOIN github_connections c ON (c.project_id,c.id)=(b.project_id,b.publication_connection_id)
            WHERE b.project_id=%s AND b.publication_frozen_at IS NOT NULL AND b.publication_confirmed_at IS NULL
              AND EXISTS (SELECT 1 FROM github_jobs j WHERE j.project_id=b.project_id AND j.backlog_id=b.id
                AND j.connection_id=c.id AND j.structure_revision=b.structure_revision
                AND j.operation_type='github_publication' AND j.status IN ('completed','failed')
                AND j.publication_released_at IS NULL)
              AND NOT EXISTS (SELECT 1 FROM github_jobs j WHERE j.project_id=b.project_id AND j.connection_id=c.id
                AND j.status IN ('queued','running'))
              AND NOT EXISTS (SELECT 1 FROM github_issues i WHERE i.project_id=b.project_id AND i.backlog_id=b.id
                AND i.repository_id=c.repository_id AND i.creation_state IN ('unknown','confirmed'))
              AND NOT EXISTS (SELECT 1 FROM github_relationship_effects r WHERE r.project_id=b.project_id
                AND r.backlog_id=b.id AND r.connection_id=c.id AND r.structure_revision=b.structure_revision
                AND r.sync_status IN ('unknown','synced'))
            """;

    private final JdbcTemplate db;

    GitHubPublicationRecovery(JdbcTemplate db) { this.db=db; }

    private record Backlog(UUID id,UUID connection,int structure) {}

    /** A null filter lets the existing lease-recovery loop find abandoned terminal work. */
    @Transactional
    public boolean releaseOne(UUID project) {
        var scope=db.query("""
                SELECT p.id FROM projects p WHERE (cast(? AS uuid) IS NULL OR p.id=?)
                AND EXISTS (SELECT 1 %s)
                ORDER BY p.id LIMIT 1 FOR UPDATE OF p SKIP LOCKED
                """.formatted(CANDIDATE.formatted("p.id")),(r,n)->r.getObject(1,UUID.class),project,project)
                .stream().findFirst();
        if (scope.isEmpty()) return false;
        UUID projectId=scope.get();

        // Re-evaluate the evidence after acquiring the project lock. Claim/reservation writers then
        // cannot start another publication or record a new remote effect before this release commits.
        var candidate=db.query("""
                SELECT b.id,b.publication_connection_id,b.structure_revision %s
                ORDER BY b.id LIMIT 1 FOR UPDATE OF b
                """.formatted(CANDIDATE.formatted("?")),(r,n)->new Backlog(r.getObject(1,UUID.class),
                r.getObject(2,UUID.class),r.getInt(3)),projectId).stream().findFirst();
        if (candidate.isEmpty()) return false;
        var backlog=candidate.get();

        db.update("""
                UPDATE github_publication_items p SET error_code=coalesce(p.error_code,(
                    SELECT i.last_error FROM github_issues i WHERE i.project_id=j.project_id
                        AND i.connection_id=j.connection_id AND i.backlog_id=j.backlog_id AND i.task_id=p.task_id
                        AND i.creation_state IN ('reserved','rejected')), 'GITHUB_NOT_SENT')
                FROM github_jobs j
                WHERE p.publication_id=j.id AND j.project_id=?
                    AND j.backlog_id=? AND j.connection_id=? AND j.structure_revision=?
                    AND j.publication_released_at IS NULL
                """,projectId,backlog.id,backlog.connection,backlog.structure);
        db.update("""
                UPDATE github_jobs SET publication_released_at=clock_timestamp()
                WHERE project_id=? AND backlog_id=? AND connection_id=? AND structure_revision=?
                    AND status IN ('completed','failed') AND publication_released_at IS NULL
                """,projectId,backlog.id,backlog.connection,backlog.structure);
        db.update("""
                DELETE FROM github_issues WHERE project_id=? AND connection_id=? AND backlog_id=?
                    AND creation_state IN ('reserved','rejected')
                """,projectId,backlog.connection,backlog.id);
        db.update("""
                UPDATE backlogs SET publication_frozen_at=NULL,publication_connection_id=NULL,revision=revision+1 WHERE id=?
                """,backlog.id);
        return true;
    }
}

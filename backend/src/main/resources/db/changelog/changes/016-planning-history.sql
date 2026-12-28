--liquibase formatted sql
--changeset teamai:016-planning-history splitStatements:false

ALTER TABLE job_idempotency ADD COLUMN response_snapshot JSONB,
    ADD CONSTRAINT ck_job_response_snapshot CHECK (
        response_snapshot IS NULL OR (jsonb_typeof(response_snapshot) = 'object'
            AND target_type = 'backlog' AND response_status IN (200, 201) AND response_ref = target_id
            AND response_ref IS NOT NULL)
    );

CREATE TABLE backlog_review_history (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    project_id UUID NOT NULL,
    backlog_id UUID NOT NULL,
    actor_id UUID NOT NULL REFERENCES users(id),
    revision INTEGER NOT NULL,
    structure_revision INTEGER NOT NULL,
    outcome VARCHAR(12) NOT NULL,
    reason VARCHAR(2000),
    corrections_count INTEGER,
    active_review_duration_ms BIGINT,
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT fk_review_history_backlog FOREIGN KEY(project_id, backlog_id) REFERENCES backlogs(project_id,id),
    CONSTRAINT uq_review_history_revision UNIQUE(backlog_id,revision),
    CONSTRAINT ck_review_history_revision CHECK (structure_revision > 0 AND revision >= structure_revision),
    CONSTRAINT ck_review_history_metrics CHECK (
        (corrections_count IS NULL OR corrections_count >= 0)
        AND (active_review_duration_ms IS NULL OR active_review_duration_ms >= 0)
    ),
    CONSTRAINT ck_review_history_outcome CHECK (
        (reason IS NULL OR reason ~ '[^[:space:]]')
        AND (CASE outcome
           WHEN 'accepted' THEN corrections_count IS NOT NULL AND corrections_count=0
           WHEN 'modified' THEN corrections_count IS NOT NULL AND corrections_count>0
           WHEN 'rejected' THEN reason IS NOT NULL
           WHEN 'invalidated' THEN reason IS NULL AND corrections_count IS NULL AND active_review_duration_ms IS NULL
           ELSE FALSE END)
    )
);
CREATE INDEX ix_backlog_review_project_recorded ON backlog_review_history(project_id,recorded_at,id);
CREATE INDEX ix_backlog_review_history_actor ON backlog_review_history(actor_id);

-- The latest event, including an explicit invalidation, determines the effective review.
CREATE VIEW v_effective_backlog_reviews AS
SELECT latest.* FROM (
    SELECT DISTINCT ON (backlog_id) * FROM backlog_review_history ORDER BY backlog_id,revision DESC
) latest WHERE latest.outcome <> 'invalidated';

CREATE TABLE backlog_task_status_history (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    project_id UUID NOT NULL,
    backlog_id UUID NOT NULL,
    task_id UUID NOT NULL,
    actor_id UUID NOT NULL REFERENCES users(id),
    revision INTEGER NOT NULL,
    structure_revision INTEGER NOT NULL,
    previous_status VARCHAR(20) NOT NULL,
    next_status VARCHAR(20) NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT fk_task_status_history_backlog FOREIGN KEY(project_id,backlog_id) REFERENCES backlogs(project_id,id),
    CONSTRAINT uq_task_status_history_revision UNIQUE(backlog_id,task_id,revision),
    CONSTRAINT ck_task_status_history_revision CHECK (structure_revision > 0 AND revision >= structure_revision),
    CONSTRAINT ck_task_status_history_transition CHECK (
        (previous_status='draft' AND next_status='ready')
        OR (previous_status='ready' AND next_status IN ('draft','in_progress','cancelled'))
        OR (previous_status='in_progress' AND next_status IN ('in_review','cancelled'))
        OR (previous_status='in_review' AND next_status IN ('done','in_progress','cancelled'))
    )
);
CREATE INDEX ix_task_status_history_project_recorded ON backlog_task_status_history(project_id,recorded_at,id);
CREATE INDEX ix_task_status_history_actor ON backlog_task_status_history(actor_id);

-- Validate current scope when appending, but retain history after a task is removed.
CREATE FUNCTION verify_planning_history() RETURNS trigger LANGUAGE plpgsql
SET search_path = pg_catalog, public AS $verify$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM backlogs b JOIN project_members m ON m.project_id=b.project_id
        WHERE b.id=NEW.backlog_id AND b.project_id=NEW.project_id AND b.revision=NEW.revision
          AND b.structure_revision=NEW.structure_revision AND m.user_id=NEW.actor_id) THEN
        RAISE EXCEPTION 'Invalid planning history scope or revision' USING ERRCODE='23514';
    END IF;
    IF TG_TABLE_NAME='backlog_task_status_history' THEN
        IF NOT EXISTS (SELECT 1 FROM tasks t WHERE t.backlog_id=NEW.backlog_id
            AND t.id=NEW.task_id AND t.status=NEW.next_status) THEN
            RAISE EXCEPTION 'Invalid planning history task' USING ERRCODE='23514';
        END IF;
    ELSE
        IF NOT EXISTS (SELECT 1 FROM backlogs b JOIN project_members m
            ON m.project_id=b.project_id AND m.user_id=NEW.actor_id
            WHERE b.id=NEW.backlog_id AND b.origin_operation_id IS NOT NULL AND (
                (NEW.outcome IN ('accepted','modified') AND b.status='approved'
                  AND b.approved_by=NEW.actor_id AND b.approved_at=NEW.recorded_at AND m.role='owner')
                OR (NEW.outcome='rejected' AND b.status='rejected' AND m.role='owner')
                OR (NEW.outcome='invalidated' AND b.status='draft' AND b.structure_revision>1)
            )) THEN
            RAISE EXCEPTION 'Invalid backlog review state or actor' USING ERRCODE='23514';
        END IF;
    END IF;
    RETURN NEW;
END
$verify$;
CREATE TRIGGER trg_review_history_scope BEFORE INSERT ON backlog_review_history
    FOR EACH ROW EXECUTE FUNCTION verify_planning_history();
CREATE TRIGGER trg_task_status_history_scope BEFORE INSERT ON backlog_task_status_history
    FOR EACH ROW EXECUTE FUNCTION verify_planning_history();

REVOKE ALL ON FUNCTION verify_planning_history() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION verify_planning_history() TO app_write;
GRANT SELECT, INSERT ON backlog_review_history, backlog_task_status_history TO app_write;
GRANT SELECT ON v_effective_backlog_reviews TO app_write;
GRANT USAGE ON SEQUENCE backlog_review_history_id_seq, backlog_task_status_history_id_seq TO app_write;

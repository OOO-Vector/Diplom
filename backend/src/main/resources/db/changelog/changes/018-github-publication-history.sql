--liquibase formatted sql
--changeset teamai:018-github-publication-history splitStatements:false

ALTER TABLE github_jobs
    ADD COLUMN publishable_task_count INTEGER,
    ADD COLUMN required_relationship_count INTEGER,
    ADD COLUMN publication_released_at TIMESTAMPTZ,
    ADD CONSTRAINT ck_github_publication_counts CHECK (
        (publishable_task_count IS NULL AND required_relationship_count IS NULL)
        OR (operation_type='github_publication' AND publishable_task_count IS NOT NULL AND publishable_task_count>0
            AND required_relationship_count IS NOT NULL AND required_relationship_count>=0)),
    ADD CONSTRAINT ck_github_publication_release CHECK (
        publication_released_at IS NULL OR (operation_type='github_publication' AND status IN ('completed','failed')));

-- For an already edited revision, only selected nodes and saved relationship endpoints are recoverable.
UPDATE github_jobs j
SET publishable_task_count=greatest(1,CASE WHEN b.structure_revision=j.structure_revision
    THEN (SELECT count(*) FROM tasks t WHERE t.backlog_id=b.id)
    ELSE (SELECT count(*) FROM (
        SELECT p.task_id FROM github_publication_items p WHERE p.publication_id=j.id
        UNION SELECT r.from_task_id FROM github_relationship_effects r WHERE
            (r.connection_id,r.backlog_id,r.structure_revision)=(j.connection_id,j.backlog_id,j.structure_revision)
        UNION SELECT r.to_task_id FROM github_relationship_effects r WHERE
            (r.connection_id,r.backlog_id,r.structure_revision)=(j.connection_id,j.backlog_id,j.structure_revision)
    ) known) END),
    required_relationship_count=(SELECT count(*) FROM github_relationship_effects r WHERE
        (r.connection_id,r.backlog_id,r.structure_revision)=(j.connection_id,j.backlog_id,j.structure_revision)),
    publication_released_at=CASE WHEN j.status IN ('completed','failed') AND (
        b.structure_revision<>j.structure_revision
        OR b.publication_connection_id IS DISTINCT FROM j.connection_id
        OR (EXISTS (SELECT 1 FROM github_publication_items p WHERE p.publication_id=j.id)
            AND NOT EXISTS (SELECT 1 FROM github_publication_items p WHERE p.publication_id=j.id AND p.error_code IS NULL))
    ) THEN j.finished_at END
FROM backlogs b
WHERE j.operation_type='github_publication' AND (b.project_id,b.id)=(j.project_id,j.backlog_id);

CREATE FUNCTION guard_github_publication_snapshot() RETURNS trigger LANGUAGE plpgsql
SET search_path = pg_catalog, public AS $scope$
BEGIN
    IF (OLD.publishable_task_count IS NOT NULL AND
        (OLD.publishable_task_count,OLD.required_relationship_count)
        IS DISTINCT FROM (NEW.publishable_task_count,NEW.required_relationship_count))
       OR (OLD.publication_released_at IS NOT NULL AND
           OLD.publication_released_at IS DISTINCT FROM NEW.publication_released_at) THEN
        RAISE EXCEPTION 'Immutable GitHub publication snapshot' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $scope$;
CREATE TRIGGER trg_github_publication_snapshot BEFORE UPDATE OF publishable_task_count,required_relationship_count,publication_released_at
    ON github_jobs FOR EACH ROW EXECUTE FUNCTION guard_github_publication_snapshot();

GRANT UPDATE (publishable_task_count,required_relationship_count,publication_released_at) ON github_jobs TO app_write;

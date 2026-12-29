--liquibase formatted sql
--changeset teamai:015-backlog-revisions splitStatements:false

ALTER TABLE ai_operations ADD CONSTRAINT uq_ai_operation_specification UNIQUE (project_id, specification_id, id);

ALTER TABLE backlogs
    ADD COLUMN revision INTEGER NOT NULL DEFAULT 1,
    ADD COLUMN structure_revision INTEGER NOT NULL DEFAULT 1,
    ADD COLUMN approved_structure_revision INTEGER,
    ADD COLUMN approved_by UUID REFERENCES users(id),
    ADD COLUMN origin_operation_id UUID,
    ADD COLUMN publication_frozen_at TIMESTAMPTZ,
    ADD COLUMN publication_confirmed_at TIMESTAMPTZ,
    ADD COLUMN baseline_backlog_id UUID GENERATED ALWAYS AS
        (CASE WHEN origin_operation_id IS NOT NULL THEN id END) STORED,
    ADD CONSTRAINT uq_backlog_origin_operation UNIQUE (origin_operation_id),
    ADD CONSTRAINT fk_backlog_origin_operation FOREIGN KEY (project_id, specification_id, origin_operation_id)
        REFERENCES ai_operations(project_id, specification_id, id),
    ADD CONSTRAINT ck_backlog_revisions CHECK (structure_revision > 0 AND revision >= structure_revision);

-- Historical rows have no known generated graph or approver. Keep their original values.
ALTER TABLE backlogs DROP CONSTRAINT ck_backlog_status, DROP CONSTRAINT ck_backlog_approval,
    ADD CONSTRAINT ck_backlog_status CHECK (status IN ('draft','approved','published','rejected')),
    ADD CONSTRAINT ck_backlog_review_revision CHECK (
        (
            (status IN ('draft','rejected') AND approved_at IS NULL
                AND approved_by IS NULL AND approved_structure_revision IS NULL)
            OR (status IN ('approved','published') AND approved_at IS NOT NULL
                AND ((origin_operation_id IS NULL AND approved_by IS NULL AND approved_structure_revision IS NULL)
                    OR (origin_operation_id IS NOT NULL AND approved_by IS NOT NULL
                        AND approved_structure_revision IS NOT NULL AND approved_structure_revision = structure_revision)))
        )
        AND (origin_operation_id IS NOT NULL OR status <> 'rejected')
    ),
    ADD CONSTRAINT ck_backlog_publication_freeze CHECK (
        (publication_frozen_at IS NULL OR (status IN ('approved','published') AND isfinite(publication_frozen_at)))
        AND (publication_confirmed_at IS NULL
             OR (publication_frozen_at IS NOT NULL AND isfinite(publication_confirmed_at)
                 AND publication_confirmed_at >= publication_frozen_at))
        AND (origin_operation_id IS NULL OR status <> 'published' OR publication_confirmed_at IS NOT NULL)
    );

CREATE TABLE backlog_generated_baselines (
    backlog_id UUID PRIMARY KEY,
    project_id UUID NOT NULL,
    tasks JSONB NOT NULL,
    dependencies JSONB NOT NULL,
    CONSTRAINT uq_baseline_project_backlog UNIQUE (project_id, backlog_id),
    CONSTRAINT fk_baseline_backlog FOREIGN KEY (project_id, backlog_id) REFERENCES backlogs(project_id,id),
    CONSTRAINT ck_baseline_graph_shape CHECK (
        CASE WHEN jsonb_typeof(tasks) = 'array' AND jsonb_typeof(dependencies) = 'array' THEN
            jsonb_array_length(tasks) BETWEEN 1 AND 300 AND jsonb_array_length(dependencies) <= 1000
        ELSE FALSE END
    )
);
ALTER TABLE backlogs ADD CONSTRAINT fk_backlog_generated_baseline
    FOREIGN KEY (project_id, baseline_backlog_id) REFERENCES backlog_generated_baselines(project_id, backlog_id)
    DEFERRABLE INITIALLY DEFERRED;
ALTER TABLE tasks ADD COLUMN requirement_references VARCHAR(120)[] NOT NULL DEFAULT '{}',
    ADD CONSTRAINT ck_task_requirement_references CHECK (
        cardinality(requirement_references) <= 30
        AND coalesce(array_ndims(requirement_references), 1) = 1
        AND array_position(requirement_references, NULL) IS NULL
    );
CREATE INDEX ix_backlog_project_versions ON backlogs(project_id, created_at DESC, id DESC);
CREATE INDEX ix_backlog_approver ON backlogs(approved_by) WHERE approved_by IS NOT NULL;

CREATE FUNCTION guard_backlog_revision() RETURNS trigger LANGUAGE plpgsql
SET search_path = pg_catalog, public AS $guard$
BEGIN
    IF TG_OP='INSERT' THEN
        IF NEW.origin_operation_id IS NOT NULL AND
                (NEW.status <> 'draft' OR NEW.revision <> 1 OR NEW.structure_revision <> 1) THEN
            RAISE EXCEPTION 'A generated backlog starts as draft revision 1' USING ERRCODE='23514';
        END IF;
        RETURN NEW;
    END IF;
    IF NEW.origin_operation_id IS DISTINCT FROM OLD.origin_operation_id
       OR (OLD.origin_operation_id IS NOT NULL AND
          (NEW.id, NEW.project_id, NEW.specification_id, NEW.version, NEW.created_at)
          IS DISTINCT FROM (OLD.id, OLD.project_id, OLD.specification_id, OLD.version, OLD.created_at)) THEN
        RAISE EXCEPTION 'Immutable backlog origin' USING ERRCODE='23514';
    END IF;
    IF OLD.origin_operation_id IS NOT NULL AND (to_jsonb(NEW) - 'baseline_backlog_id') IS DISTINCT FROM (to_jsonb(OLD) - 'baseline_backlog_id') THEN
        IF NEW.revision::bigint <> OLD.revision::bigint + 1
           OR NEW.structure_revision::bigint NOT BETWEEN OLD.structure_revision AND OLD.structure_revision::bigint+1
           OR OLD.status = 'rejected'
           OR (OLD.status = 'published' AND NEW.status <> 'published')
           OR (OLD.status = 'draft' AND NEW.status = 'published')
           OR (OLD.publication_frozen_at IS NOT NULL AND NEW.structure_revision <> OLD.structure_revision)
           OR (OLD.publication_confirmed_at IS NOT NULL AND
               (NEW.publication_confirmed_at IS DISTINCT FROM OLD.publication_confirmed_at
                OR NEW.publication_frozen_at IS DISTINCT FROM OLD.publication_frozen_at))
           OR (OLD.status = 'approved' AND NEW.status = 'draft' AND NEW.structure_revision = OLD.structure_revision)
           OR (NEW.structure_revision <> OLD.structure_revision AND NEW.status <> 'draft') THEN
            RAISE EXCEPTION 'Invalid backlog revision or transition' USING ERRCODE='23514';
        END IF;
    END IF;
    RETURN NEW;
END
$guard$;
CREATE TRIGGER trg_backlog_revision BEFORE INSERT OR UPDATE ON backlogs
    FOR EACH ROW EXECUTE FUNCTION guard_backlog_revision();

CREATE FUNCTION guard_backlog_graph_write() RETURNS trigger LANGUAGE plpgsql
SET search_path = pg_catalog, public AS $guard$
DECLARE b backlogs%ROWTYPE;
DECLARE key UUID;
DECLARE edit BOOLEAN := TRUE;
BEGIN
    IF TG_OP = 'UPDATE' AND NEW.backlog_id <> OLD.backlog_id THEN
        RAISE EXCEPTION 'Cannot move a graph row to a different backlog' USING ERRCODE='23514';
    END IF;
    IF TG_TABLE_NAME = 'tasks' AND TG_OP = 'UPDATE' THEN
        edit := (to_jsonb(NEW) - ARRAY['status','updated_at']) IS DISTINCT FROM
                (to_jsonb(OLD) - ARRAY['status','updated_at']);
    END IF;
    key := CASE WHEN TG_OP = 'DELETE' THEN OLD.backlog_id ELSE NEW.backlog_id END;
    SELECT * INTO b FROM backlogs WHERE id=key FOR UPDATE;
    IF b.origin_operation_id IS NOT NULL AND (b.status='rejected' OR
       (edit AND (b.status <> 'draft' OR b.publication_frozen_at IS NOT NULL))) THEN
        RAISE EXCEPTION 'Backlog structure is not editable' USING ERRCODE='23514';
    END IF;
    RETURN CASE WHEN TG_OP = 'DELETE' THEN OLD ELSE NEW END;
END
$guard$;
CREATE TRIGGER trg_dbplan_task_write BEFORE INSERT OR UPDATE OR DELETE ON tasks
    FOR EACH ROW EXECUTE FUNCTION guard_backlog_graph_write();
CREATE TRIGGER trg_dbplan_dependency_write BEFORE INSERT OR UPDATE OR DELETE ON task_dependencies
    FOR EACH ROW EXECUTE FUNCTION guard_backlog_graph_write();

CREATE FUNCTION verify_managed_backlog_graph() RETURNS trigger LANGUAGE plpgsql
SET search_path = pg_catalog, public AS $verify$
DECLARE b backlogs%ROWTYPE;
DECLARE key UUID;
BEGIN
    IF TG_TABLE_NAME = 'backlogs' THEN
        key := NEW.id;
    ELSIF TG_OP = 'DELETE' THEN
        key := OLD.backlog_id;
    ELSE
        key := NEW.backlog_id;
    END IF;
    SELECT * INTO b FROM backlogs WHERE id=key;
    IF b.origin_operation_id IS NULL THEN RETURN NULL; END IF;
    IF (b.status IN ('approved','published') AND NOT EXISTS (SELECT 1 FROM tasks WHERE backlog_id=key))
       OR (SELECT count(*) FROM tasks WHERE backlog_id=key) > 300
       OR (SELECT count(*) FROM task_dependencies WHERE backlog_id=key) > 1000
       OR EXISTS (
           SELECT 1 FROM tasks t LEFT JOIN tasks parent ON parent.id=t.parent_task_id AND parent.backlog_id=key
           WHERE t.backlog_id=key AND (
               (t.task_type='epic' AND t.parent_task_id IS NOT NULL)
               OR (t.parent_task_id IS NOT NULL AND parent.id IS NULL)
               OR (t.task_type='story' AND parent.task_type IS DISTINCT FROM 'epic')
               OR (t.task_type='task' AND (coalesce(t.description,'') !~ '[^[:space:]]'
                                    OR coalesce(t.acceptance_criteria,'') !~ '[^[:space:]]'))
           )
       ) OR EXISTS (
           WITH RECURSIVE ancestors(child, ancestor) AS (
               SELECT id, parent_task_id FROM tasks WHERE backlog_id=key AND parent_task_id IS NOT NULL
               UNION
               SELECT a.child, t.parent_task_id FROM ancestors a JOIN tasks t ON t.id=a.ancestor
               WHERE t.backlog_id=key AND t.parent_task_id IS NOT NULL
           )
           SELECT 1 FROM ancestors WHERE child=ancestor
       ) THEN
        RAISE EXCEPTION 'Invalid backlog graph' USING ERRCODE='23514', CONSTRAINT='ck_managed_backlog_graph';
    END IF;
    RETURN NULL;
END
$verify$;
CREATE CONSTRAINT TRIGGER trg_verify_backlog_graph AFTER INSERT OR UPDATE ON backlogs
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION verify_managed_backlog_graph();
CREATE CONSTRAINT TRIGGER trg_verify_backlog_tasks AFTER INSERT OR UPDATE OR DELETE ON tasks
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION verify_managed_backlog_graph();
CREATE CONSTRAINT TRIGGER trg_verify_backlog_edges AFTER INSERT OR DELETE OR UPDATE ON task_dependencies
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION verify_managed_backlog_graph();

CREATE FUNCTION reject_generated_baseline_mutation() RETURNS trigger LANGUAGE plpgsql AS $guard$
BEGIN
    RAISE EXCEPTION 'Generated backlog baseline is immutable' USING ERRCODE='23514';
END
$guard$;
CREATE TRIGGER trg_generated_baseline_immutable BEFORE UPDATE OR DELETE ON backlog_generated_baselines
    FOR EACH ROW EXECUTE FUNCTION reject_generated_baseline_mutation();
GRANT SELECT, INSERT ON backlog_generated_baselines TO app_write;

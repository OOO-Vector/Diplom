--liquibase formatted sql
--changeset teamai:021-conflict-evidence-and-review splitStatements:false

CREATE TABLE approved_decision_generations (
    project_id UUID PRIMARY KEY REFERENCES projects(id),
    generation BIGINT NOT NULL CHECK (generation > 0)
);

INSERT INTO approved_decision_generations(project_id,generation)
SELECT DISTINCT project_id,1 FROM architectural_decisions WHERE current_approved_version_id IS NOT NULL;

CREATE FUNCTION advance_approved_decisions() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER
SET search_path=pg_catalog,public AS $body$
BEGIN
    INSERT INTO approved_decision_generations(project_id,generation) VALUES (NEW.project_id,1)
    ON CONFLICT(project_id) DO UPDATE SET generation=approved_decision_generations.generation+1;
    RETURN NULL;
END $body$;

CREATE TRIGGER trg_approved_decision_generation AFTER UPDATE OF current_approved_version_id ON architectural_decisions
    FOR EACH ROW WHEN (OLD.current_approved_version_id IS DISTINCT FROM NEW.current_approved_version_id)
    EXECUTE FUNCTION advance_approved_decisions();
CREATE TRIGGER trg_insert_approved_decision_generation AFTER INSERT ON architectural_decisions
    FOR EACH ROW WHEN (NEW.current_approved_version_id IS NOT NULL) EXECUTE FUNCTION advance_approved_decisions();

CREATE FUNCTION conflict_model_identity(model ml_models) RETURNS JSONB LANGUAGE sql STABLE
SET search_path=pg_catalog,public AS $body$
    SELECT jsonb_build_object('modelName',model.name,'modelVersion',model.version,'algorithm',model.algorithm,
        'artifactSha256',model.artifact_sha256,'featureSchemaVersion',model.training_config->>'featureSchemaVersion',
        'embeddingModel',model.training_config->>'embeddingModel',
        'embeddingDimensions',model.training_config->'embeddingDimensions')
$body$;

ALTER TABLE ai_operations ADD CONSTRAINT uq_conflict_operation_scope
    UNIQUE(project_id,decision_id,decision_version_id,id);

ALTER TABLE conflict_checks DROP CONSTRAINT ck_conflict_explanation,
    ADD COLUMN approved_generation BIGINT,
    ADD COLUMN model_id UUID REFERENCES ml_models(id),
    ADD COLUMN managed_operation_id UUID GENERATED ALWAYS AS
        (CASE WHEN approved_generation IS NOT NULL THEN ai_operation_id END) STORED,
    ADD COLUMN model_identity JSONB,
    ADD COLUMN explanation_status VARCHAR(24),
    ADD COLUMN explanation_error_code VARCHAR(80),
    ADD COLUMN explanation_error_retryable BOOLEAN,
    ADD COLUMN explanation_error_id UUID,
    ADD CONSTRAINT fk_managed_conflict_operation FOREIGN KEY(project_id,proposed_decision_id,proposed_version_id,managed_operation_id)
        REFERENCES ai_operations(project_id,decision_id,decision_version_id,id) NOT VALID,
    ADD CONSTRAINT ck_conflict_explanation CHECK (
        (approved_generation IS NULL AND num_nonnulls(model_id,model_identity,explanation_status,
            explanation_error_code,explanation_error_retryable,explanation_error_id)=0
            AND (result='no_conflict' OR (explanation IS NOT NULL AND length(btrim(explanation)) > 0)))
        OR
        (approved_generation IS NOT NULL AND approved_generation>=0 AND ai_operation_id IS NOT NULL
            AND model_id IS NOT NULL AND model_identity IS NOT NULL AND jsonb_typeof(model_identity)='object'
            AND explanation_status IS NOT NULL AND (
                (explanation_status='available' AND explanation IS NOT NULL AND length(btrim(explanation))>0
                    AND num_nonnulls(explanation_error_code,explanation_error_retryable,explanation_error_id)=0)
                OR (explanation_status='failed' AND explanation IS NULL
                    AND num_nonnulls(explanation_error_code,explanation_error_retryable,explanation_error_id)=3)
                OR (explanation_status='not_applicable' AND explanation IS NULL
                    AND num_nonnulls(explanation_error_code,explanation_error_retryable,explanation_error_id)=0))));

CREATE UNIQUE INDEX ux_managed_conflict_operation ON conflict_checks(ai_operation_id) WHERE approved_generation IS NOT NULL;

ALTER TABLE knowledge_source_versions ADD CONSTRAINT uq_knowledge_adr_citation
    UNIQUE(project_id,source_id,id,decision_id,decision_version_id);

ALTER TABLE conflict_evidence ADD COLUMN source_id UUID, ADD COLUMN source_version_id UUID, ADD COLUMN chunk_id UUID,
    ADD CONSTRAINT fk_conflict_citation FOREIGN KEY(project_id,source_id,source_version_id,chunk_id)
        REFERENCES knowledge_chunks(project_id,source_id,source_version_id,id),
    ADD CONSTRAINT fk_conflict_citation_adr FOREIGN KEY(project_id,source_id,source_version_id,related_decision_id,decision_version_id)
        REFERENCES knowledge_source_versions(project_id,source_id,id,decision_id,decision_version_id)
    DEFERRABLE INITIALLY DEFERRED;

ALTER TABLE conflict_evidence ADD CONSTRAINT ck_conflict_citation_columns
    CHECK(num_nonnulls(source_id,source_version_id,chunk_id) IN (0,3));

ALTER TABLE ml_predictions ADD COLUMN threshold DOUBLE PRECISION CHECK(threshold BETWEEN 0 AND 1),
    ALTER COLUMN confidence_score TYPE DOUBLE PRECISION;
CREATE FUNCTION verify_managed_prediction() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,public AS $body$
BEGIN
    IF EXISTS (SELECT 1 FROM conflict_checks c JOIN ai_operations a ON a.project_id=c.project_id AND a.id=c.ai_operation_id
        WHERE c.project_id=NEW.project_id AND c.id=NEW.conflict_check_id AND c.approved_generation IS NOT NULL
            AND (a.status<>'running' OR c.model_id<>NEW.model_id OR NEW.threshold IS NULL
            OR NEW.confidence_score IS NULL OR NEW.prediction<>CASE WHEN NEW.confidence_score>=NEW.threshold
                THEN 'conflict' ELSE 'no_conflict' END
            OR NOT EXISTS (SELECT 1 FROM conflict_evidence e WHERE e.project_id=c.project_id
                AND e.conflict_check_id=c.id AND e.related_decision_id=NEW.compared_decision_id
                AND e.decision_version_id=NEW.compared_version_id AND e.chunk_id IS NOT NULL))) THEN
        RAISE EXCEPTION 'Invalid managed prediction model or threshold' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $body$;
CREATE TRIGGER trg_managed_prediction BEFORE INSERT ON ml_predictions
    FOR EACH ROW EXECUTE FUNCTION verify_managed_prediction();

ALTER TABLE adr_version_reviews ADD COLUMN override_justification TEXT,
    ADD COLUMN acknowledged_insufficient_context BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT ck_adr_review_override CHECK (
        override_justification IS NULL OR (outcome='approve' AND length(btrim(override_justification)) BETWEEN 1 AND 4000)),
    ADD CONSTRAINT ck_adr_review_ack CHECK (NOT acknowledged_insufficient_context OR outcome='approve');

CREATE FUNCTION check_conflict_evidence_write() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,public AS $body$
BEGIN
    IF EXISTS (SELECT 1 FROM conflict_checks c JOIN ai_operations o ON o.id=c.ai_operation_id AND o.project_id=c.project_id
        WHERE c.id=NEW.conflict_check_id AND c.project_id=NEW.project_id AND c.approved_generation IS NOT NULL
            AND (o.status<>'running' OR NEW.chunk_id IS NULL)) THEN
        RAISE EXCEPTION 'Missing citation or finalized conflict evidence' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $body$;
CREATE TRIGGER trg_conflict_evidence_write BEFORE INSERT ON conflict_evidence
    FOR EACH ROW EXECUTE FUNCTION check_conflict_evidence_write();

CREATE FUNCTION verify_managed_conflict_result() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,public AS $body$
DECLARE prediction_count INTEGER;
DECLARE evidence_count INTEGER;
DECLARE positive_count INTEGER;
BEGIN
    SELECT count(*),count(*) FILTER(WHERE prediction='conflict') INTO prediction_count,positive_count
        FROM ml_predictions p WHERE p.project_id=NEW.project_id AND p.conflict_check_id=NEW.id;
    SELECT count(*) INTO evidence_count FROM conflict_evidence e WHERE e.project_id=NEW.project_id AND e.conflict_check_id=NEW.id;
    IF NOT EXISTS (SELECT 1 FROM ai_operations a WHERE a.project_id=NEW.project_id AND a.id=NEW.ai_operation_id
           AND a.result_id=NEW.id AND a.status='completed')
        OR prediction_count<>evidence_count OR prediction_count>5
        OR (NEW.result='insufficient_context')<>(prediction_count=0)
        OR (NEW.result='possible_conflict')<>(positive_count>0) THEN
        RAISE EXCEPTION 'Invalid managed conflict settlement' USING ERRCODE='23514';
    END IF;
    RETURN NULL;
END $body$;
CREATE CONSTRAINT TRIGGER trg_managed_conflict_result AFTER INSERT ON conflict_checks
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW WHEN (NEW.approved_generation IS NOT NULL)
    EXECUTE FUNCTION verify_managed_conflict_result();

CREATE FUNCTION managed_conflict_current(check_row conflict_checks) RETURNS BOOLEAN LANGUAGE sql STABLE
SET search_path=pg_catalog,public AS $body$
    SELECT EXISTS (
        SELECT 1 FROM ai_operations o
        JOIN decision_versions v ON v.project_id=check_row.project_id AND v.decision_id=check_row.proposed_decision_id
            AND v.id=check_row.proposed_version_id AND v.version_status='proposed'
        JOIN ml_models m ON m.id=check_row.model_id AND m.is_active AND conflict_model_identity(m)=check_row.model_identity
        WHERE o.id=check_row.ai_operation_id AND o.project_id=check_row.project_id
            AND o.status='completed' AND o.result_id=check_row.id
            AND check_row.approved_generation=coalesce(
                (SELECT g.generation FROM approved_decision_generations g WHERE g.project_id=check_row.project_id),0)
            AND CASE check_row.result WHEN 'insufficient_context' THEN NOT EXISTS (
                SELECT 1 FROM architectural_decisions d WHERE d.project_id=check_row.project_id
                    AND d.current_approved_version_id IS NOT NULL)
            ELSE EXISTS (SELECT 1 FROM ml_predictions p WHERE p.project_id=check_row.project_id
                AND p.conflict_check_id=check_row.id AND p.model_id=check_row.model_id)
                AND (check_row.result='possible_conflict')=EXISTS (
                    SELECT 1 FROM ml_predictions p WHERE p.project_id=check_row.project_id
                        AND p.conflict_check_id=check_row.id AND p.model_id=check_row.model_id AND p.prediction='conflict')
            END
            AND NOT EXISTS (
                SELECT 1 FROM conflict_evidence e JOIN architectural_decisions d ON d.id=e.related_decision_id
                    AND d.project_id=e.project_id
                WHERE e.conflict_check_id=check_row.id AND e.project_id=check_row.project_id
                    AND d.current_approved_version_id IS DISTINCT FROM e.decision_version_id))
$body$;

-- This routine is the only permission added for changing ADR lifecycle.
CREATE FUNCTION apply_managed_adr_review(
    project UUID, decision UUID, proposal UUID, actor UUID, expected INTEGER, review_id UUID,
    action TEXT, check_id UUID, comment_text TEXT, justification TEXT, acknowledged BOOLEAN
) RETURNS TEXT LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,public AS $body$
DECLARE aggregate architectural_decisions%ROWTYPE;
DECLARE checked conflict_checks%ROWTYPE;
DECLARE project_status TEXT;
DECLARE target_state TEXT;
DECLARE now_at TIMESTAMPTZ:=clock_timestamp();
BEGIN
    SELECT p.status INTO project_status FROM projects p WHERE p.id=project FOR UPDATE;
    IF NOT EXISTS (SELECT 1 FROM project_members m JOIN users u ON u.id=m.user_id AND u.is_active
           WHERE m.project_id=project AND m.user_id=actor AND m.role='owner') THEN
        RETURN 'FORBIDDEN';
    END IF;
    IF project_status='archived' THEN RETURN 'PROJECT_ARCHIVED'; END IF;
    SELECT * INTO aggregate FROM architectural_decisions d WHERE d.project_id=project AND d.id=decision FOR UPDATE;
    IF NOT FOUND THEN RETURN 'NOT_FOUND'; END IF;
    SELECT v.version_status INTO target_state FROM decision_versions v
        WHERE v.project_id=project AND v.decision_id=decision AND v.id=proposal FOR UPDATE;
    IF NOT FOUND THEN RETURN 'NOT_FOUND'; END IF;
    IF aggregate.revision<>expected THEN RETURN 'STALE_REVISION'; END IF;
    IF target_state<>'proposed' THEN RETURN 'INVALID_DECISION_STATE'; END IF;
    IF action IS NULL OR action NOT IN ('approve','reject','request_revision')
        OR acknowledged IS NULL OR length(comment_text)>4000 OR length(justification)>4000 THEN
        RETURN 'VALIDATION_ERROR';
    END IF;
    IF check_id IS NOT NULL THEN
        SELECT * INTO checked FROM conflict_checks c WHERE c.project_id=project AND c.proposed_decision_id=decision
            AND c.proposed_version_id=proposal AND c.id=check_id;
        IF NOT FOUND THEN RETURN 'NOT_FOUND'; END IF;
    END IF;
    IF action='approve' THEN
        IF check_id IS NULL THEN RETURN 'CONFLICT_CHECK_REQUIRED'; END IF;
        PERFORM 1 FROM ml_models m WHERE m.id=checked.model_id FOR SHARE;
        IF NOT managed_conflict_current(checked) THEN RETURN 'STALE_CONFLICT_CHECK'; END IF;
        IF checked.result='possible_conflict' AND (justification IS NULL OR btrim(justification)='') THEN
            RETURN 'OVERRIDE_REQUIRED';
        END IF;
        IF checked.result='insufficient_context' AND NOT acknowledged THEN RETURN 'ACKNOWLEDGEMENT_REQUIRED'; END IF;
        IF aggregate.current_approved_version_id IS NOT NULL THEN
            UPDATE decision_versions SET version_status='superseded' WHERE id=aggregate.current_approved_version_id;
        END IF;
        UPDATE decision_versions SET version_status='accepted',reviewed_at=now_at,reviewed_by=actor WHERE id=proposal;
        UPDATE architectural_decisions SET current_approved_version_id=proposal,revision=revision+1,updated_at=now_at
            WHERE id=decision;
    ELSE
        IF comment_text IS NULL OR btrim(comment_text)='' THEN RETURN 'REVIEW_REASON_REQUIRED'; END IF;
        IF justification IS NOT NULL OR acknowledged THEN RETURN 'VALIDATION_ERROR'; END IF;
        UPDATE decision_versions SET version_status=CASE action WHEN 'reject' THEN 'rejected' ELSE 'revision_requested' END,
            reviewed_at=now_at,reviewed_by=actor WHERE id=proposal;
        UPDATE architectural_decisions SET revision=revision+1,updated_at=now_at WHERE id=decision;
    END IF;
    INSERT INTO adr_version_reviews(id,project_id,decision_id,decision_version_id,reviewer_id,conflict_check_id,
        outcome,reason,reviewed_at,override_justification,acknowledged_insufficient_context)
    VALUES(review_id,project,decision,proposal,actor,check_id,action,comment_text,now_at,justification,acknowledged);
    RETURN 'APPLIED';
END $body$;

REVOKE ALL ON FUNCTION advance_approved_decisions() FROM PUBLIC;
REVOKE ALL ON FUNCTION apply_managed_adr_review(UUID,UUID,UUID,UUID,INTEGER,UUID,TEXT,UUID,TEXT,TEXT,BOOLEAN) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION apply_managed_adr_review(UUID,UUID,UUID,UUID,INTEGER,UUID,TEXT,UUID,TEXT,TEXT,BOOLEAN) TO app_write;
GRANT SELECT ON approved_decision_generations TO app_write;
REVOKE UPDATE,DELETE ON conflict_checks,conflict_evidence,ml_predictions FROM app_write;
REVOKE INSERT,UPDATE,DELETE ON ml_models,ml_datasets,ml_training_examples FROM app_write;

ALTER TABLE job_idempotency DROP CONSTRAINT ck_job_response_snapshot,
    ADD CONSTRAINT ck_job_response_snapshot CHECK (
        response_snapshot IS NULL OR (jsonb_typeof(response_snapshot)='object' AND response_status IN (200,201)
            AND response_ref IS NOT NULL AND (
                (target_type='backlog' AND response_ref=target_id)
                OR (target_type='project' AND operation_type IN ('create_knowledge_source','create_decision'))
                OR (target_type='decision' AND operation_type IN ('create_decision_version','review_decision')))));

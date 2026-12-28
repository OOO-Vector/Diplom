--liquibase formatted sql
--changeset teamai:023-conflict-model-revision splitStatements:false

ALTER TABLE ml_models ADD COLUMN configuration_revision BIGINT NOT NULL DEFAULT 1
    CHECK (configuration_revision > 0);

CREATE FUNCTION track_conflict_model_configuration() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,public AS $body$
BEGIN
    NEW.configuration_revision:=OLD.configuration_revision;
    IF (NEW.dataset_id,NEW.name,NEW.version,NEW.model_type,NEW.algorithm,NEW.artifact_uri,
        NEW.artifact_sha256,NEW.training_config,NEW.training_seed,NEW.is_active) IS DISTINCT FROM
       (OLD.dataset_id,OLD.name,OLD.version,OLD.model_type,OLD.algorithm,OLD.artifact_uri,
        OLD.artifact_sha256,OLD.training_config,OLD.training_seed,OLD.is_active) THEN
        NEW.configuration_revision:=OLD.configuration_revision+1;
    END IF;
    RETURN NEW;
END $body$;

CREATE TRIGGER trg_conflict_model_configuration BEFORE UPDATE ON ml_models
    FOR EACH ROW EXECUTE FUNCTION track_conflict_model_configuration();

ALTER TABLE conflict_checks ADD COLUMN model_configuration_revision BIGINT
    CHECK (model_configuration_revision > 0);
-- Preserve earlier evidence without assigning a revision that was never captured.
ALTER TABLE conflict_checks ADD CONSTRAINT ck_managed_conflict_model_revision
    CHECK (approved_generation IS NULL OR model_configuration_revision IS NOT NULL) NOT VALID;

CREATE OR REPLACE FUNCTION managed_conflict_current(check_row conflict_checks) RETURNS BOOLEAN LANGUAGE sql STABLE
SET search_path=pg_catalog,public AS $body$
    SELECT EXISTS (
        SELECT 1 FROM ai_operations o
        JOIN decision_versions v ON v.project_id=check_row.project_id AND v.decision_id=check_row.proposed_decision_id
            AND v.id=check_row.proposed_version_id AND v.version_status='proposed'
        JOIN ml_models m ON m.id=check_row.model_id AND m.is_active AND conflict_model_identity(m)=check_row.model_identity
            AND m.configuration_revision=check_row.model_configuration_revision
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

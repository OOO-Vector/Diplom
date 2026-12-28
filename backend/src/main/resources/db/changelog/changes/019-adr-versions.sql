--liquibase formatted sql
--changeset teamai:019-adr-versions splitStatements:false

ALTER TABLE architectural_decisions ADD COLUMN revision INTEGER NOT NULL DEFAULT 1 CHECK (revision>0),
    ADD COLUMN current_approved_version_id UUID;
ALTER TABLE decision_versions ADD COLUMN project_id UUID, ADD COLUMN title VARCHAR(250),
    ADD COLUMN version_status VARCHAR(24) NOT NULL DEFAULT 'proposed'
        CHECK (version_status IN ('proposed','accepted','rejected','revision_requested','superseded')),
    ADD COLUMN proposal_source_count INTEGER NOT NULL DEFAULT 0 CHECK(proposal_source_count BETWEEN 0 AND 20),
    ADD COLUMN reviewed_at TIMESTAMPTZ, ADD COLUMN reviewed_by UUID REFERENCES users(id),
    ADD CONSTRAINT ck_adr_review_metadata CHECK ((reviewed_at IS NULL)=(reviewed_by IS NULL));
UPDATE decision_versions v SET project_id=d.project_id,title=d.title FROM architectural_decisions d WHERE d.id=v.decision_id;
ALTER TABLE decision_versions ALTER COLUMN project_id SET NOT NULL, ALTER COLUMN title SET NOT NULL,
    ADD CONSTRAINT fk_adr_version_scope FOREIGN KEY(project_id,decision_id) REFERENCES architectural_decisions(project_id,id),
    ADD CONSTRAINT uq_adr_version_scope UNIQUE(project_id,decision_id,id);
ALTER TABLE architectural_decisions ADD CONSTRAINT fk_adr_approved_version
    FOREIGN KEY(project_id,id,current_approved_version_id) REFERENCES decision_versions(project_id,decision_id,id)
    DEFERRABLE INITIALLY DEFERRED;
CREATE UNIQUE INDEX ux_adr_accepted_version ON decision_versions(decision_id) WHERE version_status='accepted';

CREATE FUNCTION guard_adr_payload() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,public AS $body$
BEGIN
    IF TG_OP='INSERT' THEN
        SELECT coalesce(NEW.project_id,d.project_id),coalesce(NEW.title,d.title)
            INTO NEW.project_id,NEW.title FROM architectural_decisions d WHERE d.id=NEW.decision_id;
        IF NOT FOUND THEN RAISE EXCEPTION 'Missing decision' USING ERRCODE='23503'; END IF;
    ELSIF (to_jsonb(NEW)-ARRAY['version_status','reviewed_at','reviewed_by'])
        IS DISTINCT FROM (to_jsonb(OLD)-ARRAY['version_status','reviewed_at','reviewed_by']) THEN
        RAISE EXCEPTION 'ADR payload is immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $body$;
CREATE TRIGGER trg_adr_payload BEFORE INSERT OR UPDATE ON decision_versions FOR EACH ROW EXECUTE FUNCTION guard_adr_payload();

CREATE FUNCTION verify_adr_accepted_pointer() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,public AS $body$
DECLARE target UUID;
DECLARE pointer UUID;
DECLARE accepted UUID;
BEGIN
    IF TG_TABLE_NAME='decision_versions' THEN target := NEW.decision_id; ELSE target := NEW.id; END IF;
    SELECT current_approved_version_id INTO pointer FROM architectural_decisions WHERE id=target;
    SELECT id INTO accepted FROM decision_versions WHERE decision_id=target AND version_status='accepted';
    IF pointer IS DISTINCT FROM accepted THEN
        RAISE EXCEPTION 'ADR accepted version must match current pointer' USING ERRCODE='23514';
    END IF;
    RETURN NULL;
END $body$;
CREATE CONSTRAINT TRIGGER trg_adr_check_pointer AFTER INSERT OR UPDATE ON architectural_decisions
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION verify_adr_accepted_pointer();
CREATE CONSTRAINT TRIGGER trg_adr_check_accepted AFTER INSERT OR UPDATE ON decision_versions
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION verify_adr_accepted_pointer();

ALTER TABLE conflict_checks ADD CONSTRAINT uq_adr_conflict_evidence UNIQUE(project_id,proposed_decision_id,proposed_version_id,id);
CREATE TABLE adr_version_reviews (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL,
    decision_id UUID NOT NULL,
    decision_version_id UUID NOT NULL,
    reviewer_id UUID NOT NULL REFERENCES users(id),
    conflict_check_id UUID,
    outcome VARCHAR(24) NOT NULL CHECK(outcome IN ('approve','reject','request_revision')),
    reason TEXT,
    reviewed_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY(project_id,decision_id,decision_version_id) REFERENCES decision_versions(project_id,decision_id,id),
    FOREIGN KEY(project_id,decision_id,decision_version_id,conflict_check_id)
        REFERENCES conflict_checks(project_id,proposed_decision_id,proposed_version_id,id),
    CHECK (outcome<>'approve' OR conflict_check_id IS NOT NULL)
);
CREATE INDEX ix_adr_review_version ON adr_version_reviews(decision_id,decision_version_id,reviewed_at,id);

REVOKE UPDATE, DELETE ON architectural_decisions,decision_versions FROM app_write;
REVOKE INSERT ON architectural_decisions,decision_versions FROM app_write;
GRANT INSERT(id,project_id,decision_key,title,created_by) ON architectural_decisions TO app_write;
GRANT UPDATE(title,revision,updated_at) ON architectural_decisions TO app_write;
GRANT INSERT(id,decision_id,project_id,version,title,context_text,decision_text,rationale,consequences,created_by,proposal_source_count)
    ON decision_versions TO app_write;
GRANT SELECT ON adr_version_reviews TO app_write;

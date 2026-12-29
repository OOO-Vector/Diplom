--liquibase formatted sql
--changeset teamai:017-github-integration splitStatements:false

ALTER TABLE github_connections DROP CONSTRAINT uq_github_connection_project,
    ADD COLUMN current_connection BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN revision INTEGER NOT NULL DEFAULT 1 CHECK (revision > 0),
    ADD COLUMN verified_at TIMESTAMPTZ,
    ADD CONSTRAINT ck_github_active_current CHECK (status <> 'active' OR current_connection);
CREATE UNIQUE INDEX uq_github_connection_project ON github_connections(project_id) WHERE current_connection;
CREATE INDEX ix_github_connection_repository ON github_connections(repository_id,installation_id) WHERE current_connection;
CREATE FUNCTION guard_github_connection_identity() RETURNS trigger LANGUAGE plpgsql
SET search_path = pg_catalog, public AS $guard$
BEGIN
    IF (NEW.id,NEW.project_id,NEW.repository_id,NEW.installation_id)
        IS DISTINCT FROM (OLD.id,OLD.project_id,OLD.repository_id,OLD.installation_id) THEN
        RAISE EXCEPTION 'Immutable GitHub connection identity' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $guard$;
CREATE TRIGGER trg_github_connection_identity BEFORE UPDATE ON github_connections
    FOR EACH ROW EXECUTE FUNCTION guard_github_connection_identity();

ALTER TABLE github_issues DROP CONSTRAINT ck_github_issue_sync_status,
    ADD COLUMN creation_state VARCHAR(12) NOT NULL DEFAULT 'reserved',
    ADD COLUMN remote_state VARCHAR(10) NOT NULL DEFAULT 'unknown',
    ADD COLUMN remote_updated_at TIMESTAMPTZ,
    ADD CONSTRAINT ck_issue_remote_state CHECK (remote_state IN ('open','closed','unknown')),
    ADD CONSTRAINT ck_github_issue_sync_status CHECK (sync_status IN ('pending','synced','failed','unknown'));
UPDATE github_issues SET creation_state=CASE WHEN github_issue_id IS NOT NULL AND github_issue_number IS NOT NULL
    AND github_issue_url IS NOT NULL THEN 'confirmed' ELSE 'unknown' END;
ALTER TABLE github_issues ADD CONSTRAINT ck_issue_creation_state CHECK (
    creation_state IN ('reserved','unknown','rejected','confirmed')
    AND (creation_state <> 'confirmed' OR num_nonnulls(github_issue_id,github_issue_number,github_issue_url)=3));

ALTER TABLE github_issues ADD COLUMN repository_id BIGINT;
UPDATE github_issues i SET repository_id=c.repository_id
    FROM github_connections c WHERE (c.project_id,c.id)=(i.project_id,i.connection_id);
ALTER TABLE github_issues ALTER COLUMN repository_id SET NOT NULL;
ALTER TABLE github_connections ADD CONSTRAINT uq_github_connection_repository_binding
    UNIQUE (project_id,id,repository_id);
ALTER TABLE github_issues ADD CONSTRAINT fk_github_issue_repository_binding
    FOREIGN KEY (project_id,connection_id,repository_id) REFERENCES github_connections(project_id,id,repository_id);
ALTER TABLE github_issues ADD CONSTRAINT uq_github_repository_task UNIQUE(project_id,repository_id,task_id);
CREATE UNIQUE INDEX ux_github_repository_issue ON github_issues(project_id,repository_id,github_issue_id)
    WHERE github_issue_id IS NOT NULL;
CREATE FUNCTION set_github_issue_repository() RETURNS trigger LANGUAGE plpgsql
SET search_path = pg_catalog, public AS $scope$
BEGIN
    SELECT repository_id INTO NEW.repository_id FROM github_connections
        WHERE id=NEW.connection_id AND project_id=NEW.project_id;
    IF NOT FOUND THEN RAISE EXCEPTION 'Invalid GitHub repository scope' USING ERRCODE='23503'; END IF;
    RETURN NEW;
END $scope$;
CREATE TRIGGER trg_github_issue_repository BEFORE INSERT ON github_issues
    FOR EACH ROW EXECUTE FUNCTION set_github_issue_repository();

ALTER TABLE backlogs ADD COLUMN publication_connection_id UUID,
    ADD CONSTRAINT fk_backlog_publication_connection FOREIGN KEY (project_id,publication_connection_id)
        REFERENCES github_connections(project_id,id),
    ADD CONSTRAINT ck_backlog_publication_connection CHECK (
        publication_connection_id IS NULL OR publication_frozen_at IS NOT NULL);
CREATE INDEX ix_backlog_publication_connection ON backlogs(publication_connection_id)
    WHERE publication_connection_id IS NOT NULL;

CREATE TABLE github_authorization_attempts (
    state_digest BYTEA PRIMARY KEY CHECK (octet_length(state_digest)=32),
    project_id UUID NOT NULL REFERENCES projects(id),
    actor_id UUID NOT NULL REFERENCES users(id),
    installation_id BIGINT NOT NULL CHECK (installation_id>0),
    repository_id BIGINT NOT NULL CHECK (repository_id>0),
    intent VARCHAR(10) NOT NULL CHECK (intent IN ('connect','replace')),
    expected_revision INTEGER,
    verifier_ciphertext BYTEA,
    expires_at TIMESTAMPTZ NOT NULL,
    claimed_at TIMESTAMPTZ,
    idempotency_key VARCHAR(128),
    request_digest BYTEA,
    response_snapshot JSONB,
    response_status INTEGER,
    CONSTRAINT ck_github_auth_revision CHECK ((intent='replace')=(expected_revision IS NOT NULL)
        AND (expected_revision IS NULL OR expected_revision>0)),
    CONSTRAINT ck_github_auth_claim CHECK (
        (claimed_at IS NULL AND idempotency_key IS NULL AND request_digest IS NULL)
        OR (claimed_at IS NOT NULL AND verifier_ciphertext IS NULL AND idempotency_key IS NOT NULL
            AND idempotency_key ~ '^[A-Za-z0-9._~-]{16,128}$' AND request_digest IS NOT NULL
            AND octet_length(request_digest)=32)),
    CONSTRAINT ck_github_auth_response CHECK ((response_snapshot IS NULL AND response_status IS NULL)
        OR (claimed_at IS NOT NULL AND response_snapshot IS NOT NULL AND jsonb_typeof(response_snapshot)='object'
            AND response_status IS NOT NULL AND response_status IN (200,201,400,403,404,409,412,503))),
    UNIQUE (project_id,actor_id,intent,idempotency_key)
);
CREATE INDEX ix_github_auth_expiry ON github_authorization_attempts(expires_at);
CREATE INDEX ix_github_auth_project ON github_authorization_attempts(project_id,expires_at);
CREATE INDEX ix_github_auth_actor ON github_authorization_attempts(actor_id);

-- Task IDs are snapshots tied to a publication job. A no-effect batch must not prevent
-- the subsequently unfrozen draft from removing tasks.
CREATE TABLE github_publication_items (
    project_id UUID NOT NULL,
    publication_id UUID NOT NULL,
    task_id UUID NOT NULL,
    error_code VARCHAR(80),
    PRIMARY KEY (publication_id,task_id),
    FOREIGN KEY (project_id,publication_id) REFERENCES github_jobs(project_id,id)
);
CREATE TABLE github_relationship_effects (
    project_id UUID NOT NULL,
    connection_id UUID NOT NULL,
    backlog_id UUID NOT NULL,
    structure_revision INTEGER NOT NULL CHECK (structure_revision>0),
    kind VARCHAR(12) NOT NULL CHECK (kind IN ('sub_issue','blocked_by')),
    from_task_id UUID NOT NULL,
    to_task_id UUID NOT NULL CHECK (to_task_id<>from_task_id),
    sync_status VARCHAR(12) NOT NULL DEFAULT 'pending' CHECK (sync_status IN ('pending','synced','unknown','failed')),
    error_code VARCHAR(80),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (connection_id,backlog_id,structure_revision,kind,from_task_id,to_task_id),
    FOREIGN KEY (project_id,connection_id) REFERENCES github_connections(project_id,id),
    FOREIGN KEY (project_id,backlog_id) REFERENCES backlogs(project_id,id)
);
CREATE INDEX ix_github_relationship_backlog ON github_relationship_effects(project_id,backlog_id);

CREATE FUNCTION guard_github_effect_scope() RETURNS trigger LANGUAGE plpgsql
SET search_path = pg_catalog, public AS $scope$
BEGIN
    IF TG_TABLE_NAME='github_publication_items' THEN
        IF NOT EXISTS (SELECT 1 FROM github_jobs j JOIN tasks t ON t.backlog_id=j.backlog_id
            WHERE j.id=NEW.publication_id AND j.project_id=NEW.project_id AND
                  j.operation_type='github_publication' AND t.id=NEW.task_id) THEN
            RAISE EXCEPTION 'Invalid GitHub publication task scope' USING ERRCODE='23503';
        END IF;
    ELSE
        IF NOT EXISTS (SELECT 1 FROM backlogs b JOIN tasks a ON a.backlog_id=b.id
            JOIN tasks z ON z.backlog_id=b.id
            WHERE b.id=NEW.backlog_id AND b.project_id=NEW.project_id AND
              b.publication_connection_id=NEW.connection_id AND b.structure_revision=NEW.structure_revision AND
              a.id=NEW.from_task_id AND z.id=NEW.to_task_id AND (
                  (NEW.kind='sub_issue' AND z.parent_task_id=a.id)
                  OR (NEW.kind='blocked_by' AND EXISTS (SELECT 1 FROM task_dependencies d
                      WHERE d.backlog_id=b.id AND d.blocking_task_id=a.id AND d.blocked_task_id=z.id))
              )) THEN
            RAISE EXCEPTION 'Invalid GitHub relationship scope' USING ERRCODE='23503';
        END IF;
    END IF;
    RETURN NEW;
END $scope$;
CREATE TRIGGER trg_github_publication_item_scope BEFORE INSERT ON github_publication_items
    FOR EACH ROW EXECUTE FUNCTION guard_github_effect_scope();
CREATE TRIGGER trg_github_relationship_scope BEFORE INSERT ON github_relationship_effects
    FOR EACH ROW EXECUTE FUNCTION guard_github_effect_scope();

CREATE TABLE github_webhook_deliveries (
    delivery_id UUID PRIMARY KEY,
    content_digest BYTEA NOT NULL CHECK (octet_length(content_digest)=32),
    event_name VARCHAR(80) NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX ix_github_webhook_received ON github_webhook_deliveries(received_at);

GRANT SELECT, INSERT, UPDATE, DELETE ON github_authorization_attempts TO app_write;
GRANT SELECT, INSERT ON github_publication_items, github_webhook_deliveries TO app_write;
GRANT UPDATE (error_code) ON github_publication_items TO app_write;
GRANT SELECT, INSERT ON github_relationship_effects TO app_write;
GRANT UPDATE (sync_status,error_code,updated_at) ON github_relationship_effects TO app_write;

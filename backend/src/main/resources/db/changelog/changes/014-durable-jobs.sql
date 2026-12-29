--liquibase formatted sql

--changeset teamai:014-durable-jobs splitStatements:false

-- A nullable input distinguishes the historical execution records from new durable AI jobs.
ALTER TABLE ai_operations
    ADD COLUMN specification_id UUID,
    ADD COLUMN question_message_id UUID,
    ADD COLUMN decision_id UUID,
    ADD COLUMN decision_version_id UUID,
    ADD COLUMN source_id UUID,
    ADD COLUMN source_version_id UUID,
    ADD COLUMN result_id UUID,
    ADD COLUMN stage VARCHAR(80),
    ADD COLUMN retry_of UUID,
    ADD COLUMN error_code VARCHAR(80),
    ADD COLUMN error_retryable BOOLEAN,
    ADD COLUMN error_correlation_id UUID,
    ADD CONSTRAINT uq_ai_operation_actor_type UNIQUE (project_id, initiated_by, operation_type, id),
    ADD CONSTRAINT fk_ai_job_spec FOREIGN KEY (project_id, specification_id) REFERENCES specifications(project_id, id),
    ADD CONSTRAINT fk_ai_job_question FOREIGN KEY (project_id, question_message_id) REFERENCES chat_messages(project_id, id),
    ADD CONSTRAINT fk_ai_job_decision FOREIGN KEY (project_id, decision_id) REFERENCES architectural_decisions(project_id, id),
    ADD CONSTRAINT fk_ai_job_proposal FOREIGN KEY (decision_id, decision_version_id) REFERENCES decision_versions(decision_id, id),
    ADD CONSTRAINT fk_ai_job_source FOREIGN KEY (project_id, source_id) REFERENCES knowledge_sources(project_id, id),
    ADD CONSTRAINT fk_ai_job_retry FOREIGN KEY (project_id, initiated_by, operation_type, retry_of)
        REFERENCES ai_operations(project_id, initiated_by, operation_type, id),
    ADD CONSTRAINT ck_ai_job_retry_not_self CHECK (retry_of IS NULL OR retry_of <> id),
    ADD CONSTRAINT ck_ai_job_input CHECK (
        CASE WHEN stage IS NULL THEN
            num_nonnulls(specification_id, question_message_id, decision_id, decision_version_id, source_id, source_version_id) = 0
        ELSE stage ~ '^[a-z][a-z0-9_]{0,79}$' AND
            CASE operation_type
                WHEN 'task_decomposition' THEN specification_id IS NOT NULL AND num_nonnulls(question_message_id, decision_id, decision_version_id, source_id, source_version_id) = 0
                WHEN 'context_chat' THEN question_message_id IS NOT NULL AND num_nonnulls(specification_id, decision_id, decision_version_id, source_id, source_version_id) = 0
                WHEN 'conflict_check' THEN decision_id IS NOT NULL AND decision_version_id IS NOT NULL AND num_nonnulls(specification_id, question_message_id, source_id, source_version_id) = 0
                WHEN 'context_indexing' THEN source_id IS NOT NULL AND source_version_id IS NOT NULL AND num_nonnulls(specification_id, question_message_id, decision_id, decision_version_id) = 0
                ELSE FALSE
            END
        END
    ),
    ADD CONSTRAINT ck_ai_job_output CHECK (
        CASE WHEN stage IS NULL THEN
            num_nonnulls(result_id, retry_of, error_code, error_retryable, error_correlation_id) = 0
        ELSE (result_id IS NOT NULL) = (status = 'completed') AND
            CASE WHEN status = 'failed' THEN
                error_code IS NOT NULL AND error_code ~ '^[A-Z][A-Z0-9_]{0,79}$'
                AND error_retryable IS NOT NULL AND error_correlation_id IS NOT NULL AND error_message = error_code
            ELSE num_nonnulls(error_code, error_retryable, error_correlation_id) = 0
            END
        END
    );

CREATE INDEX ix_ai_job_spec ON ai_operations(project_id, specification_id) WHERE specification_id IS NOT NULL;
CREATE INDEX ix_ai_job_question ON ai_operations(project_id, question_message_id) WHERE question_message_id IS NOT NULL;
CREATE INDEX ix_ai_job_decision ON ai_operations(project_id, decision_id) WHERE decision_id IS NOT NULL;
CREATE INDEX ix_ai_job_proposal ON ai_operations(decision_id, decision_version_id) WHERE decision_version_id IS NOT NULL;
CREATE INDEX ix_ai_job_source ON ai_operations(project_id, source_id) WHERE source_id IS NOT NULL;
CREATE INDEX ix_ai_job_retry ON ai_operations(project_id, initiated_by, operation_type, retry_of) WHERE retry_of IS NOT NULL;

CREATE UNIQUE INDEX ux_ai_job_active_input
    ON ai_operations(project_id, operation_type, (coalesce(specification_id, question_message_id, decision_version_id, source_version_id)))
    WHERE stage IS NOT NULL AND status IN ('queued', 'running');

-- GitHub verification is synchronous. Only publication and reconciliation are job types.
CREATE TABLE github_jobs (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id),
    initiated_by UUID NOT NULL REFERENCES users(id),
    operation_type VARCHAR(30) NOT NULL,
    connection_id UUID NOT NULL,
    backlog_id UUID,
    structure_revision INTEGER,
    publication_job_id UUID,
    status VARCHAR(20) NOT NULL DEFAULT 'queued',
    stage VARCHAR(80) NOT NULL DEFAULT 'queued',
    result_id UUID,
    error_code VARCHAR(80),
    error_retryable BOOLEAN,
    error_correlation_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    started_at TIMESTAMPTZ,
    finished_at TIMESTAMPTZ,
    CONSTRAINT uq_github_job_project_id UNIQUE (project_id, id),
    CONSTRAINT uq_github_job_actor_type UNIQUE (project_id, initiated_by, operation_type, id),
    CONSTRAINT uq_github_job_connection_id UNIQUE (project_id, connection_id, id),
    CONSTRAINT fk_github_job_connection FOREIGN KEY (project_id, connection_id) REFERENCES github_connections(project_id, id),
    CONSTRAINT fk_github_job_backlog FOREIGN KEY (project_id, backlog_id) REFERENCES backlogs(project_id, id),
    CONSTRAINT fk_github_job_publication FOREIGN KEY (project_id, connection_id, publication_job_id) REFERENCES github_jobs(project_id, connection_id, id),
    CONSTRAINT ck_github_job_input CHECK (
        (operation_type = 'github_publication' AND backlog_id IS NOT NULL
            AND structure_revision IS NOT NULL AND structure_revision > 0 AND publication_job_id IS NULL)
        OR (operation_type = 'github_reconciliation' AND backlog_id IS NULL AND structure_revision IS NULL
            AND (publication_job_id IS NULL OR publication_job_id <> id))
    ),
    CONSTRAINT ck_github_job_lifecycle CHECK (
        stage ~ '^[a-z][a-z0-9_]{0,79}$'
        AND (started_at IS NULL OR started_at >= created_at)
        AND ((status = 'queued' AND started_at IS NULL AND finished_at IS NULL)
          OR (status = 'running' AND started_at IS NOT NULL AND finished_at IS NULL)
          OR (status IN ('completed', 'failed') AND started_at IS NOT NULL AND finished_at IS NOT NULL AND finished_at >= started_at))
    ),
    CONSTRAINT ck_github_job_output CHECK (
        (result_id IS NOT NULL) = (status = 'completed')
        AND CASE WHEN status = 'failed' THEN
            error_code IS NOT NULL AND error_code ~ '^[A-Z][A-Z0-9_]{0,79}$'
            AND error_retryable IS NOT NULL AND error_correlation_id IS NOT NULL
        ELSE num_nonnulls(error_code, error_retryable, error_correlation_id) = 0 END
    )
);
CREATE INDEX ix_github_job_backlog ON github_jobs(project_id, backlog_id) WHERE backlog_id IS NOT NULL;
CREATE INDEX ix_github_job_publication ON github_jobs(project_id, connection_id, publication_job_id) WHERE publication_job_id IS NOT NULL;
CREATE INDEX ix_github_job_actor ON github_jobs(initiated_by);
CREATE UNIQUE INDEX ux_github_job_active_publication ON github_jobs(project_id, connection_id, backlog_id)
    WHERE operation_type = 'github_publication' AND status IN ('queued', 'running');
CREATE UNIQUE INDEX ux_github_job_active_reconcile ON github_jobs(project_id, connection_id, publication_job_id) NULLS NOT DISTINCT
    WHERE operation_type = 'github_reconciliation' AND status IN ('queued', 'running');

ALTER TABLE outbox_events
    ADD COLUMN ai_operation_id UUID,
    ADD COLUMN github_job_id UUID,
    ADD COLUMN claim_owner UUID,
    ADD COLUMN lease_until TIMESTAMPTZ,
    ADD COLUMN claim_generation BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN max_attempts INTEGER,
    ADD COLUMN failure_code VARCHAR(80),
    ADD CONSTRAINT uq_outbox_ai_operation UNIQUE (ai_operation_id),
    ADD CONSTRAINT uq_outbox_github_job UNIQUE (github_job_id),
    ADD CONSTRAINT fk_outbox_ai_operation FOREIGN KEY (project_id, ai_operation_id) REFERENCES ai_operations(project_id, id),
    ADD CONSTRAINT fk_outbox_github_job FOREIGN KEY (project_id, github_job_id) REFERENCES github_jobs(project_id, id),
    ADD CONSTRAINT ck_outbox_job_binding CHECK (
        CASE WHEN max_attempts IS NULL THEN
            num_nonnulls(ai_operation_id, github_job_id, claim_owner, lease_until, failure_code) = 0 AND claim_generation = 0
        ELSE max_attempts BETWEEN 1 AND 100 AND retry_count <= max_attempts AND claim_generation = retry_count
            AND ((ai_operation_id IS NOT NULL AND github_job_id IS NULL AND aggregate_type = 'ai_operation' AND aggregate_id = ai_operation_id)
              OR (github_job_id IS NOT NULL AND ai_operation_id IS NULL AND aggregate_type = 'github_job' AND aggregate_id = github_job_id))
            AND ((status = 'processing' AND claim_owner IS NOT NULL AND lease_until IS NOT NULL
                  AND isfinite(lease_until) AND lease_until > created_at AND claim_generation > 0)
              OR (status <> 'processing' AND claim_owner IS NULL AND lease_until IS NULL))
            AND (status <> 'pending' OR retry_count < max_attempts)
            AND (status NOT IN ('processed', 'failed') OR claim_generation > 0)
            AND (status <> 'failed' OR failure_code IS NOT NULL)
            AND (failure_code IS NULL OR failure_code ~ '^[A-Z][A-Z0-9_]{0,79}$')
            AND last_error IS NULL
        END
    );
CREATE INDEX ix_outbox_job_due ON outbox_events(next_attempt_at, id) WHERE max_attempts IS NOT NULL AND status = 'pending';
CREATE INDEX ix_outbox_job_lease ON outbox_events(lease_until, id) WHERE max_attempts IS NOT NULL AND status = 'processing';

CREATE TABLE job_attempts (
    outbox_id UUID NOT NULL REFERENCES outbox_events(id),
    generation BIGINT NOT NULL,
    worker_id UUID NOT NULL,
    started_at TIMESTAMPTZ NOT NULL,
    finished_at TIMESTAMPTZ,
    outcome VARCHAR(20) NOT NULL DEFAULT 'running',
    failure_code VARCHAR(80),
    CONSTRAINT pk_job_attempt PRIMARY KEY (outbox_id, generation),
    CONSTRAINT ck_job_attempt_state CHECK (
        generation > 0 AND isfinite(started_at)
        AND ((outcome = 'running' AND finished_at IS NULL)
          OR (outcome IN ('succeeded', 'retryable_failure', 'lease_expired', 'terminal_failure')
              AND finished_at IS NOT NULL AND isfinite(finished_at) AND finished_at >= started_at))
        AND ((outcome IN ('retryable_failure', 'lease_expired', 'terminal_failure')
                AND failure_code IS NOT NULL AND failure_code ~ '^[A-Z][A-Z0-9_]{0,79}$')
          OR (outcome IN ('running', 'succeeded') AND failure_code IS NULL))
    )
);
CREATE UNIQUE INDEX ux_job_attempt_running ON job_attempts(outbox_id) WHERE outcome = 'running';

CREATE TABLE job_idempotency (
    project_id UUID NOT NULL REFERENCES projects(id),
    actor_id UUID NOT NULL REFERENCES users(id),
    operation_type VARCHAR(80) NOT NULL,
    target_type VARCHAR(50) NOT NULL,
    target_id UUID NOT NULL,
    idempotency_key VARCHAR(128) COLLATE "C" NOT NULL,
    request_digest BYTEA NOT NULL,
    response_status SMALLINT NOT NULL,
    response_location VARCHAR(512),
    response_ref UUID,
    ai_operation_id UUID,
    github_job_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT pk_job_idempotency PRIMARY KEY (project_id, actor_id, operation_type, target_type, target_id, idempotency_key),
    CONSTRAINT fk_idempotency_ai FOREIGN KEY (project_id, actor_id, operation_type, ai_operation_id)
        REFERENCES ai_operations(project_id, initiated_by, operation_type, id) DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT fk_idempotency_github FOREIGN KEY (project_id, actor_id, operation_type, github_job_id)
        REFERENCES github_jobs(project_id, initiated_by, operation_type, id) DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT ck_job_idempotency_data CHECK (
        operation_type ~ '^[a-z][a-z0-9_]{0,79}$' AND target_type ~ '^[a-z][a-z0-9_]{0,49}$'
        AND (target_type <> 'project' OR target_id = project_id)
        AND idempotency_key ~ '^[A-Za-z0-9._~-]{16,128}$' AND octet_length(request_digest) = 32
        AND isfinite(created_at) AND isfinite(expires_at) AND expires_at >= created_at + INTERVAL '24 hours'
        AND response_status BETWEEN 200 AND 299
        AND (response_location IS NULL OR response_location ~ '^/api/v1/[a-zA-Z0-9/_-]+$')
        AND num_nonnulls(ai_operation_id, github_job_id) <= 1
        AND (response_status = 202) = (num_nonnulls(ai_operation_id, github_job_id) = 1)
        AND (num_nonnulls(ai_operation_id, github_job_id) = 0 OR
            (response_status = 202 AND response_location IS NOT NULL AND response_ref IS NOT NULL
              AND response_ref = coalesce(ai_operation_id, github_job_id)))
    )
);
CREATE INDEX ix_job_idempotency_expiry ON job_idempotency(expires_at);
CREATE INDEX ix_job_idempotency_actor ON job_idempotency(actor_id);
CREATE INDEX ix_job_idempotency_ai ON job_idempotency(ai_operation_id) WHERE ai_operation_id IS NOT NULL;
CREATE INDEX ix_job_idempotency_github ON job_idempotency(github_job_id) WHERE github_job_id IS NOT NULL;

CREATE FUNCTION guard_job_idempotency_deletion() RETURNS trigger LANGUAGE plpgsql
SET search_path = pg_catalog, public AS $guard$
DECLARE job_status TEXT;
BEGIN
    IF OLD.expires_at > clock_timestamp() THEN
        RAISE EXCEPTION 'Idempotency retention has not elapsed' USING ERRCODE = '23514';
    END IF;
    IF OLD.ai_operation_id IS NOT NULL THEN
        SELECT status INTO job_status FROM ai_operations WHERE id = OLD.ai_operation_id FOR SHARE;
    ELSIF OLD.github_job_id IS NOT NULL THEN
        SELECT status INTO job_status FROM github_jobs WHERE id = OLD.github_job_id FOR SHARE;
    END IF;
    IF num_nonnulls(OLD.ai_operation_id, OLD.github_job_id) = 1
        AND (job_status IS NULL OR job_status NOT IN ('completed', 'failed')) THEN
        RAISE EXCEPTION 'Idempotency is retained for an active job' USING ERRCODE = '23514';
    END IF;
    RETURN OLD;
END
$guard$;
CREATE TRIGGER trg_job_idempotency_retention BEFORE DELETE ON job_idempotency
    FOR EACH ROW EXECUTE FUNCTION guard_job_idempotency_deletion();

REVOKE ALL ON FUNCTION guard_job_idempotency_deletion() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION guard_job_idempotency_deletion() TO app_write;
GRANT SELECT, INSERT ON github_jobs, job_attempts, job_idempotency TO app_write;
GRANT UPDATE (status, stage, result_id, error_code, error_retryable, error_correlation_id, started_at, finished_at)
    ON github_jobs TO app_write;
GRANT UPDATE (finished_at, outcome, failure_code) ON job_attempts TO app_write;
GRANT DELETE ON job_idempotency TO app_write;

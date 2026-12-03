--liquibase formatted sql
--changeset teamai:025-analytics-journal splitStatements:false

CREATE TABLE analytics_events (
    event_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    stream TEXT NOT NULL CHECK (stream IN ('operation','review')),
    aggregate_id UUID NOT NULL,
    aggregate_revision BIGINT NOT NULL CHECK (aggregate_revision > 0),
    event_type TEXT NOT NULL,
    schema_version SMALLINT NOT NULL DEFAULT 1 CHECK (schema_version > 0),
    occurred_at TIMESTAMPTZ NOT NULL,
    operation_type TEXT,
    duration_ms BIGINT CHECK (duration_ms >= 0),
    input_tokens INTEGER CHECK (input_tokens >= 0),
    output_tokens INTEGER CHECK (output_tokens >= 0),
    review_outcome TEXT CHECK (review_outcome IN ('accepted','modified','rejected','invalidated')),
    corrections_count INTEGER CHECK (corrections_count >= 0),
    active_review_ms BIGINT CHECK (active_review_ms >= 0),
    available_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    attempts SMALLINT NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 5),
    processed_at TIMESTAMPTZ,
    failed_at TIMESTAMPTZ,
    failure_code TEXT,
    UNIQUE (stream,aggregate_id,aggregate_revision),
    CHECK ((stream='operation' AND event_type IN ('operation_completed','operation_failed')
        AND operation_type IS NOT NULL AND operation_type IN ('task_decomposition','context_chat','conflict_check','context_indexing')
        AND num_nonnulls(review_outcome,corrections_count,active_review_ms)=0)
        OR (stream='review' AND event_type IN ('review_recorded','review_invalidated')
        AND review_outcome IS NOT NULL AND (event_type='review_invalidated')=(review_outcome='invalidated')
        AND num_nonnulls(operation_type,duration_ms,input_tokens,output_tokens)=0)),
    CHECK (num_nonnulls(processed_at,failed_at)<=1)
);
CREATE INDEX ix_analytics_pending ON analytics_events(available_at,event_id)
    WHERE processed_at IS NULL AND failed_at IS NULL;

CREATE TABLE analytics_revisions (
    project_id UUID PRIMARY KEY REFERENCES projects(id) ON DELETE CASCADE,
    revision BIGINT NOT NULL CHECK (revision>0),
    projected_at TIMESTAMPTZ NOT NULL
);
CREATE TABLE analytics_operation_facts (
    operation_id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    finished_at TIMESTAMPTZ NOT NULL,
    operation_type TEXT NOT NULL,
    completed BOOLEAN NOT NULL,
    duration_ms BIGINT,
    input_tokens INTEGER,
    output_tokens INTEGER
);
CREATE INDEX ix_analytics_operations_range ON analytics_operation_facts(project_id,finished_at);
CREATE TABLE analytics_review_facts (
    backlog_id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    revision BIGINT NOT NULL,
    reviewed_at TIMESTAMPTZ NOT NULL,
    outcome TEXT NOT NULL,
    corrections_count INTEGER,
    active_review_ms BIGINT
);
CREATE INDEX ix_analytics_reviews_range ON analytics_review_facts(project_id,reviewed_at) WHERE outcome<>'invalidated';

CREATE FUNCTION analytics_capture_operation() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER
SET search_path=pg_catalog,public AS $body$
BEGIN
    IF NEW.status NOT IN ('completed','failed') OR NEW.finished_at IS NULL THEN RETURN NULL; END IF;
    IF TG_OP='UPDATE' AND OLD.status IN ('completed','failed') AND OLD.finished_at IS NOT NULL THEN RETURN NULL; END IF;
    INSERT INTO analytics_events(project_id,stream,aggregate_id,aggregate_revision,event_type,occurred_at,
        operation_type,duration_ms,input_tokens,output_tokens)
    VALUES(NEW.project_id,'operation',NEW.id,1,'operation_'||NEW.status,NEW.finished_at,
        NEW.operation_type,NEW.duration_ms,NEW.input_tokens,NEW.output_tokens)
    ON CONFLICT(stream,aggregate_id,aggregate_revision) DO NOTHING;
    IF FOUND THEN PERFORM pg_notify('analytics_ingest',''); END IF;
    RETURN NULL;
END $body$;
CREATE TRIGGER trg_analytics_operation AFTER INSERT OR UPDATE OF status,finished_at ON ai_operations
    FOR EACH ROW EXECUTE FUNCTION analytics_capture_operation();

CREATE FUNCTION analytics_capture_review() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER
SET search_path=pg_catalog,public AS $body$
BEGIN
    INSERT INTO analytics_events(project_id,stream,aggregate_id,aggregate_revision,event_type,occurred_at,
        review_outcome,corrections_count,active_review_ms)
    VALUES(NEW.project_id,'review',NEW.backlog_id,NEW.revision,
        CASE WHEN NEW.outcome='invalidated' THEN 'review_invalidated' ELSE 'review_recorded' END,NEW.recorded_at,
        NEW.outcome,NEW.corrections_count,NEW.active_review_duration_ms)
    ON CONFLICT(stream,aggregate_id,aggregate_revision) DO NOTHING;
    IF FOUND THEN PERFORM pg_notify('analytics_ingest',''); END IF;
    RETURN NULL;
END $body$;
CREATE TRIGGER trg_analytics_review AFTER INSERT ON backlog_review_history
    FOR EACH ROW EXECUTE FUNCTION analytics_capture_review();

-- Trigger installation and reconstruction are serialized with writes by the migration transaction.
INSERT INTO analytics_events(project_id,stream,aggregate_id,aggregate_revision,event_type,occurred_at,
    operation_type,duration_ms,input_tokens,output_tokens)
SELECT project_id,'operation',id,1,'operation_'||status,finished_at,operation_type,duration_ms,input_tokens,output_tokens
FROM ai_operations WHERE status IN ('completed','failed') AND finished_at IS NOT NULL
ON CONFLICT(stream,aggregate_id,aggregate_revision) DO NOTHING;

-- Retain the latest revision even when it is a tombstone.
INSERT INTO analytics_events(project_id,stream,aggregate_id,aggregate_revision,event_type,occurred_at,
    review_outcome,corrections_count,active_review_ms)
SELECT DISTINCT ON (backlog_id) project_id,'review',backlog_id,revision,
    CASE WHEN outcome='invalidated' THEN 'review_invalidated' ELSE 'review_recorded' END,
    recorded_at,outcome,corrections_count,active_review_duration_ms
FROM backlog_review_history ORDER BY backlog_id,revision DESC
ON CONFLICT(stream,aggregate_id,aggregate_revision) DO NOTHING;

CREATE FUNCTION analytics_project_one() RETURNS TEXT LANGUAGE plpgsql SECURITY DEFINER
SET search_path=pg_catalog,public AS $body$
DECLARE event analytics_events%ROWTYPE;
DECLARE changed BOOLEAN;
BEGIN
    SELECT * INTO event FROM analytics_events
        WHERE processed_at IS NULL AND failed_at IS NULL AND available_at<=clock_timestamp()
        ORDER BY available_at,event_id LIMIT 1 FOR UPDATE SKIP LOCKED;
    IF NOT FOUND THEN RETURN 'idle'; END IF;
    IF event.schema_version<>1 THEN
        UPDATE analytics_events SET failed_at=clock_timestamp(),failure_code='UNSUPPORTED_SCHEMA'
            WHERE event_id=event.event_id;
        RETURN 'unsupported';
    END IF;
    BEGIN
        IF event.stream='operation' THEN
            INSERT INTO analytics_operation_facts VALUES(event.aggregate_id,event.project_id,event.occurred_at,
                event.operation_type,event.event_type='operation_completed',event.duration_ms,event.input_tokens,event.output_tokens)
            ON CONFLICT(operation_id) DO NOTHING;
        ELSE
            INSERT INTO analytics_review_facts VALUES(event.aggregate_id,event.project_id,event.aggregate_revision,
                event.occurred_at,event.review_outcome,event.corrections_count,event.active_review_ms)
            ON CONFLICT(backlog_id) DO UPDATE SET revision=EXCLUDED.revision,reviewed_at=EXCLUDED.reviewed_at,
                outcome=EXCLUDED.outcome,corrections_count=EXCLUDED.corrections_count,active_review_ms=EXCLUDED.active_review_ms
            WHERE analytics_review_facts.revision<EXCLUDED.revision;
        END IF;
        changed := FOUND;
        IF changed THEN
            INSERT INTO analytics_revisions VALUES(event.project_id,1,clock_timestamp())
            ON CONFLICT(project_id) DO UPDATE SET revision=analytics_revisions.revision+1,projected_at=clock_timestamp();
            PERFORM pg_notify('analytics_projection',event.project_id::TEXT);
        END IF;
        UPDATE analytics_events SET processed_at=clock_timestamp(),attempts=event.attempts+1 WHERE event_id=event.event_id;
        RETURN 'processed';
    EXCEPTION WHEN OTHERS THEN
        UPDATE analytics_events SET attempts=event.attempts+1,failure_code=SQLSTATE,
            failed_at=CASE WHEN event.attempts=4 THEN clock_timestamp() ELSE NULL END,
            available_at=clock_timestamp()+make_interval(secs=>power(2,event.attempts))
            WHERE event_id=event.event_id;
        RETURN CASE WHEN event.attempts=4 THEN 'failed' ELSE 'retry' END;
    END;
END $body$;

REVOKE ALL ON FUNCTION analytics_capture_operation(), analytics_capture_review(), analytics_project_one() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION analytics_project_one() TO app_write;
GRANT SELECT ON analytics_revisions,analytics_operation_facts,analytics_review_facts TO app_write;

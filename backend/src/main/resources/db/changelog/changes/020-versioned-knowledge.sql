--liquibase formatted sql
--changeset teamai:020-versioned-knowledge splitStatements:false

ALTER TABLE knowledge_sources DROP CONSTRAINT ck_knowledge_type,DROP CONSTRAINT ck_knowledge_reference,
    ADD COLUMN backlog_id UUID, ADD COLUMN task_id UUID, ADD COLUMN retired_at TIMESTAMPTZ,
    ADD CONSTRAINT fk_knowledge_backlog FOREIGN KEY(project_id,backlog_id) REFERENCES backlogs(project_id,id),
    ADD CONSTRAINT ck_knowledge_reference CHECK (
        (source_type='specification' AND specification_id IS NOT NULL AND num_nonnulls(decision_id,backlog_id,task_id)=0)
        OR (source_type='decision' AND decision_id IS NOT NULL AND num_nonnulls(specification_id,backlog_id,task_id)=0)
        OR (source_type='task' AND backlog_id IS NOT NULL AND task_id IS NOT NULL AND num_nonnulls(specification_id,decision_id)=0)
        OR (source_type IN ('manual','github') AND num_nonnulls(specification_id,decision_id,backlog_id,task_id)=0));
CREATE UNIQUE INDEX ux_knowledge_task ON knowledge_sources(project_id,task_id) WHERE task_id IS NOT NULL;

CREATE FUNCTION guard_knowledge_identity() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,public AS $body$
BEGIN
    IF (NEW.id,NEW.project_id,NEW.source_type,NEW.specification_id,NEW.decision_id,NEW.backlog_id,NEW.task_id)
        IS DISTINCT FROM
       (OLD.id,OLD.project_id,OLD.source_type,OLD.specification_id,OLD.decision_id,OLD.backlog_id,OLD.task_id) THEN
        RAISE EXCEPTION 'Knowledge source identity is immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $body$;
CREATE TRIGGER trg_knowledge_identity BEFORE UPDATE ON knowledge_sources
    FOR EACH ROW EXECUTE FUNCTION guard_knowledge_identity();

CREATE TABLE knowledge_source_versions (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL,
    source_id UUID NOT NULL,
    version INTEGER NOT NULL CHECK(version>0),
    title VARCHAR(250) NOT NULL,
    content TEXT NOT NULL CHECK(length(btrim(content))>0),
    content_sha256 BYTEA NOT NULL CHECK(octet_length(content_sha256)=32),
    created_by UUID REFERENCES users(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    decision_id UUID,
    decision_version_id UUID,
    task_revision INTEGER CHECK(task_revision>0),
    task_snapshot JSONB,
    CHECK ((task_revision IS NULL AND task_snapshot IS NULL)
        OR (task_revision IS NOT NULL AND task_snapshot IS NOT NULL AND jsonb_typeof(task_snapshot)='object')),
    active_generation_id UUID,
    FOREIGN KEY(project_id,source_id) REFERENCES knowledge_sources(project_id,id),
    FOREIGN KEY(project_id,decision_id,decision_version_id) REFERENCES decision_versions(project_id,decision_id,id),
    CHECK ((decision_id IS NULL)=(decision_version_id IS NULL)),
    UNIQUE(source_id,version),
    UNIQUE(project_id,source_id,id)
);
CREATE UNIQUE INDEX ux_knowledge_adr_version ON knowledge_source_versions(source_id,decision_version_id)
    WHERE decision_version_id IS NOT NULL;

ALTER TABLE ai_operations ADD CONSTRAINT uq_ai_knowledge_binding UNIQUE(project_id,source_id,source_version_id,id),
    ADD CONSTRAINT fk_ai_source_version_scope FOREIGN KEY(project_id,source_id,source_version_id)
        REFERENCES knowledge_source_versions(project_id,source_id,id) NOT VALID;

CREATE TABLE knowledge_index_generations (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL,
    source_id UUID NOT NULL,
    source_version_id UUID NOT NULL,
    embedding_model VARCHAR(200) NOT NULL CHECK(embedding_model='text-embedding-3-small'),
    dimensions INTEGER NOT NULL CHECK(dimensions=1536),
    chunk_count INTEGER NOT NULL CHECK(chunk_count BETWEEN 1 AND 2048),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY(project_id,source_id,source_version_id,id)
        REFERENCES ai_operations(project_id,source_id,source_version_id,id),
    UNIQUE(project_id,source_id,source_version_id,id)
);
ALTER TABLE knowledge_source_versions ADD CONSTRAINT fk_knowledge_active_generation
    FOREIGN KEY(project_id,source_id,id,active_generation_id)
    REFERENCES knowledge_index_generations(project_id,source_id,source_version_id,id);
ALTER TABLE knowledge_chunks DROP CONSTRAINT uq_chunk_index,
    ADD COLUMN project_id UUID, ADD COLUMN source_version_id UUID, ADD COLUMN generation_id UUID, ADD COLUMN token_count INTEGER,
    ADD CONSTRAINT fk_chunk_generation FOREIGN KEY(project_id,source_id,source_version_id,generation_id)
        REFERENCES knowledge_index_generations(project_id,source_id,source_version_id,id),
    ADD CONSTRAINT ux_knowledge_fragment_scope UNIQUE(project_id,source_id,source_version_id,id),
    ADD CONSTRAINT ck_managed_chunk CHECK (
        (generation_id IS NULL AND num_nonnulls(project_id,source_version_id,token_count)=0)
        OR (generation_id IS NOT NULL AND project_id IS NOT NULL AND source_version_id IS NOT NULL
            AND token_count IS NOT NULL AND token_count BETWEEN 1 AND 500
            AND embedding IS NOT NULL AND embedding_model='text-embedding-3-small'
            AND vector_dims(embedding)=1536 AND vector_norm(embedding)>0 AND length(content)<=4000));
CREATE UNIQUE INDEX uq_chunk_index ON knowledge_chunks(source_id,chunk_index) WHERE generation_id IS NULL;
CREATE UNIQUE INDEX ux_knowledge_generation_chunk ON knowledge_chunks(generation_id,chunk_index) WHERE generation_id IS NOT NULL;
CREATE INDEX ix_knowledge_version_operation ON ai_operations(source_version_id,created_at DESC,id DESC) WHERE source_version_id IS NOT NULL;

CREATE FUNCTION guard_index_chunk_position() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,public AS $body$
BEGIN
    IF NEW.generation_id IS NOT NULL AND NEW.chunk_index >= (
        SELECT chunk_count FROM knowledge_index_generations WHERE id=NEW.generation_id) THEN
        RAISE EXCEPTION 'Chunk exceeds index generation range' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $body$;
CREATE TRIGGER trg_index_chunk_position BEFORE INSERT ON knowledge_chunks
    FOR EACH ROW EXECUTE FUNCTION guard_index_chunk_position();

CREATE TABLE adr_proposal_sources (
    project_id UUID NOT NULL,
    decision_id UUID NOT NULL,
    decision_version_id UUID NOT NULL,
    position INTEGER NOT NULL CHECK(position BETWEEN 0 AND 19),
    source_id UUID NOT NULL,
    source_version_id UUID NOT NULL,
    chunk_id UUID,
    PRIMARY KEY(decision_version_id,position),
    FOREIGN KEY(project_id,decision_id,decision_version_id) REFERENCES decision_versions(project_id,decision_id,id),
    FOREIGN KEY(project_id,source_id,source_version_id) REFERENCES knowledge_source_versions(project_id,source_id,id),
    FOREIGN KEY(project_id,source_id,source_version_id,chunk_id) REFERENCES knowledge_chunks(project_id,source_id,source_version_id,id)
);

CREATE FUNCTION guard_proposal_source_position() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,public AS $body$
BEGIN
    IF NEW.position >= (SELECT proposal_source_count FROM decision_versions WHERE id=NEW.decision_version_id) THEN
        RAISE EXCEPTION 'Source exceeds ADR proposal range' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $body$;
CREATE TRIGGER trg_proposal_source_position BEFORE INSERT ON adr_proposal_sources
    FOR EACH ROW EXECUTE FUNCTION guard_proposal_source_position();

CREATE FUNCTION verify_proposal_source_count() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,public AS $body$
BEGIN
    IF NEW.proposal_source_count <> (SELECT count(*) FROM adr_proposal_sources WHERE decision_version_id=NEW.id) THEN
        RAISE EXCEPTION 'Incomplete ADR proposal sources' USING ERRCODE='23514';
    END IF;
    RETURN NULL;
END $body$;
CREATE CONSTRAINT TRIGGER trg_adr_proposal_sources_complete AFTER INSERT ON decision_versions
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION verify_proposal_source_count();

ALTER TABLE job_idempotency DROP CONSTRAINT ck_job_response_snapshot,
    ADD CONSTRAINT ck_job_response_snapshot CHECK (
        response_snapshot IS NULL OR (jsonb_typeof(response_snapshot)='object' AND response_status IN (200,201)
            AND response_ref IS NOT NULL AND (
                (target_type='backlog' AND response_ref=target_id)
                OR (target_type='project' AND operation_type IN ('create_knowledge_source','create_decision'))
                OR (target_type='decision' AND operation_type='create_decision_version'))));

CREATE FUNCTION verify_knowledge_payload() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,public AS $body$
DECLARE scope knowledge_sources%ROWTYPE;
DECLARE expected INTEGER;
BEGIN
    IF TG_OP='UPDATE' AND (to_jsonb(NEW)-ARRAY['active_generation_id','content_sha256'])
        IS DISTINCT FROM (to_jsonb(OLD)-ARRAY['active_generation_id','content_sha256']) THEN
        RAISE EXCEPTION 'Knowledge version payload is immutable' USING ERRCODE='23514';
    END IF;
    IF TG_OP='INSERT' THEN NEW.content_sha256:=sha256(convert_to(NEW.content,'UTF8')); END IF;
    SELECT * INTO scope FROM knowledge_sources WHERE project_id=NEW.project_id AND id=NEW.source_id;
    IF NOT FOUND OR scope.source_type='github' OR
       (scope.source_type='decision' AND (scope.decision_id IS DISTINCT FROM NEW.decision_id OR NEW.decision_version_id IS NULL))
       OR (scope.source_type<>'decision' AND NEW.decision_version_id IS NOT NULL)
       OR ((scope.source_type='task') IS DISTINCT FROM (NEW.task_revision IS NOT NULL)) THEN
        RAISE EXCEPTION 'Invalid knowledge provenance' USING ERRCODE='23514';
    END IF;
    IF TG_OP='INSERT' AND scope.source_type='specification' AND NOT EXISTS (
        SELECT 1 FROM specifications spec WHERE spec.project_id=scope.project_id AND spec.id=scope.specification_id
            AND spec.content=NEW.content AND spec.title=NEW.title) THEN
        RAISE EXCEPTION 'Invalid specification snapshot provenance' USING ERRCODE='23514';
    END IF;
    IF TG_OP='INSERT' AND scope.source_type='task' AND NOT EXISTS (
        SELECT 1 FROM tasks t JOIN backlogs b ON b.id=t.backlog_id
        WHERE t.id=scope.task_id AND b.id=scope.backlog_id AND b.project_id=scope.project_id
          AND b.structure_revision=NEW.task_revision) THEN
        RAISE EXCEPTION 'Invalid task snapshot provenance' USING ERRCODE='23514';
    END IF;
    IF NEW.active_generation_id IS NOT NULL THEN
        SELECT chunk_count INTO expected FROM knowledge_index_generations WHERE id=NEW.active_generation_id
             AND project_id=NEW.project_id AND source_id=NEW.source_id AND source_version_id=NEW.id;
        IF expected IS NULL OR expected <> (SELECT count(*) FROM knowledge_chunks WHERE generation_id=NEW.active_generation_id)
           OR EXISTS (SELECT 1 FROM knowledge_chunks WHERE generation_id=NEW.active_generation_id AND chunk_index>=expected) THEN
            RAISE EXCEPTION 'Incomplete knowledge index' USING ERRCODE='23514';
        END IF;
    END IF;
    RETURN NEW;
END $body$;
CREATE TRIGGER trg_knowledge_payload BEFORE INSERT OR UPDATE ON knowledge_source_versions
    FOR EACH ROW EXECUTE FUNCTION verify_knowledge_payload();

CREATE FUNCTION snapshot_specification(spec specifications) RETURNS void LANGUAGE plpgsql
SET search_path=pg_catalog,public AS $body$
DECLARE source UUID;
BEGIN
    SELECT id INTO source FROM knowledge_sources WHERE project_id=spec.project_id AND specification_id=spec.id
        ORDER BY id LIMIT 1;
    IF source IS NULL THEN
        source := gen_random_uuid();
        INSERT INTO knowledge_sources(id,project_id,source_type,specification_id,title)
            VALUES(source,spec.project_id,'specification',spec.id,spec.title);
    END IF;
    INSERT INTO knowledge_source_versions(id,project_id,source_id,version,title,content,created_by,created_at)
        VALUES(gen_random_uuid(),spec.project_id,source,1,spec.title,spec.content,spec.uploaded_by,spec.created_at)
        ON CONFLICT(source_id,version) DO NOTHING;
END $body$;
CREATE FUNCTION capture_specification_knowledge() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,public AS $body$
BEGIN PERFORM snapshot_specification(NEW); RETURN NULL; END $body$;
CREATE TRIGGER trg_specification_knowledge AFTER INSERT ON specifications
    FOR EACH ROW EXECUTE FUNCTION capture_specification_knowledge();

CREATE FUNCTION snapshot_task(work tasks) RETURNS void LANGUAGE plpgsql
SET search_path=pg_catalog,public AS $body$
DECLARE source UUID;
DECLARE graph backlogs%ROWTYPE;
DECLARE body TEXT;
DECLARE latest knowledge_source_versions%ROWTYPE;
DECLARE snapshot JSONB;
DECLARE blockers TEXT;
DECLARE blocked TEXT;
BEGIN
    SELECT * INTO graph FROM backlogs WHERE id=work.backlog_id;
    SELECT id INTO source FROM knowledge_sources WHERE project_id=graph.project_id AND task_id=work.id;
    IF source IS NULL THEN
        source := gen_random_uuid();
        INSERT INTO knowledge_sources(id,project_id,source_type,backlog_id,task_id,title)
            VALUES(source,graph.project_id,'task',work.backlog_id,work.id,work.title);
    END IF;
    SELECT string_agg(blocking_task_id::text,', ' ORDER BY blocking_task_id) INTO blockers FROM task_dependencies
        WHERE backlog_id=work.backlog_id AND blocked_task_id=work.id;
    SELECT string_agg(blocked_task_id::text,', ' ORDER BY blocked_task_id) INTO blocked FROM task_dependencies
        WHERE backlog_id=work.backlog_id AND blocking_task_id=work.id;
    snapshot := (to_jsonb(work)-ARRAY['status','updated_at','created_at']) ||
        jsonb_build_object('blockingTaskIds',blockers,'blockedTaskIds',blocked);
    body := concat_ws(E'\n\n',work.title,work.description,work.acceptance_criteria,
        'Type: '||work.task_type,'Priority: '||work.priority,'Order: '||work.sort_order,
        'Parent: '||work.parent_task_id,array_to_string(work.requirement_references,', '),
        'Blocked by: '||blockers,'Blocks: '||blocked);
    SELECT * INTO latest FROM knowledge_source_versions WHERE source_id=source ORDER BY version DESC LIMIT 1;
    IF latest.id IS NULL OR latest.task_snapshot IS DISTINCT FROM snapshot THEN
        INSERT INTO knowledge_source_versions(id,project_id,source_id,version,title,content,task_revision,task_snapshot)
            VALUES(gen_random_uuid(),graph.project_id,source,coalesce(latest.version,0)+1,work.title,body,graph.structure_revision,snapshot);
    END IF;
    UPDATE knowledge_sources SET retired_at=NULL,updated_at=clock_timestamp(),title=work.title WHERE id=source;
END $body$;
CREATE FUNCTION sync_knowledge_task(target UUID) RETURNS void LANGUAGE plpgsql
SET search_path=pg_catalog,public AS $body$
DECLARE current_task tasks%ROWTYPE;
BEGIN
    SELECT * INTO current_task FROM tasks WHERE id=target;
    IF FOUND THEN PERFORM snapshot_task(current_task);
    ELSE UPDATE knowledge_sources SET retired_at=clock_timestamp() WHERE task_id=target AND retired_at IS NULL;
    END IF;
END $body$;
CREATE FUNCTION capture_task_knowledge() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,public AS $body$
BEGIN
    PERFORM sync_knowledge_task(CASE WHEN TG_OP='DELETE' THEN OLD.id ELSE NEW.id END);
    RETURN NULL;
END $body$;
CREATE CONSTRAINT TRIGGER trg_task_knowledge AFTER INSERT OR UPDATE OF title,description,acceptance_criteria,
    task_type,priority,sort_order,parent_task_id,requirement_references OR DELETE ON tasks
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION capture_task_knowledge();

CREATE FUNCTION capture_dependency_knowledge() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,public AS $body$
BEGIN
    IF TG_OP<>'INSERT' THEN
        PERFORM sync_knowledge_task(OLD.blocking_task_id);
        PERFORM sync_knowledge_task(OLD.blocked_task_id);
    END IF;
    IF TG_OP<>'DELETE' THEN
        PERFORM sync_knowledge_task(NEW.blocking_task_id);
        PERFORM sync_knowledge_task(NEW.blocked_task_id);
    END IF;
    RETURN NULL;
END $body$;
CREATE CONSTRAINT TRIGGER trg_dependency_knowledge AFTER INSERT OR UPDATE OR DELETE ON task_dependencies
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION capture_dependency_knowledge();

CREATE FUNCTION capture_approved_adr_knowledge() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,public AS $body$
DECLARE source UUID;
DECLARE approved decision_versions%ROWTYPE;
BEGIN
    IF NEW.current_approved_version_id IS NOT DISTINCT FROM OLD.current_approved_version_id
        OR NEW.current_approved_version_id IS NULL THEN RETURN NULL; END IF;
    SELECT * INTO approved FROM decision_versions WHERE decision_id=NEW.id AND project_id=NEW.project_id
        AND id=NEW.current_approved_version_id;
    IF NOT FOUND THEN RAISE EXCEPTION 'Missing approved ADR payload' USING ERRCODE='23503'; END IF;
    SELECT id INTO source FROM knowledge_sources WHERE project_id=NEW.project_id AND decision_id=NEW.id ORDER BY id LIMIT 1;
    IF source IS NULL THEN
        source:=gen_random_uuid();
        INSERT INTO knowledge_sources(id,project_id,source_type,decision_id,title)
            VALUES(source,NEW.project_id,'decision',NEW.id,approved.title);
    END IF;
    INSERT INTO knowledge_source_versions(id,project_id,source_id,version,title,content,created_by,decision_id,decision_version_id)
        VALUES(gen_random_uuid(),NEW.project_id,source,approved.version,approved.title,
            concat_ws(E'\n\n',approved.title,approved.context_text,approved.decision_text,approved.rationale,approved.consequences),
            approved.created_by,NEW.id,approved.id) ON CONFLICT DO NOTHING;
    RETURN NULL;
END $body$;
CREATE TRIGGER trg_approved_adr_knowledge AFTER UPDATE OF current_approved_version_id ON architectural_decisions
    FOR EACH ROW EXECUTE FUNCTION capture_approved_adr_knowledge();

SELECT snapshot_specification(s) FROM specifications s;
SELECT snapshot_task(t) FROM tasks t;

GRANT SELECT, INSERT ON knowledge_source_versions,knowledge_index_generations,adr_proposal_sources TO app_write;
GRANT UPDATE(active_generation_id) ON knowledge_source_versions TO app_write;
REVOKE UPDATE, DELETE ON knowledge_chunks FROM app_write;

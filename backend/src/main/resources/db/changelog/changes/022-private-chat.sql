--liquibase formatted sql
--changeset teamai:022-private-chat splitStatements:false

ALTER TABLE chat_messages ADD COLUMN sequence INTEGER, ADD COLUMN reply_to_message_id UUID,
    ADD COLUMN answer_status VARCHAR(24), ADD COLUMN source_ids UUID[];
WITH ordered AS (
    SELECT id,row_number() OVER (PARTITION BY session_id ORDER BY created_at,id) AS position FROM chat_messages
)
UPDATE chat_messages m SET sequence=ordered.position FROM ordered WHERE ordered.id=m.id;

ALTER TABLE chat_messages ALTER COLUMN sequence SET NOT NULL,
    ADD CONSTRAINT ck_chat_sequence CHECK (sequence>0),
    ADD CONSTRAINT uq_chat_sequence UNIQUE(session_id,sequence),
    ADD CONSTRAINT uq_chat_session_message UNIQUE(project_id,session_id,id),
    ADD CONSTRAINT uq_chat_question_actor UNIQUE(project_id,id,author_id),
    ADD CONSTRAINT fk_chat_reply_session FOREIGN KEY(project_id,session_id,reply_to_message_id)
        REFERENCES chat_messages(project_id,session_id,id),
    ADD CONSTRAINT ck_managed_chat_answer CHECK (
        (reply_to_message_id IS NULL AND answer_status IS NULL)
        OR (sender='assistant' AND reply_to_message_id IS NOT NULL AND ai_operation_id IS NOT NULL
            AND answer_status IS NOT NULL AND answer_status IN ('grounded','insufficient_context'))),
    ADD CONSTRAINT ck_managed_chat_question CHECK (
        source_ids IS NULL OR (sender='user' AND cardinality(source_ids)<=20 AND array_position(source_ids,NULL) IS NULL));

CREATE UNIQUE INDEX ux_chat_single_answer ON chat_messages(reply_to_message_id) WHERE reply_to_message_id IS NOT NULL;
ALTER TABLE ai_operations ADD CONSTRAINT uq_chat_operation_question UNIQUE(project_id,question_message_id,id),
    ADD CONSTRAINT fk_chat_operation_author FOREIGN KEY(project_id,question_message_id,initiated_by)
        REFERENCES chat_messages(project_id,id,author_id) NOT VALID;
ALTER TABLE chat_messages ADD CONSTRAINT fk_chat_answer_operation
    FOREIGN KEY(project_id,reply_to_message_id,ai_operation_id)
    REFERENCES ai_operations(project_id,question_message_id,id);

ALTER TABLE ai_operations ADD COLUMN chat_session_id UUID,
    ADD CONSTRAINT fk_chat_operation_session FOREIGN KEY(project_id,chat_session_id,question_message_id)
        REFERENCES chat_messages(project_id,session_id,id);
CREATE UNIQUE INDEX ux_chat_single_outstanding ON ai_operations(project_id,chat_session_id)
    WHERE chat_session_id IS NOT NULL AND status IN ('queued','running');

CREATE FUNCTION bind_chat_operation() RETURNS trigger LANGUAGE plpgsql SET search_path=pg_catalog,public AS $body$
BEGIN
    IF TG_OP='UPDATE' THEN
        IF (NEW.chat_session_id,NEW.question_message_id,NEW.initiated_by)
            IS DISTINCT FROM (OLD.chat_session_id,OLD.question_message_id,OLD.initiated_by) THEN
            RAISE EXCEPTION 'Chat operation binding is immutable' USING ERRCODE='23514';
        END IF;
    ELSIF NEW.question_message_id IS NOT NULL THEN
        SELECT q.session_id INTO NEW.chat_session_id FROM chat_messages q
           WHERE q.id=NEW.question_message_id AND q.project_id=NEW.project_id;
    ELSIF NEW.chat_session_id IS NOT NULL THEN
        RAISE EXCEPTION 'Chat operation requires a question' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $body$;
CREATE TRIGGER trg_chat_operation_binding BEFORE INSERT OR UPDATE OF chat_session_id,question_message_id,initiated_by ON ai_operations
    FOR EACH ROW EXECUTE FUNCTION bind_chat_operation();

CREATE FUNCTION append_chat_message() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,public AS $body$
DECLARE owner_id UUID;
DECLARE next_sequence INTEGER;
BEGIN
    SELECT s.created_by INTO owner_id FROM chat_sessions s WHERE s.project_id=NEW.project_id
        AND s.id=NEW.session_id FOR UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'Missing chat session' USING ERRCODE='23503'; END IF;
    IF NEW.source_ids IS NOT NULL AND NEW.author_id IS DISTINCT FROM owner_id THEN
        RAISE EXCEPTION 'Managed question must belong to the session owner' USING ERRCODE='23514';
    END IF;
    IF NEW.reply_to_message_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM chat_messages q WHERE q.project_id=NEW.project_id AND q.session_id=NEW.session_id
            AND q.id=NEW.reply_to_message_id AND q.source_ids IS NOT NULL AND q.author_id=owner_id) THEN
        RAISE EXCEPTION 'Missing original assistant question' USING ERRCODE='23514';
    END IF;
    SELECT coalesce(max(sequence),0)+1 INTO next_sequence FROM chat_messages WHERE session_id=NEW.session_id;
    NEW.sequence=next_sequence;
    RETURN NEW;
END $body$;
CREATE TRIGGER trg_chat_message_sequence BEFORE INSERT ON chat_messages
    FOR EACH ROW EXECUTE FUNCTION append_chat_message();

ALTER TABLE chat_message_sources ADD COLUMN source_version_id UUID,
    ADD CONSTRAINT fk_managed_chat_citation FOREIGN KEY(project_id,source_id,source_version_id,chunk_id)
        REFERENCES knowledge_chunks(project_id,source_id,source_version_id,id);

CREATE FUNCTION verify_managed_chat_citation() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,public AS $body$
BEGIN
    IF EXISTS (SELECT 1 FROM chat_messages m JOIN ai_operations a ON a.project_id=m.project_id AND a.id=m.ai_operation_id
        WHERE m.project_id=NEW.project_id AND m.id=NEW.message_id AND m.reply_to_message_id IS NOT NULL
            AND (NEW.source_version_id IS NULL OR a.status<>'running')) THEN
        RAISE EXCEPTION 'Managed citation must reference an exact source version' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $body$;
CREATE TRIGGER trg_managed_chat_citation BEFORE INSERT ON chat_message_sources
    FOR EACH ROW EXECUTE FUNCTION verify_managed_chat_citation();

CREATE FUNCTION verify_managed_chat_answer() RETURNS trigger LANGUAGE plpgsql
SET search_path=pg_catalog,public AS $body$
DECLARE citation_count INTEGER;
BEGIN
    SELECT count(*) INTO citation_count FROM chat_message_sources c WHERE c.project_id=NEW.project_id AND c.message_id=NEW.id;
    IF (NEW.answer_status='grounded' AND citation_count NOT BETWEEN 1 AND 5)
        OR (NEW.answer_status='insufficient_context' AND citation_count<>0)
        OR NOT EXISTS (SELECT 1 FROM ai_operations a WHERE a.project_id=NEW.project_id AND a.id=NEW.ai_operation_id
            AND a.question_message_id=NEW.reply_to_message_id AND a.result_id=NEW.id AND a.status='completed') THEN
        RAISE EXCEPTION 'Invalid managed answer settlement' USING ERRCODE='23514';
    END IF;
    RETURN NULL;
END $body$;
CREATE CONSTRAINT TRIGGER trg_managed_chat_answer AFTER INSERT ON chat_messages
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW WHEN (NEW.reply_to_message_id IS NOT NULL)
    EXECUTE FUNCTION verify_managed_chat_answer();

CREATE INDEX ix_chat_session_owner_timeline ON chat_sessions(project_id,created_by,updated_at DESC,id DESC);

REVOKE UPDATE,DELETE ON chat_sessions,chat_messages,chat_message_sources FROM app_write;
GRANT UPDATE(updated_at) ON chat_sessions TO app_write;

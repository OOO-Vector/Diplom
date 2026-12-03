--liquibase formatted sql
--changeset teamai:024-semantic-interaction-identity splitStatements:false

-- Keep the JSON identity of historical vector-only checks byte-equivalent.
CREATE OR REPLACE FUNCTION conflict_model_identity(model ml_models) RETURNS JSONB LANGUAGE sql STABLE
SET search_path=pg_catalog,public AS $body$
    SELECT jsonb_build_object('modelName',model.name,'modelVersion',model.version,'algorithm',model.algorithm,
        'artifactSha256',model.artifact_sha256,'featureSchemaVersion',model.training_config->>'featureSchemaVersion',
        'embeddingModel',model.training_config->>'embeddingModel',
        'embeddingDimensions',model.training_config->'embeddingDimensions')
        || CASE WHEN jsonb_exists(model.training_config,'bundleSha256')
            THEN jsonb_build_object('bundleSha256',model.training_config->>'bundleSha256') ELSE '{}'::jsonb END
$body$;

ALTER TABLE ml_models ADD CONSTRAINT ck_semantic_interaction_registry CHECK (
    training_config->>'featureSchemaVersion' IS DISTINCT FROM 'semantic-interaction-301-v1'
    OR (jsonb_exists_all(training_config,ARRAY['bundleSha256','baseFeatureSchemaVersion','nliRevision','threshold','embeddingModel','embeddingDimensions'])
        AND coalesce(training_config->>'bundleSha256' ~ '^[0-9a-f]{64}$',FALSE)
        AND coalesce(training_config->>'nliRevision' ~ '^[0-9a-f]{40}$',FALSE)
        AND coalesce(training_config->>'baseFeatureSchemaVersion'='pair-6145-v1',FALSE)
        AND coalesce(training_config->>'embeddingModel'='text-embedding-3-small',FALSE)
        AND coalesce(training_config->'embeddingDimensions'='1536'::jsonb,FALSE)
        AND coalesce(jsonb_typeof(training_config->'threshold')='number',FALSE)));

\set ON_ERROR_STOP on
BEGIN;
SELECT set_config('teamai.ml.ready_bundle', :'ready_bundle', true);
LOCK TABLE ml_models, ml_datasets IN SHARE ROW EXCLUSIVE MODE;

DO $body$
DECLARE bundle CONSTANT TEXT := '94b0c1ae6b4d3105c496b8911156b5193ba39b367f3e20d85cd84059ce68a16a';
DECLARE digest CONSTANT TEXT := 'ccb67bb7ed841df77e7021059a349fbb8fe373fca2f1c70b3ae403eaee7be59d';
DECLARE manifest CONSTANT TEXT := '536a531548b82130709cbfde38497b771cf8d158aeeacfe5fbaa5f56c9ab4e64';
DECLARE checkpoint CONSTANT TEXT := '2cf3734af56d1ce76156';
DECLARE dataset ml_datasets%ROWTYPE;
DECLARE registered ml_models%ROWTYPE;
DECLARE config JSONB := jsonb_build_object(
    'featureSchemaVersion','semantic-interaction-301-v1','baseFeatureSchemaVersion','pair-6145-v1',
    'embeddingModel','text-embedding-3-small','embeddingDimensions',1536,'bundleSha256',bundle,
    'nliModel','cross-encoder/nli-deberta-v3-small','nliRevision','fa2804872c3b4bd748f38c0185cc85775361e735',
    'nliMaximumLength',512,'threshold',0.36858537793159485,'experiment','EXP-15','inputDimensions',301,
    'architecture',jsonb_build_array(301,32,16,1),'trainingReport',jsonb_build_object('bestEpoch',4,'dropout',0.3,
        'learningRate',0.001,'weightDecay',0.01,'batchSize',64,'seed',123),
    'trainedAtSource','Last recorded TensorBoard training event for EXP-15 checkpoint',
    'humanLabelReview','pending','scoreCalibrated',false,'test',jsonb_build_object('samples',1490,
        'accuracy',0.7785234899328859,'precision',0.7382319173363949,'recall',0.8630872483221477,
        'f1',0.7957920792079208,'rocAuc',0.8745696139813522,'meetsSrs',false));
BEGIN
    IF current_setting('teamai.ml.ready_bundle',true) IS DISTINCT FROM bundle THEN
        RAISE EXCEPTION 'Verified ML readiness is required';
    END IF;
    INSERT INTO ml_datasets(id,name,version,description,origin,content_sha256)
    VALUES (gen_random_uuid(),'ADR conflict dataset','3.0.0-candidate',
        'Synthetic candidate with held-out splits. Digest identifies the frozen dataset manifest. Independent label review pending.','synthetic',manifest)
    ON CONFLICT(name,version) DO NOTHING;
    SELECT * INTO dataset FROM ml_datasets WHERE name='ADR conflict dataset' AND version='3.0.0-candidate';
    IF dataset.content_sha256<>manifest OR dataset.origin<>'synthetic' THEN RAISE EXCEPTION 'Dataset identity mismatch'; END IF;

    SELECT * INTO registered FROM ml_models WHERE name='Semantic Interaction MLP' AND version=checkpoint;
    IF FOUND AND (registered.artifact_sha256,registered.dataset_id,registered.algorithm,registered.training_config)
        IS DISTINCT FROM (digest,dataset.id,'mlp',config) THEN
        RAISE EXCEPTION 'Existing model identity differs from the frozen release';
    END IF;
    UPDATE ml_models SET is_active=false
        WHERE name='Semantic Interaction MLP' AND version<>checkpoint AND is_active;
    INSERT INTO ml_models(id,dataset_id,name,version,model_type,algorithm,artifact_uri,artifact_sha256,training_config,
                          training_seed,precision_score,recall_score,f1_score,trained_at,is_active)
    VALUES (gen_random_uuid(),dataset.id,'Semantic Interaction MLP',checkpoint,'classifier','mlp','ml/model/model.onnx',
        digest,config,123,0.7382,0.8631,0.7958,TIMESTAMPTZ '2026-12-03 17:06:45.096182+00',true)
    ON CONFLICT(name,version) DO UPDATE SET is_active=true WHERE NOT ml_models.is_active;
END $body$;
COMMIT;

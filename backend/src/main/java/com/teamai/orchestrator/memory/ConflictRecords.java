package com.teamai.orchestrator.memory;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.ai.FrozenModel;
import com.teamai.orchestrator.core.api.PageResponse;
import com.teamai.orchestrator.core.application.ProjectService;
import com.teamai.orchestrator.operations.OperationHandler.Conflict;
import com.teamai.orchestrator.operations.OperationView;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.teamai.orchestrator.memory.KnowledgeStore.time;
import static com.teamai.orchestrator.memory.KnowledgeStore.uuid;

@Repository
class ConflictRecords {
    private static final String SCOPE=" WHERE c.project_id=? AND c.proposed_decision_id=? AND c.proposed_version_id=?"
            +" AND c.approved_generation IS NOT NULL";
    private final JdbcTemplate db;
    private final ObjectMapper json;

    ConflictRecords(JdbcTemplate db,ObjectMapper json) {
        this.db=db;
        this.json=json;
    }

    record Statement(UUID decisionId,String status,AiProviders.DecisionStatement content) {}
    record Pair(Statement approved,ContextEngine.Passage passage,AiProviders.Prediction prediction) {}
    record Evidence(UUID decisionId,UUID versionId,WorkflowEvidence.Citation citation,String predictedClass,
                    Double score,String modelVersion,UUID modelId,String featureSchemaVersion,double threshold) {}
    record Check(UUID id,UUID operationId,UUID decisionId,UUID versionId,Instant checkedAt,String result,String freshness,
                 List<Evidence> evidence,String explanationStatus,String explanation,
                 @JsonInclude(JsonInclude.Include.NON_NULL) OperationView.Error explanationError) {}
    record Explanation(String status,String text,OperationView.Error error) {}

    Statement statement(UUID project,Conflict input) {
        return db.query("""
                SELECT * FROM decision_versions WHERE project_id=? AND decision_id=? AND id=?
                """,(r,n)->statement(r),project,input.decisionId(),input.versionId()).stream()
                .findFirst().orElseThrow(MemoryAccess::missing);
    }

    Statement citedDecision(UUID project,ContextEngine.Passage reference) {
        return db.query("""
                SELECT v.* FROM knowledge_source_versions s JOIN decision_versions v
                  ON v.project_id=s.project_id AND v.decision_id=s.decision_id AND v.id=s.decision_version_id
                WHERE s.project_id=? AND s.source_id=? AND s.id=?
                """,(r,n)->statement(r),project,reference.sourceId(),reference.sourceVersionId())
                .stream().findFirst().orElseThrow(MemoryAccess::missing);
    }

    long approvedGeneration(UUID project) {
        return db.queryForObject("""
                SELECT coalesce((SELECT generation FROM approved_decision_generations WHERE project_id=?),0)
                """,Long.class,project);
    }

    record ModelBinding(UUID id,long revision) {}

    Optional<ModelBinding> activeModel(AiProviders.ModelIdentity model) {
        if (model==null || !AiProviders.EMBEDDING_MODEL.equals(model.embeddingModel())
                || model.embeddingDimensions()!=AiProviders.EMBEDDING_DIMENSIONS
                || !(FrozenModel.IDENTITY.equals(model) || "pair-6145-v1".equals(model.featureSchemaVersion()))
                || !("mlp".equals(model.algorithm()) || "logistic_regression".equals(model.algorithm()))) return Optional.empty();
        return db.query("""
                SELECT id,configuration_revision FROM ml_models m WHERE m.name=? AND m.version=? AND m.is_active
                    AND conflict_model_identity(m)=?::jsonb
                    AND (NOT ? OR (m.training_config->>'nliRevision'=? AND m.training_config->'threshold'=?::jsonb))
                """,(r,n)->new ModelBinding(uuid(r,"id"),r.getLong("configuration_revision")),model.modelName(),model.modelVersion(),json.writeValueAsString(model),FrozenModel.IDENTITY.equals(model),FrozenModel.NLI_REVISION,
                Double.toString(FrozenModel.THRESHOLD)).stream().findFirst();
    }

    UUID save(UUID project,Conflict input,UUID operation,long generation,ModelBinding binding,AiProviders.ModelIdentity model,
              String outcome,Explanation explanation,List<Pair> pairs) {
        UUID id=UUID.randomUUID();
        var error=explanation.error;
        db.update("""
                INSERT INTO conflict_checks(id,project_id,proposed_decision_id,proposed_version_id,ai_operation_id,
                    approved_generation,model_id,model_configuration_revision,model_identity,result,explanation_status,explanation,
                    explanation_error_code,explanation_error_retryable,explanation_error_id)
                VALUES (?,?,?,?,?,?,?,?,?::jsonb,?,?,?,?,?,?)
                """,id,project,input.decisionId(),input.versionId(),operation,generation,binding.id,binding.revision,json.writeValueAsString(model),
                outcome,explanation.status,explanation.text,error==null?null:error.code(),
                error==null?null:error.retryable(),error==null?null:error.correlationId());
        for (var pair : pairs) {
            var p=pair.passage;
            var decision=pair.approved;
            var prediction=pair.prediction;
            db.update("""
                    INSERT INTO conflict_evidence(id,project_id,conflict_check_id,related_decision_id,decision_version_id,
                        evidence_text,source_id,source_version_id,chunk_id)
                    VALUES (?,?,?,?,?,?,?,?,?)
                    """,UUID.randomUUID(),project,id,decision.decisionId,decision.content.versionId(),
                    p.excerpt(),p.sourceId(),p.sourceVersionId(),p.chunkId());
            db.update("""
                    INSERT INTO ml_predictions(id,project_id,conflict_check_id,compared_decision_id,compared_version_id,
                        model_id,prediction,confidence_score,threshold)
                    VALUES (?,?,?,?,?,?,?,?,?)
                    """,UUID.randomUUID(),project,id,decision.decisionId,decision.content.versionId(),binding.id,
                    prediction.predictedClass(),prediction.score(),prediction.threshold());
        }
        return id;
    }

    PageResponse<Check> list(UUID project,Conflict input,int page,int size) {
        long offset=ProjectService.page(page,size).getOffset();
        long count=db.queryForObject("SELECT count(*) FROM conflict_checks c"+SCOPE,Long.class,project,input.decisionId(),input.versionId());
        var items=db.query("SELECT c.*,managed_conflict_current(c) AS current FROM conflict_checks c"+SCOPE
                +" ORDER BY checked_at DESC,id DESC LIMIT ? OFFSET ?",(r,n)->check(r),project,input.decisionId(),
                input.versionId(),size,offset);
        return PageResponse.of(items,page,size,count);
    }

    Check read(UUID project,Conflict input,UUID id) {
        return db.query("SELECT c.*,managed_conflict_current(c) AS current FROM conflict_checks c"+SCOPE+" AND c.id=?",
                (r,n)->check(r),project,input.decisionId(),input.versionId(),id).stream().findFirst().orElseThrow(MemoryAccess::missing);
    }

    private Check check(ResultSet row) throws SQLException {
        UUID id=uuid(row,"id");
        UUID project=uuid(row,"project_id");
        var evidence=db.query("""
                SELECT e.*,v.title,p.prediction,p.confidence_score,p.threshold,m.model_id,m.model_identity
                FROM conflict_evidence e JOIN conflict_checks m ON m.project_id=e.project_id AND m.id=e.conflict_check_id
                JOIN knowledge_source_versions v ON v.project_id=e.project_id AND v.source_id=e.source_id AND v.id=e.source_version_id
                JOIN ml_predictions p ON p.project_id=e.project_id AND p.conflict_check_id=e.conflict_check_id
                    AND p.compared_version_id=e.decision_version_id AND p.model_id=m.model_id
                WHERE e.project_id=? AND e.conflict_check_id=? ORDER BY p.created_at,p.id
                """,(r,n)->{
            var citation=WorkflowEvidence.Citation.of(project,uuid(r,"source_id"),uuid(r,"source_version_id"),uuid(r,"chunk_id"),
                    r.getString("title"),r.getString("evidence_text"));
            var model=json.readTree(r.getString("model_identity"));
            return new Evidence(uuid(r,"related_decision_id"),uuid(r,"decision_version_id"),citation,r.getString("prediction"),
                    r.getObject("confidence_score",Double.class),model.get("modelVersion").asString(),uuid(r,"model_id"),
                    model.get("featureSchemaVersion").asString(),r.getDouble("threshold"));
        },project,id);
        String code=row.getString("explanation_error_code");
        OperationView.Error error=code==null?null:new OperationView.Error(code,"Conflict explanation could not be completed",
                row.getBoolean("explanation_error_retryable"),uuid(row,"explanation_error_id"));
        return new Check(id,uuid(row,"ai_operation_id"),uuid(row,"proposed_decision_id"),uuid(row,"proposed_version_id"),
                time(row,"checked_at"),row.getString("result"),row.getBoolean("current")?"current":"stale",evidence,
                row.getString("explanation_status"),row.getString("explanation"),error);
    }

    private static Statement statement(ResultSet row) throws SQLException {
        var content=new AiProviders.DecisionStatement(uuid(row,"id"),row.getString("title"),row.getString("context_text"),
                row.getString("decision_text"),row.getString("rationale"),row.getString("consequences"));
        return new Statement(uuid(row,"decision_id"),row.getString("version_status"),content);
    }
}

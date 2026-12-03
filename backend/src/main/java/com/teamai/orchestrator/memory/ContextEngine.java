package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.operations.OperationHandler.ClassifiedFailure;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.teamai.orchestrator.memory.KnowledgeStore.uuid;

@Service
public class ContextEngine {
    private static final String SCOPED = """
            WITH eligible AS MATERIALIZED (
                SELECT s.id source_id,v.id version_id,v.active_generation_id
                FROM knowledge_sources s JOIN knowledge_source_versions v ON v.project_id=s.project_id AND v.source_id=s.id
                WHERE s.project_id=? AND (NOT ? OR s.source_type='decision')
                  AND (?='' OR s.id=ANY(string_to_array(?,',')::uuid[]))
                  AND %s
                LIMIT ?
            ), candidates AS MATERIALIZED (
                SELECT c.id,c.source_id,c.source_version_id,c.chunk_index,c.content,c.token_count,c.embedding
                FROM eligible e JOIN knowledge_index_generations g ON g.id=e.active_generation_id
                JOIN knowledge_chunks c ON c.generation_id=g.id AND c.source_id=e.source_id AND c.source_version_id=e.version_id
                WHERE g.embedding_model='text-embedding-3-small' AND g.dimensions=1536
                    AND c.embedding_model=g.embedding_model AND vector_dims(c.embedding)=g.dimensions
                LIMIT ?
            )
            """.formatted(KnowledgeStore.ELIGIBLE);

    public enum Purpose { PROJECT, TASK, CONFLICT, ASSISTANT }
    public enum EvidenceStatus { AVAILABLE, EMPTY, INSUFFICIENT_CONTEXT }
    public enum FailureReason { UNAVAILABLE, TIMEOUT, RATE_LIMITED, INVALID_EMBEDDING, PROVIDER_REJECTED, INDEX_NOT_READY, CANDIDATE_BUDGET_EXCEEDED }

    public static final class RetrievalFailure extends RuntimeException {
        private final FailureReason reason;

        RetrievalFailure(FailureReason reason) {
            super("Context retrieval could not be completed");
            this.reason=reason;
        }

        public FailureReason reason() { return reason; }
    }

    public record RetrievalBudget(int topK,int maxContextTokens,int maxCandidates) {
        public RetrievalBudget {
            if (topK<1 || topK>5 || maxContextTokens<1 || maxContextTokens>2500 || maxCandidates<1 || maxCandidates>10000)
                throw CoreException.invalid();
        }
        public static RetrievalBudget defaults() { return new RetrievalBudget(5,2500,5000); }
    }

    public record ContextQuery(UUID projectId,UUID actor,Purpose purpose,Set<UUID> optionalSourceIds,
                               String query,RetrievalBudget budget) {
        public ContextQuery {
            MemoryRequests.validateText(query,12000);
            if (projectId==null || actor==null || purpose==null || budget==null || optionalSourceIds==null
                    || optionalSourceIds.size()>100 || optionalSourceIds.stream().anyMatch(java.util.Objects::isNull))
                throw CoreException.invalid();
            optionalSourceIds=Set.copyOf(optionalSourceIds);
        }
    }

    public record Passage(UUID sourceId,UUID sourceVersionId,UUID chunkId,String excerpt,
                          int tokenCount,double cosineDistance) {}
    public record ContextPackage(List<Passage> passages,EvidenceStatus evidenceStatus,String embeddingModel,int embeddingDimensions) {}
    private record Scope(int versions,int missing,int candidates) {}

    private final JdbcTemplate db;
    private final TransactionTemplate read;
    private final KnowledgeTokens tokens;
    private final Optional<AiProviders.EmbeddingProvider> provider;

    ContextEngine(JdbcTemplate db,PlatformTransactionManager manager,KnowledgeTokens tokens,
                  Optional<AiProviders.EmbeddingProvider> provider) {
        this.db=db; this.tokens=tokens; this.provider=provider;
        read=new TransactionTemplate(manager);
        read.setReadOnly(true);
        read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    public ContextPackage retrieve(ContextQuery query,AiProviders.Budget execution) {
        if (tokens.count(query.query)>512) throw CoreException.invalid();
        var restriction=query.optionalSourceIds.stream().sorted().map(UUID::toString).collect(Collectors.joining(","));
        Object[] args={query.projectId,query.purpose==Purpose.CONFLICT,restriction,restriction,
                query.budget.maxCandidates+1,query.budget.maxCandidates+1};
        var initial=read.execute(status->scope(query,args));
        if (initial.versions==0) return result(List.of(),EvidenceStatus.EMPTY);
        var embedding=provider.orElseThrow(()->new RetrievalFailure(FailureReason.UNAVAILABLE));
        requireReady(initial);
        String vector;
        try {
            execution.check();
            vector=IndexKnowledge.vector(embedding.embed(query.query,execution)).literal();
            execution.check();
        } catch (ClassifiedFailure | IllegalArgumentException e) {
            throw new RetrievalFailure(FailureReason.INVALID_EMBEDDING);
        } catch (AiProviders.Failure e) {
            throw new RetrievalFailure(switch (e.reason()) {
                case UNAVAILABLE -> FailureReason.UNAVAILABLE;
                case TIMEOUT -> FailureReason.TIMEOUT;
                case RATE_LIMITED -> FailureReason.RATE_LIMITED;
                case INVALID_RESPONSE -> FailureReason.INVALID_EMBEDDING;
                case REJECTED -> FailureReason.PROVIDER_REJECTED;
            });
        }
        return read.execute(status->rank(query,args,vector));
    }

    private Scope scope(ContextQuery query,Object[] args) {
        if (!Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM project_members m JOIN users u ON u.id=m.user_id
                    WHERE m.project_id=? AND m.user_id=? AND u.is_active)
                """,Boolean.class,query.projectId,query.actor))) throw MemoryAccess.missing();
        Scope scope=db.queryForObject(SCOPED+"""
                SELECT (SELECT count(*) FROM eligible) version_count,
                       (SELECT count(*) FROM eligible e WHERE NOT EXISTS (
                           SELECT 1 FROM knowledge_index_generations g WHERE g.id=e.active_generation_id
                           AND g.embedding_model='text-embedding-3-small' AND g.dimensions=1536)) missing_count,
                       (SELECT count(*) FROM candidates) candidate_count
                """,(r,n)->new Scope(r.getInt(1),r.getInt(2),r.getInt(3)),args);
        if (scope.versions>query.budget.maxCandidates || scope.candidates>query.budget.maxCandidates)
            throw new RetrievalFailure(FailureReason.CANDIDATE_BUDGET_EXCEEDED);
        return scope;
    }

    private static void requireReady(Scope scope) {
        if (scope.missing>0 || scope.versions>0 && scope.candidates==0)
            throw new RetrievalFailure(FailureReason.INDEX_NOT_READY);
    }

    private ContextPackage rank(ContextQuery query,Object[] args,String vector) {
        var current=scope(query,args);
        if (current.versions==0) return result(List.of(),EvidenceStatus.EMPTY);
        requireReady(current);
        var ranking=java.util.Arrays.copyOf(args,args.length+2);
        ranking[args.length]=vector;
        ranking[args.length+1]=query.budget.topK;
        var rows=db.query(SCOPED+"""
                SELECT id,source_id,source_version_id,content,token_count,embedding <=> ?::vector AS distance
                FROM candidates
                ORDER BY distance,source_id,source_version_id,chunk_index,id LIMIT ?
                """,(r,n)->new Passage(uuid(r,"source_id"),uuid(r,"source_version_id"),uuid(r,"id"),
                r.getString("content"),r.getInt("token_count"),r.getDouble("distance")),ranking);
        var passages=new ArrayList<Passage>();
        int remaining=query.budget.maxContextTokens;
        for (var row : rows) {
            if (!Double.isFinite(row.cosineDistance)) throw new RetrievalFailure(FailureReason.INVALID_EMBEDDING);
            if (row.tokenCount<=remaining) {
                passages.add(row);
                remaining-=row.tokenCount;
            }
        }
        return result(List.copyOf(passages),passages.isEmpty()?EvidenceStatus.INSUFFICIENT_CONTEXT:EvidenceStatus.AVAILABLE);
    }

    private static ContextPackage result(List<Passage> hits,EvidenceStatus state) {
        return new ContextPackage(hits,state,AiProviders.EMBEDDING_MODEL,AiProviders.EMBEDDING_DIMENSIONS);
    }
}

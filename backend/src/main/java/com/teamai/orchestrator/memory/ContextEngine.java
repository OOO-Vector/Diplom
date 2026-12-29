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
    private static final int MAX_SCOPE_VERSIONS=10_000;
    private static final String SCOPED = """
            WITH eligible AS MATERIALIZED (
                SELECT s.id source_id,v.id version_id,v.active_generation_id,s.source_type
                FROM knowledge_sources s JOIN knowledge_source_versions v ON v.project_id=s.project_id AND v.source_id=s.id
                WHERE s.project_id=? AND (NOT ? OR s.source_type='decision')
                  AND (?='' OR s.id=ANY(string_to_array(?,',')::uuid[]))
                  AND %s
                LIMIT ?
            ), candidates AS MATERIALIZED (
                SELECT c.id,c.source_id,c.source_version_id,c.chunk_index,c.content,c.token_count,c.embedding,e.source_type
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
        private final Integer missingVersions;

        RetrievalFailure(FailureReason reason) {
            this(reason,null);
        }

        RetrievalFailure(FailureReason reason,Integer missingVersions) {
            super("Context retrieval could not be completed");
            this.reason=reason;
            this.missingVersions=missingVersions;
        }

        public FailureReason reason() { return reason; }
        public Integer missingVersions() { return missingVersions; }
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
                          int tokenCount,double cosineDistance,String sourceType) {}
    public record ContextPackage(List<Passage> passages,EvidenceStatus evidenceStatus,int missingVersions,
                                 String embeddingModel,int embeddingDimensions) {}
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
        return retrieve(query,execution,AiProviders.TokenUsage.IGNORE);
    }

    ContextPackage retrieve(ContextQuery query,AiProviders.Budget execution,AiProviders.TokenUsage usage) {
        if (tokens.count(query.query)>512) throw CoreException.invalid();
        var restriction=query.optionalSourceIds.stream().sorted().map(UUID::toString).collect(Collectors.joining(","));
        Object[] args={query.projectId,query.purpose==Purpose.CONFLICT,restriction,restriction,
                MAX_SCOPE_VERSIONS+1,query.budget.maxCandidates+1};
        var initial=read.execute(status->scope(query,args));
        if (initial.versions==0) return result(List.of(),EvidenceStatus.EMPTY,0);
        var embedding=provider.orElseThrow(()->new RetrievalFailure(FailureReason.UNAVAILABLE));
        requireReady(query.purpose,initial);
        String vector;
        try {
            execution.check();
            var result=embedding.embed(query.query,execution);
            usage.record(result);
            vector=IndexKnowledge.vector(result).literal();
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
        if (scope.versions>MAX_SCOPE_VERSIONS || scope.candidates>query.budget.maxCandidates)
            throw new RetrievalFailure(FailureReason.CANDIDATE_BUDGET_EXCEEDED);
        return scope;
    }

    private static void requireReady(Purpose purpose,Scope scope) {
        if (scope.candidates==0 || purpose==Purpose.CONFLICT && scope.missing>0)
            throw new RetrievalFailure(FailureReason.INDEX_NOT_READY,scope.missing);
    }

    private ContextPackage rank(ContextQuery query,Object[] args,String vector) {
        var current=scope(query,args);
        if (current.versions==0) return result(List.of(),EvidenceStatus.EMPTY,0);
        requireReady(query.purpose,current);
        var ranking=java.util.Arrays.copyOf(args,args.length+4);
        ranking[args.length]=vector;
        ranking[args.length+1]=query.purpose==Purpose.CONFLICT;
        ranking[args.length+2]=query.purpose==Purpose.ASSISTANT;
        ranking[args.length+3]=query.budget.topK;
        var rows=db.query(SCOPED+"""
                , scored AS (
                    SELECT id,source_id,source_version_id,content,token_count,source_type,chunk_index,
                        embedding <=> ?::vector AS distance FROM candidates
                ), ranked AS (
                    SELECT *,row_number() OVER (PARTITION BY source_version_id ORDER BY distance,chunk_index,id) version_rank
                    FROM scored
                )
                SELECT * FROM ranked
                WHERE NOT ? OR version_rank=1
                ORDER BY CASE WHEN ? AND source_type='decision' THEN 0 ELSE 1 END,distance,source_id,source_version_id,chunk_index,id LIMIT ?
                """,(r,n)->new Passage(uuid(r,"source_id"),uuid(r,"source_version_id"),uuid(r,"id"),
                r.getString("content"),r.getInt("token_count"),r.getDouble("distance"),r.getString("source_type")),ranking);
        var passages=new ArrayList<Passage>();
        int remaining=query.budget.maxContextTokens;
        for (var row : rows) {
            if (!Double.isFinite(row.cosineDistance)) throw new RetrievalFailure(FailureReason.INVALID_EMBEDDING);
            if (row.tokenCount<=remaining) {
                passages.add(row);
                remaining-=row.tokenCount;
            }
        }
        boolean insufficient=passages.isEmpty() || query.purpose==Purpose.ASSISTANT && current.missing>0;
        return result(List.copyOf(passages),insufficient?EvidenceStatus.INSUFFICIENT_CONTEXT:EvidenceStatus.AVAILABLE,current.missing);
    }

    private static ContextPackage result(List<Passage> hits,EvidenceStatus state,int missingVersions) {
        return new ContextPackage(hits,state,missingVersions,AiProviders.EMBEDDING_MODEL,AiProviders.EMBEDDING_DIMENSIONS);
    }
}

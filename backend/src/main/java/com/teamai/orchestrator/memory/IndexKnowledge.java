package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.operations.OperationHandler;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
class IndexKnowledge implements OperationHandler {
    private static final int EMBEDDING_BATCH_SIZE=32;
    private final KnowledgeStore store;
    private final KnowledgeTokens tokens;
    private final Optional<AiProviders.EmbeddingProvider> provider;

    IndexKnowledge(KnowledgeStore store,KnowledgeTokens tokens,Optional<AiProviders.EmbeddingProvider> provider) {
        this.store=store; this.tokens=tokens; this.provider=provider;
    }

    @Override public Kind kind() { return Kind.context_indexing; }
    @Override public boolean available() { return provider.isPresent(); }

    @Override public void validate(UUID project,UUID actor,Input input) {
        var indexing=(Indexing)input;
        store.stored(project,indexing.sourceId(),indexing.versionId());
        if (!store.indexable(project,indexing.sourceId(),indexing.versionId())) throw MemoryAccess.conflict("INVALID_STATE");
    }

    @Override public Result execute(Work work) {
        var in=(Indexing)work.input();
        validate(work.project(),work.actor(),in);
        var source=store.stored(work.project(),in.sourceId(),in.versionId());
        var embedding=provider.orElseThrow(()->new ClassifiedFailure(FailureCode.PROVIDER_UNAVAILABLE));
        List<KnowledgeStore.Indexed> indexed=new ArrayList<>();
        String identity=null;
        Integer inputUsage=0,outputUsage=0;
        AiProviders.Budget budget=work.deadline()::remaining;
        try {
            budget.check();
            var chunks=tokens.chunks(source.text());
            int batchSize=embedding instanceof AiProviders.BatchEmbeddingProvider?EMBEDDING_BATCH_SIZE:1;
            for (int start=0; start<chunks.size(); start+=batchSize) {
                budget.check();
                var batch=chunks.subList(start,Math.min(start+batchSize,chunks.size()));
                var result=embed(embedding,batch.stream().map(KnowledgeTokens.Chunk::text).toList(),budget);
                budget.check();
                if (result==null || result.value()==null || result.value().size()!=batch.size()
                        || !AiProviders.EMBEDDING_MODEL.equals(result.model())
                        || !indexed.isEmpty() && !java.util.Objects.equals(identity,result.provider()))
                    throw new ClassifiedFailure(FailureCode.INVALID_PROVIDER_RESPONSE);
                identity=result.provider();
                inputUsage=add(inputUsage,result.inputTokens());
                outputUsage=add(outputUsage,result.outputTokens());
                for (int i=0; i<batch.size(); i++) {
                    var chunk=batch.get(i);
                    indexed.add(new KnowledgeStore.Indexed(chunk.text(),chunk.tokens(),vector(result.value().get(i))));
                }
            }
            if (indexed.isEmpty()) throw new ClassifiedFailure(FailureCode.INVALID_PROVIDER_RESPONSE);
            return new Result(()->{
                checkWriteDeadline(budget);
                var version=store.activate(work.project(),in.sourceId(),in.versionId(),work.id(),indexed);
                checkWriteDeadline(budget);
                return version;
            },
                    inputUsage,outputUsage,identity,AiProviders.EMBEDDING_MODEL);
        } catch (AiProviders.Failure e) {
            throw new ClassifiedFailure(switch (e.reason()) {
                case UNAVAILABLE -> FailureCode.PROVIDER_UNAVAILABLE;
                case RATE_LIMITED -> FailureCode.PROVIDER_RATE_LIMITED;
                case TIMEOUT -> FailureCode.OPERATION_TIMEOUT;
                case INVALID_RESPONSE -> FailureCode.INVALID_PROVIDER_RESPONSE;
                case REJECTED -> FailureCode.PROVIDER_REJECTED;
            });
        } catch (IllegalArgumentException | ArithmeticException e) {
            throw new ClassifiedFailure(FailureCode.INVALID_PROVIDER_RESPONSE);
        }
    }

    private static void checkWriteDeadline(AiProviders.Budget budget) {
        if (Thread.currentThread().isInterrupted() || budget.remaining().isZero())
            throw new ClassifiedFailure(FailureCode.OPERATION_TIMEOUT);
    }

    private static AiProviders.Result<List<AiProviders.Embedding>> embed(AiProviders.EmbeddingProvider provider,
                                                                        List<String> texts,AiProviders.Budget budget) throws AiProviders.Failure {
        if (provider instanceof AiProviders.BatchEmbeddingProvider batch) return batch.embedBatch(texts,budget);
        var single=provider.embed(texts.getFirst(),budget);
        if (single==null || single.value()==null) throw new ClassifiedFailure(FailureCode.INVALID_PROVIDER_RESPONSE);
        return new AiProviders.Result<>(List.of(single.value()),single.provider(),single.model(),single.inputTokens(),single.outputTokens());
    }

    private static Integer add(Integer total,Integer sample) {
        if (sample!=null && sample<0) throw new IllegalArgumentException("Invalid token usage");
        return total==null || sample==null?null:Math.addExact(total,sample);
    }

    static KnowledgeStore.AiVector vector(AiProviders.Result<AiProviders.Embedding> result) {
        if (result==null || result.value()==null || !AiProviders.EMBEDDING_MODEL.equals(result.model()))
            throw new ClassifiedFailure(FailureCode.INVALID_PROVIDER_RESPONSE);
        return vector(result.value());
    }

    private static KnowledgeStore.AiVector vector(AiProviders.Embedding embedding) {
        if (embedding==null) throw new ClassifiedFailure(FailureCode.INVALID_PROVIDER_RESPONSE);
        float[] coordinates=embedding.vector();
        double squaredNorm=0;
        for (float coordinate : coordinates) squaredNorm+=(double)coordinate*coordinate;
        double norm=Math.sqrt(squaredNorm);
        for (int i=0;i<coordinates.length;i++) coordinates[i]=(float)(coordinates[i]/norm);
        return new KnowledgeStore.AiVector(Arrays.toString(coordinates));
    }
}

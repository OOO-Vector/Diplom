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
            for (var chunk : tokens.chunks(source.text())) {
                budget.check();
                var result=embedding.embed(chunk.text(),budget);
                budget.check();
                var vector=vector(result);
                if (!indexed.isEmpty() && !java.util.Objects.equals(identity,result.provider()))
                    throw new ClassifiedFailure(FailureCode.INVALID_PROVIDER_RESPONSE);
                identity=result.provider();
                inputUsage=add(inputUsage,result.inputTokens());
                outputUsage=add(outputUsage,result.outputTokens());
                indexed.add(new KnowledgeStore.Indexed(chunk.text(),chunk.tokens(),vector));
            }
            if (indexed.isEmpty()) throw new ClassifiedFailure(FailureCode.INVALID_PROVIDER_RESPONSE);
            return new Result(()->store.activate(work.project(),in.sourceId(),in.versionId(),work.id(),indexed),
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

    private static Integer add(Integer total,Integer sample) {
        if (sample!=null && sample<0) throw new IllegalArgumentException("Invalid token usage");
        return total==null || sample==null?null:Math.addExact(total,sample);
    }

    static KnowledgeStore.AiVector vector(AiProviders.Result<AiProviders.Embedding> result) {
        if (result==null || result.value()==null || !AiProviders.EMBEDDING_MODEL.equals(result.model()))
            throw new ClassifiedFailure(FailureCode.INVALID_PROVIDER_RESPONSE);
        float[] coordinates=result.value().vector();
        double squaredNorm=0;
        for (float coordinate : coordinates) squaredNorm+=(double)coordinate*coordinate;
        double norm=Math.sqrt(squaredNorm);
        for (int i=0;i<coordinates.length;i++) coordinates[i]=(float)(coordinates[i]/norm);
        return new KnowledgeStore.AiVector(Arrays.toString(coordinates));
    }
}

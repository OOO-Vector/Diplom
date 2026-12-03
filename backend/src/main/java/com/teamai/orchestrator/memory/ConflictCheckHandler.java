package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.operations.OperationHandler;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Component
class ConflictCheckHandler implements OperationHandler {
    private final ConflictRecords records;
    private final ContextEngine context;
    private final KnowledgeTokens tokens;
    private final Optional<AiProviders.EmbeddingProvider> embeddings;
    private final Optional<AiProviders.ConflictInferenceProvider> inference;
    private final ConflictExplanations explanations;

    ConflictCheckHandler(ConflictRecords records,ContextEngine context,KnowledgeTokens tokens,
                         Optional<AiProviders.EmbeddingProvider> embeddings,
                         Optional<AiProviders.ConflictInferenceProvider> inference,
                         ConflictExplanations explanations) {
        this.records=records;
        this.context=context;
        this.tokens=tokens;
        this.embeddings=embeddings;
        this.inference=inference;
        this.explanations=explanations;
    }

    @Override public Kind kind() { return Kind.conflict_check; }

    @Override public boolean available() { return embeddings.isPresent() && inference.isPresent(); }

    @Override public void validate(UUID project,UUID actor,Input input) {
        if (!"proposed".equals(records.statement(project,(Conflict)input).status())) throw MemoryAccess.conflict("INVALID_STATE");
        if (inference.flatMap(p->records.activeModel(p.model())).isEmpty())
            throw new CoreException(503,"SERVICE_UNAVAILABLE","Compatible inference model is unavailable");
    }

    @Override public Result execute(Work work) {
        var input=(Conflict)work.input();
        long generation=records.approvedGeneration(work.project());
        var proposed=records.statement(work.project(),input);
        if (!"proposed".equals(proposed.status())) throw new ClassifiedFailure(FailureCode.CONFLICT_CONTEXT_CHANGED);
        var provider=inference.orElseThrow(()->new ClassifiedFailure(FailureCode.PROVIDER_UNAVAILABLE));
        var model=provider.model();
        var binding=records.activeModel(model).orElseThrow(()->new ClassifiedFailure(FailureCode.PROVIDER_UNAVAILABLE));
        AiProviders.Budget budget=work.deadline()::remaining;
        try {
            var query=tokens.retrievalQuery(proposed.content().title()+"\n"+proposed.content().decision());
            var pack=context.retrieve(new ContextEngine.ContextQuery(work.project(),work.actor(),ContextEngine.Purpose.CONFLICT,
                    Set.of(),query,ContextEngine.RetrievalBudget.defaults()),budget);
            if (generation!=records.approvedGeneration(work.project())) throw new ClassifiedFailure(FailureCode.CONFLICT_CONTEXT_CHANGED);
            var evaluated=new ArrayList<ConflictRecords.Pair>();
            String outcome="insufficient_context";
            if (!pack.passages().isEmpty()) {
                budget.check();
                var left=encode(provider,proposed.content(),budget);
                for (var passage : pack.passages()) {
                    budget.check();
                    var approved=records.citedDecision(work.project(),passage);
                    var right=encode(provider,approved.content(),budget);
                    budget.check();
                    var prediction=provider.predict(new AiProviders.InferenceInput(model,left.vector(),right.vector()),budget);
                    budget.check();
                    validatePrediction(model,prediction);
                    if (!evaluated.isEmpty() && evaluated.getFirst().prediction().threshold()!=prediction.threshold())
                        throw WorkflowEvidence.invalid();
                    evaluated.add(new ConflictRecords.Pair(approved,passage,prediction));
                }
                outcome=evaluated.stream().anyMatch(pair->"conflict".equals(pair.prediction().predictedClass()))
                        ?"possible_conflict":"no_conflict";
            } else if (pack.evidenceStatus()!=ContextEngine.EvidenceStatus.EMPTY) {
                throw new ClassifiedFailure(FailureCode.INDEX_NOT_READY);
            }
            String result=outcome;
            var explanation=explanations.explain(proposed.content(),result,pack.passages(),work.deadline());
            return new Result(()->records.save(work.project(),input,work.id(),generation,binding,model,result,explanation,evaluated),
                    null,null,evaluated.isEmpty()?null:"ml-inference",evaluated.isEmpty() || model.modelVersion().length()>100
                        ?null:model.modelVersion());
        } catch (ContextEngine.RetrievalFailure e) {
            throw new ClassifiedFailure(WorkflowEvidence.code(e.reason()));
        } catch (AiProviders.Failure e) {
            throw new ClassifiedFailure(WorkflowEvidence.code(e.reason()));
        } catch (IllegalArgumentException e) {
            throw WorkflowEvidence.invalid();
        }
    }

    private static AiProviders.Embedding encode(AiProviders.ConflictInferenceProvider provider,
                                               AiProviders.DecisionStatement statement,AiProviders.Budget budget) throws AiProviders.Failure {
        var value=provider.encode(statement,budget);
        if (value==null) throw WorkflowEvidence.invalid();
        return value;
    }

    private static void validatePrediction(AiProviders.ModelIdentity model,AiProviders.Prediction prediction) {
        if (prediction==null || !model.equals(prediction.model()) || !unit(prediction.score()) || !unit(prediction.threshold())
                || !(prediction.score()>=prediction.threshold()?"conflict":"no_conflict").equals(prediction.predictedClass()))
            throw WorkflowEvidence.invalid();
    }

    private static boolean unit(double value) { return Double.isFinite(value) && value>=0 && value<=1; }

}

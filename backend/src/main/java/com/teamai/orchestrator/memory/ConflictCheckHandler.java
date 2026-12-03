package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.operations.OperationHandler;
import com.teamai.orchestrator.operations.OperationView;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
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
    private final Optional<AiProviders.ConflictExplanationProvider> explanations;

    ConflictCheckHandler(ConflictRecords records,ContextEngine context,KnowledgeTokens tokens,
                         Optional<AiProviders.EmbeddingProvider> embeddings,
                         Optional<AiProviders.ConflictInferenceProvider> inference,
                         Optional<AiProviders.ConflictExplanationProvider> explanations) {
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
        UUID modelId=records.activeModel(model).orElseThrow(()->new ClassifiedFailure(FailureCode.PROVIDER_UNAVAILABLE));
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
            var explanation=explain(proposed.content(),result,pack.passages(),budget);
            return new Result(()->records.save(work.project(),input,work.id(),generation,modelId,model,result,explanation,evaluated),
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

    private ConflictRecords.Explanation explain(AiProviders.DecisionStatement proposal,String outcome,
                                                List<ContextEngine.Passage> passages,AiProviders.Budget budget) {
        if (passages.isEmpty()) return new ConflictRecords.Explanation("not_applicable",null,null);
        var provider=explanations.orElse(null);
        if (provider==null) return explanationFailure(FailureCode.PROVIDER_UNAVAILABLE);
        long allotted=Math.min(Duration.ofSeconds(10).toNanos(),budget.remaining().minusSeconds(1).toNanos());
        var deadline=new Deadline(System.nanoTime()+Math.max(0,allotted));
        AiProviders.Budget bounded=deadline::remaining;
        try {
            bounded.check();
            var result=provider.explain(new AiProviders.ConflictEvidence(proposal.decision(),outcome,WorkflowEvidence.input(passages)),bounded);
            bounded.check();
            if (result==null || result.value()==null) throw WorkflowEvidence.invalid();
            MemoryRequests.validateText(result.value().text(),12000);
            WorkflowEvidence.selected(result.value().evidenceIds(),passages);
            return new ConflictRecords.Explanation("available",result.value().text(),null);
        } catch (AiProviders.Failure e) {
            return explanationFailure(WorkflowEvidence.code(e.reason()));
        } catch (RuntimeException e) {
            return explanationFailure(FailureCode.INVALID_PROVIDER_RESPONSE);
        }
    }

    private static ConflictRecords.Explanation explanationFailure(FailureCode code) {
        boolean retryable=code==FailureCode.PROVIDER_UNAVAILABLE || code==FailureCode.OPERATION_TIMEOUT
                || code==FailureCode.PROVIDER_RATE_LIMITED;
        return new ConflictRecords.Explanation("failed",null,new OperationView.Error(code.name(),
                "Conflict explanation could not be completed",retryable,UUID.randomUUID()));
    }
}

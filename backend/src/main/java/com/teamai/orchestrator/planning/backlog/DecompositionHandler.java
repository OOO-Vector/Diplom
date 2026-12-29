package com.teamai.orchestrator.planning.backlog;

import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.operations.OperationHandler;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

import static com.teamai.orchestrator.ai.AiProviders.Diagnostic.SCHEMA_MISMATCH;
import static com.teamai.orchestrator.ai.AiProviders.Diagnostic.INVALID_MODEL_IDENTITY;

@Component
class DecompositionHandler implements OperationHandler {
    private final BacklogStore store;
    private final Optional<AiProviders.DecompositionProvider> provider;

    DecompositionHandler(BacklogStore store, Optional<AiProviders.DecompositionProvider> provider) {
        this.store = store;
        this.provider = provider;
    }

    @Override public Kind kind() { return Kind.task_decomposition; }
    @Override public boolean available() { return provider.isPresent(); }

    @Override public void validate(UUID project, UUID actor, Input input) {
        store.requireSpecification(project, ((Decomposition)input).specificationId());
    }

    @Override public Result execute(Work work) {
        var input = (Decomposition)work.input();
        var spec = store.specification(work.project(),input.specificationId())
                .orElseThrow(BacklogGraph::missing);
        var adapter = provider.orElseThrow(() -> new ClassifiedFailure(FailureCode.PROVIDER_UNAVAILABLE));
        try {
            AiProviders.Budget budget = work.deadline()::remaining;
            budget.check();
            var response = adapter.generate(spec,budget,work.usage());
            budget.check();
            if (response == null) throw new ClassifiedFailure(FailureCode.INVALID_PROVIDER_RESPONSE, SCHEMA_MISMATCH);
            var observed = work.usage().snapshot();
            work.usage().record(observed.input() == null ? response.inputTokens() : null,
                    observed.output() == null ? response.outputTokens() : null);
            if (observed.provider() == null) work.usage().identify(response.provider(), response.model());
            try {
                var payload = response.value();
                if (payload != null && payload.tasks() != null) {
                    for (var node : payload.tasks()) if (node != null) node.validateEvidence(spec.text());
                }
                var graph = BacklogGraph.generated(payload);
                budget.check();
                return new Result(() -> store.install(work.project(),spec.id(),work.id(),graph),
                        null,null,response.provider(),response.model());
            } catch (BacklogGraph.Invalid e) {
                throw new ClassifiedFailure(FailureCode.INVALID_PROVIDER_RESPONSE, e.diagnostic());
            } catch (IllegalArgumentException e) {
                throw new ClassifiedFailure(FailureCode.INVALID_PROVIDER_RESPONSE, INVALID_MODEL_IDENTITY);
            }
        } catch (AiProviders.Failure e) {
            throw new ClassifiedFailure(switch (e.reason()) {
                case UNAVAILABLE -> FailureCode.PROVIDER_UNAVAILABLE;
                case RATE_LIMITED -> FailureCode.PROVIDER_RATE_LIMITED;
                case TIMEOUT -> FailureCode.OPERATION_TIMEOUT;
                case INVALID_RESPONSE -> FailureCode.INVALID_PROVIDER_RESPONSE;
                case REJECTED -> FailureCode.PROVIDER_REJECTED;
            }, e.diagnostic());
        }
    }
}

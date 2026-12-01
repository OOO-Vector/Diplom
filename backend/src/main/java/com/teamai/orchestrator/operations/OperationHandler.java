package com.teamai.orchestrator.operations;

import java.util.Objects;
import java.util.UUID;

/** Domain extension point. Only registered kinds can be submitted or dispatched. */
public interface OperationHandler {
    enum Kind {
        task_decomposition, context_chat, conflict_check, context_indexing
    }

    sealed interface Input permits Decomposition, Chat, Conflict, Indexing {
        Kind kind();
    }
    record Decomposition(UUID specificationId) implements Input {
        public Decomposition { Objects.requireNonNull(specificationId); }
        public Kind kind() { return Kind.task_decomposition; }
    }
    record Chat(UUID questionId) implements Input {
        public Chat { Objects.requireNonNull(questionId); }
        public Kind kind() { return Kind.context_chat; }
    }
    record Conflict(UUID decisionId, UUID versionId) implements Input {
        public Conflict { Objects.requireNonNull(decisionId); Objects.requireNonNull(versionId); }
        public Kind kind() { return Kind.conflict_check; }
    }
    record Indexing(UUID sourceId, UUID versionId) implements Input {
        public Indexing { Objects.requireNonNull(sourceId); Objects.requireNonNull(versionId); }
        public Kind kind() { return Kind.context_indexing; }
    }

    record Work(UUID id, UUID project, UUID actor, Input input, long attempt) {}

    /** Domain writes join the fenced settlement transaction. No remote calls or independent transactions. */
    @FunctionalInterface interface ResultWriter {
        UUID persist();
    }

    record Result(ResultWriter writer, Integer inputTokens, Integer outputTokens) {
        public Result {
            Objects.requireNonNull(writer);
            if ((inputTokens != null && inputTokens < 0) || (outputTokens != null && outputTokens < 0))
                throw new IllegalArgumentException("Invalid usage");
        }
    }

    class TransientFailure extends Exception {
        public TransientFailure() { super("Transient operation failure"); }
    }

    Kind kind();

    /** Check eligibility beyond the shared project and chat guards. Executed inside the submission transaction. */
    void validate(UUID project, UUID actor, Input input);

    /** Compute outside a transaction. The domain adapter must apply finite provider deadlines. */
    Result execute(Work work) throws TransientFailure;
}

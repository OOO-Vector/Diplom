package com.teamai.orchestrator.operations;

import com.teamai.orchestrator.ai.AiProviders;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;

/** Domain extension point. Only registered kinds can be submitted or dispatched. */
public interface OperationHandler {
    enum Kind {
        task_decomposition, context_chat, conflict_check, context_indexing, github_publication, github_reconciliation;
        boolean github() { return this == github_publication || this == github_reconciliation; }
    }

    sealed interface Input permits Decomposition, Chat, Conflict, Indexing, GitHubPublication, GitHubReconciliation {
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

    record GitHubPublication(UUID connectionId, UUID backlogId, int structureRevision) implements Input {
        public Kind kind() { return Kind.github_publication; }
    }

    record GitHubReconciliation(UUID connectionId, UUID publicationId) implements Input {
        public Kind kind() { return Kind.github_reconciliation; }
    }

    record Deadline(long monotonicEnd) {
        public Duration remaining() {
            return Duration.ofNanos(Math.max(0, monotonicEnd - System.nanoTime()));
        }
    }

    record Work(UUID id, UUID project, UUID actor, Input input, long attempt, Deadline deadline, Usage usage) {}

    /** One execution attempt's provider-reported subtotals, including work before a classified failure. */
    final class Usage implements AiProviders.TokenUsage {
        private Integer input;
        private Integer output;
        private String provider;
        private String model;

        @Override public void record(Integer input, Integer output) { add(input,output); }

        @Override public synchronized void identify(String provider, String model) {
            if (Result.validIdentity(provider,80) && Result.validIdentity(model,100)) {
                this.provider=provider;
                this.model=model;
            }
        }

        public synchronized void add(Integer inputTokens, Integer outputTokens) {
            input = sum(input, inputTokens);
            output = sum(output, outputTokens);
        }

        public synchronized Counts snapshot() { return new Counts(input, output, provider, model); }

        private static Integer sum(Integer current, Integer reported) {
            if (reported == null || reported < 0) return current;
            return current == null ? reported : Math.addExact(current, reported);
        }

        public record Counts(Integer input, Integer output, String provider, String model) {
            Counts plus(Result result) {
                return new Counts(sum(input,result.inputTokens()),sum(output,result.outputTokens()),
                        provider==null?result.provider():provider,model==null?result.model():model);
            }
        }
    }

    /** Domain writes join the fenced settlement transaction. No remote calls or independent transactions. */
    @FunctionalInterface interface ResultWriter {
        UUID persist();
    }

    record Result(ResultWriter writer, Integer inputTokens, Integer outputTokens, String provider, String model) {
        public Result(ResultWriter writer, Integer inputTokens, Integer outputTokens) {
            this(writer, inputTokens, outputTokens, null, null);
        }

        private static boolean validIdentity(String value, int limit) {
            return value == null || (!value.isBlank() && value.codePointCount(0, value.length()) <= limit
                    && value.codePoints().noneMatch(Character::isISOControl));
        }

        public Result {
            Objects.requireNonNull(writer);
            if ((inputTokens != null && inputTokens < 0) || (outputTokens != null && outputTokens < 0))
                throw new IllegalArgumentException("Invalid usage");
            if (!validIdentity(provider, 80) || !validIdentity(model, 100))
                throw new IllegalArgumentException("Invalid provider or model identity");
        }
    }

    class TransientFailure extends Exception {
        public TransientFailure() { super("Transient operation failure"); }
    }

    enum FailureCode {
        PROVIDER_UNAVAILABLE(true), PROVIDER_RATE_LIMITED(true), OPERATION_TIMEOUT(true),
        INVALID_PROVIDER_RESPONSE(false), PROVIDER_REJECTED(false),
        INDEX_NOT_READY(true), CONFLICT_CONTEXT_CHANGED(true), SOURCE_SCOPE_INVALID(false);

        private final boolean retryable;
        FailureCode(boolean retryable) { this.retryable = retryable; }
        boolean retryable() { return retryable; }
    }

    final class ClassifiedFailure extends RuntimeException {
        private final FailureCode code;
        private final AiProviders.Diagnostic diagnostic;
        public ClassifiedFailure(FailureCode code) {
            this(code, null);
        }
        public ClassifiedFailure(FailureCode code, AiProviders.Diagnostic diagnostic) {
            super("Operation handler failed");
            this.code = Objects.requireNonNull(code);
            this.diagnostic = diagnostic;
        }
        public FailureCode code() { return code; }
        public AiProviders.Diagnostic diagnostic() { return diagnostic; }
    }

    Kind kind();
    default boolean available() { return true; }

    /** Check eligibility beyond the shared project and chat guards. Executed inside the submission transaction. */
    void validate(UUID project, UUID actor, Input input);

    /**
     * Compute outside a transaction. Await cancellation cooperatively. External adapters must cap
     * connect, response and whole-call timeouts by the remaining budget and stop retrying at zero.
     * Return actual provider/model identifiers and usage when known. Domain writes belong to ResultWriter only.
     */
    Result execute(Work work) throws TransientFailure;
}

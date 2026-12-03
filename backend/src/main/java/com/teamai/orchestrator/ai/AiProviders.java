package com.teamai.orchestrator.ai;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Provider-independent inputs and outputs. No provider is registered by default. */
public final class AiProviders {
    public static final String EMBEDDING_MODEL = "text-embedding-3-small";
    public static final int EMBEDDING_DIMENSIONS = 1536;

    private AiProviders() {}

    @FunctionalInterface
    public interface Budget {
        Duration remaining();

        default void check() throws Failure {
            if (Thread.currentThread().isInterrupted() || remaining().compareTo(Duration.ZERO) <= 0)
                throw new Failure(Reason.TIMEOUT);
        }
    }

    public enum Reason { UNAVAILABLE, RATE_LIMITED, TIMEOUT, INVALID_RESPONSE, REJECTED }

    public static final class Failure extends Exception {
        private final Reason reason;

        public Failure(Reason reason) {
            super("AI provider operation failed");
            this.reason = Objects.requireNonNull(reason);
        }

        public Reason reason() { return reason; }
    }

    public record Result<T>(T value, String provider, String model, Integer inputTokens, Integer outputTokens) {}

    @FunctionalInterface
    public interface DecompositionProvider {
        Result<Decomposition> generate(Specification specification, Budget budget) throws Failure;
    }

    public record Specification(UUID id, int version, String title, String text) {}
    public record Decomposition(List<Node> tasks, List<Edge> dependencies) {}
    public record Node(String id, String type, String parentId, String title, String description,
                       String acceptanceCriteria, Integer priority, Integer sortOrder, List<String> requirementReferences) {}
    public record Edge(String blockingId, String blockedId) {}

    @FunctionalInterface
    public interface EmbeddingProvider {
        Result<Embedding> embed(String text, Budget budget) throws Failure;
    }

    /** Returns one embedding per input in the input order, with aggregate usage. */
    @FunctionalInterface
    public interface BatchEmbeddingProvider extends EmbeddingProvider {
        Result<List<Embedding>> embedBatch(List<String> texts,Budget budget) throws Failure;

        @Override default Result<Embedding> embed(String text,Budget budget) throws Failure {
            var batch=embedBatch(List.of(text),budget);
            if (batch==null || batch.value()==null || batch.value().size()!=1 || batch.value().getFirst()==null)
                throw new Failure(Reason.INVALID_RESPONSE);
            return new Result<>(batch.value().getFirst(),batch.provider(),batch.model(),batch.inputTokens(),batch.outputTokens());
        }
    }

    public record Embedding(float[] vector) {
        public Embedding {
            if (vector == null || vector.length != EMBEDDING_DIMENSIONS) throw new IllegalArgumentException("Invalid embedding size");
            boolean nonzero=false;
            for (float value : vector) {
                if (!Float.isFinite(value)) throw new IllegalArgumentException("Invalid embedding coordinate");
                nonzero |= value!=0;
            }
            if (!nonzero) throw new IllegalArgumentException("Embedding has zero norm");
            vector = vector.clone();
        }
        @Override public float[] vector() { return vector.clone(); }
    }

    @FunctionalInterface
    public interface AssistantProvider {
        Result<Answer> answer(Question question, Budget budget) throws Failure;
    }
    public record Passage(UUID id, String text) {}
    public record Question(String text, List<Passage> passages) {}
    public record Answer(String text, boolean insufficientContext, List<UUID> evidenceIds) {}

    @FunctionalInterface
    public interface ConflictExplanationProvider {
        Result<Explanation> explain(ConflictEvidence evidence, Budget budget) throws Failure;
    }
    public record ConflictEvidence(String left, String right, List<Passage> evidence) {}
    public record Explanation(String text, List<UUID> evidenceIds) {}
}

package com.teamai.orchestrator.ai;

import com.fasterxml.jackson.annotation.JsonInclude;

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

    @FunctionalInterface
    public interface TokenUsage {
        TokenUsage IGNORE = (input, output) -> {};

        /** Report each provider response once, with null for an unreported direction. */
        void record(Integer input, Integer output);

        default void identify(String provider, String model) {}

        default void record(Result<?> result) {
            if (result != null) record(result.inputTokens(), result.outputTokens());
        }
    }

    public enum Reason { UNAVAILABLE, RATE_LIMITED, TIMEOUT, INVALID_RESPONSE, REJECTED }

    public enum Diagnostic {
        INPUT_LIMIT, RESPONSE_TOO_LARGE, INVALID_RESPONSE_ENVELOPE, INVALID_RESPONSE_STATUS,
        INVALID_MODEL_IDENTITY, INCOMPLETE_RESPONSE, OUTPUT_TOKEN_LIMIT, CONTENT_FILTERED,
        PROVIDER_REFUSAL, MISSING_STRUCTURED_OUTPUT, INVALID_JSON, SCHEMA_MISMATCH,
        DUPLICATE_TASK_ID, UNKNOWN_PARENT_ID, INVALID_HIERARCHY, INVALID_DEPENDENCY,
        DEPENDENCY_CYCLE, MISSING_ACCEPTANCE_CRITERIA, INVALID_SOURCE_REFERENCE,
        MISSING_SOURCE_REFERENCE, UNKNOWN_SOURCE_REFERENCE, MALFORMED_SOURCE_REFERENCE,
        DUPLICATE_SOURCE_REFERENCE, OVERSIZED_SOURCE_REFERENCE
    }

    public static final class Failure extends Exception {
        private final Reason reason;
        private final Diagnostic diagnostic;

        public Failure(Reason reason) {
            this(reason, null);
        }

        public Failure(Reason reason, Diagnostic diagnostic) {
            super("AI provider operation failed");
            this.reason = Objects.requireNonNull(reason);
            this.diagnostic = diagnostic;
        }

        public Reason reason() { return reason; }
        public Diagnostic diagnostic() { return diagnostic; }
    }

    public record Result<T>(T value, String provider, String model, Integer inputTokens, Integer outputTokens) {}

    @FunctionalInterface
    public interface DecompositionProvider {
        Result<Decomposition> generate(Specification specification, Budget budget, TokenUsage usage) throws Failure;
    }

    public record Specification(UUID id, int version, String title, String text) {}
    public record Decomposition(List<Node> tasks, List<Edge> dependencies) {}
    public record Node(String id, String type, String parentId, String title, String description,
                       String acceptanceCriteria, Integer priority, Integer sortOrder, List<String> requirementReferences) {
        public void validateEvidence(String specification) throws Failure {
            if (requirementReferences == null || "task".equals(type) && requirementReferences.isEmpty())
                throw new Failure(Reason.INVALID_RESPONSE, Diagnostic.MISSING_SOURCE_REFERENCE);
            if (requirementReferences.size() > 30)
                throw new Failure(Reason.INVALID_RESPONSE, Diagnostic.OVERSIZED_SOURCE_REFERENCE);
            var seen = new java.util.HashSet<String>();
            for (String ref : requirementReferences) {
                if (ref == null || ref.isBlank() || ref.codePoints().anyMatch(c -> c == 0 || c >= 0xd800 && c <= 0xdfff))
                    throw new Failure(Reason.INVALID_RESPONSE, Diagnostic.MALFORMED_SOURCE_REFERENCE);
                if (ref.codePointCount(0, ref.length()) > 120)
                    throw new Failure(Reason.INVALID_RESPONSE, Diagnostic.OVERSIZED_SOURCE_REFERENCE);
                if (!specification.contains(ref))
                    throw new Failure(Reason.INVALID_RESPONSE, Diagnostic.UNKNOWN_SOURCE_REFERENCE);
                if (!seen.add(ref))
                    throw new Failure(Reason.INVALID_RESPONSE, Diagnostic.DUPLICATE_SOURCE_REFERENCE);
            }
        }
    }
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
        Result<Answer> answer(Question question, Budget budget, TokenUsage usage) throws Failure;
    }
    public record Passage(UUID id, String text, String sourceType) {
        public Passage(UUID id,String text) { this(id,text,"decision"); }
    }
    public record ConversationTurn(String sender,String text) {}
    public record Question(String text,List<ConversationTurn> history,List<Passage> passages,
                           String evidenceStatus,int missingVersions) {}
    public record Answer(String text, boolean insufficientContext, List<UUID> evidenceIds) {}

    /** The adapter supplies the frozen training-time ADR-to-vector transform. */
    public interface ConflictInferenceProvider {
        ModelIdentity model();
        default void checkReady(Budget budget) throws Failure { budget.check(); }
        Prediction predict(DecisionPair input,Budget budget,TokenUsage usage) throws Failure;
    }
    public record ModelIdentity(String modelName,String modelVersion,String algorithm,String artifactSha256,
                                String featureSchemaVersion,String embeddingModel,int embeddingDimensions,
                                @JsonInclude(JsonInclude.Include.NON_NULL) String bundleSha256) {
        public ModelIdentity(String modelName,String modelVersion,String algorithm,String artifactSha256,
                             String featureSchemaVersion,String embeddingModel,int embeddingDimensions) {
            this(modelName,modelVersion,algorithm,artifactSha256,featureSchemaVersion,embeddingModel,embeddingDimensions,null);
        }
    }
    public record DecisionStatement(UUID versionId,String title,String context,String decision,String rationale,String consequences) {}
    public record DecisionPair(ModelIdentity model,DecisionStatement existing,DecisionStatement proposed) {}
    public record InferenceInput(ModelIdentity model,String decisionA,String decisionB,String projectContext,
                                 float[] vectorA,float[] vectorB) {
        public InferenceInput {
            Objects.requireNonNull(model);
            vectorA=new Embedding(vectorA).vector();
            vectorB=new Embedding(vectorB).vector();
        }
        @Override public float[] vectorA() { return vectorA.clone(); }
        @Override public float[] vectorB() { return vectorB.clone(); }
    }
    public record Prediction(ModelIdentity model,String predictedClass,double score,double threshold) {}

    @FunctionalInterface
    public interface ConflictExplanationProvider {
        Result<Explanation> explain(ConflictEvidence evidence, Budget budget, TokenUsage usage) throws Failure;
    }
    public record ConflictComparison(String approvedDecision, Passage evidence, String predictedClass,
                                     double score, double threshold) {}
    public record ConflictEvidence(String proposedDecision, String outcome, List<ConflictComparison> comparisons) {
        public List<Passage> evidence() { return comparisons.stream().map(ConflictComparison::evidence).toList(); }
    }
    public record Explanation(String text, List<UUID> evidenceIds) {}
}

package com.teamai.orchestrator.operations;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.UUID;

public record OperationView(UUID id, UUID projectId, String type, String status, String stage, int attempt,
                            Instant createdAt, Instant startedAt, Instant finishedAt, Long durationMs,
                            Integer inputTokens, Integer outputTokens, String provider, String model, UUID retryOf,
                            @JsonInclude(JsonInclude.Include.NON_NULL) String result,
                            @JsonInclude(JsonInclude.Include.NON_NULL) Error error) {
    public record Error(String code, String message, boolean retryable, UUID correlationId) {}

    static OperationView accepted(UUID id, UUID project, String type, Instant created, UUID retryOf) {
        return new OperationView(id, project, type, "queued", "queued", 0, created,
                null, null, null, null, null, null, null, retryOf, null, null);
    }
}

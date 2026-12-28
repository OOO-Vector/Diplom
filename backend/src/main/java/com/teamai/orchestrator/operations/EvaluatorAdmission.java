package com.teamai.orchestrator.operations;

import com.teamai.orchestrator.core.application.CoreException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Explicit enrollment and a persistent admission ceiling on a dedicated evaluator database. */
@Component
class EvaluatorAdmission {
    private final boolean enabled;
    private final Set<UUID> actors;
    private final int budget;

    EvaluatorAdmission(@Value("${teamai.evaluator.enabled:false}") boolean enabled,
                       @Value("${teamai.evaluator.actors:}") String configuredActors,
                       @Value("${teamai.evaluator.operation-limit:12}") int budget) {
        this.enabled = enabled;
        this.budget = budget;
        if (enabled && (configuredActors.isBlank() || budget < 1 || budget > 100))
            throw new IllegalArgumentException("Evaluator mode requires enrolled user IDs and an operation limit of 1–100");
        actors = enabled ? Arrays.stream(configuredActors.split(",", -1)).map(String::strip)
                .map(UUID::fromString).collect(Collectors.toUnmodifiableSet()) : Set.of();
    }

    boolean enabled() { return enabled; }

    boolean allows(UUID actor) { return !enabled || actors.contains(actor); }

    boolean exhausted(long used) { return enabled && used >= budget; }

    void requireActor(UUID actor) {
        if (!allows(actor)) throw CoreException.forbidden();
    }

    void requireCapacity(long used) {
        if (exhausted(used))
            throw new CoreException(429, "RATE_LIMITED", "Evaluator operation budget exhausted");
    }
}

package com.teamai.orchestrator.operations;

import com.teamai.orchestrator.ai.AiProviders.Diagnostic;
import com.teamai.orchestrator.infrastructure.telemetry.RequestTelemetry;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
class OperationTelemetry {
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(OperationTelemetry.class);
    private final MeterRegistry metrics;

    OperationTelemetry(MeterRegistry metrics) { this.metrics = metrics; }

    void submitted(UUID operation, OperationHandler.Kind kind) {
        String correlation = org.slf4j.MDC.get("correlationId");
        afterCommit(() -> {
            metrics.counter("teamai.operations.submitted", "type", kind.name()).increment();
            RequestTelemetry.correlation(LOG.atInfo(), correlation)
                    .addKeyValue("event", "operation_submitted").addKeyValue("operationId", operation)
                    .addKeyValue("operationType", kind.name())
                    .log("Operation admitted");
        });
    }

    void settled(UUID operation, OperationHandler.Kind kind, String outcome, String code,
                 long started, OperationHandler.Usage.Counts usage) {
        settled(operation, kind, outcome, code, started, usage, null, null, null);
    }

    void settled(UUID operation, OperationHandler.Kind kind, String outcome, String code,
                 long started, OperationHandler.Usage.Counts usage, UUID correlation, Long generation,
                 Diagnostic diagnostic) {
        long elapsed = System.nanoTime() - started;
        metrics.timer("teamai.operations.execution", "type", kind.name(), "outcome", outcome)
                .record(elapsed, TimeUnit.NANOSECONDS);
        if (usage != null) {
            if (usage.input() != null) metrics.counter("teamai.operations.tokens", "direction", "input").increment(usage.input());
            if (usage.output() != null) metrics.counter("teamai.operations.tokens", "direction", "output").increment(usage.output());
        }
        var event = RequestTelemetry.correlation(LOG.atInfo(), correlation)
                .addKeyValue("event", "operation_settled").addKeyValue("operationId", operation)
                .addKeyValue("operationType", kind.name()).addKeyValue("outcome", outcome)
                .addKeyValue("errorCode", code).addKeyValue("durationMs", TimeUnit.NANOSECONDS.toMillis(elapsed));
        if (correlation != null) event.addKeyValue("errorCorrelationId", correlation).addKeyValue("attempt", generation);
        if (diagnostic != null) event.addKeyValue("diagnosticReason", diagnostic.name());
        event.log("Operation attempt settled");
    }

    private static void afterCommit(Runnable action) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() { action.run(); }
        });
    }
}

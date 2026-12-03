package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.operations.OperationHandler.Deadline;
import com.teamai.orchestrator.operations.OperationHandler.FailureCode;
import com.teamai.orchestrator.operations.OperationView;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Component
class ConflictExplanations {
    private final Optional<AiProviders.ConflictExplanationProvider> provider;
    private final Duration timeout;
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(2,2,0,TimeUnit.SECONDS,
            new SynchronousQueue<>(),runnable->{
                var thread=new Thread(runnable,"conflict-explanation");
                thread.setDaemon(true);
                return thread;
            });

    ConflictExplanations(Optional<AiProviders.ConflictExplanationProvider> provider,
                         @Value("${teamai.conflict.explanation-timeout-ms:10000}") long timeoutMillis) {
        if (timeoutMillis<1 || timeoutMillis>10_000) throw new IllegalArgumentException("Invalid conflict explanation timeout");
        this.provider=provider;
        timeout=Duration.ofMillis(timeoutMillis);
    }

    ConflictRecords.Explanation explain(AiProviders.DecisionStatement proposal,String outcome,
                                        List<ConflictRecords.Pair> comparisons,Deadline operation,AiProviders.TokenUsage usage) {
        if (comparisons.isEmpty()) return new ConflictRecords.Explanation("not_applicable",null,null);
        if (provider.isEmpty()) return failure(FailureCode.PROVIDER_UNAVAILABLE);
        // Keep time for the handler to hand the classification back to the fenced settlement.
        long allotted=Math.min(timeout.toNanos(),operation.remaining().minusSeconds(1).toNanos());
        if (allotted<=0) return failure(FailureCode.OPERATION_TIMEOUT);
        var deadline=new Deadline(System.nanoTime()+allotted);
        AiProviders.Budget bounded=deadline::remaining;
        try {
            var passages=comparisons.stream().map(ConflictRecords.Pair::passage).toList();
            var evidence=new AiProviders.ConflictEvidence(proposal.decision(),outcome,comparisons.stream()
                    .map(pair->new AiProviders.ConflictComparison(pair.approved().content().decision(),
                            new AiProviders.Passage(pair.passage().chunkId(),pair.passage().excerpt()),
                            pair.prediction().predictedClass(),pair.prediction().score(),pair.prediction().threshold()))
                    .toList());
            var future=executor.submit(()->{
                bounded.check();
                return provider.orElseThrow().explain(evidence,bounded,usage);
            });
            try {
                var response=future.get(deadline.remaining().toNanos(),TimeUnit.NANOSECONDS);
                bounded.check();
                if (response==null || response.value()==null) throw WorkflowEvidence.invalid();
                MemoryRequests.validateText(response.value().text(),12000);
                WorkflowEvidence.selected(response.value().evidenceIds(),passages);
                return new ConflictRecords.Explanation("available",response.value().text(),null);
            } catch (TimeoutException e) {
                future.cancel(true);
                return failure(FailureCode.OPERATION_TIMEOUT);
            } catch (InterruptedException e) {
                future.cancel(true);
                Thread.currentThread().interrupt();
                return failure(FailureCode.OPERATION_TIMEOUT);
            } catch (ExecutionException e) {
                if (e.getCause() instanceof AiProviders.Failure providerFailure)
                    return failure(WorkflowEvidence.code(providerFailure.reason()));
                return failure(FailureCode.INVALID_PROVIDER_RESPONSE);
            }
        } catch (RejectedExecutionException e) {
            // An interrupt-ignoring provider occupies its thread until it actually returns.
            return failure(FailureCode.PROVIDER_RATE_LIMITED);
        } catch (AiProviders.Failure e) {
            return failure(WorkflowEvidence.code(e.reason()));
        } catch (RuntimeException e) {
            return failure(FailureCode.INVALID_PROVIDER_RESPONSE);
        }
    }

    private static ConflictRecords.Explanation failure(FailureCode code) {
        boolean retryable=code==FailureCode.PROVIDER_UNAVAILABLE || code==FailureCode.OPERATION_TIMEOUT
                || code==FailureCode.PROVIDER_RATE_LIMITED;
        return new ConflictRecords.Explanation("failed",null,new OperationView.Error(code.name(),
                "Conflict explanation could not be completed",retryable,UUID.randomUUID()));
    }

    @PreDestroy void shutdown() {
        executor.shutdownNow();
    }
}

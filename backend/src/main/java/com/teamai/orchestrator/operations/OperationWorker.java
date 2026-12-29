package com.teamai.orchestrator.operations;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Semaphore;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "teamai.operations.worker-enabled", havingValue = "true", matchIfMissing = true)
class OperationWorker {
    private static final Logger LOG = LoggerFactory.getLogger(OperationWorker.class);
    private final Operations operations;
    private final Semaphore permits;
    private final ExecutorService pool;
    private final UUID worker = UUID.randomUUID();

    OperationWorker(Operations operations, @Value("${teamai.operations.workers:2}") int concurrency) {
        if (concurrency < 1 || concurrency > 32) throw new IllegalArgumentException("Invalid worker count");
        this.operations = operations;
        permits = new Semaphore(concurrency);
        pool = new ThreadPoolExecutor(concurrency, concurrency, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(concurrency), runnable -> {
                    var thread = new Thread(runnable, "operation-supervisor");
                    thread.setDaemon(true);
                    return thread;
                });
    }

    @Scheduled(fixedDelayString = "${teamai.operations.poll-ms:1000}")
    void poll() {
        int free = permits.availablePermits();
        for (int i = 0; i < free && permits.tryAcquire(); i++) {
            try {
                pool.execute(() -> {
                    try {
                        operations.dispatchOne(worker);
                    } catch (RuntimeException e) {
                        // Do not log provider text, SQL parameters or untrusted input.
                        LOG.warn("operation_dispatch_failed failure_type={}", e.getClass().getSimpleName());
                    } finally {
                        permits.release();
                    }
                });
            } catch (java.util.concurrent.RejectedExecutionException e) {
                permits.release();
                return;
            }
        }
    }

    @Scheduled(fixedDelayString = "${teamai.operations.poll-ms:1000}")
    void recover() {
        // A separate scheduler action keeps recovery independent of execution pool admission.
        try {
            for (int i = 0; i < 32 && operations.recoverExpired(); i++) {
                // Commit each recovered event separately.
            }
        } catch (RuntimeException e) {
            LOG.warn("operation_recovery_failed failure_type={}", e.getClass().getSimpleName());
        }
    }

    @PreDestroy void close() {
        pool.shutdownNow();
        try {
            pool.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

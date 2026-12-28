package com.teamai.orchestrator.operations;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

@Component
class OperationExecution {
    private final Semaphore permits;
    private final ThreadPoolExecutor pool;

    OperationExecution(@Value("${teamai.operations.workers:2}") int workers) {
        if (workers < 1 || workers > 32) throw new IllegalArgumentException("Invalid worker count");
        permits = new Semaphore(workers);
        var sequence = new AtomicInteger();
        pool = new ThreadPoolExecutor(workers, workers, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(workers), runnable -> {
                    var thread = new Thread(runnable, "operation-handler-" + sequence.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                });
    }

    Slot tryAcquire() {
        return !pool.isShutdown() && permits.tryAcquire() ? new Slot() : null;
    }

    final class Slot implements AutoCloseable {
        private boolean handedOff;

        <T> T execute(Callable<T> work, OperationHandler.Deadline deadline)
                throws TimeoutException, InterruptedException, ExecutionException {
            if (handedOff) throw new IllegalStateException("Execution slot already used");
            if (deadline.remaining().isZero()) throw new TimeoutException();
            var future = new Task<T>(() -> {
                if (deadline.remaining().isZero()) throw new TimeoutException();
                return work.call();
            });
            try {
                pool.execute(future);
                handedOff = true;
            } catch (RejectedExecutionException e) {
                if (pool.isShutdown()) throw new InterruptedException("Operation execution is stopping");
                throw e;
            }
            try {
                T result = future.get(deadline.remaining().toNanos(), TimeUnit.NANOSECONDS);
                if (deadline.remaining().isZero()) throw new TimeoutException();
                return result;
            } catch (CancellationException e) {
                throw new InterruptedException("Operation execution was cancelled");
            } catch (TimeoutException | InterruptedException e) {
                future.cancel(true);
                throw e;
            }
        }

        @Override public void close() {
            if (!handedOff) permits.release();
        }
    }

    private final class Task<T> extends FutureTask<T> {
        Task(Callable<T> work) { super(work); }

        @Override public void run() {
            try {
                super.run();
            } finally {
                // A cancelled Future does not release a still-running handler.
                permits.release();
            }
        }
    }

    @PreDestroy void close() {
        for (Runnable pending : pool.shutdownNow()) {
            ((FutureTask<?>) pending).cancel(false);
            permits.release();
        }
        try {
            pool.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

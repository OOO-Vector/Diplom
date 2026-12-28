package com.teamai.orchestrator.operations;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;

class OperationExecutionTests {
    private static OperationHandler.Deadline deadline(long millis) {
        return new OperationHandler.Deadline(System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(millis));
    }

    @Test void cancellingWaitDoesNotCreateCapacityForStillRunningCode() throws Exception {
        var execution = new OperationExecution(1);
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var exited = new CountDownLatch(1);
        try (var supervisors = Executors.newSingleThreadExecutor()) {
            var supervisor = supervisors.submit(() -> {
                try (var slot = execution.tryAcquire()) {
                    assertNotNull(slot);
                    assertThrows(TimeoutException.class, () -> slot.execute(() -> {
                        started.countDown();
                        while (release.getCount() != 0) {
                            try {
                                if (!release.await(5,TimeUnit.SECONDS)) throw new AssertionError("Fixture not released");
                            } catch (InterruptedException ignored) {
                                interrupted.countDown();
                            }
                        }
                        exited.countDown();
                        return "late";
                    }, deadline(1000)));
                }
            });
            try {
                assertTrue(started.await(5,TimeUnit.SECONDS));
                supervisor.get(5,TimeUnit.SECONDS);
                assertTrue(interrupted.await(5,TimeUnit.SECONDS));
                assertNull(execution.tryAcquire());
            } finally { release.countDown(); }
            assertTrue(exited.await(5,TimeUnit.SECONDS));
        } finally { execution.close(); }
        assertNull(execution.tryAcquire());
    }

    @Test void expiredReservationNeverCallsHandlerAndIsReusable() throws Exception {
        var execution = new OperationExecution(1);
        try {
            try (var slot = execution.tryAcquire()) {
                assertNotNull(slot);
                assertThrows(TimeoutException.class, () -> slot.execute(() -> fail("Handler called after deadline"),
                        deadline(0)));
            }
            try (var slot = execution.tryAcquire()) {
                assertNotNull(slot);
                assertEquals("done",slot.execute(() -> "done",deadline(5000)));
            }
        } finally { execution.close(); }
    }
}

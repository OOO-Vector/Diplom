package com.teamai.orchestrator.operations;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class AssistantRateLimitTests {
    @Test void perUserProjectAndGlobalLimitsRecoverAndDoNotAllocateDeniedKeys() {
        var time=new AtomicLong();
        var rate=new AssistantRateLimit(30,2,3,4,time::get);
        var first=UUID.randomUUID();
        var second=UUID.randomUUID();
        var project=UUID.randomUUID();
        var otherProject=UUID.randomUUID();
        rate.reserve(first,project);
        rate.reserve(first,otherProject);
        assertEquals(30,assertThrows(AssistantRateLimit.Limited.class,()->rate.reserve(first,project)).retryAfterSeconds());
        rate.reserve(second,project);
        var undo=rate.reserve(second,project);
        assertThrows(AssistantRateLimit.Limited.class,()->rate.reserve(UUID.randomUUID(),otherProject));
        undo.run();
        rate.reserve(UUID.randomUUID(),project);
        assertThrows(AssistantRateLimit.Limited.class,()->rate.reserve(UUID.randomUUID(),project));
        time.addAndGet(Duration.ofSeconds(29).toNanos());
        assertEquals(1,assertThrows(AssistantRateLimit.Limited.class,()->rate.reserve(first,project)).retryAfterSeconds());
        time.addAndGet(Duration.ofSeconds(1).toNanos());
        assertDoesNotThrow(()->rate.reserve(first,project));
    }

    @Test void oneUserCannotBypassLimitWithConcurrentSubmissionsAcrossProjects() throws Exception {
        var time=new AtomicLong();
        var rate=new AssistantRateLimit(30,3,8,12,time::get);
        var user=UUID.randomUUID();
        var gate=new CountDownLatch(1);
        try (var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var results=new ArrayList<java.util.concurrent.Future<Boolean>>();
            for (int i=0;i<16;i++) results.add(pool.submit(()->{
                assertTrue(gate.await(3,TimeUnit.SECONDS));
                try {
                    rate.reserve(user,UUID.randomUUID());
                    return true;
                } catch (AssistantRateLimit.Limited e) {
                    return false;
                }
            }));
            gate.countDown();
            int admitted=0;
            for (var result : results) if (result.get(5,TimeUnit.SECONDS)) admitted++;
            assertEquals(3,admitted);
        }
    }

    @Test void projectQuotaDoesNotBlockAnotherProjectAndOldRollbackCannotFreeNewWindow() {
        var time=new AtomicLong();
        var rate=new AssistantRateLimit(1,1,1,3,time::get);
        var user=UUID.randomUUID();
        var project=UUID.randomUUID();
        var undo=rate.reserve(user,project);
        assertThrows(AssistantRateLimit.Limited.class,()->rate.reserve(UUID.randomUUID(),project));
        assertDoesNotThrow(()->rate.reserve(UUID.randomUUID(),UUID.randomUUID()));
        time.set(Duration.ofSeconds(1).toNanos());
        rate.reserve(user,project);
        undo.run();
        assertThrows(AssistantRateLimit.Limited.class,()->rate.reserve(user,project));
    }
}

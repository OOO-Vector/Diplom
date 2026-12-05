package com.teamai.orchestrator.infrastructure.security;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BoundedPasswordEncoderTests {
    @Test
    void loginAndRegistrationShareCapacityAndReleaseAfterFailure() throws Exception {
        var delegate = mock(PasswordEncoder.class);
        var entered = new CountDownLatch(4);
        var release = new CountDownLatch(1);
        when(delegate.matches("password", "hash")).thenAnswer(invocation -> {
            entered.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("test timeout");
            throw new IllegalArgumentException("invalid hash");
        });
        when(delegate.encode("new password")).thenReturn("encoded");
        var encoder = new BoundedPasswordEncoder(delegate);
        try (var executor = Executors.newFixedThreadPool(4)) {
            var tasks = new java.util.ArrayList<Future<?>>();
            for (int i = 0; i < 4; i++) tasks.add(executor.submit(() -> encoder.matches("password", "hash")));
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                assertThrows(AuthRateLimiter.Limited.class, () -> encoder.encode("new password"));
                assertThrows(AuthRateLimiter.Limited.class, () -> encoder.matches("password", "hash"));
                verify(delegate, never()).encode(any());
            } finally { release.countDown(); }
            for (var task : tasks) assertThrows(ExecutionException.class, () -> task.get(10, TimeUnit.SECONDS));
        }
        assertEquals("encoded", encoder.encode("new password"));
    }
}

package com.teamai.orchestrator;

import com.teamai.orchestrator.infrastructure.security.AuthRateLimiter;
import com.teamai.orchestrator.infrastructure.security.AuthClientAddress;
import com.teamai.orchestrator.core.api.UserController;
import com.teamai.orchestrator.core.application.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import java.time.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AuthRateLimiterTests {
    @Test void registrationLimitsTheWholeSiteAndKeepsThePerClientLimit() {
        var users = mock(UserService.class);
        var limiter = new AuthRateLimiter(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        var controller = new UserController(users, limiter, new AuthClientAddress(true));
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("10.0.0.2");
        request.addHeader("X-TeamAI-Client-IP", "192.0.2.1");
        for (int i = 0; i < 5; i++) controller.register(null, request);
        assertThrows(AuthRateLimiter.Limited.class, () -> controller.register(null, request));
        for (int i = 2; i <= 26; i++) {
            request.removeHeader("X-TeamAI-Client-IP");
            request.addHeader("X-TeamAI-Client-IP", "192.0.2." + i);
            controller.register(null, request);
        }
        request.removeHeader("X-TeamAI-Client-IP");
        request.addHeader("X-TeamAI-Client-IP", "192.0.2.27");
        assertThrows(AuthRateLimiter.Limited.class, () -> controller.register(null, request));
        verify(users, times(30)).register(null);
    }

    @Test void directRequestsCannotSupplyTheirOwnClientAddress() {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("10.0.0.2");
        request.addHeader("X-TeamAI-Client-IP", "192.0.2.1");
        assertEquals("10.0.0.2", new AuthClientAddress(false).resolve(request));
        request.addHeader("X-TeamAI-Client-IP", "192.0.2.2");
        assertEquals("10.0.0.2", new AuthClientAddress(true).resolve(request));
        request.removeHeader("X-TeamAI-Client-IP");
        request.addHeader("X-TeamAI-Client-IP", "192.0.2.1, 192.0.2.2");
        assertEquals("10.0.0.2", new AuthClientAddress(true).resolve(request));
    }

    @Test void trustedEdgeUsesOnlyOneValidAddressAndFallsBackWhenAbsent() {
        var addresses = new AuthClientAddress(true);
        var request = new MockHttpServletRequest();
        request.setRemoteAddr("10.0.0.2");
        request.addHeader("X-Forwarded-For", "192.0.2.1");
        assertEquals("10.0.0.2", addresses.resolve(request));
        request.addHeader("X-TeamAI-Client-IP", "2001:db8::5");
        assertEquals("2001:db8::5", addresses.resolve(request));
    }

    @Test void limitIsAtomicAndWindowExpires() throws Exception {
        var now = new java.util.concurrent.atomic.AtomicReference<>(Instant.parse("2026-11-23T12:00:00Z"));
        Clock clock = new Clock() {
            public ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(ZoneId zone) { return this; }
            public Instant instant() { return now.get(); }
        };
        var limiter = new AuthRateLimiter(clock); var accepted = new AtomicInteger();
        try (var pool = Executors.newFixedThreadPool(8)) {
            var jobs = new java.util.ArrayList<Future<?>>();
            for (int i = 0; i < 30; i++) jobs.add(pool.submit(() -> {
                try { limiter.acquire("same-key", 5); accepted.incrementAndGet(); }
                catch (AuthRateLimiter.Limited expected) { assertTrue(expected.retryAfter() > 0); }
            }));
            for (var job : jobs) job.get(10, TimeUnit.SECONDS);
        }
        assertEquals(5, accepted.get());
        now.set(now.get().plusSeconds(60)); assertDoesNotThrow(() -> limiter.acquire("same-key", 5));
    }
}

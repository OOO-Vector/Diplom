package com.teamai.orchestrator.analytics;

import com.teamai.orchestrator.core.application.CoreException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.authentication.BadCredentialsException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AnalyticsSubscriptionPolicyTests {
    private final Instant now = Instant.parse("2026-04-04T00:00:00Z");
    private final UUID project = UUID.randomUUID(), actor = UUID.randomUUID(), secondActor = UUID.randomUUID();
    private final AnalyticsReadModel read = mock(AnalyticsReadModel.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final AnalyticsSubscriptions subscriptions = new AnalyticsSubscriptions(read, Clock.fixed(now, ZoneOffset.UTC), meters, 2, 1);
    private final AnalyticsWindow window = new AnalyticsWindow(now.minusSeconds(3600), now);

    @AfterEach void close() {
        subscriptions.shutdown();
        meters.close();
    }

    @Test void expiredAuthenticationNeverReadsAnalytics() {
        assertThatThrownBy(() -> subscriptions.subscribe(project, actor, now, window, null))
                .isInstanceOf(BadCredentialsException.class);
        verifyNoInteractions(read);
    }

    @ParameterizedTest
    @ValueSource(strings = {"other:0", "overflow", "leading-zero", "future"})
    void cursorCannotResumeAnotherProjectOrSkipCurrentRevision(String value) {
        when(read.authorizedRevision(project, actor)).thenReturn(7L);
        var cursor = switch (value) {
            case "overflow" -> project + ":9223372036854775808";
            case "leading-zero" -> project + ":01";
            case "future" -> project + ":8";
            default -> UUID.randomUUID() + ":7";
        };
        assertThatThrownBy(() -> subscriptions.subscribe(project, actor, now.plusSeconds(5), window, cursor))
                .isInstanceOfSatisfying(CoreException.class, failure -> assertThat(failure.status()).isEqualTo(400));
        verify(read, never()).snapshot(any(), any(), any());
    }

    @Test void limitsAreIndependentPerActorAndGlobalWhileSnapshotsAreInFlight() throws Exception {
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        when(read.snapshot(eq(project), any(UUID.class), same(window))).thenAnswer(call -> {
            entered.countDown();
            release.await(10, TimeUnit.SECONDS);
            throw CoreException.forbidden();
        });
        try {
            subscriptions.subscribe(project, actor, now.plusSeconds(30), window, null);
            assertRateLimited(actor);
            subscriptions.subscribe(project, secondActor, now.plusSeconds(30), window, null);
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertRateLimited(UUID.randomUUID());
            assertThat(meters.get("teamai.analytics.sse.active").gauge().value()).isEqualTo(2);
        } finally {
            release.countDown();
        }
    }

    @Test void closedWriterRejectsSubscriptionsAndReleasesCapacityReservation() {
        subscriptions.shutdown();
        assertThatThrownBy(() -> subscriptions.subscribe(project, actor, now.plusSeconds(5), window, null))
                .isInstanceOfSatisfying(CoreException.class, failure -> assertThat(failure.status()).isEqualTo(503));
        assertThat(meters.get("teamai.analytics.sse.active").gauge().value()).isZero();
        verify(read, never()).snapshot(any(), any(), any());
    }

    private void assertRateLimited(UUID subscriber) {
        assertThatThrownBy(() -> subscriptions.subscribe(project, subscriber, now.plusSeconds(30), window, null))
                .isInstanceOfSatisfying(CoreException.class, failure -> assertThat(failure.status()).isEqualTo(429));
    }
}

package com.teamai.orchestrator.analytics;

import com.teamai.orchestrator.core.application.CoreException;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@Component
class AnalyticsSubscriptions {
    private static final int HEARTBEAT_SECONDS=2;
    private final AnalyticsReadModel read;
    private final Clock clock;
    private final int globalLimit;
    private final int userLimit;
    private final Set<Subscription> active=new HashSet<>();
    private final java.util.concurrent.ExecutorService writers=Executors.newVirtualThreadPerTaskExecutor();

    AnalyticsSubscriptions(AnalyticsReadModel read,Clock clock,io.micrometer.core.instrument.MeterRegistry metrics,
                           @Value("${teamai.analytics.stream-global-limit:100}") int globalLimit,
                           @Value("${teamai.analytics.stream-user-limit:5}") int userLimit) {
        if (globalLimit<1 || globalLimit>500 || userLimit<1 || userLimit>globalLimit)
            throw new IllegalArgumentException("Invalid analytics subscription limits");
        this.read=read;
        this.clock=clock;
        this.globalLimit=globalLimit;
        this.userLimit=userLimit;
        io.micrometer.core.instrument.Gauge.builder("teamai.analytics.sse.active", this, subscriptions -> {
            synchronized (subscriptions.active) { return subscriptions.active.size(); }
        }).register(metrics);
    }

    SseEmitter subscribe(UUID project,UUID actor,Instant expiresAt,AnalyticsWindow window,String lastEventId) {
        if (expiresAt==null || !clock.instant().isBefore(expiresAt))
            throw new org.springframework.security.authentication.BadCredentialsException("Authentication required");
        long current=read.authorizedRevision(project,actor);
        if (lastEventId!=null && cursor(project,lastEventId)>current) throw CoreException.invalid();
        var subscriber=new Subscription(project,actor);
        var emitter=new SseEmitter(120_000L);
        emitter.onCompletion(subscriber::stop);
        emitter.onTimeout(subscriber::stop);
        emitter.onError(error->subscriber.stop());
        synchronized (active) {
            if (active.size()>=globalLimit || active.stream().filter(s->s.actor.equals(actor)).count()>=userLimit)
                throw new CoreException(429,"RATE_LIMITED","Too many analytics streams");
            active.add(subscriber);
        }
        try {
            writers.execute(()->run(subscriber,emitter,expiresAt,window,lastEventId!=null));
        } catch (java.util.concurrent.RejectedExecutionException e) {
            remove(subscriber);
            throw new CoreException(503,"SERVICE_UNAVAILABLE","Analytics streaming unavailable");
        }
        return emitter;
    }

    void signal(UUID project) {
        synchronized (active) {
            active.stream().filter(s->s.project.equals(project)).forEach(s->s.pending.offer(Boolean.TRUE));
        }
    }

    private void run(Subscription s,SseEmitter emitter,Instant expiresAt,AnalyticsWindow window,boolean resume) {
        try {
            var snapshot=read.snapshot(s.project,s.actor,window);
            if (!allowed(s,expiresAt)) return;
            send(s,emitter,resume?"reset":"snapshot",snapshot);
            long last=snapshot.revision();
            while (allowed(s,expiresAt)) {
                boolean signalled=s.pending.poll(HEARTBEAT_SECONDS,TimeUnit.SECONDS)!=null;
                if (!allowed(s,expiresAt)) break;
                long revision=read.authorizedRevision(s.project,s.actor);
                if (revision>last) {
                    snapshot=read.snapshot(s.project,s.actor,window);
                    if (!allowed(s,expiresAt)) break;
                    send(s,emitter,"update",snapshot);
                    last=snapshot.revision();
                } else if (!signalled) {
                    emitter.send(SseEmitter.event().comment("heartbeat"));
                }
            }
        } catch (IOException | CoreException | IllegalStateException ignored) {
            // A closed transport or revoked membership ends the stream. Reconnect starts with a full snapshot.
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (org.springframework.dao.DataAccessException unavailable) {
            // Close rather than deliver a snapshot whose authorization or freshness cannot be established.
        } finally {
            remove(s);
            emitter.complete();
        }
    }

    private boolean allowed(Subscription s,Instant expiry) {
        return !s.stopped && clock.instant().isBefore(expiry);
    }

    private static void send(Subscription s,SseEmitter emitter,String name,AnalyticsSnapshot snapshot) throws IOException {
        emitter.send(SseEmitter.event().name(name).id(s.project+":"+snapshot.revision())
                .reconnectTime(1000L).data(snapshot,org.springframework.http.MediaType.APPLICATION_JSON));
    }

    private void remove(Subscription s) {
        synchronized (active) { active.remove(s); }
    }

    static long cursor(UUID project,String value) {
        if (value.length()>56 || !value.startsWith(project+":")) throw CoreException.invalid();
        String number=value.substring(37);
        if (!number.matches("0|[1-9][0-9]{0,18}")) throw CoreException.invalid();
        try { return Long.parseLong(number); }
        catch (NumberFormatException e) { throw CoreException.invalid(); }
    }

    @PreDestroy void shutdown() {
        synchronized (active) { active.forEach(Subscription::stop); }
        writers.shutdownNow();
    }

    private static final class Subscription {
        private final UUID project;
        private final UUID actor;
        private final ArrayBlockingQueue<Boolean> pending=new ArrayBlockingQueue<>(1);
        private volatile boolean stopped;
        private Subscription(UUID project,UUID actor) { this.project=project; this.actor=actor; }
        private void stop() { stopped=true; pending.offer(Boolean.TRUE); }
    }
}

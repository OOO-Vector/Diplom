package com.teamai.orchestrator.operations;

import com.teamai.orchestrator.core.application.CoreException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

@Component
public final class AssistantRateLimit {
    private static final long SECOND = Duration.ofSeconds(1).toNanos();
    private final long interval;
    private final int perUser;
    private final int perProject;
    private final int global;
    private final LongSupplier now;
    private Window window;

    @Autowired
    AssistantRateLimit(@Value("${teamai.assistant.rate.window-seconds:60}") int seconds,
                       @Value("${teamai.assistant.rate.per-user:8}") int perUser,
                       @Value("${teamai.assistant.rate.per-project:30}") int perProject,
                       @Value("${teamai.assistant.rate.global:120}") int global) {
        this(seconds, perUser, perProject, global, System::nanoTime);
    }

    AssistantRateLimit(int seconds, int perUser, int perProject, int global, LongSupplier now) {
        if (seconds < 1 || seconds > 3600 || perUser < 1 || perProject < perUser
                || global < perProject || global > 10_000) {
            throw new IllegalArgumentException("Invalid assistant request limits");
        }
        this.interval = seconds * SECOND;
        this.perUser = perUser;
        this.perProject = perProject;
        this.global = global;
        this.now = now;
    }

    void admit(UUID actor, UUID project) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("Assistant admission requires a transaction");
        }
        var undo = reserve(actor, project);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) undo.run();
            }
        });
    }

    synchronized Runnable reserve(UUID actor, UUID project) {
        long current = now.getAsLong();
        if (window == null || current - window.started >= interval) window = new Window(current);
        long remaining = interval - (current - window.started);
        if (window.total == global || window.users.getOrDefault(actor, 0) == perUser
                || window.projects.getOrDefault(project, 0) == perProject) {
            throw new Limited((remaining + SECOND - 1) / SECOND);
        }
        var charged = window;
        charged.total++;
        charged.users.merge(actor, 1, Integer::sum);
        charged.projects.merge(project, 1, Integer::sum);
        return () -> release(charged, actor, project);
    }

    private synchronized void release(Window charged, UUID actor, UUID project) {
        if (charged != window) return;
        charged.total--;
        decrement(charged.users, actor);
        decrement(charged.projects, project);
    }

    private static void decrement(Map<UUID, Integer> counts, UUID key) {
        counts.computeIfPresent(key, (id, count) -> count == 1 ? null : count - 1);
    }

    private static final class Window {
        final long started;
        final Map<UUID, Integer> users = new HashMap<>();
        final Map<UUID, Integer> projects = new HashMap<>();
        int total;

        Window(long started) { this.started = started; }
    }

    public static final class Limited extends CoreException {
        private final long retryAfterSeconds;

        Limited(long retryAfterSeconds) {
            super(429, "RATE_LIMITED", "Assistant request rate exceeded");
            this.retryAfterSeconds = retryAfterSeconds;
        }

        public long retryAfterSeconds() { return retryAfterSeconds; }
    }
}

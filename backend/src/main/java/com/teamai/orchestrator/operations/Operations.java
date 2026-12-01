package com.teamai.orchestrator.operations;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.core.application.ProjectAccess;
import com.teamai.orchestrator.operations.OperationHandler.*;
import com.teamai.orchestrator.operations.OperationStore.Claim;
import com.teamai.orchestrator.operations.OperationStore.Job;
import com.teamai.orchestrator.operations.OperationStore.Reservation;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class Operations {
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._~-]{16,128}");
    private final OperationStore store;
    private final ProjectAccess access;
    private final EnumMap<Kind, OperationHandler> handlers = new EnumMap<>(Kind.class);
    private final TransactionTemplate transactions;
    private final int projectLimit;
    private final int globalLimit;
    private final int attempts;
    private final int lease;

    Operations(OperationStore store, ProjectAccess access, List<OperationHandler> configured,
               PlatformTransactionManager manager,
               @Value("${teamai.operations.project-limit:8}") int projectLimit,
               @Value("${teamai.operations.global-limit:100}") int globalLimit,
               @Value("${teamai.operations.max-attempts:3}") int attempts,
               @Value("${teamai.operations.lease-seconds:120}") int lease) {
        this.store = store;
        this.access = access;
        this.projectLimit = projectLimit;
        this.globalLimit = globalLimit;
        this.attempts = attempts;
        this.lease = lease;
        if (projectLimit < 1 || globalLimit < projectLimit || attempts < 1 || attempts > 100 || lease < 1 || lease > 3600)
            throw new IllegalArgumentException("Invalid operation limits");
        for (var handler : configured) {
            if (handlers.putIfAbsent(handler.kind(), handler) != null)
                throw new IllegalStateException("Duplicate operation handler");
        }
        transactions = new TransactionTemplate(manager);
        transactions.setIsolationLevel(Isolation.READ_COMMITTED.value());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public OperationView get(UUID project, UUID id) {
        UUID actor = access.actor();
        member(project, actor, false);
        var job = store.ai(project, id);
        return job.isPresent() ? visible(job.get(), actor).view()
                : store.github(project, id).orElseThrow(Operations::missing);
    }

    /** Called by a future domain route inside its transaction, with a pre-normalized SHA-256 digest. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OperationView submit(UUID project, Input input, UUID target, String key, byte[] requestDigest) {
        UUID actor = access.actor();
        requireWritable(project, actor);
        checkKey(key);
        if (target == null || requestDigest == null || requestDigest.length != 32) throw CoreException.invalid();
        if (input instanceof Chat chat && !store.chatOwner(project, actor, chat)) throw missing();
        return submit(project, actor, input, "input", target, key, requestDigest, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OperationView retry(UUID project, UUID original, String key) {
        UUID actor = access.actor();
        requireWritable(project, actor);
        checkKey(key);
        var job = visible(store.ai(project, original).orElseThrow(Operations::missing), actor);
        if (!actor.equals(job.actor())) throw CoreException.forbidden();
        var digest = digest("POST " + OperationStore.path(project, original) + "/retries");
        var existing = store.reservation(project, actor, job.input().kind(), "retry", original, key);
        if (existing.isPresent()) return replay(project, existing.get(), digest);
        if (!"failed".equals(job.view().status()) || job.view().error() == null || !job.view().error().retryable())
            throw conflict("INVALID_STATE");
        return submit(project, actor, job.input(), "retry", original, key, digest, original);
    }

    private OperationView submit(UUID project, UUID actor, Input input, String targetType, UUID target,
                                 String key, byte[] digest, UUID retryOf) {
        var existing = store.reservation(project, actor, input.kind(), targetType, target, key);
        if (existing.isPresent()) return replay(project, existing.get(), digest);
        var handler = handlers.get(input.kind());
        if (handler == null) throw new CoreException(503, "SERVICE_UNAVAILABLE", "Operation handler is unavailable");
        handler.validate(project, actor, input);
        store.lockCapacity();
        if (store.alreadyActive(project, input)) throw conflict("INVALID_STATE");
        if (store.unfinished(project) >= projectLimit || store.unfinished(null) >= globalLimit)
            throw new CoreException(429, "RATE_LIMITED", "Operation queue is at capacity");
        var id = UUID.randomUUID();
        if (!store.reserve(project, actor, input.kind(), targetType, target, key, digest, id)) {
            var stored = store.reservation(project, actor, input.kind(), targetType, target, key).orElseThrow();
            return replay(project, stored, digest);
        }
        store.enqueue(id, project, actor, input, retryOf, attempts);
        return accepted(store.ai(project, id).orElseThrow());
    }

    public boolean dispatchOne(UUID worker) {
        Optional<Claim> next = Objects.requireNonNull(transactions.execute(tx -> store.claim(handlers.keySet(), worker, lease)));
        if (next.isEmpty()) return false;
        var claim = next.get();
        if (claim.exhausted()) return true;

        var job = transactions.execute(tx -> {
            var found = store.ai(claim.project(), claim.job()).orElseThrow();
            if (!store.owns(claim)) return null;
            if (!authorized(found)) {
                store.failure(claim, "OPERATION_ACCESS_REVOKED", false, store.budget(claim), 0);
                return null;
            }
            return found;
        });
        if (job == null) return true;
        var handler = handlers.get(job.input().kind());
        try {
            var result = handler.execute(new Work(job.id(), job.project(), job.actor(), job.input(), claim.generation()));
            transactions.executeWithoutResult(tx -> {
                if (authorized(job)) store.succeed(claim, result);
                else store.failure(claim, "OPERATION_ACCESS_REVOKED", false, store.budget(claim), 0);
            });
        } catch (TransientFailure e) {
            transactions.executeWithoutResult(tx -> {
                boolean allowed = authorized(job);
                store.failure(claim, allowed ? "PROVIDER_UNAVAILABLE" : "OPERATION_ACCESS_REVOKED", allowed,
                        store.budget(claim), 1 << (int)Math.min(claim.generation()-1, 5));
            });
        } catch (RuntimeException e) {
            transactions.executeWithoutResult(tx -> store.failure(claim, "OPERATION_FAILED", false, store.budget(claim), 0));
        }
        return true;
    }

    private boolean authorized(Job job) {
        return store.authorizedForWork(job.project(), job.actor())
                && (!(job.input() instanceof Chat chat) || store.chatOwner(job.project(), job.actor(), chat));
    }

    private Job visible(Job job, UUID actor) {
        if (job.input() instanceof Chat chat && !store.chatOwner(job.project(), actor, chat)) throw missing();
        return job;
    }

    private ProjectAccess.Scope member(UUID project, UUID actor, boolean lock) {
        try {
            return access.member(project, actor, lock);
        } catch (CoreException e) {
            if (e.status() == 404) throw missing();
            throw e;
        }
    }

    private void requireWritable(UUID project, UUID actor) {
        if (ProjectAccess.archived(member(project, actor, true).project())) throw CoreException.archived();
    }

    private OperationView replay(UUID project, Reservation existing, byte[] digest) {
        if (!MessageDigest.isEqual(existing.digest(), digest)) throw conflict("IDEMPOTENCY_CONFLICT");
        return accepted(store.ai(project, existing.operation()).orElseThrow());
    }

    private static OperationView accepted(Job job) {
        return OperationView.accepted(job.id(),job.project(),job.input().kind().name(),job.view().createdAt(),job.view().retryOf());
    }

    private static void checkKey(String key) {
        if (key == null || !KEY.matcher(key).matches()) throw CoreException.invalid();
    }

    private static byte[] digest(String normalized) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(normalized.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static CoreException missing() { return new CoreException(404, "NOT_FOUND", "Operation not found"); }
    private static CoreException conflict(String code) { return new CoreException(409, code, "Operation conflict"); }
}

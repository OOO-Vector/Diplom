package com.teamai.orchestrator.operations;

import com.teamai.orchestrator.ai.AiProviders.Diagnostic;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.core.application.ProjectAccess;
import com.teamai.orchestrator.github.GitHubPublicationRecovery;
import com.teamai.orchestrator.operations.OperationHandler.*;
import com.teamai.orchestrator.operations.OperationStore.Claim;
import com.teamai.orchestrator.operations.OperationStore.Job;
import com.teamai.orchestrator.operations.OperationStore.Reservation;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

@Service
public class Operations {
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._~-]{16,128}");
    private final OperationStore store;
    private final GitHubPublicationRecovery publicationRecovery;
    private final ProjectAccess access;
    private final EnumMap<Kind, OperationHandler> handlers = new EnumMap<>(Kind.class);
    private final TransactionTemplate transactions;
    private final int projectLimit;
    private final int globalLimit;
    private final int attempts;
    private final int lease;
    private final int deadlineMillis;
    private final OperationExecution execution;
    private final AssistantRateLimit assistantRate;
    private final OperationTelemetry telemetry;
    private final EvaluatorAdmission evaluator;
    private final ObservationRegistry observations;

    Operations(OperationStore store, ProjectAccess access, List<OperationHandler> configured,
               GitHubPublicationRecovery publicationRecovery,
               PlatformTransactionManager manager, OperationExecution execution, AssistantRateLimit assistantRate, OperationTelemetry telemetry, ObservationRegistry observations,
               EvaluatorAdmission evaluator,
               @Value("${teamai.operations.project-limit:8}") int projectLimit,
               @Value("${teamai.operations.global-limit:100}") int globalLimit,
               @Value("${teamai.operations.max-attempts:3}") int attempts,
               @Value("${teamai.operations.lease-seconds:120}") int lease,
               @Value("${teamai.operations.execution-deadline-ms:90000}") int deadlineMillis) {
        this.store = store;
        this.publicationRecovery = publicationRecovery;
        this.access = access;
        this.projectLimit = projectLimit;
        this.globalLimit = globalLimit;
        this.attempts = attempts;
        this.lease = lease;
        this.deadlineMillis = deadlineMillis;
        this.execution = execution;
        this.assistantRate = assistantRate;
        this.telemetry = telemetry;
        this.observations = observations;
        this.evaluator = evaluator;
        if (evaluator.enabled() && attempts != 1)
            throw new IllegalArgumentException("Evaluator mode requires exactly one execution attempt per operation");
        if (deadlineMillis < 1 || deadlineMillis + 500L > lease * 1000L)
            throw new IllegalArgumentException("Execution deadline must end at least 500 ms before the lease");
        if (projectLimit < 1 || globalLimit < projectLimit || attempts < 1 || attempts > 100 || lease < 1 || lease > 3600)
            throw new IllegalArgumentException("Invalid operation limits");
        for (var handler : configured) {
            if (!handler.available()) continue;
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

    /** Called by a domain route inside its transaction, with a pre-normalized SHA-256 digest. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OperationView submit(UUID project, Input input, UUID target, String key, byte[] requestDigest) {
        if (input.kind().github()) throw CoreException.invalid();
        UUID actor = access.actor();
        requireWritable(project, actor);
        checkKey(key);
        if (target == null || requestDigest == null || requestDigest.length != 32) throw CoreException.invalid();
        if (input instanceof Chat chat && !store.chatOwner(project, actor, chat)) throw missing();
        return submit(project, actor, input, "input", target, key, requestDigest, null);
    }

    /** Resolve chat replay before creating another question. The caller has already checked session ownership. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Optional<OperationView> chatReplay(UUID project,UUID session,String key,byte[] digest) {
        UUID actor=access.actor();
        requireWritable(project,actor);
        checkKey(key);
        return store.reservation(project,actor,Kind.context_chat,"input",session,key)
                .map(reserved->replay(project,reserved,digest));
    }

    /** System polling uses the current active owner for the existing project operation policy. */
    @Transactional(isolation = Isolation.READ_COMMITTED, timeout = 5)
    public boolean enqueueSystemIndex(UUID project,UUID owner,Indexing input) {
        if (!evaluator.allows(owner) || !handlers.containsKey(input.kind()) || !store.tryLockSystemIndexAdmission(project)
                || ProjectAccess.archived(access.owner(project,owner).project())
                || !store.authorizedForWork(project,owner) || store.indexPreviouslyQueued(project,input)) return false;
        if (evaluator.enabled() && evaluator.exhausted(store.aiAdmissions())) return false;
        String key="system-index-"+input.versionId();
        submit(project,owner,input,"input",input.versionId(),key,digest(key),null);
        return true;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public OperationView retry(UUID project, UUID original, String key) {
        UUID actor = access.actor();
        var membership=member(project,actor,true);
        checkKey(key);
        var job = visible(store.ai(project, original).orElseThrow(Operations::missing), actor);
        if (ProjectAccess.archived(membership.project())) throw CoreException.archived();
        if (!actor.equals(job.actor())) throw CoreException.forbidden();
        var digest = digest("POST " + OperationStore.path(project, original) + "/retries");
        var existing = store.reservation(project, actor, job.input().kind(), "retry", original, key);
        if (existing.isPresent()) return replay(project, existing.get(), digest);
        if (!"failed".equals(job.view().status()) || job.view().error() == null || !job.view().error().retryable())
            throw conflict("INVALID_STATE");
        var retry = submit(project, actor, job.input(), "retry", original, key, digest, original);
        // The project row lock serializes retry admission. Replaying a reservation still works.
        if (job.input().kind() == Kind.task_decomposition && "INVALID_PROVIDER_RESPONSE".equals(job.view().error().code()))
            store.consumeDecompositionRetry(original);
        return retry;
    }

    private OperationView submit(UUID project, UUID actor, Input input, String targetType, UUID target,
                                 String key, byte[] digest, UUID retryOf) {
        evaluator.requireActor(actor);
        var existing = store.reservation(project, actor, input.kind(), targetType, target, key);
        if (existing.isPresent()) return replay(project, existing.get(), digest);
        var handler = handlers.get(input.kind());
        if (handler == null) throw new CoreException(503, "SERVICE_UNAVAILABLE", "Operation handler is unavailable");
        handler.validate(project, actor, input);
        store.lockCapacity();
        if (evaluator.enabled()) evaluator.requireCapacity(store.aiAdmissions());
        if (store.alreadyActive(project, input)) throw conflict("INVALID_STATE");
        if (store.unfinished(project) >= projectLimit || store.unfinished(null) >= globalLimit)
            throw new CoreException(429, "RATE_LIMITED", "Operation queue is at capacity");
        var id = UUID.randomUUID();
        if (!store.reserve(project, actor, input.kind(), targetType, target, key, digest, id)) {
            var stored = store.reservation(project, actor, input.kind(), targetType, target, key).orElseThrow();
            return replay(project, stored, digest);
        }
        if (input.kind() == Kind.context_chat) assistantRate.admit(actor, project);
        store.enqueue(id, project, actor, input, retryOf, attempts);
        return accepted(store.ai(project, id).orElseThrow());
    }

    /** Called under the domain command's project lock before testing mutable preconditions. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Optional<OperationView> githubReplay(UUID project,Kind kind,UUID target,String key,byte[] digest) {
        UUID actor=access.actor();
        requireWritable(project,actor);
        checkKey(key);
        if (!kind.github() || target==null || digest==null || digest.length!=32) throw CoreException.invalid();
        return store.reservation(project,actor,kind,"input",target,key).map(existing -> {
            if (!MessageDigest.isEqual(existing.digest(),digest)) throw conflict("IDEMPOTENCY_CONFLICT");
            return githubAccepted(project,existing.operation());
        });
    }

    /** The caller reserves domain effects in this same transaction. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public OperationView submitGitHub(UUID project,Input input,UUID target,String key,byte[] digest) {
        var existing=githubReplay(project,input.kind(),target,key,digest);
        if (existing.isPresent()) return existing.get();
        UUID actor=access.actor();
        var handler=handlers.get(input.kind());
        if (handler==null) throw new CoreException(503,"SERVICE_UNAVAILABLE","GitHub operation handler is unavailable");
        handler.validate(project,actor,input);
        store.lockCapacity();
        if (store.activeGitHub(project,input)) throw conflict("PUBLICATION_IN_FLIGHT");
        if (store.unfinished(project)>=projectLimit || store.unfinished(null)>=globalLimit)
            throw new CoreException(429,"RATE_LIMITED","Operation queue is at capacity");
        UUID id=UUID.randomUUID();
        if (!store.reserve(project,actor,input.kind(),"input",target,key,digest,id))
            return githubReplay(project,input.kind(),target,key,digest).orElseThrow();
        store.enqueueGitHub(id,project,actor,input,attempts);
        return githubAccepted(project,id);
    }

    public boolean githubFence(Work work,boolean checkActor) {
        if (!work.input().kind().github() || !org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("GitHub fencing requires an active domain transaction");
        return (!checkActor || store.authorizedForWork(work.project(),work.actor()))
                && store.ownsGitHub(work.id(),work.attempt());
    }

    private OperationView githubAccepted(UUID project,UUID id) {
        var job=store.github(project,id).orElseThrow(Operations::missing);
        return OperationView.accepted(id,project,job.type(),job.createdAt(),null);
    }

    public boolean dispatchOne(UUID worker) {
        try (var slot = execution.tryAcquire()) {
            if (slot == null) return false;
            var deadline = new Deadline(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(deadlineMillis));
            Optional<Claim> next = Objects.requireNonNull(transactions.execute(tx ->
                    store.claim(handlers.keySet(), worker, lease)));
            if (next.isEmpty()) return false;
            var claim = next.get();
            if (!claim.exhausted()) {
                // Async work starts a separate trace. The durable operation ID links it to submission.
                var observation = Observation.createNotStarted("teamai.operation.dispatch", observations)
                        .highCardinalityKeyValue("operation.id", claim.job().toString()).start();
                try (var scope = observation.openScope()) {
                    dispatch(slot, claim, deadline);
                } finally {
                    observation.stop();
                }
            }
            if (claim.github() && !Thread.currentThread().isInterrupted()) publicationRecovery.releaseOne(claim.project());
            return true;
        }
    }

    private void dispatch(OperationExecution.Slot slot, Claim claim, Deadline deadline) {
        var job = transactions.execute(tx -> {
            var found = (claim.github()?store.githubJob(claim.project(),claim.job()):store.ai(claim.project(),claim.job())).orElseThrow();
            if (!store.owns(claim)) return null;
            if (!authorized(found)) {
                store.failure(claim, "OPERATION_ACCESS_REVOKED", false, store.budget(claim), 0, null);
                return null;
            }
            return found;
        });
        if (job == null) return;
        var handler = handlers.get(job.input().kind());
        long started = System.nanoTime();
        var usage = new Usage();
        var work = new Work(job.id(), job.project(), job.actor(), job.input(), claim.generation(), deadline, usage);
        try {
            var result = slot.execute(() -> handler.execute(work), deadline);
            var counts = usage.snapshot();
            var disposition = transactions.execute(tx -> {
                if (authorized(job)) return store.succeed(claim, result, counts.plus(result)) ? "completed" : null;
                return store.failure(claim, "OPERATION_ACCESS_REVOKED", false, store.budget(claim), 0, counts);
            });
            if (disposition != null) {
                boolean completed = disposition.equals("completed");
                telemetry.settled(job.id(), job.input().kind(), disposition, completed ? null : "OPERATION_ACCESS_REVOKED",
                        started, completed ? counts.plus(result) : counts);
            }
        } catch (TimeoutException e) {
            fail(claim, job, "OPERATION_TIMEOUT", true, usage.snapshot(), started);
        } catch (InterruptedException e) {
            // Shutdown/interruption does not have to reach the database. Lease recovery owns the
            // attempt if the supervisor did not reach settlement. Its late result is discarded.
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof ClassifiedFailure failure) {
                fail(claim, job, failure.code().name(), failure.code().retryable(), usage.snapshot(), started, failure.diagnostic());
                return;
            }
            boolean timeout = e.getCause() instanceof TimeoutException;
            boolean transientFailure = e.getCause() instanceof TransientFailure;
            String code = timeout ? "OPERATION_TIMEOUT" : transientFailure ? "PROVIDER_UNAVAILABLE" : "OPERATION_FAILED";
            fail(claim, job, code, timeout || transientFailure, usage.snapshot(), started);
        } catch (ClassifiedFailure failure) {
            // The local result writer may also exhaust the operation deadline.
            fail(claim,job,failure.code().name(),failure.code().retryable(),usage.snapshot(), started,failure.diagnostic());
        } catch (RuntimeException e) {
            // The result writer, job and outbox update already rolled back as one transaction.
            fail(claim, job, "OPERATION_FAILED", false, usage.snapshot(), started);
        }
    }

    private void fail(Claim claim, Job job, String code, boolean retryable, Usage.Counts usage, long started) {
        fail(claim, job, code, retryable, usage, started, null);
    }

    private void fail(Claim claim, Job job, String code, boolean retryable, Usage.Counts usage, long started,
                      Diagnostic diagnostic) {
        var correlation = UUID.randomUUID();
        var settlement = transactions.execute(tx -> {
            boolean allowed = authorized(job);
            String effectiveCode = allowed ? code : "OPERATION_ACCESS_REVOKED";
            boolean explicitRecovery = allowed && job.input().kind() == Kind.task_decomposition && job.view().retryOf() == null
                    && "INVALID_PROVIDER_RESPONSE".equals(code) && recoverableGeneration(diagnostic);
            String disposition = store.failure(claim, effectiveCode, allowed && retryable, explicitRecovery,
                    store.budget(claim), OperationStore.retryDelay(claim.generation()), usage, correlation);
            return disposition == null ? null : new Settlement(disposition, effectiveCode);
        });
        if (settlement != null) telemetry.settled(job.id(), job.input().kind(), settlement.outcome, settlement.code, started, usage,
                correlation, claim.generation(), code.equals(settlement.code) ? diagnostic : null);
    }

    private static boolean recoverableGeneration(Diagnostic diagnostic) {
        return switch (diagnostic) {
            case MISSING_STRUCTURED_OUTPUT, INVALID_JSON, SCHEMA_MISMATCH, DUPLICATE_TASK_ID, UNKNOWN_PARENT_ID,
                    INVALID_HIERARCHY, INVALID_DEPENDENCY, DEPENDENCY_CYCLE, MISSING_ACCEPTANCE_CRITERIA,
                    INVALID_SOURCE_REFERENCE, MISSING_SOURCE_REFERENCE, UNKNOWN_SOURCE_REFERENCE, MALFORMED_SOURCE_REFERENCE,
                    DUPLICATE_SOURCE_REFERENCE, OVERSIZED_SOURCE_REFERENCE -> true;
            case null, default -> false;
        };
    }

    private record Settlement(String outcome, String code) {}

    public boolean recoverExpired() {
        boolean recovered=Boolean.TRUE.equals(transactions.execute(tx -> store.recoverExpired()));
        return publicationRecovery.releaseOne(null) || recovered;
    }

    private boolean authorized(Job job) {
        return (job.input().kind().github() || evaluator.allows(job.actor()))
                && store.authorizedForWork(job.project(), job.actor())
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

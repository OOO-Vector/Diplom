package com.teamai.orchestrator.operations;

import com.teamai.orchestrator.ai.AiProviders.Diagnostic;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.core.application.ProjectAccess;
import com.teamai.orchestrator.core.domain.Project;
import com.teamai.orchestrator.github.GitHubPublicationRecovery;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.teamai.orchestrator.operations.OperationHandler.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OperationsPolicyTests {
    private static final String KEY = "unit-command-key-01";
    private final UUID actor = UUID.randomUUID();
    private final Project project = new Project(actor, "Project", null, Instant.EPOCH);
    private final UUID projectId = project.getId();
    private final UUID target = UUID.randomUUID();
    private final UUID original = UUID.randomUUID();
    private final Decomposition input = new Decomposition(target);
    private final byte[] digest = new byte[32];
    private final OperationStore store = mock(OperationStore.class);
    private final ProjectAccess access = mock(ProjectAccess.class);
    private final OperationHandler handler = mock(OperationHandler.class);
    private final OperationExecution execution = new OperationExecution(1);
    private final OperationTelemetry telemetry = mock(OperationTelemetry.class);
    private Operations operations;

    @BeforeEach void setup() {
        when(access.actor()).thenReturn(actor);
        when(access.member(projectId, actor, true)).thenReturn(new ProjectAccess.Scope(project, null));
        when(access.member(projectId, actor, false)).thenReturn(new ProjectAccess.Scope(project, null));
        when(handler.kind()).thenReturn(Kind.task_decomposition);
        when(handler.available()).thenReturn(true);
        var manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        operations = new Operations(store, access, List.of(handler), mock(GitHubPublicationRecovery.class),
                manager, execution, mock(AssistantRateLimit.class),
                telemetry, ObservationRegistry.NOOP, new EvaluatorAdmission(false, "", 10),
                2, 4, 3, 120, 90_000);
    }

    @AfterEach void close() {
        execution.close();
    }

    @Test void revokedAccessAfterExecutionDiscardsTheWriterAndPreservesUsage() throws Exception {
        var claim = claim();
        when(store.authorizedForWork(projectId, actor)).thenReturn(true, false);
        var writer = mock(ResultWriter.class);
        when(handler.execute(any())).thenAnswer(call -> {
            Work work = call.getArgument(0);
            work.usage().record(7, 0);
            return new Result(writer, null, null);
        });
        assertTrue(operations.dispatchOne(claim.owner()));
        verify(store).failure(claim, "OPERATION_ACCESS_REVOKED", false, 3, 0,
                new Usage.Counts(7, 0, null, null));
        verify(store, never()).succeed(any(), any(), any());
        verifyNoInteractions(writer);
    }

    @Test void transientProviderFailureRetainsTheAttemptBudget() throws Exception {
        var claim = claim();
        when(store.authorizedForWork(projectId, actor)).thenReturn(true);
        when(handler.execute(any())).thenThrow(new TransientFailure());
        assertTrue(operations.dispatchOne(claim.owner()));
        verify(store).failure(eq(claim), eq("PROVIDER_UNAVAILABLE"), eq(true), eq(false), eq(3), eq(1),
                eq(new Usage.Counts(null, null, null, null)), any(UUID.class));
    }

    @Test void invalidProviderResponseDoesNotConsumeAnotherAutomaticAttempt() throws Exception {
        var claim = claim();
        when(store.authorizedForWork(projectId, actor)).thenReturn(true);
        when(handler.execute(any())).thenThrow(new ClassifiedFailure(FailureCode.INVALID_PROVIDER_RESPONSE));
        assertTrue(operations.dispatchOne(claim.owner()));
        verify(store).failure(eq(claim), eq("INVALID_PROVIDER_RESPONSE"), eq(false), eq(false), eq(3), eq(1),
                eq(new Usage.Counts(null, null, null, null)), any(UUID.class));
    }

    @ParameterizedTest
    @CsvSource({"INVALID_SOURCE_REFERENCE,false,true", "UNKNOWN_SOURCE_REFERENCE,false,true", "INVALID_JSON,true,false",
            "INVALID_RESPONSE_ENVELOPE,false,false", "INVALID_MODEL_IDENTITY,false,false"})
    void generationFailurePersistsCorrelationAndOffersOnlyPermittedExplicitRecovery(
            Diagnostic diagnostic, boolean retry, boolean explicitRecovery) throws Exception {
        var claim = claim();
        if (retry) {
            var retryView = OperationView.accepted(original, projectId, input.kind().name(), Instant.EPOCH, UUID.randomUUID());
            when(store.ai(projectId, original)).thenReturn(Optional.of(job(actor, input, retryView)));
        }
        when(store.authorizedForWork(projectId, actor)).thenReturn(true);
        var counts = new Usage.Counts(320, 1540, "openai", "gpt-6-luna");
        when(handler.execute(any())).thenAnswer(call -> {
            Work work = call.getArgument(0);
            work.usage().record(counts.input(), counts.output());
            work.usage().identify(counts.provider(), counts.model());
            throw new ClassifiedFailure(FailureCode.INVALID_PROVIDER_RESPONSE, diagnostic);
        });
        when(store.failure(eq(claim), eq("INVALID_PROVIDER_RESPONSE"), eq(false), eq(explicitRecovery),
                eq(3), eq(1), eq(counts), any(UUID.class))).thenReturn("failed");

        assertTrue(operations.dispatchOne(claim.owner()));
        var correlation = org.mockito.ArgumentCaptor.forClass(UUID.class);
        verify(store).failure(eq(claim), eq("INVALID_PROVIDER_RESPONSE"), eq(false), eq(explicitRecovery),
                eq(3), eq(1), eq(counts), correlation.capture());
        verify(telemetry).settled(eq(original), eq(input.kind()), eq("failed"), eq("INVALID_PROVIDER_RESPONSE"),
                anyLong(), eq(counts), eq(correlation.getValue()), eq(claim.generation()), eq(diagnostic));
        verify(store, never()).succeed(any(), any(), any());
    }

    @Test void explicitRecoveryIsConsumedOnlyAfterAdmissionAndSameKeyReplaysIt() {
        var failed = new OperationView(original, projectId, input.kind().name(), "failed", "failed", 1,
                Instant.EPOCH, null, null, null, 320, 1540, "openai", "gpt-6-luna", null, null,
                new OperationView.Error("INVALID_PROVIDER_RESPONSE", "Operation failed", true, UUID.randomUUID()));
        when(store.ai(projectId, original)).thenReturn(Optional.of(job(actor, input, failed)));
        var submittedId = org.mockito.ArgumentCaptor.forClass(UUID.class);
        when(store.reserve(eq(projectId), eq(actor), eq(input.kind()), eq("retry"), eq(original), eq(KEY),
                any(byte[].class), submittedId.capture())).thenAnswer(call -> {
            UUID id = call.getArgument(7);
            when(store.ai(projectId, id)).thenReturn(Optional.of(new OperationStore.Job(id, projectId, actor, input,
                    OperationView.accepted(id, projectId, input.kind().name(), Instant.EPOCH, original))));
            return true;
        });
        var result = operations.retry(projectId, original, KEY);
        assertEquals(submittedId.getValue(), result.id());
        assertEquals(original, result.retryOf());
        var order = inOrder(store);
        order.verify(store).enqueue(result.id(), projectId, actor, input, original, 3);
        order.verify(store).consumeDecompositionRetry(original);
        var commandDigest = org.mockito.ArgumentCaptor.forClass(byte[].class);
        verify(store).reserve(eq(projectId), eq(actor), eq(input.kind()), eq("retry"), eq(original), eq(KEY),
                commandDigest.capture(), eq(result.id()));
        when(store.reservation(projectId, actor, input.kind(), "retry", original, KEY))
                .thenReturn(Optional.of(new OperationStore.Reservation(result.id(), commandDigest.getValue())));
        assertEquals(result.id(), operations.retry(projectId, original, KEY).id());
        verify(store).consumeDecompositionRetry(original);
    }

    @Test void claimedButReplacedLeaseDoesNotRunTheHandler() throws Exception {
        var claim = claim();
        when(store.owns(claim)).thenReturn(false);
        assertTrue(operations.dispatchOne(claim.owner()));
        verify(handler, never()).execute(any());
        verify(store, never()).succeed(any(), any(), any());
    }

    @Test void idempotentReplayReturnsPriorOperationWithoutValidatingOrReservingAgain() {
        when(store.reservation(projectId, actor, input.kind(), "input", target, KEY))
                .thenReturn(Optional.of(new OperationStore.Reservation(original, digest)));
        when(store.ai(projectId, original)).thenReturn(Optional.of(job(actor, input, accepted(input))));
        assertEquals(original, operations.submit(projectId, input, target, KEY, digest).id());
        var different = digest.clone();
        different[0] = 1;
        assertEquals("IDEMPOTENCY_CONFLICT", assertThrows(CoreException.class,
                () -> operations.submit(projectId, input, target, KEY, different)).code());
        verify(handler, never()).validate(any(), any(), any());
        verify(store, never()).reserve(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test void archivedProjectsFailBeforeOperationAdmission() {
        project.archive(Instant.EPOCH);
        assertEquals("PROJECT_ARCHIVED", assertThrows(CoreException.class,
                () -> operations.submit(projectId, input, target, KEY, digest)).code());
        verifyNoInteractions(store);
    }

    @Test void admissionChecksSharedCapacityAfterValidationAndBeforeReservation() {
        when(store.unfinished(null)).thenReturn(4L);
        assertEquals(429, assertThrows(CoreException.class,
                () -> operations.submit(projectId, input, target, KEY, digest)).status());
        var order = inOrder(handler, store);
        order.verify(handler).validate(projectId, actor, input);
        order.verify(store).lockCapacity();
        order.verify(store).unfinished(null);
        verify(store, never()).reserve(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test void activeOperationsFailBeforeTakingAnotherReservation() {
        when(store.alreadyActive(projectId, input)).thenReturn(true);
        assertEquals("INVALID_STATE", assertThrows(CoreException.class,
                () -> operations.submit(projectId, input, target, KEY, digest)).code());
        verify(store, never()).reserve(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test void retryRequiresOriginalActorAndATerminalRetryableFailure() {
        when(store.ai(projectId, original)).thenReturn(Optional.of(job(UUID.randomUUID(), input, accepted(input))));
        assertEquals(403, assertThrows(CoreException.class, () -> operations.retry(projectId, original, KEY)).status());
        when(store.ai(projectId, original)).thenReturn(Optional.of(job(actor, input, accepted(input))));
        assertEquals("INVALID_STATE", assertThrows(CoreException.class, () -> operations.retry(projectId, original, KEY)).code());
        verify(store, never()).reserve(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test void anotherMembersChatIsConcealedEvenToAProjectMemberWithTheOperationId() {
        var chat = new Chat(target);
        when(store.ai(projectId, original)).thenReturn(Optional.of(job(UUID.randomUUID(), chat, accepted(chat))));
        assertEquals(404, assertThrows(CoreException.class, () -> operations.get(projectId, original)).status());
        verify(store).chatOwner(projectId, actor, chat);
    }

    @Test void usagePreservesUnknownAndObservedZeroAndAddsOnlyReportedDirections() {
        var usage = new Usage();
        usage.record(null, 0);
        assertNull(usage.snapshot().input());
        assertEquals(0, usage.snapshot().output());
        usage.record(12, null);
        usage.record(5, 3);
        usage.identify("provider", "model");
        usage.identify("invalid\nprovider", "model");
        assertEquals(new Usage.Counts(17, 3, "provider", "model"), usage.snapshot());
    }

    private OperationView accepted(Input command) {
        return OperationView.accepted(original, projectId, command.kind().name(), Instant.EPOCH, null);
    }

    private OperationStore.Job job(UUID owner, Input command, OperationView view) {
        return new OperationStore.Job(original, projectId, owner, command, view);
    }

    private OperationStore.Claim claim() {
        var claim = new OperationStore.Claim(UUID.randomUUID(), original, projectId, UUID.randomUUID(), 1, false, false);
        when(store.claim(Set.of(input.kind()), claim.owner(), 120)).thenReturn(Optional.of(claim));
        when(store.ai(projectId, original)).thenReturn(Optional.of(job(actor, input, accepted(input))));
        when(store.owns(claim)).thenReturn(true);
        when(store.budget(claim)).thenReturn(3);
        return claim;
    }
}

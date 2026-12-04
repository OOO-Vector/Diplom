package com.teamai.orchestrator;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.core.application.ProjectAccess;
import com.teamai.orchestrator.core.domain.Project;
import com.teamai.orchestrator.planning.application.SpecificationExtractor;
import com.teamai.orchestrator.planning.application.SpecificationService;
import com.teamai.orchestrator.planning.persistence.SpecificationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SpecificationServicePolicyTests {
    private final UUID actor = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-01-02T03:04:05.123456789Z");
    private final Project project = new Project(actor, "Campus", null, now);
    private final UUID id = project.getId();
    private final ProjectAccess access = mock(ProjectAccess.class);
    private final SpecificationRepository repository = mock(SpecificationRepository.class);
    private final SpecificationExtractor extractor = mock(SpecificationExtractor.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final SpecificationService service = new SpecificationService(access, repository, extractor, transactions,
            Clock.fixed(now, ZoneOffset.UTC));
    private final byte[] data = "booking policy".getBytes(StandardCharsets.UTF_8);
    private final ByteArrayInputStream input = new ByteArrayInputStream(data);

    @BeforeEach void authorize() {
        when(access.actor()).thenReturn(actor);
        when(access.member(id, actor, false)).thenReturn(new ProjectAccess.Scope(project, null));
        when(access.member(id, actor, true)).thenReturn(new ProjectAccess.Scope(project, null));
        when(transactions.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
    }

    @Test void uploadSanitizesPathAndAllocatesVersionOnlyAfterLockedRecheck() {
        when(extractor.extract(input, data.length, "text/plain", "room_.txt")).thenReturn("booking policy");
        when(repository.lastVersion(id)).thenReturn(7L);
        var result = service.upload(id, "  Booking rules  ", "C:\\private\\room?.txt", "text/plain", data.length, input);

        assertThat(result.version()).isEqualTo(8);
        assertThat(result.title()).isEqualTo("Booking rules");
        assertThat(result.createdAt()).isEqualTo(Instant.parse("2026-01-02T03:04:05.123456Z"));
        var order = inOrder(access, extractor, repository);
        order.verify(access).member(id, actor, false);
        order.verify(extractor).extract(input, data.length, "text/plain", "room_.txt");
        order.verify(access).member(id, actor, true);
        order.verify(repository).lastVersion(id);
        order.verify(repository).insert(result, "booking policy");
    }

    @Test void archivedWhileExtractingIsRejectedAfterLockedRecheck() {
        when(extractor.extract(any(), anyLong(), anyString(), anyString())).thenAnswer(call -> {
            project.archive(now);
            return "booking";
        });
        assertCode("PROJECT_ARCHIVED", () -> service.upload(id, "Booking", "rooms.txt", "text/plain", data.length, input));
        verifyNoInteractions(repository);
    }

    @Test void invalidLabelAndVersionExhaustionLeaveNoPartialWrite() {
        assertCode("VALIDATION_ERROR", () -> service.upload(id, "\u00A0", "rooms.txt", "text/plain", data.length, input));
        verifyNoInteractions(repository, extractor);

        when(repository.lastVersion(id)).thenReturn((long) Integer.MAX_VALUE);
        assertCode("SPECIFICATION_VERSION_LIMIT", () -> service.upload(id, "Booking", "rooms.txt", "text/plain", data.length, input));
        verify(repository, never()).insert(any(), anyString());
    }

    private static void assertCode(String code, org.assertj.core.api.ThrowableAssert.ThrowingCallable operation) {
        assertThatThrownBy(operation).isInstanceOfSatisfying(CoreException.class, failure -> assertThat(failure.code()).isEqualTo(code));
    }
}

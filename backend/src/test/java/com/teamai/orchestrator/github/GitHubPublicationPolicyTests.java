package com.teamai.orchestrator.github;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.operations.OperationHandler.Kind;
import com.teamai.orchestrator.operations.OperationView;
import com.teamai.orchestrator.operations.Operations;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GitHubPublicationPolicyTests {
    private static final String KEY = "publication-test-key";
    private final UUID project = UUID.randomUUID(), backlog = UUID.randomUUID();
    private final UUID one = UUID.randomUUID(), two = UUID.randomUUID();
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final GitHubScope scope = mock(GitHubScope.class);
    private final Operations operations = mock(Operations.class);
    private final GitHubPublications publications = new GitHubPublications(db, scope, mock(GitHubConnections.class),
            operations, JsonMapper.builder().build());

    @Test void idempotentPublicationCanonicalizesTaskOrderBeforeReadingMutableState() {
        var existing = mock(OperationView.class);
        when(operations.githubReplay(eq(project), eq(Kind.github_publication), eq(backlog), eq(KEY), any(byte[].class)))
                .thenReturn(Optional.of(existing));
        assertSame(existing, publications.publish(project, backlog, List.of(one, two), "\"4\"", KEY));
        assertSame(existing, publications.publish(project, backlog, List.of(two, one), "\"4\"", KEY));
        assertSame(existing, publications.publish(project, backlog, List.of(two, one), "\"5\"", KEY));
        var payloads = ArgumentCaptor.forClass(byte[].class);
        verify(operations, times(3)).githubReplay(eq(project), eq(Kind.github_publication), eq(backlog), eq(KEY), payloads.capture());
        assertArrayEquals(payloads.getAllValues().get(0), payloads.getAllValues().get(1));
        assertFalse(java.util.Arrays.equals(payloads.getAllValues().get(1), payloads.getAllValues().get(2)));
        verifyNoInteractions(db);
    }

    @Test void duplicateSelectionsNeverReachTheReservationOrRemotePath() {
        assertEquals(400, assertThrows(CoreException.class,
                () -> publications.publish(project, backlog, List.of(one, one), "\"4\"", KEY)).status());
        verifyNoInteractions(db, operations);
    }
}

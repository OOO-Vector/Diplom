package com.teamai.orchestrator.github;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.core.application.ProjectAccess;
import com.teamai.orchestrator.core.domain.Project;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GitHubScopeTests {
    private final ProjectAccess access = mock(ProjectAccess.class);
    private final GitHubScope scope = new GitHubScope(access);
    private final UUID project = UUID.randomUUID();
    private final UUID actor = UUID.randomUUID();

    @Test void archivedProjectsAllowReadsButRejectWritesEvenByAnOwner() {
        var archived = mock(Project.class);
        when(archived.getStatus()).thenReturn("archived");
        var membership = new ProjectAccess.Scope(archived, null);
        when(access.member(project, actor, false)).thenReturn(membership);
        when(access.owner(project, actor)).thenReturn(membership);
        assertDoesNotThrow(() -> scope.check(project, actor, false, false));
        assertEquals("PROJECT_ARCHIVED", assertThrows(CoreException.class,
                () -> scope.check(project, actor, true, true)).code());
    }

    @Test void concealedResourcesAndRoleDenialKeepDistinctPublicSemantics() {
        when(access.member(project, actor, true)).thenThrow(CoreException.missing());
        when(access.owner(project, actor)).thenThrow(CoreException.forbidden());
        assertEquals("NOT_FOUND", assertThrows(CoreException.class, () -> scope.check(project, actor, true, false)).code());
        assertEquals(403, assertThrows(CoreException.class, () -> scope.check(project, actor, true, true)).status());
    }

    @Test void requiresExactRevisionBeforeMutatingAndRejectsAnUnsafeKey() {
        assertEquals(428, assertThrows(CoreException.class, () -> GitHubScope.revision(null)).status());
        assertEquals(42, GitHubScope.revision("\"42\""));
        assertDoesNotThrow(() -> GitHubScope.expect(42, 42));
        assertEquals(412, assertThrows(CoreException.class, () -> GitHubScope.expect(42, 41)).status());
        assertDoesNotThrow(() -> GitHubScope.key("publication-retry-1"));
        assertThrows(CoreException.class, () -> GitHubScope.key("contains a space"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"42", "W/\"42\"", "\"01\"", "\"2147483648\""})
    void rejectsMalformedOrOverflowingRevision(String supplied) {
        assertEquals(400, assertThrows(CoreException.class, () -> GitHubScope.revision(supplied)).status());
    }
}

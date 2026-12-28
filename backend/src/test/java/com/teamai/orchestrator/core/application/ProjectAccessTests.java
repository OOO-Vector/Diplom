package com.teamai.orchestrator.core.application;

import com.teamai.orchestrator.core.domain.Project;
import com.teamai.orchestrator.core.domain.ProjectMember;
import com.teamai.orchestrator.core.persistence.ProjectMemberRepository;
import com.teamai.orchestrator.core.persistence.ProjectRepository;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProjectAccessTests {
    private final ProjectRepository projects = mock(ProjectRepository.class);
    private final ProjectMemberRepository memberships = mock(ProjectMemberRepository.class);
    private final UserService users = mock(UserService.class);
    private final ProjectAccess access = new ProjectAccess(projects, memberships, users);
    private final UUID actor = UUID.randomUUID();
    private final Project project = new Project(actor, "Project", null, Instant.EPOCH);

    @Test void ownerWritesLockTheProjectBeforeReadingRoleAndRejectMembers() {
        var id = new ProjectMember.Id(project.getId(), actor);
        when(projects.lock(project.getId())).thenReturn(Optional.of(project));
        when(memberships.findById(id)).thenReturn(Optional.of(new ProjectMember(project.getId(), actor, "member", Instant.EPOCH)));
        assertEquals(403, assertThrows(CoreException.class, () -> access.owner(project.getId(), actor)).status());
        var order = inOrder(projects, memberships);
        order.verify(projects).lock(project.getId());
        order.verify(memberships).findById(id);
    }

    @Test void missingMembershipAndMissingProjectHaveTheSamePublicFailure() {
        when(projects.findById(project.getId())).thenReturn(Optional.of(project));
        var foreign = assertThrows(CoreException.class, () -> access.member(project.getId(), actor, false));
        var absent = assertThrows(CoreException.class, () -> access.member(UUID.randomUUID(), actor, false));
        assertEquals(404, foreign.status());
        assertEquals(foreign.code(), absent.code());
        assertEquals(foreign.getMessage(), absent.getMessage());
    }

    @Test void requiresBearerPrincipalAndRevalidatesTheAccountBeforeReturningActor() {
        var original = SecurityContextHolder.getContext();
        try {
            SecurityContextHolder.setContext(SecurityContextHolder.createEmptyContext());
            assertThrows(BadCredentialsException.class, access::actor);
            verifyNoInteractions(users);
            var principal = Jwt.withTokenValue("fixture").header("alg", "RS256").subject(actor.toString()).build();
            SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(principal, List.of()));
            when(users.current(actor.toString())).thenThrow(CoreException.missing());
            assertThrows(CoreException.class, access::actor);
            verify(users).current(actor.toString());
        } finally {
            SecurityContextHolder.setContext(original);
        }
    }
}

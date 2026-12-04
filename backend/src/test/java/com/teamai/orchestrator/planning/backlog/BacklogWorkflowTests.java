package com.teamai.orchestrator.planning.backlog;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.core.application.ProjectAccess;
import com.teamai.orchestrator.core.domain.Project;
import com.teamai.orchestrator.operations.Operations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BacklogWorkflowTests {
    private final UUID actor = UUID.randomUUID(), id = UUID.randomUUID(), specification = UUID.randomUUID();
    private final UUID origin = UUID.randomUUID(), taskId = UUID.randomUUID(), prerequisite = UUID.randomUUID();
    private final Project project = new Project(actor, "Project", null, Instant.EPOCH);
    private final ProjectAccess access = mock(ProjectAccess.class);
    private final BacklogStore store = mock(BacklogStore.class);
    private final Backlogs backlogs = new Backlogs(access, store, mock(Operations.class), JsonMapper.builder().build());
    private final BacklogStore.Summary approved = summary("approved");

    @BeforeEach void setup() {
        when(access.actor()).thenReturn(actor);
        when(access.member(project.getId(), actor, true)).thenReturn(new ProjectAccess.Scope(project, null));
        when(access.member(project.getId(), actor, false)).thenReturn(new ProjectAccess.Scope(project, null));
        when(store.get(project.getId(), id, true)).thenReturn(approved);
    }

    @Test void cannotStartWhilePrerequisiteIsUnfinished() {
        when(store.graph(id)).thenReturn(graph("in_review"));
        assertEquals("TASK_BLOCKED", assertThrows(CoreException.class,
                () -> backlogs.transition(project.getId(), id, taskId, "\"4\"", "in_progress")).code());
        verify(store, never()).workflowRevision(any());
    }

    @Test void donePrerequisiteAllowsStartAndRecordsTheTransitionAgainstTheNewRevision() {
        var graph = graph("done");
        when(store.graph(id)).thenReturn(graph);
        var updated = new BacklogStore.Summary(id, specification, 1, 5, 2, 2,
                null, null, Instant.EPOCH, origin, "approved", "none");
        when(store.get(project.getId(), id, false)).thenReturn(updated);
        assertEquals(5, backlogs.transition(project.getId(), id, taskId, "\"4\"", "in_progress").revision());
        var order = inOrder(store);
        order.verify(store).workflowRevision(approved);
        order.verify(store).get(project.getId(), id, false);
        order.verify(store).transition(project.getId(), updated, actor, graph.task(taskId), "in_progress");
    }

    @Test void aReadyTaskCannotSkipReviewAndBecomeDone() {
        when(store.graph(id)).thenReturn(graph("done"));
        assertEquals("INVALID_TASK_TRANSITION", assertThrows(CoreException.class,
                () -> backlogs.transition(project.getId(), id, taskId, "\"4\"", "done")).code());
        verify(store, never()).workflowRevision(any());
    }

    @Test void anEmptyGraphDoesNotPassReviewValidation() {
        when(store.get(project.getId(), id, false)).thenReturn(summary("draft"));
        when(store.graph(id)).thenReturn(new BacklogGraph(List.of(), List.of()));
        assertEquals("INVALID_BACKLOG", assertThrows(CoreException.class,
                () -> backlogs.validate(project.getId(), id, "\"4\"")).code());
    }

    private BacklogStore.Summary summary(String status) {
        return new BacklogStore.Summary(id, specification, 1, 4, 2, status.equals("approved") ? 2 : null,
                null, null, Instant.EPOCH, origin, status, "none");
    }

    private BacklogGraph graph(String prerequisiteStatus) {
        var structure = new BacklogGraph.Structure("task", "Task", "Description", "Criteria", null, 2, 0, List.of());
        return new BacklogGraph(List.of(new BacklogGraph.Task(taskId, structure, "ready"),
                new BacklogGraph.Task(prerequisite, structure, prerequisiteStatus)),
                List.of(new BacklogGraph.Edge(prerequisite, taskId)));
    }
}

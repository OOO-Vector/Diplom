package com.teamai.orchestrator.planning.backlog;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.core.application.ProjectAccess;
import com.teamai.orchestrator.core.domain.Project;
import com.teamai.orchestrator.operations.Operations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.teamai.orchestrator.planning.backlog.BacklogGraph.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class BacklogMutationTests {
    private static final String MATCH = "\"4\"", KEY = "mutation-fixture-key";
    private final UUID actor = UUID.randomUUID(), id = UUID.randomUUID(), spec = UUID.randomUUID(), origin = UUID.randomUUID();
    private final Project project = new Project(actor, "Campus", null, Instant.EPOCH);
    private final UUID scope = project.getId();
    private final ProjectAccess access = mock(ProjectAccess.class);
    private final BacklogStore store = mock(BacklogStore.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final Backlogs backlogs = new Backlogs(access, store, mock(Operations.class), json);
    private final Task epic = task("epic", null, "Campus", "ready");
    private final Task story = task("story", epic.id(), "Reserve room", "ready");
    private final Task leaf = task("task", story.id(), "Check availability", "ready");
    private final BacklogGraph graph = new BacklogGraph(List.of(epic, story, leaf), List.of());

    @BeforeEach void setup() {
        when(access.actor()).thenReturn(actor);
        when(access.member(scope, actor, true)).thenReturn(new ProjectAccess.Scope(project, null));
        when(access.owner(scope, actor)).thenReturn(new ProjectAccess.Scope(project, null));
        when(store.get(scope, id, true)).thenReturn(summary(4, "approved", "none"));
        when(store.get(scope, id, false)).thenReturn(summary(5, "draft", "none"));
        when(store.graph(id)).thenReturn(graph);
    }

    @Test void structuralEditInvalidatesApprovalAndReturnsReadyTasksToDraft() {
        var changed = new Structure("task", "Check equipment availability", "Description", "Criteria", story.id(), 2, 0, List.of());
        var result = backlogs.replaceTask(scope, id, leaf.id(), MATCH, changed);
        var order = inOrder(store);
        order.verify(store).structuralRevision(summary(4, "approved", "none"));
        order.verify(store).recordReview(scope, summary(5, "draft", "none"), actor, "invalidated", null, null);
        order.verify(store).transition(scope, summary(5, "draft", "none"), actor, leaf, "draft");
        order.verify(store).replaceTask(id, new Task(leaf.id(), changed, "ready"));
        assertThat(result.revision()).isEqualTo(5);
    }

    @Test void identicalEditAndEquivalentDependencySetDoNotAdvanceRevision() {
        var reverseGraph = new BacklogGraph(List.of(epic, story, leaf), List.of(new Edge(epic.id(), story.id())));
        when(store.graph(id)).thenReturn(reverseGraph);
        when(store.get(scope, id, false)).thenReturn(summary(4, "approved", "none"));
        assertThat(backlogs.replaceTask(scope, id, leaf.id(), MATCH, leaf.structure()).revision()).isEqualTo(4);
        assertThat(backlogs.replaceEdges(scope, id, MATCH, reverseGraph.dependencies()).revision()).isEqualTo(4);
        verify(store, never()).structuralRevision(any());
        verify(store, never()).replaceTask(any(), any());
        verify(store, never()).replaceEdges(any(), any());
    }

    @Test void deletingParentFailsWithoutChangingGraph() {
        assertCode("TASK_HAS_CHILDREN", () -> backlogs.deleteTask(scope, id, story.id(), MATCH));
        verify(store, never()).deleteTask(any(), any());
        verify(store, never()).structuralRevision(any());
    }

    @ParameterizedTest
    @CsvSource({"approved,frozen", "published,published"})
    void publicationProtectionAppliesBeforeGraphIsRead(String status, String publication) {
        when(store.get(scope, id, true)).thenReturn(summary(4, status, publication));
        assertCode("BACKLOG_FROZEN", () -> backlogs.deleteTask(scope, id, leaf.id(), MATCH));
        verify(store, never()).graph(any());
        verify(store, never()).deleteTask(any(), any());
    }

    @Test void staleRevisionDoesNotReachGraphAndMissingRevisionReturns428() {
        assertCode("STALE_REVISION", () -> backlogs.deleteTask(scope, id, leaf.id(), "\"3\""));
        assertCode("REVISION_REQUIRED", () -> backlogs.deleteTask(scope, id, leaf.id(), null));
        verify(store, never()).graph(any());
    }

    @Test void ownerApprovalRecordsCorrectionsAndPromotesOnlyDraftTasks() {
        var draftLeaf = new Task(leaf.id(), leaf.structure(), "draft");
        when(store.get(scope, id, true)).thenReturn(summary(4, "draft", "none"));
        when(store.get(scope, id, false)).thenReturn(summary(5, "approved", "none"));
        when(store.graph(id)).thenReturn(new BacklogGraph(List.of(epic, story, draftLeaf), List.of()));
        when(store.baseline(scope, id)).thenReturn(Optional.of(new BacklogGraph(List.of(epic, story), List.of())));
        var result = backlogs.review(scope, id, MATCH, KEY, new Backlogs.ReviewInput("approve", "Reviewed dependencies"));

        assertThat(result.revision()).isEqualTo(5);
        verify(access).owner(scope, actor);
        verify(store).recordReview(scope, summary(5, "approved", "none"), actor, "modified", "Reviewed dependencies", 1);
        verify(store).transition(scope, summary(5, "approved", "none"), actor, draftLeaf, "ready");
        verify(store, never()).transition(eq(scope), any(), eq(actor), eq(epic), anyString());
    }

    @Test void memberCannotReviewAndAlreadyApprovedRevisionIsNotApprovedTwice() {
        var input = new Backlogs.ReviewInput("approve", "Reviewed dependencies");
        when(access.owner(scope, actor)).thenThrow(CoreException.forbidden());
        assertCode("FORBIDDEN", () -> backlogs.review(scope, id, MATCH, KEY, input));
        verifyNoInteractions(store);
        doReturn(new ProjectAccess.Scope(project, null)).when(access).owner(scope, actor);
        assertThat(backlogs.review(scope, id, MATCH, KEY, input).status()).isEqualTo(200);
        verify(store, never()).reviewRevision(any(), any(), anyBoolean());
    }

    @Test void creationReplayKeepsOriginalLocationAndRejectsChangedContent() {
        var added = leaf.structure();
        var digest = org.mockito.ArgumentCaptor.forClass(byte[].class);
        var first = backlogs.createTask(scope, id, MATCH, KEY, added);
        verify(store).remember(eq(scope), eq(actor), eq(id), eq("create_backlog_task"), eq(KEY),
                digest.capture(), any(JsonNode.class), eq(201), eq(first.location()));
        when(store.replay(scope, actor, id, "create_backlog_task", KEY)).thenReturn(Optional.of(
                new BacklogStore.Replay(digest.getValue(), (JsonNode) first.body(), 201, first.location())));
        when(store.get(scope, id, true)).thenReturn(summary(5, "draft", "none"));

        var replay = backlogs.createTask(scope, id, MATCH, KEY, added);
        assertThat(replay.location()).isEqualTo(first.location());
        assertThat(replay.revision()).isEqualTo(first.revision());
        assertCode("IDEMPOTENCY_CONFLICT", () -> backlogs.createTask(scope, id, MATCH, KEY, story.structure()));
        verify(store).insertTask(eq(id), argThat(task -> task.structure().equals(added)));
    }

    private BacklogStore.Summary summary(int revision, String status, String publication) {
        return new BacklogStore.Summary(id, spec, 1, revision, 2, "approved".equals(status) ? 2 : null,
                null, null, Instant.EPOCH, origin, status, publication);
    }

    private static Task task(String type, UUID parent, String title, String state) {
        return new Task(UUID.randomUUID(), new Structure(type, title, "Description", "Acceptance criteria", parent, 2, 0, List.of()), state);
    }

    private static void assertCode(String code, org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(CoreException.class, failure -> assertThat(failure.code()).isEqualTo(code));
    }
}

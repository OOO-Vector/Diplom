package com.teamai.orchestrator.planning.backlog;

import com.teamai.orchestrator.core.api.PageResponse;
import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.core.application.ProjectAccess;
import com.teamai.orchestrator.core.application.ProjectService;
import com.teamai.orchestrator.operations.OperationHandler;
import com.teamai.orchestrator.operations.OperationView;
import com.teamai.orchestrator.operations.Operations;
import com.teamai.orchestrator.planning.backlog.BacklogGraph.Edge;
import com.teamai.orchestrator.planning.backlog.BacklogGraph.Structure;
import com.teamai.orchestrator.planning.backlog.BacklogGraph.Task;
import com.teamai.orchestrator.planning.backlog.BacklogStore.Summary;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
class Backlogs {
    private final ProjectAccess access;
    private final BacklogStore store;
    private final Operations operations;
    private final ObjectMapper json;

    Backlogs(ProjectAccess access, BacklogStore store, Operations operations, ObjectMapper json) {
        this.access = access;
        this.store = store;
        this.operations = operations;
        this.json = json;
    }

    record Response(Object body, Integer revision, int status, String location) {}
    record ReviewInput(String outcome, String reason) {}
    private record Locked(UUID project, UUID actor, Summary current) {}
    private record Command(String action, String key, int revision, byte[] digest) {}

    public OperationView start(UUID project, UUID spec, String key) {
        UUID actor = access.actor();
        scope(project,actor,true,false);
        store.requireSpecification(project,spec);
        return operations.submit(project,new OperationHandler.Decomposition(spec),spec,key,
                digest(("POST /api/v1/projects/"+project+"/specifications/"+spec+"/decompositions").getBytes(StandardCharsets.UTF_8)));
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = true)
    public PageResponse<Summary> list(UUID project, UUID spec, int page, int size) {
        scope(project,access.actor(),false,false);
        var paging = ProjectService.page(page,size);
        long total = store.count(project,spec);
        var rows = paging.getOffset() < total ? store.list(project,spec,size,paging.getOffset()) : List.<Summary>of();
        return PageResponse.of(rows,page,size,total);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = true)
    public Response get(UUID project, UUID id, UUID task) {
        scope(project,access.actor(),false,false);
        var current = store.get(project,id,false);
        return task == null ? detail(project,current,200,null) :
                new Response(store.graph(id).task(task).view(),current.revision(),200,null);
    }

    public Response createTask(UUID project, UUID id, String match, String key, Structure structure) {
        var locked = lock(project,id,false);
        var command = command("create_backlog_task",key,match,structure);
        var replay = replay(locked,command);
        if (replay != null) return replay;
        checkRevision(locked, command.revision());
        editable(locked.current);
        var graph = store.graph(id);
        var task = new Task(UUID.randomUUID(),structure,"draft");
        var tasks = new ArrayList<>(graph.tasks());
        tasks.add(task);
        new BacklogGraph(tasks,graph.dependencies()).validate();
        reviseStructure(locked,graph);
        store.insertTask(id,task);
        var result = detail(project,store.get(project,id,false),201,
                "/api/v1/projects/"+project+"/backlogs/"+id+"/tasks/"+task.id());
        remember(locked,command,result);
        return result;
    }

    public Response replaceTask(UUID project, UUID id, UUID task, String match, Structure structure) {
        var locked = lock(project,id,false);
        checkRevision(locked,revision(match));
        editable(locked.current);
        var graph = store.graph(id);
        var old = graph.task(task);
        if (!old.structure().equals(structure)) {
            var replacement = new Task(task,structure,old.status());
            new BacklogGraph(graph.tasks().stream().map(t -> t.id().equals(task) ? replacement : t).toList(),
                    graph.dependencies()).validate();
            reviseStructure(locked,graph);
            store.replaceTask(id,replacement);
        }
        return detail(project,store.get(project,id,false),200,null);
    }

    public Response deleteTask(UUID project, UUID id, UUID task, String match) {
        var locked = lock(project,id,false);
        checkRevision(locked,revision(match));
        editable(locked.current);
        var graph = store.graph(id);
        graph.task(task);
        if (graph.tasks().stream().anyMatch(t -> task.equals(t.structure().parentTaskId())))
            throw conflict("TASK_HAS_CHILDREN");
        var edges = graph.dependencies().stream()
                .filter(e -> !e.blockingTaskId().equals(task) && !e.blockedTaskId().equals(task)).toList();
        new BacklogGraph(graph.tasks().stream().filter(t -> !t.id().equals(task)).toList(),edges).validate();
        reviseStructure(locked,graph);
        store.deleteTask(id,task);
        return detail(project,store.get(project,id,false),200,null);
    }

    public Response replaceEdges(UUID project, UUID id, String match, List<Edge> edges) {
        var locked = lock(project,id,false);
        checkRevision(locked,revision(match));
        editable(locked.current);
        var graph = store.graph(id);
        new BacklogGraph(graph.tasks(),edges).validate();
        if (!new HashSet<>(graph.dependencies()).equals(new HashSet<>(edges))) {
            reviseStructure(locked,graph);
            store.replaceEdges(id,edges);
        }
        return detail(project,store.get(project,id,false),200,null);
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = true)
    public Map<String,Object> validate(UUID project, UUID id, String match) {
        UUID actor = access.actor();
        // Validation is a read of a consistent snapshot but the contract rejects archived projects.
        var scope = scope(project,actor,false,false);
        if (ProjectAccess.archived(scope.project())) throw CoreException.archived();
        var current = store.get(project,id,false);
        int expected = revision(match);
        if (current.revision() != expected) throw stale();
        validateReviewable(store.graph(id));
        return Map.of("revision",expected,"valid",true);
    }

    public Response review(UUID project, UUID id, String match, String key, ReviewInput input) {
        var locked = lock(project,id,true);
        var command = command("review_backlog",key,match,input);
        var replay = replay(locked,command);
        if (replay != null) return replay;
        checkRevision(locked,command.revision());
        var current = locked.current;
        boolean approve = input.outcome.equals("approve");
        boolean repeatedApproval = approve && current.approvedStructureRevision() != null
                && current.approvedStructureRevision() == current.structureRevision();
        if (!repeatedApproval) {
            editable(current);
            var graph = store.graph(id);
            if (approve) validateReviewable(graph);
            var baseline = store.baseline(project,id);
            Integer corrections = baseline.map(graph::correctionsAgainst).orElse(null);
            if (approve && corrections == null) throw BacklogGraph.invalid("INVALID_BACKLOG","tasks");
            store.reviewRevision(current,locked.actor,approve);
            var reviewed = store.get(project,id,false);
            String outcome = approve ? (corrections == 0 ? "accepted" : "modified") : "rejected";
            store.recordReview(project,reviewed,locked.actor,outcome,input.reason,corrections);
            if (approve) graph.tasks().stream().filter(t -> t.status().equals("draft"))
                    .forEach(t -> store.transition(project,reviewed,locked.actor,t,"ready"));
        }
        var result = detail(project,store.get(project,id,false),200,null);
        remember(locked,command,result);
        return result;
    }

    public Response transition(UUID project, UUID id, UUID taskId, String match, String target) {
        var locked = lock(project,id,false);
        checkRevision(locked,revision(match));
        var current = locked.current;
        var graph = store.graph(id);
        var task = graph.task(taskId);
        if (current.originOperationId() == null || !Set.of("approved","published").contains(current.status())
                || !allowedTransition(task.status(),target)) throw conflict("INVALID_TASK_TRANSITION");
        if (target.equals("in_progress") && graph.dependencies().stream()
                .anyMatch(e -> e.blockedTaskId().equals(taskId) && !graph.task(e.blockingTaskId()).status().equals("done")))
            throw conflict("TASK_BLOCKED");
        store.workflowRevision(current);
        var updated = store.get(project,id,false);
        store.transition(project,updated,locked.actor,task,target);
        return detail(project,updated,200,null);
    }

    private static boolean allowedTransition(String from, String to) {
        return switch (from) {
            case "ready" -> Set.of("in_progress","cancelled").contains(to);
            case "in_progress" -> Set.of("in_review","cancelled").contains(to);
            case "in_review" -> Set.of("in_progress","done","cancelled").contains(to);
            default -> false;
        };
    }

    private static void validateReviewable(BacklogGraph graph) {
        if (graph.tasks().isEmpty()) throw BacklogGraph.invalid("INVALID_BACKLOG","tasks");
        try {
            graph.validate();
        } catch (BacklogGraph.Invalid e) {
            throw BacklogGraph.invalid("INVALID_BACKLOG",e.field());
        }
    }

    private Locked lock(UUID project, UUID id, boolean owner) {
        UUID actor = access.actor();
        scope(project,actor,true,owner);
        return new Locked(project,actor,store.get(project,id,true));
    }

    private ProjectAccess.Scope scope(UUID project, UUID actor, boolean lock, boolean owner) {
        ProjectAccess.Scope scope;
        try {
            scope = owner ? access.owner(project,actor) : access.member(project,actor,lock);
        } catch (CoreException e) {
            if (e.status() == 404) throw BacklogGraph.missing();
            throw e;
        }
        if (lock && ProjectAccess.archived(scope.project())) throw CoreException.archived();
        return scope;
    }

    private static void editable(Summary current) {
        if (current.originOperationId() == null || !Set.of("approved","draft").contains(current.status())
                || !current.publicationState().equals("none")) throw conflict("BACKLOG_FROZEN");
    }

    private void reviseStructure(Locked locked, BacklogGraph graph) {
        store.structuralRevision(locked.current);
        var updated = store.get(locked.project,locked.current.id(),false);
        if (locked.current.approvedStructureRevision() != null) {
            store.recordReview(locked.project,updated,locked.actor,"invalidated",null,null);
            graph.tasks().stream().filter(t -> t.status().equals("ready"))
                    .forEach(t -> store.transition(locked.project,updated,locked.actor,t,"draft"));
        }
    }

    private Response detail(UUID project, Summary current, int status, String location) {
        var graph = store.graph(current.id());
        ObjectNode body = json.valueToTree(current);
        body.set("tasks",json.valueToTree(graph.tasks().stream().map(Task::view).toList()));
        body.set("dependencies",json.valueToTree(graph.dependencies()));
        body.set("effectiveFinalReview",json.valueToTree(store.effectiveReview(project,current.id())));
        return new Response(body,current.revision(),status,location);
    }

    private Command command(String action, String key, String match, Object normalized) {
        if (key == null || !key.matches("[A-Za-z0-9._~-]{16,128}")) throw CoreException.invalid();
        int expected = revision(match);
        return new Command(action,key,expected,digest(json.writeValueAsBytes(List.of(action,expected,normalized))));
    }

    private Response replay(Locked locked, Command command) {
        return store.replay(locked.project,locked.actor,locked.current.id(),command.action,command.key)
                .map(found -> {
                    if (!MessageDigest.isEqual(found.digest(),command.digest)) throw conflict("IDEMPOTENCY_CONFLICT");
                    return new Response(found.body(),found.body().get("revision").asInt(),found.httpStatus(),found.location());
                }).orElse(null);
    }

    private void remember(Locked locked, Command command, Response result) {
        store.remember(locked.project,locked.actor,locked.current.id(),command.action,command.key,command.digest,
                (JsonNode)result.body,result.status,result.location);
    }

    private static byte[] digest(byte[] normalized) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(normalized);
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static void checkRevision(Locked locked, int revision) {
        if (locked.current.revision() != revision) throw stale();
    }

    private static int revision(String match) {
        if (match == null) throw new CoreException(428,"REVISION_REQUIRED","Backlog revision required");
        if (!match.matches("\"[1-9][0-9]{0,9}\"")) throw CoreException.invalid();
        try {
            return Integer.parseInt(match.substring(1,match.length()-1));
        } catch (NumberFormatException e) { throw CoreException.invalid(); }
    }

    static CoreException stale() { return new CoreException(412,"STALE_REVISION","Backlog revision changed"); }
    static CoreException conflict(String code) { return new CoreException(409,code,"Backlog state conflict"); }
}

package com.teamai.orchestrator.planning.backlog;

import com.teamai.orchestrator.ai.AiProviders;
import com.teamai.orchestrator.core.application.CoreException;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static com.teamai.orchestrator.ai.AiProviders.Diagnostic.*;

record BacklogGraph(List<Task> tasks, List<Edge> dependencies) {
    record Structure(String type, String title, String description, String acceptanceCriteria, UUID parentTaskId,
                     int priority, int sortOrder, List<String> requirementReferences) {}

    record Task(UUID id, Structure structure, String status) {
        View view() {
            return new View(id, structure.type(), structure.title(), structure.description(), structure.acceptanceCriteria(),
                    structure.parentTaskId(), structure.priority(), structure.sortOrder(), structure.requirementReferences(), status);
        }
    }

    record View(UUID id, String type, String title, String description, String acceptanceCriteria, UUID parentTaskId,
                int priority, int sortOrder, List<String> requirementReferences, String status) {}
    record Edge(UUID blockingTaskId, UUID blockedTaskId) {}

    static BacklogGraph generated(AiProviders.Decomposition payload) {
        if (payload == null || payload.tasks() == null || payload.dependencies() == null ||
                payload.tasks().isEmpty() || payload.tasks().size() > 300 || payload.dependencies().size() > 1000)
            throw invalid("INVALID_TASK", "tasks");
        Map<String, UUID> ids = new HashMap<>();
        for (var node : payload.tasks()) {
            if (node == null || !validText(node.id(), 120) || !node.id().matches("[A-Za-z0-9][A-Za-z0-9_-]*"))
                throw invalid("INVALID_TASK_REFERENCE", "tasks");
            if (ids.putIfAbsent(node.id(), UUID.randomUUID()) != null)
                throw new Invalid("INVALID_TASK_REFERENCE", "tasks", DUPLICATE_TASK_ID);
        }
        var tasks = payload.tasks().stream().map(node -> {
            UUID parent = node.parentId() == null ? null : resolve(ids, node.parentId(), "parentTaskId");
            if (node.priority() == null || node.sortOrder() == null || node.requirementReferences() == null)
                throw invalid("INVALID_TASK", "tasks");
            return new Task(ids.get(node.id()), new Structure(node.type(), node.title(), node.description(),
                    node.acceptanceCriteria(), parent, node.priority(), node.sortOrder(), node.requirementReferences()), "draft");
        }).toList();
        var edges = payload.dependencies().stream().map(edge -> {
            if (edge == null) throw new Invalid("INVALID_TASK_REFERENCE", "dependencies", INVALID_DEPENDENCY);
            return new Edge(resolve(ids, edge.blockingId(), "dependencies"), resolve(ids, edge.blockedId(), "dependencies"));
        }).toList();
        var graph = new BacklogGraph(tasks, edges);
        graph.validate();
        // Detach from provider-owned collections after validation and before scheduling persistence.
        return new BacklogGraph(tasks.stream().map(t -> {
            var s = t.structure();
            return new Task(t.id(), new Structure(s.type(),s.title(),s.description(),s.acceptanceCriteria(),s.parentTaskId(),
                    s.priority(),s.sortOrder(),List.copyOf(s.requirementReferences())), "draft");
        }).toList(), edges);
    }

    private static UUID resolve(Map<String, UUID> ids, String key, String field) {
        UUID id = ids.get(key);
        if (id == null) throw new Invalid("INVALID_TASK_REFERENCE", field,
                "parentTaskId".equals(field) ? UNKNOWN_PARENT_ID : INVALID_DEPENDENCY);
        return id;
    }

    void validate() {
        if (tasks.size() > 300) throw invalid("INVALID_TASK", "tasks");
        if (dependencies.size() > 1000) throw invalid("INVALID_TASK_REFERENCE", "dependencies");
        Map<UUID, Task> byId = new HashMap<>();
        for (Task t : tasks) {
            if (t.id() == null || byId.putIfAbsent(t.id(), t) != null)
                throw invalid("INVALID_TASK_REFERENCE", "tasks");
            validate(t.structure());
        }
        for (Task t : tasks) {
            var type = t.structure().type();
            UUID parentId = t.structure().parentTaskId();
            var parent = byId.get(parentId);
            if (parentId != null && parent == null) throw invalid("INVALID_TASK_REFERENCE", "parentTaskId");
            if (type.equals("epic") && parent != null ||
                    type.equals("story") && (parent == null || !parent.structure().type().equals("epic")))
                throw invalid("INVALID_HIERARCHY", "parentTaskId");
            Set<UUID> seen = new HashSet<>();
            seen.add(t.id());
            for (var next = parent; next != null; next = byId.get(next.structure().parentTaskId())) {
                if (!seen.add(next.id())) throw invalid("INVALID_HIERARCHY", "parentTaskId");
            }
        }

        Map<UUID, Integer> remaining = new HashMap<>();
        Map<UUID, List<UUID>> outgoing = new HashMap<>();
        Set<Edge> seen = new HashSet<>();
        byId.keySet().forEach(id -> remaining.put(id, 0));
        for (Edge e : dependencies) {
            if (e == null || !byId.containsKey(e.blockingTaskId()) || !byId.containsKey(e.blockedTaskId()) || !seen.add(e))
                throw invalid("INVALID_TASK_REFERENCE", "dependencies");
            outgoing.computeIfAbsent(e.blockingTaskId(), id -> new java.util.ArrayList<>()).add(e.blockedTaskId());
            remaining.merge(e.blockedTaskId(), 1, Integer::sum);
        }
        var ready = new ArrayDeque<UUID>();
        remaining.forEach((id, count) -> { if (count == 0) ready.add(id); });
        int visited = 0;
        while (!ready.isEmpty()) {
            visited++;
            for (UUID id : outgoing.getOrDefault(ready.remove(), List.of()))
                if (remaining.merge(id, -1, Integer::sum) == 0) ready.add(id);
        }
        if (visited != tasks.size()) throw invalid("DEPENDENCY_CYCLE", "dependencies");
    }

    static void validate(Structure s) {
        if ("task".equals(s.type()) && (s.acceptanceCriteria() == null || s.acceptanceCriteria().isBlank()))
            throw new Invalid("INVALID_TASK", "tasks", MISSING_ACCEPTANCE_CRITERIA);
        if (s.type() == null || !Set.of("epic", "story", "task").contains(s.type())
                || !validText(s.title(), 250) || s.priority() < 1 || s.priority() > 5 || s.sortOrder() < 0
                || s.description() != null && !validText(s.description(), 8000)
                || s.acceptanceCriteria() != null && !validText(s.acceptanceCriteria(), 8000)
                || "task".equals(s.type()) && s.description() == null)
            throw invalid("INVALID_TASK", "tasks");
        if (s.requirementReferences() == null || s.requirementReferences().size() > 30
                || s.requirementReferences().stream().anyMatch(ref -> !validText(ref, 120)))
            throw new Invalid("INVALID_TASK", "tasks", INVALID_SOURCE_REFERENCE);
    }

    static boolean validText(String value, int limit) {
        return value != null && !value.isBlank() && value.codePointCount(0, value.length()) <= limit
                && value.codePoints().noneMatch(c -> c == 0 || c >= 0xD800 && c <= 0xDFFF);
    }

    Task task(UUID id) {
        return tasks.stream().filter(t -> t.id().equals(id)).findFirst().orElseThrow(BacklogGraph::missing);
    }

    int correctionsAgainst(BacklogGraph baseline) {
        Map<UUID, Structure> before = new HashMap<>();
        Map<UUID, Structure> after = new HashMap<>();
        baseline.tasks.forEach(t -> before.put(t.id(), t.structure()));
        tasks.forEach(t -> after.put(t.id(), t.structure()));
        Set<UUID> changed = new HashSet<>(before.keySet());
        changed.addAll(after.keySet());
        changed.removeIf(id -> Objects.equals(before.get(id), after.get(id)));
        Set<Edge> edges = new HashSet<>(baseline.dependencies);
        dependencies.forEach(e -> { if (!edges.add(e)) edges.remove(e); });
        edges.forEach(e -> { changed.add(e.blockingTaskId()); changed.add(e.blockedTaskId()); });
        return changed.size();
    }

    static final class Invalid extends CoreException {
        private final String field;
        private final AiProviders.Diagnostic diagnostic;
        Invalid(String code, String field, AiProviders.Diagnostic diagnostic) {
            super(422, code, "Invalid backlog graph");
            this.field = field;
            this.diagnostic = diagnostic;
        }
        String field() { return field; }
        AiProviders.Diagnostic diagnostic() { return diagnostic; }
    }

    static Invalid invalid(String code, String field) {
        var diagnostic = switch (code) {
            case "INVALID_HIERARCHY" -> INVALID_HIERARCHY;
            case "DEPENDENCY_CYCLE" -> DEPENDENCY_CYCLE;
            default -> "dependencies".equals(field) ? INVALID_DEPENDENCY : SCHEMA_MISMATCH;
        };
        return new Invalid(code, field, diagnostic);
    }
    static CoreException missing() { return new CoreException(404, "NOT_FOUND", "Planning resource not found"); }
}

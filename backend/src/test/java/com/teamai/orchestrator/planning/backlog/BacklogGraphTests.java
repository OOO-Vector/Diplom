package com.teamai.orchestrator.planning.backlog;

import com.teamai.orchestrator.ai.AiProviders;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static com.teamai.orchestrator.ai.AiProviders.Diagnostic.*;

class BacklogGraphTests {
    private static AiProviders.Node node(String id, String type, String parent) {
        return new AiProviders.Node(id,type,parent,id,"Description","Acceptance",3,0,List.of("FR-DEC-012"));
    }

    private static BacklogGraph graph(List<AiProviders.Node> nodes, AiProviders.Edge... edges) {
        return BacklogGraph.generated(new AiProviders.Decomposition(nodes,List.of(edges)));
    }

    private static void invalid(String code, Runnable action) {
        assertEquals(code,assertThrows(BacklogGraph.Invalid.class,action::run).code());
    }

    @Test void rejectsMissingDuplicateAndCyclicHierarchy() {
        invalid("INVALID_TASK",() -> BacklogGraph.generated(null));
        invalid("INVALID_TASK",() -> graph(List.of()));
        var task = node("a","task",null);
        invalid("INVALID_TASK_REFERENCE",() -> graph(List.of(task,task)));
        invalid("INVALID_TASK_REFERENCE",() -> graph(List.of(node("a","task","missing"))));
        invalid("INVALID_HIERARCHY",() -> graph(List.of(task,node("story","story","a"))));
        invalid("INVALID_HIERARCHY",() -> graph(List.of(node("a","task","b"),node("b","task","a"))));
        invalid("INVALID_HIERARCHY",() -> graph(List.of(task,node("root","epic","a"))));
        invalid("INVALID_TASK",() -> graph(List.of(new AiProviders.Node("a","task",null,"Title",null,null,3,0,List.of()))));
        invalid("INVALID_TASK",() -> graph(List.of(new AiProviders.Node("a","task",null,"Title","Description","AC",6,0,List.of()))));
        invalid("INVALID_TASK",() -> graph(List.of(new AiProviders.Node("a","task",null,"Title","Description","AC",null,0,List.of()))));
    }

    @Test void rejectsInvalidEdgesAndDetachesProviderOwnedReferences() {
        var refs = new ArrayList<>(List.of("FR-DEC-012"));
        var first = new AiProviders.Node("a","task",null,"A","Description","Acceptance",2,0,refs);
        var tasks = List.of(first,node("b","task",null));
        var edge = new AiProviders.Edge("a","b");
        var graph = graph(tasks,edge);
        refs.clear();
        assertEquals(List.of("FR-DEC-012"),graph.tasks().getFirst().structure().requirementReferences());
        assertEquals(graph.tasks().getFirst().id(),graph.dependencies().getFirst().blockingTaskId());
        assertEquals(graph.tasks().getLast().id(),graph.dependencies().getFirst().blockedTaskId());
        invalid("INVALID_TASK_REFERENCE",() -> graph(tasks,edge,edge));
        invalid("INVALID_TASK_REFERENCE",() -> graph(tasks,new AiProviders.Edge("a","foreign")));
        invalid("DEPENDENCY_CYCLE",() -> graph(tasks,new AiProviders.Edge("a","a")));
        invalid("DEPENDENCY_CYCLE",() -> graph(tasks,edge,new AiProviders.Edge("b","a")));
    }

    @Test void distinguishesInvalidGeneratedGraphReferencesAndCycles() {
        var first=node("a","task",null);
        var second=node("b","task",null);
        assertEquals(DUPLICATE_TASK_ID,assertThrows(BacklogGraph.Invalid.class,()->graph(List.of(first,first))).diagnostic());
        assertEquals(UNKNOWN_PARENT_ID,assertThrows(BacklogGraph.Invalid.class,
                ()->graph(List.of(node("a","task","unknown")))).diagnostic());
        assertEquals(INVALID_HIERARCHY,assertThrows(BacklogGraph.Invalid.class,
                ()->graph(List.of(first,node("story","story","a")))).diagnostic());
        assertEquals(INVALID_DEPENDENCY,assertThrows(BacklogGraph.Invalid.class,
                ()->graph(List.of(first,second),new AiProviders.Edge("b","unknown"))).diagnostic());
        assertEquals(DEPENDENCY_CYCLE,assertThrows(BacklogGraph.Invalid.class,
                ()->graph(List.of(first,second),new AiProviders.Edge("a","b"),new AiProviders.Edge("b","a"))).diagnostic());
    }

    @Test void embeddingBoundaryRequiresFiniteCoordinatesAndBudgetStopsOnExpiry() throws Exception {
        var vector = new float[AiProviders.EMBEDDING_DIMENSIONS];
        assertThrows(IllegalArgumentException.class,() -> new AiProviders.Embedding(vector));
        vector[0]=1;
        var embedding = new AiProviders.Embedding(vector);
        vector[0] = Float.NaN;
        assertThrows(IllegalArgumentException.class,() -> new AiProviders.Embedding(vector));
        assertThrows(IllegalArgumentException.class,() -> new AiProviders.Embedding(new float[1]));
        float[] result = embedding.vector();
        assertEquals(1f,result[0]);
        result[1] = 4;
        assertEquals(0f,embedding.vector()[1]);
        AiProviders.Budget remaining = () -> Duration.ofSeconds(1);
        remaining.check();
        AiProviders.Budget expired = () -> Duration.ZERO;
        assertEquals(AiProviders.Reason.TIMEOUT,assertThrows(AiProviders.Failure.class,expired::check).reason());
    }
}

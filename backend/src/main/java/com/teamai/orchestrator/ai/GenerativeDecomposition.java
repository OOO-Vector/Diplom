package com.teamai.orchestrator.ai;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.teamai.orchestrator.ai.GenerativePayload.*;

final class GenerativeDecomposition {
    private GenerativeDecomposition() {}

    static AiProviders.Result<AiProviders.Decomposition> generate(OpenAiResponses client,OpenAiResponses.Template template,
            OpenAiResponses.Limits limits,AiProviders.Specification spec,AiProviders.Budget budget,AiProviders.TokenUsage usage)
            throws AiProviders.Failure {
        var response=client.generate(template,limits,
                Map.of("title",spec.title(),"version",spec.version(),"specification",spec.text()),budget,usage);
        var graph=response.payload();
        exact(graph,"tasks","dependencies");
        List<AiProviders.Node> tasks=new ArrayList<>();
        for (var node:array(graph.get("tasks"),300)) {
            exact(node,"id","type","parentId","title","description","acceptanceCriteria","priority","sortOrder","requirementReferences");
            String type=text(node.get("type"),8);
            if (!Set.of("epic","story","task").contains(type)) throw invalid();
            String description=nullableText(node.get("description"),8000);
            String criteria=nullableText(node.get("acceptanceCriteria"),8000);
            List<String> references=new ArrayList<>();
            Set<String> seen=new HashSet<>();
            for (var ref:array(node.get("requirementReferences"),30)) {
                String exactText=text(ref,120);
                if (!spec.text().contains(exactText) || !seen.add(exactText)) throw invalid();
                references.add(exactText);
            }
            if ("task".equals(type) && (description==null || criteria==null || references.isEmpty())) throw invalid();
            var parent=node.get("parentId");
            tasks.add(new AiProviders.Node(localId(node.get("id")),type,parent.isNull()?null:localId(parent),
                    text(node.get("title"),250),description,criteria,integer(node.get("priority"),1,5),
                    integer(node.get("sortOrder"),0,Integer.MAX_VALUE),List.copyOf(references)));
        }
        if (tasks.isEmpty()) throw invalid();
        List<AiProviders.Edge> edges=new ArrayList<>();
        for (var edge:array(graph.get("dependencies"),1000)) {
            exact(edge,"blockingId","blockedId");
            edges.add(new AiProviders.Edge(localId(edge.get("blockingId")),localId(edge.get("blockedId"))));
        }
        return response.as(new AiProviders.Decomposition(List.copyOf(tasks),List.copyOf(edges)));
    }

    private static String localId(tools.jackson.databind.JsonNode node) throws AiProviders.Failure {
        String id=text(node,120);
        if (!id.matches("[A-Za-z0-9][A-Za-z0-9_-]*")) throw invalid();
        return id;
    }
}

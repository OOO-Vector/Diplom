package com.teamai.orchestrator.ai;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.teamai.orchestrator.ai.GenerativePayload.*;
import static com.teamai.orchestrator.ai.AiProviders.Diagnostic.*;
import static com.teamai.orchestrator.ai.AiProviders.Reason.INVALID_RESPONSE;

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
            var acceptance=node.path("acceptanceCriteria");
            if ("task".equals(node.path("type").asString())
                    && (acceptance.isMissingNode() || acceptance.isNull() || acceptance.isString() && acceptance.asString().isBlank()))
                throw new AiProviders.Failure(INVALID_RESPONSE, MISSING_ACCEPTANCE_CRITERIA);
            exact(node,"id","type","parentId","title","description","acceptanceCriteria","priority","sortOrder","requirementReferences");
            String type=text(node.get("type"),8);
            if (!Set.of("epic","story","task").contains(type)) throw invalid();
            String description=nullableText(node.get("description"),8000);
            String criteria=nullableText(acceptance,8000);
            List<String> references=new ArrayList<>();
            try {
                for (var ref:array(node.get("requirementReferences"),30))
                    references.add(text(ref,120));
            } catch (AiProviders.Failure failure) {
                throw new AiProviders.Failure(INVALID_RESPONSE, INVALID_SOURCE_REFERENCE);
            }
            if ("task".equals(type) && description==null) throw invalid();
            var parent=node.get("parentId");
            var task=new AiProviders.Node(localId(node.get("id")),type,parent.isNull()?null:localId(parent),
                    text(node.get("title"),250),description,criteria,integer(node.get("priority"),1,5),
                    integer(node.get("sortOrder"),0,Integer.MAX_VALUE),List.copyOf(references));
            task.validateEvidence(spec.text());
            tasks.add(task);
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

package com.teamai.orchestrator.ai;

import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.regex.Pattern;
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
        var catalog = Catalog.from(spec.text());
        var response=client.generate(template,limits,
                Map.of("title",spec.title(),"version",spec.version(),"specification",catalog.annotatedSource()),budget,usage);
        var graph=response.payload();
        exact(graph,"tasks","dependencies");
        List<AiProviders.Node> tasks=new ArrayList<>();
        for (var node:array(graph.get("tasks"),300)) {
            var acceptance=node.path("acceptanceCriteria");
            if ("task".equals(node.path("type").asString())
                    && (acceptance.isMissingNode() || acceptance.isNull() || acceptance.isString() && acceptance.asString().isBlank()))
                throw new AiProviders.Failure(INVALID_RESPONSE, MISSING_ACCEPTANCE_CRITERIA);
            var references = catalog.resolve(node.path("requirementReferences"), "task".equals(node.path("type").asString()));
            exact(node,"id","type","parentId","title","description","acceptanceCriteria","priority","sortOrder","requirementReferences");
            String type=text(node.get("type"),8);
            if (!Set.of("epic","story","task").contains(type)) throw invalid();
            String description=nullableText(node.get("description"),8000);
            String criteria=nullableText(acceptance,8000);
            if ("task".equals(type) && description==null) throw invalid();
            var parent=node.get("parentId");
            var task=new AiProviders.Node(localId(node.get("id")),type,parent.isNull()?null:localId(parent),
                    text(node.get("title"),250),description,criteria,integer(node.get("priority"),1,5),
                    integer(node.get("sortOrder"),0,Integer.MAX_VALUE),references);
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

    /** Adds inline labels to a single copy of the input and maps them to original evidence. */
    record Catalog(String annotatedSource, Map<String, String> references) {
        private static final Pattern EXPLICIT = Pattern.compile(
                "(?m)^[ \\t]*(?:[-*+] +)?([A-Z][A-Z0-9]{0,15}(?:-[A-Z][A-Z0-9]{0,15}){0,3}-[0-9]{1,8})(?=[:.\\s]|$)");
        private static final Pattern LABEL = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]*");
        private static final int EVIDENCE_LENGTH = 120;

        static Catalog from(String source) {
            var anchors = new java.util.TreeMap<Integer, String>();
            var counts = new HashMap<String, Integer>();
            var match = EXPLICIT.matcher(source);
            while (match.find()) {
                int start = match.start(1) - match.start() < 32 ? match.start() : match.start(1);
                anchors.put(start, match.group(1));
                counts.merge(match.group(1), 1, Integer::sum);
            }
            var wire = new StringBuilder(source.length());
            var references = new HashMap<String, String>();
            int ordinal = 0;
            for (int start = 0; start < source.length();) {
                var next = anchors.higherKey(start);
                int sectionEnd = next == null ? source.length() : next;
                int end = segmentEnd(source, start, sectionEnd);
                String raw = source.substring(start, end);
                String excerpt = raw.strip();
                if (!excerpt.isBlank()) {
                    String explicit = anchors.get(start);
                    boolean unique = explicit != null && counts.get(explicit) == 1;
                    String label = unique ? explicit : "s" + Integer.toString(++ordinal, 36);
                    references.put(label, unique ? explicit : excerpt);
                    wire.append("[[").append(label).append("]]");
                }
                wire.append(raw.replace("[", "\\["));
                start = end;
            }
            return new Catalog(wire.toString(), Map.copyOf(references));
        }

        private static int segmentEnd(String text, int start, int sectionEnd) {
            int boundary = start;
            int wordBreak = -1;
            int count = 0;
            while (boundary < sectionEnd && count < EVIDENCE_LENGTH) {
                int cp = text.codePointAt(boundary);
                boundary += Character.charCount(cp);
                if (++count >= EVIDENCE_LENGTH / 2 && Character.isWhitespace(cp)) wordBreak = boundary;
            }
            return boundary < sectionEnd && wordBreak > start ? wordBreak : boundary;
        }

        List<String> resolve(JsonNode node, boolean executable) throws AiProviders.Failure {
            if (node.isMissingNode() || node.isNull() || executable && node.isArray() && node.isEmpty())
                throw new AiProviders.Failure(INVALID_RESPONSE, MISSING_SOURCE_REFERENCE);
            if (!node.isArray()) throw new AiProviders.Failure(INVALID_RESPONSE, MALFORMED_SOURCE_REFERENCE);
            if (node.size() > 30) throw new AiProviders.Failure(INVALID_RESPONSE, OVERSIZED_SOURCE_REFERENCE);
            var resolved = new LinkedHashSet<String>();
            for (var item : node) {
                if (!item.isString()) throw new AiProviders.Failure(INVALID_RESPONSE, MALFORMED_SOURCE_REFERENCE);
                String label = item.asString();
                if (label.length() > EVIDENCE_LENGTH)
                    throw new AiProviders.Failure(INVALID_RESPONSE, OVERSIZED_SOURCE_REFERENCE);
                if (!LABEL.matcher(label).matches())
                    throw new AiProviders.Failure(INVALID_RESPONSE, MALFORMED_SOURCE_REFERENCE);
                String evidence = references.get(label);
                if (evidence == null) throw new AiProviders.Failure(INVALID_RESPONSE, UNKNOWN_SOURCE_REFERENCE);
                resolved.add(evidence);
            }
            return List.copyOf(resolved);
        }
    }

    private static String localId(tools.jackson.databind.JsonNode node) throws AiProviders.Failure {
        String id=text(node,120);
        if (!id.matches("[A-Za-z0-9][A-Za-z0-9_-]*")) throw invalid();
        return id;
    }
}

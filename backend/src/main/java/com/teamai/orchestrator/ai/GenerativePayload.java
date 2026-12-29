package com.teamai.orchestrator.ai;

import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.teamai.orchestrator.ai.AiProviders.Reason.INVALID_RESPONSE;

final class GenerativePayload {
    private GenerativePayload() {}

    static void exact(JsonNode node,String... fields) throws AiProviders.Failure {
        if (!node.isObject() || node.size()!=fields.length) throw invalid();
        for (String field:fields) if (!node.has(field)) throw invalid();
    }

    static JsonNode array(JsonNode node,int max) throws AiProviders.Failure {
        if (!node.isArray() || node.size()>max) throw invalid();
        return node;
    }

    static String text(JsonNode node,int max) throws AiProviders.Failure {
        if (!node.isString()) throw invalid();
        String value=node.asString();
        if (value.isBlank() || value.codePointCount(0,value.length())>max
                || value.codePoints().anyMatch(c->c==0 || c>=0xd800 && c<=0xdfff)) throw invalid();
        return value;
    }

    static String nullableText(JsonNode node,int max) throws AiProviders.Failure {
        return node.isNull()?null:text(node,max);
    }

    static int integer(JsonNode node,int min,int max) throws AiProviders.Failure {
        if (!node.isIntegralNumber() || !node.canConvertToInt() || node.asInt()<min || node.asInt()>max) throw invalid();
        return node.asInt();
    }

    static List<UUID> citations(JsonNode node,List<AiProviders.Passage> passages) throws AiProviders.Failure {
        var allowed=new HashSet<String>();
        passages.forEach(passage->allowed.add(passage.id().toString()));
        List<UUID> citations=new ArrayList<>();
        for (var item:array(node,5)) {
            String id=text(item,36);
            if (!allowed.remove(id)) throw invalid();
            citations.add(UUID.fromString(id));
        }
        return List.copyOf(citations);
    }

    static AiProviders.Failure invalid() {
        return new AiProviders.Failure(INVALID_RESPONSE, AiProviders.Diagnostic.SCHEMA_MISMATCH);
    }
}

package com.teamai.orchestrator.memory;

import com.teamai.orchestrator.core.application.CoreException;
import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

final class MemoryRequests {
    private MemoryRequests() {}

    static JsonNode read(ObjectMapper mapper,HttpServletRequest request,int maxBytes) throws IOException {
        byte[] bytes=request.getInputStream().readNBytes(maxBytes+1);
        if (bytes.length>maxBytes) throw new CoreException(413,"PAYLOAD_TOO_LARGE","Request exceeds size limit");
        try {
            var reader=mapper.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
            JsonNode node=reader.readValue(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
            if (node==null || !node.isObject()) throw CoreException.invalid();
            return node;
        } catch (JacksonException | CharacterCodingException e) {
            throw CoreException.invalid();
        }
    }

    static Knowledge.Document document(JsonNode input) {
        fields(input,Set.of("title","text"),Set.of());
        return new Knowledge.Document(string(input.get("title")),string(input.get("text")));
    }

    static Decisions.Proposal proposal(JsonNode input) {
        fields(input,Set.of("title","context","decision","rationale","sourceReferences"),Set.of("consequences"));
        var array=input.get("sourceReferences");
        if (!array.isArray() || array.isEmpty() || array.size()>20) throw CoreException.invalid();
        var refs=new ArrayList<Decisions.Reference>();
        for (var item : array) {
            fields(item,Set.of("sourceId","sourceVersionId"),Set.of("chunkId"));
            refs.add(new Decisions.Reference(uuid(item.get("sourceId")),uuid(item.get("sourceVersionId")),
                    item.has("chunkId")?uuid(item.get("chunkId")):null));
        }
        if (new HashSet<>(refs).size()!=refs.size()) throw CoreException.invalid();
        var consequences=input.get("consequences");
        return new Decisions.Proposal(text(input,"title",250),text(input,"context",12000),text(input,"decision",12000),
                text(input,"rationale",12000),consequences==null || consequences.isNull()?null:text(input,"consequences",12000),
                List.copyOf(refs));
    }

    static void validateText(String text,int limit) {
        if (text==null || text.codePointCount(0,text.length())>limit
                || text.codePoints().noneMatch(c->!Character.isWhitespace(c) && !Character.isSpaceChar(c))
                || text.codePoints().anyMatch(c->c==0 || c>=0xd800 && c<=0xdfff)) throw CoreException.invalid();
    }

    private static String text(JsonNode input,String name,int max) {
        String value=string(input.get(name));
        validateText(value,max);
        return value;
    }

    private static void fields(JsonNode input,Set<String> required,Set<String> optional) {
        if (!input.isObject() || required.stream().anyMatch(k->!input.has(k))
                || input.properties().stream().anyMatch(e->!required.contains(e.getKey()) && !optional.contains(e.getKey())))
            throw CoreException.invalid();
    }

    private static String string(JsonNode value) {
        if (!value.isString()) throw CoreException.invalid();
        return value.asString();
    }

    private static UUID uuid(JsonNode node) {
        String value=string(node);
        try {
            UUID id=UUID.fromString(value);
            if (!id.toString().equalsIgnoreCase(value)) throw CoreException.invalid();
            return id;
        } catch (IllegalArgumentException e) {
            throw CoreException.invalid();
        }
    }
}

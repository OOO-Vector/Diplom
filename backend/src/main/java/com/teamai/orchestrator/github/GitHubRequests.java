package com.teamai.orchestrator.github;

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
import java.util.Set;
import java.util.UUID;

final class GitHubRequests {
    private GitHubRequests() {}

    static byte[] read(HttpServletRequest request,int maxBytes) throws IOException {
        byte[] bytes=request.getInputStream().readNBytes(maxBytes+1);
        if (bytes.length>maxBytes) throw GitHubScope.problem(413,"PAYLOAD_TOO_LARGE","Request exceeds size limit");
        return bytes;
    }

    static JsonNode parse(ObjectMapper json,byte[] bytes) {
        try {
            var node=json.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .<JsonNode>readValue(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
            if (node==null || !node.isObject()) throw CoreException.invalid();
            return node;
        } catch (JacksonException | CharacterCodingException e) {
            throw CoreException.invalid();
        }
    }

    static void fields(JsonNode node,Set<String> required,Set<String> optional) {
        if (required.stream().anyMatch(key->!node.has(key))
                || node.properties().stream().anyMatch(entry->!required.contains(entry.getKey()) && !optional.contains(entry.getKey())))
            throw CoreException.invalid();
    }

    static String string(JsonNode value) {
        if (!value.isString()) throw CoreException.invalid();
        return value.asString();
    }

    static UUID uuid(String text) {
        try {
            UUID id=UUID.fromString(text);
            if (!id.toString().equalsIgnoreCase(text)) throw CoreException.invalid();
            return id;
        } catch (IllegalArgumentException e) {
            throw CoreException.invalid();
        }
    }

    static long decimal(JsonNode node) {
        String value=string(node);
        if (!value.matches("[1-9][0-9]{0,18}")) throw CoreException.invalid();
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw CoreException.invalid();
        }
    }

    static long number(JsonNode node) {
        if (!node.isIntegralNumber() || !node.canConvertToLong() || node.asLong()<1) throw CoreException.invalid();
        return node.asLong();
    }
}

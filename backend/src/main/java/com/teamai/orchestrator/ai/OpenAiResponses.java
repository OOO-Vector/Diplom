package com.teamai.orchestrator.ai;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static com.teamai.orchestrator.ai.AiProviders.Reason.*;
import static com.teamai.orchestrator.ai.AiProviders.Diagnostic.*;

final class OpenAiResponses {
    static final URI ENDPOINT=URI.create("https://api.openai.com/v1/responses");
    private static final JsonMapper JSON=JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private final ProviderHttp http=new ProviderHttp(JSON);
    private final URI endpoint;
    private final String key;
    private final String model;
    private final String reasoning;
    private final AiSpendGuard spend;

    OpenAiResponses(URI endpoint,String key,String model,String reasoning) {
        this(endpoint,key,model,reasoning,null);
    }

    OpenAiResponses(URI endpoint,String key,String model,String reasoning,AiSpendGuard spend) {
        if (!model.matches("[a-zA-Z0-9][a-zA-Z0-9._:-]{0,80}")
                || !List.of("", "none","low","medium","high","xhigh","max").contains(reasoning)
                || !reasoning.isEmpty() && !model.matches("gpt-6-luna(?:-\\d{4}-\\d{2}-\\d{2})?"))
            throw new IllegalArgumentException("Invalid generative model configuration");
        this.endpoint=endpoint;
        this.key=key;
        this.model=model;
        this.reasoning=reasoning;
        this.spend=spend;
    }

    record Limits(int inputBytes,int outputTokens,Duration timeout) {
        Limits {
            if (inputBytes<512 || inputBytes>900_000 || outputTokens<128 || outputTokens>32_768
                    || timeout.isNegative() || timeout.isZero() || timeout.compareTo(Duration.ofSeconds(85))>0)
                throw new IllegalArgumentException("Invalid generative provider limits");
        }
    }

    record Template(String name,String prompt,JsonNode schema) {
        static Template load(String name) {
            return load(name, null, name);
        }

        static Template load(String name,String policy,String schemaName) {
            try (var schema=resource(schemaName+".json")) {
                String instructions=policy==null ? prompt(name) : prompt(policy).stripTrailing()+"\n\n"+prompt(name);
                return new Template(name,instructions,JSON.readTree(schema));
            } catch (IOException e) {
                throw new IllegalStateException("Cannot load checked-in provider template",e);
            }
        }

        private static String prompt(String name) throws IOException {
            try (var text=resource(name+".txt")) {
                return new String(text.readAllBytes(),StandardCharsets.UTF_8);
            }
        }

        private static java.io.InputStream resource(String name) throws IOException {
            var stream=OpenAiResponses.class.getResourceAsStream("/ai/"+name);
            if (stream==null) throw new IOException("Missing provider template");
            return stream;
        }
    }

    record Generated(String model,JsonNode payload,Integer inputTokens,Integer outputTokens) {
        <T> AiProviders.Result<T> as(T value) {
            return new AiProviders.Result<>(value,"openai",model,inputTokens,outputTokens);
        }
    }

    Generated generate(Template template,Limits limits,Object input,AiProviders.Budget budget,AiProviders.TokenUsage usage)
            throws AiProviders.Failure {
        if (key.isBlank()) throw new AiProviders.Failure(UNAVAILABLE);
        budget.check();
        String data=JSON.writeValueAsString(input);
        // UTF-8 bytes conservatively bound byte-fallback text tokens. Reserve framing and schema separately.
        var format=Map.of("type","json_schema","name",template.name(),"strict",true,"schema",template.schema());
        long inputBytes=(long)utf8(data)+utf8(template.prompt())+JSON.writeValueAsBytes(format).length+1024;
        if (inputBytes>limits.inputBytes()) throw new AiProviders.Failure(REJECTED, INPUT_LIMIT);

        var request=new java.util.LinkedHashMap<String,Object>();
        request.put("model",model);
        request.put("instructions",template.prompt());
        request.put("input",List.of(Map.of("role","user","content",data)));
        request.put("text",Map.of("format",format));
        request.put("store",false);
        request.put("truncation","disabled");
        request.put("tools",List.of());
        request.put("max_output_tokens",limits.outputTokens());
        if (!reasoning.isEmpty()) request.put("reasoning",Map.of("effort",reasoning));
        if (spend!=null) spend.generation(inputBytes,limits.outputTokens());
        var response=http.json(endpoint,request,key,budget,limits.timeout(),2*1024*1024,error->observe(error,usage));

        var actual=observe(response,usage);
        var status=response.path("status").asString();
        if ("incomplete".equals(status))
            throw new AiProviders.Failure(REJECTED, switch (response.path("incomplete_details").path("reason").asString("")) {
                case "max_output_tokens" -> OUTPUT_TOKEN_LIMIT;
                case "content_filter" -> CONTENT_FILTERED;
                default -> INCOMPLETE_RESPONSE;
            });
        if ("failed".equals(status)) {
            var code=response.path("error").path("code").asString("");
            var reason = switch (code) {
                case "server_error", "service_unavailable" -> UNAVAILABLE;
                case "rate_limit_exceeded" -> RATE_LIMITED;
                case "timeout" -> TIMEOUT;
                case "invalid_prompt", "context_length_exceeded", "content_policy_violation" -> REJECTED;
                default -> INVALID_RESPONSE;
            };
            throw new AiProviders.Failure(reason, INVALID_RESPONSE_STATUS);
        }
        if (actual==null) throw new AiProviders.Failure(INVALID_RESPONSE, INVALID_MODEL_IDENTITY);
        if (!"completed".equals(status)) throw new AiProviders.Failure(INVALID_RESPONSE, INVALID_RESPONSE_STATUS);
        if (!response.path("output").isArray()) throw new AiProviders.Failure(INVALID_RESPONSE, MISSING_STRUCTURED_OUTPUT);

        String text = null;
        for (var item:response.path("output")) {
            if ("reasoning".equals(item.path("type").asString())) continue;
            if (!"message".equals(item.path("type").asString()) || !"assistant".equals(item.path("role").asString())
                    || !item.path("content").isArray())
                throw new AiProviders.Failure(INVALID_RESPONSE, INVALID_RESPONSE_ENVELOPE);
            if (!"completed".equals(item.path("status").asString()))
                throw new AiProviders.Failure(INVALID_RESPONSE, INCOMPLETE_RESPONSE);
            for (var part:item.path("content")) {
                if ("refusal".equals(part.path("type").asString())) throw new AiProviders.Failure(REJECTED, PROVIDER_REFUSAL);
                if (!"output_text".equals(part.path("type").asString()) || !part.path("text").isString())
                    throw new AiProviders.Failure(INVALID_RESPONSE, INVALID_RESPONSE_ENVELOPE);
                if (text != null) throw new AiProviders.Failure(INVALID_RESPONSE, INVALID_RESPONSE_ENVELOPE);
                text = part.path("text").asString();
            }
        }
        if (text == null || text.isBlank()) throw new AiProviders.Failure(INVALID_RESPONSE, MISSING_STRUCTURED_OUTPUT);
        try {
            var payload=JSON.readTree(text);
            if (payload==null || !payload.isObject()) throw new AiProviders.Failure(INVALID_RESPONSE, SCHEMA_MISMATCH);
            return new Generated(actual,payload,tokenCount(response.path("usage").path("input_tokens")),
                    tokenCount(response.path("usage").path("output_tokens")));
        } catch (tools.jackson.core.JacksonException e) {
            throw new AiProviders.Failure(INVALID_RESPONSE, INVALID_JSON);
        }
    }

    private String observe(JsonNode response,AiProviders.TokenUsage usage) {
        var counts=response.path("usage");
        if (counts.isObject()) usage.record(tokenCount(counts.path("input_tokens")),tokenCount(counts.path("output_tokens")));
        var actual=response.path("model").asString();
        if (actual==null || !(model.equals(actual) || actual.startsWith(model+"-")
                && actual.substring(model.length()+1).matches("\\d{4}-\\d{2}-\\d{2}"))) return null;
        usage.identify("openai",actual);
        return actual;
    }

    private static Integer tokenCount(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToInt() && value.asInt()>=0 && value.asInt()<=2_000_000
                ? value.asInt() : null;
    }

    private static int utf8(String value) { return value.getBytes(StandardCharsets.UTF_8).length; }
}

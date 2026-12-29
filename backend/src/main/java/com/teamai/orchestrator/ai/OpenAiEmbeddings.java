package com.teamai.orchestrator.ai;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static com.teamai.orchestrator.ai.AiProviders.EMBEDDING_DIMENSIONS;
import static com.teamai.orchestrator.ai.AiProviders.EMBEDDING_MODEL;
import static com.teamai.orchestrator.ai.AiProviders.Reason.INVALID_RESPONSE;

@Component
@ConditionalOnProperty(name="teamai.embedding.enabled",havingValue="true")
final class OpenAiEmbeddings implements AiProviders.BatchEmbeddingProvider {
    private static final URI ENDPOINT=URI.create("https://api.openai.com/v1/embeddings");
    private final URI endpoint;
    private final String key;
    private final ProviderHttp http;
    private final AiSpendGuard spend;

    @Autowired
    OpenAiEmbeddings(ObjectMapper json,@Value("${OPENAI_API_KEY:}") String key,AiSpendGuard spend) {
        this(json,key,ENDPOINT,spend);
    }

    OpenAiEmbeddings(ObjectMapper json,String key,URI endpoint) {
        this(json,key,endpoint,null);
    }

    OpenAiEmbeddings(ObjectMapper json,String key,URI endpoint,AiSpendGuard spend) {
        this.key=key;
        this.endpoint=endpoint;
        this.spend=spend;
        http=new ProviderHttp(json);
    }

    @Override public AiProviders.Result<List<AiProviders.Embedding>> embedBatch(List<String> texts,AiProviders.Budget budget)
            throws AiProviders.Failure {
        if (key.isBlank()) throw new AiProviders.Failure(AiProviders.Reason.UNAVAILABLE);
        if (texts.isEmpty() || texts.size()>32 || texts.stream().anyMatch(text->text==null || text.isBlank()))
            throw new AiProviders.Failure(AiProviders.Reason.REJECTED);
        long inputEstimate=1024+texts.stream().mapToLong(text->text.getBytes(StandardCharsets.UTF_8).length).sum();
        if (inputEstimate>900_000) throw new AiProviders.Failure(AiProviders.Reason.REJECTED,AiProviders.Diagnostic.INPUT_LIMIT);
        budget.check();
        if (spend!=null) spend.embedding(inputEstimate);
        var json=http.json(endpoint,Map.of("model",EMBEDDING_MODEL,"input",texts,"dimensions",EMBEDDING_DIMENSIONS,
                "encoding_format","float"),key,budget,Duration.ofSeconds(25),2*1024*1024);
        var data=json.path("data");
        if (!EMBEDDING_MODEL.equals(json.path("model").asString()) || !data.isArray() || data.size()!=texts.size())
            throw new AiProviders.Failure(INVALID_RESPONSE);
        var ordered=new AiProviders.Embedding[texts.size()];
        for (var item : data) {
            var index=item.path("index");
            var vector=item.path("embedding");
            if (!index.isIntegralNumber() || !index.canConvertToInt() || index.asInt()<0 || index.asInt()>=texts.size()
                    || ordered[index.asInt()]!=null || !vector.isArray() || vector.size()!=EMBEDDING_DIMENSIONS)
                throw new AiProviders.Failure(INVALID_RESPONSE);
            float[] values=new float[EMBEDDING_DIMENSIONS];
            for (int i=0;i<values.length;i++) {
                if (!vector.get(i).isNumber()) throw new AiProviders.Failure(INVALID_RESPONSE);
                values[i]=vector.get(i).floatValue();
            }
            try {
                ordered[index.asInt()]=new AiProviders.Embedding(values);
            } catch (IllegalArgumentException e) {
                throw new AiProviders.Failure(INVALID_RESPONSE);
            }
        }
        var usage=json.path("usage").path("prompt_tokens");
        Integer input=null;
        if (!usage.isMissingNode()) {
            if (!usage.isIntegralNumber() || !usage.canConvertToInt() || usage.asInt()<0)
                throw new AiProviders.Failure(INVALID_RESPONSE);
            input=usage.asInt();
        }
        return new AiProviders.Result<>(List.copyOf(Arrays.asList(ordered)),"openai",EMBEDDING_MODEL,input,null);
    }
}

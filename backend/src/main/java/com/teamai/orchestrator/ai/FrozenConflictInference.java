package com.teamai.orchestrator.ai;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static com.teamai.orchestrator.ai.AiProviders.Reason.INVALID_RESPONSE;
import static com.teamai.orchestrator.ai.AiProviders.Reason.REJECTED;

@Component
@ConditionalOnProperty(name="teamai.ml.enabled",havingValue="true")
final class FrozenConflictInference implements AiProviders.ConflictInferenceProvider {
    private static final int CONTEXT_PER_DECISION=2000;
    private static final int EMBEDDING_INPUT_TOKENS=8192;
    private final Optional<AiProviders.BatchEmbeddingProvider> embeddings;
    private final ProviderHttp http;
    private final ObjectMapper json;
    private final URI root;
    private final Encoding encoding=Encodings.newLazyEncodingRegistry().getEncoding(EncodingType.CL100K_BASE);

    FrozenConflictInference(Optional<AiProviders.BatchEmbeddingProvider> embeddings,ObjectMapper json,
                            @Value("${teamai.ml.url:http://ml-inference:8000}") URI root) {
        if (!("http".equals(root.getScheme()) || "https".equals(root.getScheme())) || root.getHost()==null || root.getUserInfo()!=null
                || root.getRawQuery()!=null || root.getRawFragment()!=null || !List.of("","/").contains(root.getPath()))
            throw new IllegalArgumentException("Invalid private ML service origin");
        this.embeddings=embeddings;
        this.root=root;
        this.json=json;
        http=new ProviderHttp(json);
    }

    @Override public AiProviders.ModelIdentity model() { return FrozenModel.IDENTITY; }

    @Override public void checkReady(AiProviders.Budget budget) throws AiProviders.Failure {
        requireIdentity(http.json(root.resolve("/ready"),null,null,budget,Duration.ofSeconds(3),8192));
    }

    @Override public AiProviders.Prediction predict(AiProviders.DecisionPair input,AiProviders.Budget budget,AiProviders.TokenUsage usage)
            throws AiProviders.Failure {
        if (!model().equals(input.model())) throw new AiProviders.Failure(INVALID_RESPONSE);
        var pair=canonical(input.existing(),input.proposed());
        List<String> texts=List.of(pair.embeddingA(),pair.embeddingB());
        if (texts.stream().anyMatch(text->encoding.countTokensOrdinary(text)>EMBEDDING_INPUT_TOKENS))
            throw new AiProviders.Failure(REJECTED);
        var encoded=embeddings.orElseThrow(()->new AiProviders.Failure(AiProviders.Reason.UNAVAILABLE)).embedBatch(texts,budget);
        usage.record(encoded);
        if (encoded==null || encoded.value()==null || encoded.value().size()!=2
                || !AiProviders.EMBEDDING_MODEL.equals(encoded.model())
                || encoded.value().get(0)==null || encoded.value().get(1)==null)
            throw new AiProviders.Failure(INVALID_RESPONSE);
        var request=new AiProviders.InferenceInput(model(),pair.decisionA,pair.decisionB,pair.context,
                encoded.value().get(0).vector(),encoded.value().get(1).vector());
        var result=http.json(root.resolve("/predict"),request,null,budget,Duration.ofSeconds(25),64*1024);
        requireIdentity(result.path("model"));
        var score=result.path("score");
        var threshold=result.path("threshold");
        String label=result.path("predictedClass").asString();
        if (result.size()!=4 || !score.isNumber() || !threshold.isNumber()
                || !Double.isFinite(score.asDouble()) || score.asDouble()<0 || score.asDouble()>1
                || threshold.asDouble()!=FrozenModel.THRESHOLD
                || !(score.asDouble()>=FrozenModel.THRESHOLD?"conflict":"no_conflict").equals(label))
            throw new AiProviders.Failure(INVALID_RESPONSE);
        return new AiProviders.Prediction(model(),label,score.asDouble(),threshold.asDouble());
    }

    private void requireIdentity(JsonNode response) throws AiProviders.Failure {
        if (!response.isObject() || !json.valueToTree(model()).equals(response))
            throw new AiProviders.Failure(INVALID_RESPONSE);
    }

    record Canonical(String decisionA,String decisionB,String context) {
        String embeddingA() { return embedding(decisionA); }
        String embeddingB() { return embedding(decisionB); }
        private String embedding(String decision) { return "Project context: "+context+"\nDecision: "+decision; }
    }

    static Canonical canonical(AiProviders.DecisionStatement existing,AiProviders.DecisionStatement proposed)
            throws AiProviders.Failure {
        String first=context(existing.context()),second=context(proposed.context());
        String context=first.equals(second)?first:first+"\n\n"+second;
        String a=clean(existing.decision()),b=clean(proposed.decision());
        if (a.isEmpty() || b.isEmpty() || a.codePointCount(0,a.length())>12000 || b.codePointCount(0,b.length())>12000)
            throw new AiProviders.Failure(REJECTED);
        return new Canonical(a,b,context);
    }

    private static String context(String raw) throws AiProviders.Failure {
        String value=clean(raw);
        if (value.isEmpty()) throw new AiProviders.Failure(REJECTED);
        if (value.codePointCount(0,value.length())<=CONTEXT_PER_DECISION) return value;
        return clean(value.substring(0,value.offsetByCodePoints(0,CONTEXT_PER_DECISION)));
    }

    static String clean(String raw) {
        String text=raw.replace("\r\n","\n").replace('\r','\n');
        int first=0,last=text.length();
        while (first<last && space(text.codePointAt(first))) first+=Character.charCount(text.codePointAt(first));
        while (last>first && space(text.codePointBefore(last))) last-=Character.charCount(text.codePointBefore(last));
        return text.substring(first,last);
    }

    private static boolean space(int c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c) || c==0x85;
    }
}

package com.teamai.orchestrator.ai;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.teamai.orchestrator.ai.AiProviders.Reason.*;
import static com.teamai.orchestrator.ai.AiProviders.Diagnostic.INVALID_RESPONSE_ENVELOPE;
import static com.teamai.orchestrator.ai.AiProviders.Diagnostic.RESPONSE_TOO_LARGE;

final class ProviderHttp {
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json;

    ProviderHttp(ObjectMapper json) { this.json=json; }

    JsonNode json(URI uri,Object body,String token,AiProviders.Budget budget,Duration max,int maxBytes) throws AiProviders.Failure {
        return json(uri,body,token,budget,max,maxBytes,null);
    }

    JsonNode json(URI uri,Object body,String token,AiProviders.Budget budget,Duration max,int maxBytes,
                  java.util.function.Consumer<JsonNode> rejected) throws AiProviders.Failure {
        budget.check();
        var remaining=budget.remaining();
        var timeout=remaining.compareTo(max)<0?remaining:max;
        if (timeout.isNegative() || timeout.isZero()) throw new AiProviders.Failure(TIMEOUT);
        var request=HttpRequest.newBuilder(uri).timeout(timeout).header("Accept","application/json");
        if (token!=null) request.header("Authorization","Bearer "+token);
        if (body==null) request.GET();
        else request.header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)));
        var pending=client.sendAsync(request.build(),info->new LimitedBody(maxBytes));
        try {
            var response=pending.get(timeout.toNanos(),TimeUnit.NANOSECONDS);
            budget.check();
            int status=response.statusCode();
            if (status!=200 && rejected!=null) {
                try {
                    var error=json.readTree(response.body());
                    if (error!=null && error.isObject()) rejected.accept(error);
                } catch (tools.jackson.core.JacksonException ignored) {
                    // The HTTP status still determines the failure even if its body is not JSON.
                }
            }
            if (status==429) throw new AiProviders.Failure(RATE_LIMITED);
            if (status==408 || status==504) throw new AiProviders.Failure(TIMEOUT);
            if (status>=500) throw new AiProviders.Failure(UNAVAILABLE);
            if (status!=200) {
                if (status==409) throw new AiProviders.Failure(INVALID_RESPONSE, INVALID_RESPONSE_ENVELOPE);
                throw new AiProviders.Failure(REJECTED);
            }
            try {
                var node=json.readTree(response.body());
                if (node==null || !node.isObject())
                    throw new AiProviders.Failure(INVALID_RESPONSE, INVALID_RESPONSE_ENVELOPE);
                return node;
            } catch (tools.jackson.core.JacksonException e) {
                throw new AiProviders.Failure(INVALID_RESPONSE, INVALID_RESPONSE_ENVELOPE);
            }
        } catch (TimeoutException e) {
            pending.cancel(true);
            throw new AiProviders.Failure(TIMEOUT);
        } catch (InterruptedException e) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new AiProviders.Failure(TIMEOUT);
        } catch (ExecutionException e) {
            var cause=e.getCause();
            if (cause instanceof HttpTimeoutException) throw new AiProviders.Failure(TIMEOUT);
            if (cause instanceof OversizedBody) throw new AiProviders.Failure(INVALID_RESPONSE, RESPONSE_TOO_LARGE);
            throw new AiProviders.Failure(UNAVAILABLE);
        }
    }

    private static final class OversizedBody extends RuntimeException {}

    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final int limit;
        private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> result=new CompletableFuture<>();
        private Flow.Subscription subscription;

        LimitedBody(int limit) { this.limit=limit; }
        @Override public CompletableFuture<byte[]> getBody() { return result; }
        @Override public void onSubscribe(Flow.Subscription value) {
            subscription=value;
            value.request(1);
        }
        @Override public void onNext(List<ByteBuffer> buffers) {
            for (var buffer : buffers) {
                if (buffer.remaining()>limit-bytes.size()) {
                    subscription.cancel();
                    result.completeExceptionally(new OversizedBody());
                    return;
                }
                byte[] chunk=new byte[buffer.remaining()];
                buffer.get(chunk);
                bytes.writeBytes(chunk);
            }
            subscription.request(1);
        }
        @Override public void onError(Throwable error) { result.completeExceptionally(error); }
        @Override public void onComplete() { result.complete(bytes.toByteArray()); }
    }
}

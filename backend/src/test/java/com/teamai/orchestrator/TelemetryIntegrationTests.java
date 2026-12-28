package com.teamai.orchestrator;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.teamai.orchestrator.infrastructure.telemetry.RequestTelemetry;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TelemetryIntegrationTests extends ProjectApiTestSupport {
    private static final String SCRAPE_TOKEN = UUID.randomUUID().toString() + UUID.randomUUID();
    private final HttpClient http = HttpClient.newHttpClient();
    @LocalServerPort int port;

    @DynamicPropertySource
    static void enableMetrics(DynamicPropertyRegistry registry) {
        registry.add("teamai.telemetry.metrics-enabled", () -> "true");
        registry.add("teamai.telemetry.metrics-token", () -> SCRAPE_TOKEN);
        registry.add("management.endpoints.web.exposure.include", () -> "prometheus");
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10));
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return http.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void scrapeRequiresDedicatedCredentialAndContainsBoundedLabels() throws Exception {
        var user = actor();
        var bearer = "Bearer " + tokens.issue(user.getId());
        assertEquals(200, send(request("/api/v1/users/me").header("Authorization", bearer)).statusCode());
        var path = "/actuator/prometheus";
        for (var supplied : java.util.List.of(request(path), request(path).header("Authorization", bearer),
                request(path).headers("Authorization", "Bearer " + SCRAPE_TOKEN, "Authorization", "Bearer other"))) {
            assertEquals(403, send(supplied).statusCode());
        }
        var scrape = send(request(path).header("Authorization", "Bearer " + SCRAPE_TOKEN));
        assertEquals(200, scrape.statusCode());
        assertTrue(scrape.body().contains("jvm_memory_used_bytes"));
        assertTrue(scrape.body().contains("http_server_requests_seconds_count"));
        assertTrue(scrape.body().contains("teamai_analytics_sse_active"));
        assertFalse(scrape.body().contains(SCRAPE_TOKEN));
        assertFalse(scrape.body().contains(user.getId().toString()));
    }

    @Test
    void rejectionAndRequestLogShareGeneratedCorrelationWithoutRequestSecrets() throws Exception {
        var logger = (Logger) LoggerFactory.getLogger(RequestTelemetry.class);
        var events = new LinkedBlockingQueue<ILoggingEvent>();
        var sink = new AppenderBase<ILoggingEvent>() {
            @Override
            protected void append(ILoggingEvent event) {
                event.prepareForDeferredProcessing();
                events.offer(event);
            }
        };
        sink.start();
        logger.addAppender(sink);
        try {
            var response = send(request("/api/v1/users/me?secret=private_query_marker")
                    .header("Authorization", "Bearer private_header_marker")
                    .header("X-Correlation-ID", "untrusted_header_marker"));
            assertEquals(401, response.statusCode());
            var correlation = response.headers().firstValue("X-Correlation-ID").orElseThrow();
            assertEquals(correlation, json.readTree(response.body()).path("correlationId").asString());
            var event = events.poll(5, TimeUnit.SECONDS);
            assertNotNull(event);
            assertEquals(correlation, event.getMDCPropertyMap().get("correlationId"));
            var recorded = event.getFormattedMessage() + event.getKeyValuePairs() + event.getMDCPropertyMap();
            assertFalse(recorded.contains("private_query_marker"));
            assertFalse(recorded.contains("private_header_marker"));
            assertFalse(recorded.contains("untrusted_header_marker"));
        } finally {
            logger.detachAppender(sink);
            sink.stop();
        }
    }
}

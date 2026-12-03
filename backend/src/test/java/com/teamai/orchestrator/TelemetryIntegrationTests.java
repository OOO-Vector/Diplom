package com.teamai.orchestrator;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.teamai.orchestrator.infrastructure.telemetry.RequestTelemetry;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

class TelemetryIntegrationTests extends ProjectApiTestSupport {
    private static final String SCRAPE_TOKEN = UUID.randomUUID().toString() + UUID.randomUUID();

    @DynamicPropertySource
    static void enableMetrics(DynamicPropertyRegistry registry) {
        registry.add("teamai.telemetry.metrics-enabled", () -> "true");
        registry.add("teamai.telemetry.metrics-token", () -> SCRAPE_TOKEN);
        registry.add("management.endpoints.web.exposure.include", () -> "prometheus");
    }

    @Test
    void scrapeRequiresDedicatedCredentialAndContainsBoundedLabels() throws Exception {
        var user = actor();
        mvc.perform(as(user, get("/api/v1/users/me"))).andExpect(result -> assertEquals(200, result.getResponse().getStatus()));
        for (var request : java.util.List.of(get("/actuator/prometheus"),
                as(user, get("/actuator/prometheus")),
                get("/actuator/prometheus").header("Authorization", "Bearer " + SCRAPE_TOKEN, "Bearer other"))) {
            assertEquals(403, mvc.perform(request).andReturn().getResponse().getStatus());
        }
        var scrape = mvc.perform(get("/actuator/prometheus").header("Authorization", "Bearer " + SCRAPE_TOKEN))
                .andReturn().getResponse();
        assertEquals(200, scrape.getStatus());
        assertTrue(scrape.getContentAsString().contains("jvm_memory_used_bytes"));
        assertTrue(scrape.getContentAsString().contains("http_server_requests_seconds_count"));
        assertTrue(scrape.getContentAsString().contains("teamai_analytics_sse_active"));
        assertFalse(scrape.getContentAsString().contains(SCRAPE_TOKEN));
        assertFalse(scrape.getContentAsString().contains(user.getId().toString()));
    }

    @Test
    void rejectionAndRequestLogShareGeneratedCorrelationWithoutRequestSecrets() throws Exception {
        var logger = (Logger) LoggerFactory.getLogger(RequestTelemetry.class);
        var sink = new ListAppender<ILoggingEvent>();
        sink.start();
        logger.addAppender(sink);
        try {
            var response = mvc.perform(get("/api/v1/users/me").queryParam("secret", "private_query_marker")
                    .header("Authorization", "Bearer private_header_marker")
                    .header("X-Correlation-ID", "untrusted_header_marker")).andReturn().getResponse();
            assertEquals(401, response.getStatus());
            var correlation = response.getHeader("X-Correlation-ID");
            assertEquals(correlation, json.readTree(response.getContentAsString()).path("correlationId").asString());
            var event = sink.list.getFirst();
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

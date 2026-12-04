package com.teamai.orchestrator.infrastructure.telemetry;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class RequestTelemetry extends OncePerRequestFilter {
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(RequestTelemetry.class);
    public static final String CORRELATION_KEY = "correlationId";

    public static org.slf4j.spi.LoggingEventBuilder correlation(org.slf4j.spi.LoggingEventBuilder event, Object fallback) {
        if (MDC.get(CORRELATION_KEY) == null && fallback != null) event.addKeyValue(CORRELATION_KEY, fallback);
        return event;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith(request.getContextPath() + "/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var correlation = UUID.randomUUID().toString();
        long started = System.nanoTime();
        response.setHeader("X-Correlation-ID", correlation);
        int status = 500;
        try (var scope = MDC.putCloseable(CORRELATION_KEY, correlation)) {
            try {
                chain.doFilter(request, response);
                status = response.getStatus();
            } finally {
                LOG.atInfo().addKeyValue("event", "request_finished")
                        .addKeyValue("status", status)
                        .addKeyValue("outcome", status >= 400 ? "rejected" : "accepted")
                        .addKeyValue("durationMs", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started))
                        .log("HTTP request settled");
            }
        }
    }
}

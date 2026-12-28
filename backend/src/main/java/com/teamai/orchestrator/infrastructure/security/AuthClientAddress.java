package com.teamai.orchestrator.infrastructure.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Collections;

/** Enable edge address attribution only when the backend is reachable exclusively through the trusted proxy. */
@Component
public class AuthClientAddress {
    private final boolean trustEdge;

    public AuthClientAddress(@Value("${app.security.trust-edge-client-ip:false}") boolean trustEdge) {
        this.trustEdge = trustEdge;
    }

    public String resolve(HttpServletRequest request) {
        if (trustEdge) {
            var headers = Collections.list(request.getHeaders("X-TeamAI-Client-IP"));
            if (headers.size() == 1 && headers.getFirst().matches("[0-9A-Fa-f:.]{1,45}"))
                return headers.getFirst();
        }
        return request.getRemoteAddr();
    }
}

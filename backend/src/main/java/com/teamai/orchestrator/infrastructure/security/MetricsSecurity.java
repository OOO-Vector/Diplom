package com.teamai.orchestrator.infrastructure.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "teamai.telemetry.metrics-enabled", havingValue = "true")
class MetricsSecurity {
    @Bean
    @Order(-1)
    SecurityFilterChain metrics(HttpSecurity http,
                                @Value("${teamai.telemetry.metrics-token:}") String token) throws Exception {
        if (!token.matches("[A-Za-z0-9_-]{43,128}")) {
            throw new IllegalArgumentException("A dedicated metrics credential is required");
        }
        byte[] expected = ("Bearer " + token).getBytes(StandardCharsets.US_ASCII);
        return http.securityMatcher("/actuator/**")
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .csrf(csrf -> csrf.disable())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, failure) -> response.setStatus(403))
                        .accessDeniedHandler((request, response, failure) -> response.setStatus(403)))
                .authorizeHttpRequests(auth -> auth.requestMatchers(HttpMethod.GET, "/actuator/prometheus")
                        .access((authentication, context) -> {
                            var headers = context.getRequest().getHeaders("Authorization");
                            if (!headers.hasMoreElements()) return new AuthorizationDecision(false);
                            String header = headers.nextElement();
                            return new AuthorizationDecision(!headers.hasMoreElements() && header.length() == expected.length
                                    && MessageDigest.isEqual(expected, header.getBytes(StandardCharsets.UTF_8)));
                        }).anyRequest().denyAll())
                .build();
    }
}

package com.teamai.orchestrator.ai;

import com.sun.net.httpserver.HttpServer;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

public final class SmartCampusFixture {
    private SmartCampusFixture() {}

    public static String read(String name) {
        try (var stream = SmartCampusFixture.class.getResourceAsStream("/ai/" + name)) {
            if (stream == null) throw new IOException("Missing SmartCampus fixture");
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static AiProviders.Result<AiProviders.Decomposition> generate(
            AiProviders.Specification spec, AiProviders.Budget budget, AiProviders.TokenUsage usage) throws AiProviders.Failure {
        byte[] response = JsonMapper.builder().build().writeValueAsBytes(Map.of(
                "model", "gpt-6-luna", "status", "completed",
                "usage", Map.of("input_tokens", 320, "output_tokens", 1540),
                "output", List.of(Map.of("type", "message", "role", "assistant", "status", "completed",
                        "content", List.of(Map.of("type", "output_text", "text", read("smartcampus-response.json")))))));
        HttpServer server;
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/v1/responses", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            var endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/responses");
            var client = new OpenAiResponses(endpoint, "fixture", "gpt-6-luna", "none");
            return new OpenAiGenerative().decompositionProvider(client, new MockEnvironment()).generate(spec, budget, usage);
        } finally {
            server.stop(0);
        }
    }
}

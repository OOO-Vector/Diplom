package com.teamai.orchestrator.github;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static com.teamai.orchestrator.github.GitHubClient.Reason.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class GitHubClientTests {
    private static final Instant NOW = Instant.parse("2026-01-03T10:00:00Z");
    private static final String ISSUE = """
            {"id":401,"number":25,"html_url":"https://github.com/campus/reserve/issues/25",
             "state":"open","updated_at":"2026-01-03T10:00:00Z"}
            """;
    private final HttpClient transport = mock(HttpClient.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final ArrayDeque<HttpResponse<byte[]>> replies = new ArrayDeque<>();
    private final List<HttpRequest> requests = new ArrayList<>();
    private final GitHubClient.Repository repo = new GitHubClient.Repository(55, 60, "campus", "reserve");
    private GitHubClient client;

    @BeforeEach void useFakeTransport() throws Exception {
        var builder = mock(HttpClient.Builder.class, RETURNS_SELF);
        when(builder.build()).thenReturn(transport);
        when(transport.sendAsync(any(), any(HttpResponse.BodyHandler.class))).thenAnswer(call -> {
            requests.add(call.getArgument(0));
            return CompletableFuture.completedFuture(replies.remove());
        });
        var keys = KeyPairGenerator.getInstance("RSA");
        keys.initialize(2048);
        try (var factory = mockStatic(HttpClient.class)) {
            factory.when(HttpClient::newBuilder).thenReturn(builder);
            client = new GitHubClient(json, Clock.fixed(NOW, ZoneOffset.UTC), URI.create("https://api.example.test"),
                    URI.create("https://oauth.example.test"), "73", "test-client", "fixture", "https://app.example.test/callback",
                    keys.generateKeyPair().getPrivate());
        }
    }

    @Test void oauthVerifiesAdminInstallationRepositoryAndIssuesWithoutCreating() {
        reply(200, "{\"access_token\":\"fixture_user\"}");
        reply(200, "{\"id\":12}");
        reply(200, "{\"installations\":[{\"id\":60}]}");
        reply(200, "{\"repositories\":[{\"id\":55,\"permissions\":{\"admin\":true}}]}");
        reply(200, """
                {"id":60,"app_id":73,"suspended_at":null,"permissions":{"issues":"write","metadata":"read"}}
                """);
        reply(201, "{\"token\":\"fixture_installation\"}");
        listed("campus", "reserve");
        reply(200, "{\"id\":55,\"has_issues\":true}");
        reply(200, "[]");

        assertThat(client.authorizationUrl("one two", "challenge")).contains("state=one+two", "code_challenge_method=S256");
        assertThat(client.verify("short-code", "verifier", 60, 55)).isEqualTo(repo);
        assertThat(requests).extracting(request -> request.uri().getPath()).containsExactly(
                "/login/oauth/access_token", "/user", "/user/installations", "/user/installations/60/repositories",
                "/app/installations/60", "/app/installations/60/access_tokens", "/installation/repositories",
                "/repos/campus/reserve", "/repos/campus/reserve/issues");
        assertThat(requests).filteredOn(request -> request.method().equals("POST")).hasSize(2);
        String signedJwt = requests.get(4).headers().firstValue("Authorization").orElseThrow().substring(7);
        var claims = json.readTree(java.util.Base64.getUrlDecoder().decode(signedJwt.split("\\.")[1]));
        assertThat(claims.path("iss").asString()).isEqualTo("73");
        assertThat(claims.path("exp").asLong()).isEqualTo(NOW.getEpochSecond() + 480);
        assertThat(requests.getLast().headers().firstValue("Authorization")).contains("Bearer fixture_installation");
    }

    @Test void oauthWithoutRepositoryAdminNeverMintsInstallationToken() {
        reply(200, "{\"access_token\":\"fixture_user\"}");
        reply(200, "{\"id\":12}");
        reply(200, "{\"installations\":[{\"id\":60}]}");
        reply(200, "{\"repositories\":[{\"id\":55,\"permissions\":{\"admin\":false}}]}");
        assertReason(FORBIDDEN, () -> client.verify("code", "verifier", 60, 55));
        assertThat(requests).hasSize(4);
    }

    @Test void repositoryBindingRejectsResponseFromDifferentIdAndUnsafePath() {
        listed("campus", "reserve");
        reply(200, "{\"id\":99,\"has_issues\":true}");
        assertReason(FORBIDDEN, () -> client.verifyRepository(repo, "fixture", deadline()));
        listed("campus", "..");
        assertReason(INVALID_RESPONSE, () -> client.verifyRepository(repo, "fixture", deadline()));
        assertThat(requests).extracting(request -> request.uri().getPath()).containsExactly(
                "/installation/repositories", "/repos/campus/reserve", "/installation/repositories");
    }

    @Test void exactMarkerMustComeFromThisAppAndCannotMatchMultipleIssues() {
        String marker = "reserved-marker";
        var array = json.createArrayNode();
        var correct = (tools.jackson.databind.node.ObjectNode) json.readTree(ISSUE);
        correct.put("body", "description\n\n" + marker).putObject("performed_via_github_app").put("id", "73");
        var pullRequest = correct.deepCopy();
        pullRequest.putObject("pull_request");
        array.add(pullRequest).add(correct);
        reply(200, array.toString());
        assertThat(client.match(repo, "fixture", marker, deadline())).isEqualTo(new GitHubClient.Match(issue(), false));

        array.add(correct);
        reply(200, array.toString());
        assertThat(client.match(repo, "fixture", marker, deadline())).isEqualTo(new GitHubClient.Match(null, true));

        correct.withObjectProperty("performed_via_github_app").put("id", "74");
        reply(200, json.createArrayNode().add(correct).toString());
        assertThat(client.match(repo, "fixture", marker, deadline())).isEqualTo(new GitHubClient.Match(null, true));
    }

    @Test void tenthFullPageDoesNotProveAbsenceOfRemoteCreation() {
        var fullPage = json.createArrayNode();
        for (int i = 0; i < 100; i++) fullPage.addObject().put("body", "unrelated");
        for (int i = 0; i < 10; i++) reply(200, fullPage.toString());
        assertThat(client.match(repo, "fixture", "marker", deadline())).isEqualTo(new GitHubClient.Match(null, true));
        assertThat(requests).hasSize(10);
        assertThat(requests.getLast().uri().getQuery()).contains("page=10");
    }

    @Test void blockedByUsesBlockedIssueAsEndpointAndBlockingIssueAsIdentity() {
        var blocked = new GitHubClient.Issue(402, 26, "fixture", "open", NOW);
        reply(200, "[{\"id\":402}]");
        reply(200, "[]");
        reply(201, "{\"id\":401}");

        assertThat(client.hasRelationship(repo, "fixture", "sub_issue", issue(), blocked, deadline())).isTrue();
        assertThat(client.hasRelationship(repo, "fixture", "blocked_by", issue(), blocked, deadline())).isFalse();
        client.link(repo, "fixture", "blocked_by", issue(), blocked, deadline());
        assertThat(requests).extracting(request -> request.uri().getPath()).containsExactly(
                "/repos/campus/reserve/issues/25/sub_issues", "/repos/campus/reserve/issues/26/dependencies/blocked_by",
                "/repos/campus/reserve/issues/26/dependencies/blocked_by");
        assertThat(requests.getLast().method()).isEqualTo("POST");
    }

    @ParameterizedTest
    @CsvSource({"422,REJECTED,true", "401,AUTHORIZATION,true", "403,FORBIDDEN,true", "410,NOT_FOUND,true",
            "429,RATE_LIMITED,true", "502,UNAVAILABLE,false"})
    void githubStatusControlsWhetherCreateWasDefinitivelyRejected(int status, GitHubClient.Reason expected, boolean definitive) {
        reply(status, "{}");
        assertThatThrownBy(() -> client.create(repo, "fixture", "Booking", "Body", deadline()))
                .isInstanceOfSatisfying(GitHubClient.Failure.class, failure -> {
                    assertThat(failure.reason).isEqualTo(expected);
                    assertThat(failure.definitiveRejection()).isEqualTo(definitive);
                });
    }

    @Test void createResponseMustProveIssueIdentityAndCanonicalRepository() {
        reply(201, ISSUE);
        assertThat(client.create(repo, "fixture", "Booking", "Body", deadline())).isEqualTo(issue());
        reply(200, ISSUE);
        assertReason(INVALID_RESPONSE, () -> client.get(repo, "fixture", 26, deadline()));
        reply(201, ISSUE.replace("/campus/reserve/", "/alien/repo/"));
        assertReason(INVALID_RESPONSE, () -> client.create(repo, "fixture", "Booking", "Body", deadline()));
        reply(201, ISSUE.replace("2026-01-03T10:00:00Z", "yesterday"));
        assertReason(INVALID_RESPONSE, () -> client.create(repo, "fixture", "Booking", "Body", deadline()));
    }

    private GitHubClient.Issue issue() {
        return new GitHubClient.Issue(401, 25, "https://github.com/campus/reserve/issues/25", "open", NOW);
    }

    private void listed(String owner, String name) {
        reply(200, """
                {"repositories":[{"id":55,"owner":{"login":"%s"},"name":"%s"}]}
                """.formatted(owner, name));
    }

    @SuppressWarnings("unchecked")
    private void reply(int status, String body) {
        HttpResponse<byte[]> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body.getBytes(StandardCharsets.UTF_8));
        when(response.headers()).thenReturn(HttpHeaders.of(Map.of(), (name, value) -> true));
        replies.add(response);
    }

    private static long deadline() {
        return System.nanoTime() + Duration.ofSeconds(10).toNanos();
    }

    private static void assertReason(GitHubClient.Reason reason, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(GitHubClient.Failure.class,
                failure -> assertThat(failure.reason).isEqualTo(reason));
    }
}

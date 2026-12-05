package com.teamai.orchestrator.github;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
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
    private static final String STATELESS_TOKEN = "ghs_73_eyJhbGciOiJSUzI1NiJ9.eyJpYXQiOjE3Njc0MzQ0MDB9.fixture_signature";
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

    @ParameterizedTest
    @ValueSource(strings = {"ghs_fixture_legacy_installation_token", STATELESS_TOKEN})
    void oauthVerifiesAdminInstallationRepositoryAndIssuesWithoutCreating(String installationToken) {
        userAuthorization("true");
        appInstallation();
        reply(201, json.writeValueAsString(Map.of("token",installationToken,"expires_at","2026-01-03T11:00:00Z",
                "permissions",Map.of("issues","write","metadata","read"))));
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
        assertThat(requests.subList(1,4)).allSatisfy(request ->
                assertThat(request.headers().firstValue("Authorization")).contains("Bearer fixture_user"));
        assertThat(requests.subList(6,9)).allSatisfy(request ->
                assertThat(request.headers().firstValue("Authorization")).contains("Bearer "+installationToken));
    }

    @ParameterizedTest
    @ValueSource(strings = {"false", "\"true\"", "1", "null"})
    void oauthWithoutRepositoryAdminNeverMintsInstallationToken(String admin) {
        userAuthorization(admin);
        assertReason(FORBIDDEN, () -> client.verify("code", "verifier", 60, 55));
        assertThat(requests).hasSize(4);
    }

    @Test void logsSafeStageAndCorrelationWhenMintedTokenFailsValidation() {
        userAuthorization("true");
        appInstallation();
        reply(201, "{\"token\":\"secret-response-value with whitespace\"}");
        assertDiagnostic(INVALID_RESPONSE, "INSTALLATION_TOKEN", 201, "INVALID_TOKEN");
        assertThat(requests).hasSize(6);
    }

    @Test void logsUpstreamStatusWithoutLoggingTheErrorResponse() {
        userAuthorization("true");
        reply(503, "{\"message\":\"secret-response-value\"}");
        assertDiagnostic(UNAVAILABLE, "APP_INSTALLATION", 503, null);
        assertThat(requests).hasSize(5);
    }

    @Test void timeoutOnALaterPageDoesNotInheritThePreviousHttpStatus() {
        reply(200, "{\"access_token\":\"fixture_user\"}");
        reply(200, "{\"id\":12}");
        var envelope = json.createObjectNode();
        var page = envelope.putArray("installations");
        for (int id = 100; id < 200; id++) page.addObject().put("id", id);
        reply(200, envelope.toString());
        doAnswer(call -> {
            requests.add(call.getArgument(0));
            if (!replies.isEmpty()) return CompletableFuture.completedFuture(replies.remove());
            return CompletableFuture.failedFuture(new java.net.http.HttpTimeoutException("secret-response-value"));
        }).when(transport).sendAsync(any(), any(HttpResponse.BodyHandler.class));

        assertDiagnostic(UNAVAILABLE, "USER_INSTALLATIONS", null, "DEADLINE_EXCEEDED");
        assertThat(requests.getLast().uri().getQuery()).contains("page=2");
    }

    @Test void usesOnlyTheDocumentedTokenFieldForEachCredential() {
        reply(200, "{\"token\":\"fixture_installation\"}");
        assertReason(INVALID_RESPONSE, () -> client.verify("code", "verifier", 60, 55));
        userAuthorization("true");
        appInstallation();
        reply(201, "{\"access_token\":\"fixture_user\"}");
        assertReason(INVALID_RESPONSE, () -> client.verify("code", "verifier", 60, 55));
    }

    private void assertDiagnostic(GitHubClient.Reason reason, String stage, Integer status, String detail) {
        var logger = (Logger) LoggerFactory.getLogger(GitHubClient.class);
        Level previous = logger.getLevel();
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);
        try (var ignored = MDC.putCloseable("correlationId", "a6fa855c-51f7-4e15-9011-77e2c34e39d3")) {
            assertReason(reason, () -> client.verify("test-oauth-code", "test-pkce-verifier", 60, 55));
            assertThat(appender.list.getFirst().getMessage()).isEqualTo("github.repository_verification");
            var event = appender.list.getLast();
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getMDCPropertyMap()).containsEntry("correlationId", "a6fa855c-51f7-4e15-9011-77e2c34e39d3");
            var fields = new java.util.HashMap<String,Object>();
            event.getKeyValuePairs().forEach(pair -> fields.put(pair.key, pair.value));
            assertThat(fields).containsEntry("failureReason", reason).containsEntry("verificationOutcome", "failed");
            if (status == null) assertThat(fields).doesNotContainKey("upstreamStatus");
            else assertThat(fields).containsEntry("upstreamStatus", status);
            assertThat(fields.get("verificationStage").toString()).isEqualTo(stage);
            assertThat((Long) fields.get("durationMs")).isGreaterThanOrEqualTo(0);
            if (detail == null) assertThat(fields).doesNotContainKey("failureDetail");
            else assertThat(fields.get("failureDetail").toString()).isEqualTo(detail);
            assertThat(appender.list).allSatisfy(entry -> {
                assertThat(entry.getThrowableProxy()).isNull();
                assertThat(entry.getFormattedMessage() + entry.getKeyValuePairs()).doesNotContain(
                        "secret-response-value", "fixture_user", "test-oauth-code", "test-pkce-verifier");
            });
        } finally {
            logger.setLevel(previous);
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    private void userAuthorization(String admin) {
        reply(200, "{\"access_token\":\"fixture_user\",\"token_type\":\"bearer\",\"scope\":\"\"}");
        reply(200, "{\"id\":12,\"login\":\"reviewer\"}");
        reply(200, "{\"total_count\":1,\"installations\":[{\"id\":60,\"app_id\":73}]}");
        reply(200, """
                {"total_count":1,"repositories":[{"id":55,"name":"reserve",
                "permissions":{"admin":%s,"maintain":true,"push":true,"triage":true,"pull":true}}]}
                """.formatted(admin));
    }

    private void appInstallation() {
        reply(200, """
                {"id":60,"app_id":73,"suspended_at":null,"repository_selection":"selected",
                 "permissions":{"issues":"write","metadata":"read"}}
                """);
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

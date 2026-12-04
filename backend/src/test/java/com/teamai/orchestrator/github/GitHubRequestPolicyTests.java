package com.teamai.orchestrator.github;

import com.teamai.orchestrator.core.application.CoreException;
import com.teamai.orchestrator.infrastructure.security.ApiProblems;
import com.teamai.orchestrator.operations.OperationView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class GitHubRequestPolicyTests {
    private static final String KEY = "fixture-github-request";
    private final UUID project = UUID.randomUUID(), backlog = UUID.randomUUID(), task = UUID.randomUUID();
    private final JsonMapper json = JsonMapper.builder().build();
    private final GitHubConnections connections = mock(GitHubConnections.class);
    private final GitHubPublications publications = mock(GitHubPublications.class);
    private final GitHubController controller = new GitHubController(connections, publications, json, mock(ApiProblems.class));

    @Test void oauthUsesLosslessDecimalIdsAndSetsNoStore() throws Exception {
        var responseBody = new GitHubConnections.Authorization("https://fixture.example.test/oauth", Instant.EPOCH);
        when(connections.begin(project, "replace", 9223372036854775807L, 123, "\"4\"")).thenReturn(responseBody);
        var result = controller.authorize(project, "\"4\"", request("""
                {"intent":"replace","installationId":"9223372036854775807","repositoryId":"123"}
                """));
        assertThat(result.getBody()).isSameAs(responseBody);
        assertThat(result.getHeaders().getCacheControl()).isEqualTo("no-store");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"9223372036854775808\"", "\"001\"", "12", "\"-1\"", "\"0\""})
    void unsafeDecimalsCannotAuthorizeWrongInstallation(String raw) {
        var payload = """
                {"intent":"connect","installationId":%s,"repositoryId":"123"}
                """.formatted(raw);
        assertBad(() -> controller.authorize(project, null, request(payload)));
        verifyNoInteractions(connections);
    }

    @Test void connectionCompletionPreservesStoredReplayStatusAndRevision() throws Exception {
        var body = request("{\"state\":\"state\",\"code\":\"code\"}");
        when(connections.complete(project, "connect", null, KEY, "code", "state"))
                .thenReturn(new GitHubConnections.Outcome(201, json.readTree("{\"revision\":1}")));
        var response = controller.connect(project, KEY, body);
        assertThat(response.getHeaders().getETag()).isEqualTo("\"1\"");
        assertThat(response.getHeaders().getLocation().getPath()).endsWith("/github/connection");

        when(connections.complete(project, "replace", "\"1\"", KEY, "code", "state"))
                .thenReturn(new GitHubConnections.Outcome(403, json.readTree("{\"code\":\"GITHUB_REPOSITORY_FORBIDDEN\"}")));
        var failed = controller.replace(project, "\"1\"", KEY, request("{\"state\":\"state\",\"code\":\"code\"}"));
        assertThat(failed.getStatusCode().value()).isEqualTo(403);
        assertThat(failed.getHeaders().getContentType()).hasToString("application/problem+json");
        assertThat(failed.getHeaders().getETag()).isNull();
    }

    @Test void publicationAndBulkReconciliationReturnAsynchronousOperationReference() throws Exception {
        var id = UUID.randomUUID();
        var job = mock(OperationView.class);
        when(job.id()).thenReturn(id);
        when(publications.publish(project, backlog, List.of(task), "\"8\"", KEY)).thenReturn(job);
        when(publications.reconcile(project, null, KEY)).thenReturn(job);
        var payload = "{\"backlogId\":\"%s\",\"taskIds\":[\"%s\"]}";
        var publication = controller.publish(project, "\"8\"", KEY, request(payload.formatted(backlog, task)));
        var reconciliation = controller.reconcile(project, KEY, request("{}"));
        assertThat(publication.getHeaders().getLocation()).isEqualTo(reconciliation.getHeaders().getLocation());
        assertThat(publication.getHeaders().getLocation().getPath()).endsWith("/operations/" + id);
        assertBad(() -> controller.publish(project, "\"8\"", KEY, request(payload.formatted(backlog, "1-1-1-1-1"))));
    }

    private static MockHttpServletRequest request(String payload) {
        var request = new MockHttpServletRequest();
        request.setContent(payload.getBytes(StandardCharsets.UTF_8));
        return request;
    }

    private static void assertBad(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(CoreException.class, failure -> assertThat(failure.status()).isEqualTo(400));
    }
}

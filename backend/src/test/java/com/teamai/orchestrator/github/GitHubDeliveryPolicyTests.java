package com.teamai.orchestrator.github;

import com.teamai.orchestrator.JdbcRows;
import com.teamai.orchestrator.core.application.CoreException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

import static org.mockito.Mockito.*;

class GitHubDeliveryPolicyTests {
    private final UUID delivery = UUID.randomUUID(), project = UUID.randomUUID();
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final GitHubWebhook.Deliveries ledger = new GitHubWebhook.Deliveries(db);
    private final GitHubWebhook webhook = new GitHubWebhook(JsonMapper.builder().build(), ledger);

    @Test void verifiedIssueDeliveryUsesExactBindingAndMonotonicRemoteTimestamp() throws Exception {
        var when = Instant.parse("2026-03-01T10:00:00Z");
        var request = request("""
                {"action":"closed","repository":{"id":100},"installation":{"id":200},
                 "issue":{"id":345,"state":"closed","updated_at":"2026-03-01T10:00:00Z"}}
                """);
        when(db.update(contains("INSERT INTO github_webhook_deliveries"), eq(delivery), eq("issues"), any(byte[].class)))
                .thenReturn(1);
        var row = mock(ResultSet.class);
        when(row.getObject(1, UUID.class)).thenReturn(project);
        JdbcRows.query(db, "SELECT project_id FROM github_connections", row);

        var response = webhook.receive(request);
        assertThat(response.getStatusCode().value()).isEqualTo(204);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        var order = inOrder(db);
        order.verify(db).query(contains("SELECT id FROM projects WHERE id=? FOR UPDATE"),
                any(org.springframework.jdbc.core.RowMapper.class), eq(project));
        order.verify(db).update(contains("i.remote_updated_at<=?"), eq("closed"), eq(Timestamp.from(when)),
                eq(project), eq(100L), eq(200L), eq(345L), eq(Timestamp.from(when)));
    }

    @Test void duplicateSameDigestDoesNotDecodeAndChangedDigestIsConflict() {
        var digest = new byte[]{1, 2, 3};
        when(db.queryForObject(contains("SELECT content_digest"), eq(byte[].class), eq(delivery))).thenReturn(digest);
        when(db.queryForObject(contains("SELECT event_name"), eq(String.class), eq(delivery))).thenReturn("issues");
        @SuppressWarnings("unchecked")
        java.util.function.Supplier<GitHubWebhook.Change> decode = mock(java.util.function.Supplier.class);
        ledger.accept(delivery, "issues", digest.clone(), decode);
        assertThatThrownBy(() -> ledger.accept(delivery, "issues", new byte[]{1, 2, 4}, decode))
                .isInstanceOfSatisfying(CoreException.class, failure -> assertThat(failure.code()).isEqualTo("DELIVERY_ID_CONFLICT"));
        verifyNoInteractions(decode);
    }

    @Test void validUnrelatedActionIsAcknowledgedWithoutMappingWrite() {
        var request = request("{\"action\":\"assigned\"}");
        when(db.update(contains("INSERT INTO github_webhook_deliveries"), eq(delivery), eq("issues"), any(byte[].class)))
                .thenReturn(1);
        assertThat(webhook.receive(request).getStatusCode().value()).isEqualTo(204);
        verify(db, never()).update(contains("UPDATE github_issues"), any(Object[].class));
    }

    @Test void unsignedAndInvalidPayloadsNeverUpdateMappings() {
        var unchecked = request("{}");
        unchecked.removeAttribute(GitHubWebhook.class.getName() + ".verifiedBody");
        assertThatThrownBy(() -> webhook.receive(unchecked)).isInstanceOfSatisfying(CoreException.class,
                failure -> assertThat(failure.code()).isEqualTo("INVALID_SIGNATURE"));
        verifyNoInteractions(db);

        when(db.update(contains("INSERT INTO github_webhook_deliveries"), eq(delivery), eq("issues"), any(byte[].class)))
                .thenReturn(1);
        assertThatThrownBy(() -> webhook.receive(request("{\"action\":\"closed\",\"action\":\"opened\"}")))
                .isInstanceOfSatisfying(CoreException.class, failure -> assertThat(failure.status()).isEqualTo(400));
        verify(db, never()).update(contains("UPDATE github_issues"), any(Object[].class));
    }

    private MockHttpServletRequest request(String payload) {
        var request = new MockHttpServletRequest();
        request.addHeader("X-GitHub-Delivery", delivery.toString());
        request.addHeader("X-GitHub-Event", "issues");
        request.setAttribute(GitHubWebhook.class.getName() + ".verifiedBody", payload.getBytes(StandardCharsets.UTF_8));
        return request;
    }
}

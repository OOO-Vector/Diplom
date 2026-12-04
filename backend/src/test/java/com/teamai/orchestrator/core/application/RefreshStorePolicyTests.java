package com.teamai.orchestrator.core.application;

import com.teamai.orchestrator.JdbcRows;
import com.teamai.orchestrator.core.persistence.RefreshSessionStore;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.Mockito.*;

class RefreshStorePolicyTests {
    private final Instant issued = Instant.parse("2026-03-01T10:00:00Z");
    private final Instant expiry = issued.plusSeconds(7 * 86400L);
    private final UUID user = UUID.randomUUID(), family = UUID.randomUUID(), generation = UUID.randomUUID();
    private final byte[] digest = new byte[32];
    private final RefreshSessionStore.Family original = new RefreshSessionStore.Family(family, user, issued, expiry, null);
    private final RefreshSessionStore.Generation previous = new RefreshSessionStore.Generation(generation, issued, null, null);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RefreshSessionStore store = new RefreshSessionStore(db);

    @Test void issuanceUsesOneFamilyAndPersistsOnlyDigest() {
        var familyId = org.mockito.ArgumentCaptor.forClass(UUID.class);
        store.insert(user, digest, issued, expiry);
        var order = inOrder(db);
        order.verify(db).update(startsWith("insert into refresh_token_families"), familyId.capture(), eq(user),
                eq(Timestamp.from(issued)), eq(Timestamp.from(expiry)));
        order.verify(db).update(contains("insert into refresh_sessions"), any(UUID.class), eq(familyId.getValue()),
                eq(Timestamp.from(issued)), eq(Timestamp.from(expiry)), aryEq(digest), eq(Timestamp.from(issued)));
    }

    @Test void rotationPreservesAbsoluteExpiryAndLinksExactReplacementOnlyAfterConsume() {
        var replacement = org.mockito.ArgumentCaptor.forClass(UUID.class);
        var now = issued.plusSeconds(86400);
        when(db.update(contains("consumed_at is null and revoked_at is null"), eq(Timestamp.from(now)), any(UUID.class),
                eq(generation), eq(family))).thenReturn(1);
        store.rotate(original, previous, digest, now);
        var order = inOrder(db);
        order.verify(db).update(contains("replacement_id = ?"), eq(Timestamp.from(now)), replacement.capture(),
                eq(generation), eq(family));
        order.verify(db).update(contains("insert into refresh_sessions"), eq(replacement.getValue()), eq(family),
                eq(Timestamp.from(issued)), eq(Timestamp.from(expiry)), aryEq(digest), eq(Timestamp.from(now)));
    }

    @Test void staleGenerationCannotCreateReplacementAndClockRollbackCannotEraseRevocation() {
        assertThatThrownBy(() -> store.rotate(original, previous, digest, issued.plusSeconds(1)))
                .isInstanceOf(IllegalStateException.class);
        verify(db, never()).update(contains("insert into refresh_sessions"), any(Object[].class));
        store.revoke(original, issued.minusSeconds(1));
        verify(db).update(contains("and revoked_at is null"), eq(Timestamp.from(issued)), eq(family));
    }

    @Test void lockResolvesStableFamilyAndPreservesOriginalRevocation() throws Exception {
        var row = mock(ResultSet.class);
        var revoked = issued.plusSeconds(60);
        when(row.getObject("id", UUID.class)).thenReturn(family);
        when(row.getObject("user_id", UUID.class)).thenReturn(user);
        when(row.getTimestamp("issued_at")).thenReturn(Timestamp.from(issued));
        when(row.getTimestamp("expires_at")).thenReturn(Timestamp.from(expiry));
        when(row.getTimestamp("revoked_at")).thenReturn(Timestamp.from(revoked));
        JdbcRows.query(db, "for update of f", row);
        assertThat(store.lockFamily(digest)).contains(new RefreshSessionStore.Family(family, user, issued, expiry, revoked));
    }
}

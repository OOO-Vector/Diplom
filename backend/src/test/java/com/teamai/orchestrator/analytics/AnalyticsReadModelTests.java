package com.teamai.orchestrator.analytics;

import com.teamai.orchestrator.core.application.CoreException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AnalyticsReadModelTests {
    private final UUID project = UUID.randomUUID(), actor = UUID.randomUUID();
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AnalyticsReadModel analytics = new AnalyticsReadModel(db);
    private final AnalyticsWindow window = new AnalyticsWindow(Instant.EPOCH, Instant.EPOCH.plusSeconds(60));

    @Test void foreignProjectCannotReadTheRevisionOrAnyFacts() {
        when(db.queryForObject(anyString(), eq(Boolean.class), eq(project), eq(actor))).thenReturn(false);
        assertEquals(404, assertThrows(CoreException.class, () -> analytics.snapshot(project, actor, window)).status());
        verify(db).queryForObject(anyString(), eq(Boolean.class), eq(project), eq(actor));
        verifyNoMoreInteractions(db);
    }

    @Test void representsMissingMeasurementsAndEmptyDenominatorsSeparatelyFromZero() throws Exception {
        var row = mock(ResultSet.class);
        when(row.getLong("total")).thenReturn(0L);
        var snapshot = snapshot(row);
        assertEquals(Instant.EPOCH, snapshot.asOf());
        assertNull(snapshot.operationTotals().successRate());
        assertNull(snapshot.operationTotals().inputTokens().value());
        assertNull(snapshot.finalReviews().accepted().ratio());
        assertTrue(snapshot.operations().isEmpty());
    }

    @Test void measuredZeroTokensRemainVisibleAndRatiosUseAllTerminalOperations() throws Exception {
        var row = mock(ResultSet.class);
        when(row.getLong("total")).thenReturn(4L);
        when(row.getLong("completed")).thenReturn(3L);
        when(row.getLong("inputs")).thenReturn(1L);
        when(row.getObject("input_sum")).thenReturn(0L);
        when(row.getLong("accepted")).thenReturn(3L);
        var snapshot = snapshot(row);
        assertEquals(0.75, snapshot.operationTotals().successRate());
        assertEquals(1, snapshot.operationTotals().failed());
        assertEquals(new AnalyticsSnapshot.Measurement(0L, 1, 3), snapshot.operationTotals().inputTokens());
        assertEquals(new AnalyticsSnapshot.Measurement(null, 0, 4), snapshot.operationTotals().outputTokens());
        assertEquals(0.75, snapshot.finalReviews().accepted().ratio());
    }

    private AnalyticsSnapshot snapshot(ResultSet row) {
        when(db.queryForObject(anyString(), eq(Boolean.class), eq(project), eq(actor))).thenReturn(true);
        when(db.query(startsWith("SELECT revision"), any(RowMapper.class), eq(project))).thenReturn(List.of());
        when(db.query(startsWith("SELECT operation_type"), any(RowMapper.class), eq(project), eq(window.lower()), eq(window.upper())))
                .thenAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)));
        when(db.queryForObject(startsWith("SELECT count(*)"), any(RowMapper.class),
                eq(project), eq(window.lower()), eq(window.upper())))
                .thenAnswer(call -> call.<RowMapper<?>>getArgument(1).mapRow(row, 0));
        return analytics.snapshot(project, actor, window);
    }
}

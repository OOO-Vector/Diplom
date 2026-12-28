package com.teamai.orchestrator.analytics;

import com.teamai.orchestrator.core.application.CoreException;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AnalyticsContractTests {
    @Test void rangesAreUtcBoundedAndDoNotRoundAnInstantDown() {
        var range=AnalyticsWindow.parse("2026-01-02T03:04:05.000000001+02:00","2026-01-02T01:04:06Z");
        assertEquals(Instant.parse("2026-01-02T01:04:05.000000001Z"),range.from());
        assertEquals(Instant.parse("2026-01-02T01:04:05.000001Z"),range.lower().toInstant());
        assertEquals(range.to(),range.upper().toInstant());
        for (String end:new String[]{"2026-01-01","2026-02-31T00:00:00Z","2025-01-01T00:00:00Z","2028-01-01T00:00:00Z"})
            assertEquals(400,assertThrows(CoreException.class,()->AnalyticsWindow.parse("2026-01-01T00:00:00Z",end)).status());
    }

    @Test void cursorsCannotMoveAcrossProjectsOrOverflow() {
        UUID project=UUID.randomUUID();
        assertEquals(0,AnalyticsSubscriptions.cursor(project,project+":0"));
        assertEquals(Long.MAX_VALUE,AnalyticsSubscriptions.cursor(project,project+":"+Long.MAX_VALUE));
        for (String invalid:new String[]{"",project+":01",project+":-1",project+":9223372036854775808",UUID.randomUUID()+":1"})
            assertThrows(CoreException.class,()->AnalyticsSubscriptions.cursor(project,invalid));
    }
}

package com.teamai.orchestrator.analytics;

import com.teamai.orchestrator.core.application.CoreException;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

record AnalyticsWindow(Instant from,Instant to) {
    private static final String DATE_TIME="\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?(?:Z|[+-]\\d{2}:\\d{2})";

    static AnalyticsWindow parse(String from,String to) {
        try {
            if (!from.matches(DATE_TIME) || !to.matches(DATE_TIME)) throw CoreException.invalid();
            Instant start=OffsetDateTime.parse(from).toInstant(),end=OffsetDateTime.parse(to).toInstant();
            var span=Duration.between(start,end);
            if (span.isZero() || span.isNegative() || span.compareTo(Duration.ofDays(366))>0)
                throw CoreException.invalid();
            return new AnalyticsWindow(start,end);
        } catch (DateTimeParseException e) {
            throw CoreException.invalid();
        }
    }

    // PostgreSQL instants have microsecond precision. Both half-open bounds round up.
    OffsetDateTime lower() { return sqlBound(from); }
    OffsetDateTime upper() { return sqlBound(to); }

    private static OffsetDateTime sqlBound(Instant value) {
        return value.plusNanos((1000-value.getNano()%1000)%1000).atOffset(java.time.ZoneOffset.UTC);
    }
}

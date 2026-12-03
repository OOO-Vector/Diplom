package com.teamai.orchestrator.analytics;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record AnalyticsSnapshot(Instant from,Instant to,Instant asOf,long revision,int pollAfterSeconds,
                                List<Operations> operations,OperationsTotals operationTotals,Reviews finalReviews,
                                List<Bucket> daily) {
    public record Measurement(Number value,long measuredCount,long missingCount) {}
    public record Ratio(long count,Double ratio) {}
    public record Operations(String type,long completed,long failed,Measurement meanDurationMs,
                             Measurement medianDurationMs,Measurement inputTokens,Measurement outputTokens) {}
    public record OperationsTotals(long denominator,long completed,long failed,Double successRate,
                                   Measurement meanDurationMs,Measurement medianDurationMs,
                                   Measurement inputTokens,Measurement outputTokens) {}
    public record Reviews(long denominator,Ratio accepted,Ratio modified,Ratio rejected,
                          Measurement correctionsCount,Measurement meanActiveReviewMs) {}
    public record Bucket(LocalDate day,long completed,long failed,long accepted,long modified,long rejected) {}
}

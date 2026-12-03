package com.teamai.orchestrator.analytics;

import com.teamai.orchestrator.core.application.CoreException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static com.teamai.orchestrator.analytics.AnalyticsSnapshot.*;

@Service
class AnalyticsReadModel {
    private static final String AUTHORIZED="""
        SELECT EXISTS(SELECT 1 FROM project_members m JOIN users u ON u.id=m.user_id
         WHERE m.project_id=? AND m.user_id=? AND u.is_active)
        """;
    private static final String OPERATIONS="""
        SELECT operation_type, count(*) total,count(*) FILTER (WHERE completed) completed,
          count(duration_ms) durations,avg(duration_ms)::double precision mean,
          percentile_cont(0.5) WITHIN GROUP (ORDER BY duration_ms) median,
          count(input_tokens) inputs,sum(input_tokens) input_sum,count(output_tokens) outputs,sum(output_tokens) output_sum
        FROM analytics_operation_facts WHERE project_id=? AND finished_at>=? AND finished_at<?
        GROUP BY GROUPING SETS ((),(operation_type)) ORDER BY operation_type NULLS FIRST
        """;
    private static final String REVIEWS="""
        SELECT count(*) total,count(*) FILTER (WHERE outcome='accepted') accepted,
          count(*) FILTER (WHERE outcome='modified') modified,count(*) FILTER (WHERE outcome='rejected') rejected,
          count(corrections_count) corrections,sum(corrections_count) correction_sum,
          count(active_review_ms) active,avg(active_review_ms)::double precision active_mean
        FROM analytics_review_facts WHERE project_id=? AND reviewed_at>=? AND reviewed_at<? AND outcome<>'invalidated'
        """;
    private static final String DAILY="""
        SELECT utc_day,sum(completed)::bigint completed,sum(failed)::bigint failed,
          sum(accepted)::bigint accepted,sum(modified)::bigint modified,sum(rejected)::bigint rejected FROM (
            SELECT (finished_at AT TIME ZONE 'UTC')::date AS utc_day,
              count(*) FILTER (WHERE completed) completed,count(*) FILTER (WHERE NOT completed) failed,
              0 accepted,0 modified,0 rejected
            FROM analytics_operation_facts WHERE project_id=? AND finished_at>=? AND finished_at<? GROUP BY 1
            UNION ALL
            SELECT (reviewed_at AT TIME ZONE 'UTC')::date AS utc_day,0,0,
              count(*) FILTER (WHERE outcome='accepted'),count(*) FILTER (WHERE outcome='modified'),
              count(*) FILTER (WHERE outcome='rejected')
            FROM analytics_review_facts WHERE project_id=? AND reviewed_at>=? AND reviewed_at<? AND outcome<>'invalidated' GROUP BY 1
        ) daily GROUP BY utc_day ORDER BY utc_day
        """;
    record Revision(long number,Instant asOf) {}
    private record OperationRow(long total,Operations summary) {}
    private final JdbcTemplate db;

    AnalyticsReadModel(JdbcTemplate db) { this.db=db; }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=4)
    public AnalyticsSnapshot snapshot(UUID project,UUID actor,AnalyticsWindow window) {
        authorize(project,actor);
        var revision=revision(project);
        var rows=db.query(OPERATIONS,(r,n)->operation(r),project,window.lower(),window.upper());
        var first=rows.getFirst();
        var summary=first.summary();
        var totals=new OperationsTotals(first.total(),summary.completed(),summary.failed(),
                ratio(summary.completed(),first.total()),summary.meanDurationMs(),summary.medianDurationMs(),
                summary.inputTokens(),summary.outputTokens());
        var reviews=db.queryForObject(REVIEWS,(r,n)->review(r),project,window.lower(),window.upper());
        List<Bucket> daily=db.query(DAILY,(r,n)->new Bucket(r.getObject("utc_day",LocalDate.class),r.getLong("completed"),
                r.getLong("failed"),r.getLong("accepted"),r.getLong("modified"),r.getLong("rejected")),
                project,window.lower(),window.upper(),project,window.lower(),window.upper());
        return new AnalyticsSnapshot(window.from(),window.to(),revision.asOf(),revision.number(),4,
                rows.stream().skip(1).map(OperationRow::summary).toList(),totals,reviews,daily);
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public long authorizedRevision(UUID project,UUID actor) {
        authorize(project,actor);
        return revision(project).number();
    }

    private void authorize(UUID project,UUID actor) {
        if (!Boolean.TRUE.equals(db.queryForObject(AUTHORIZED,Boolean.class,project,actor)))
            throw CoreException.missing();
    }

    private Revision revision(UUID project) {
        return db.query("SELECT revision,projected_at FROM analytics_revisions WHERE project_id=?",
                (r,n)->new Revision(r.getLong(1),r.getTimestamp(2).toInstant()),project)
                .stream().findFirst().orElseGet(()->new Revision(0,Instant.EPOCH));
    }

    private static OperationRow operation(ResultSet r) throws SQLException {
        long total=r.getLong("total"), completed=r.getLong("completed"), durations=r.getLong("durations");
        return new OperationRow(total,new Operations(r.getString("operation_type"),completed,total-completed,
                measurement(r,"mean",durations,total),measurement(r,"median",durations,total),
                measurement(r,"input_sum",r.getLong("inputs"),total),
                measurement(r,"output_sum",r.getLong("outputs"),total)));
    }

    private static Reviews review(ResultSet r) throws SQLException {
        long total=r.getLong("total");
        return new Reviews(total,outcome(r.getLong("accepted"),total),outcome(r.getLong("modified"),total),
                outcome(r.getLong("rejected"),total),measurement(r,"correction_sum",r.getLong("corrections"),total),
                measurement(r,"active_mean",r.getLong("active"),total));
    }

    private static Measurement measurement(ResultSet r,String column,long measured,long total) throws SQLException {
        return new Measurement((Number)r.getObject(column),measured,total-measured);
    }

    private static Ratio outcome(long value,long total) { return new Ratio(value,ratio(value,total)); }
    private static Double ratio(long value,long total) { return total==0?null:(double)value/total; }
}

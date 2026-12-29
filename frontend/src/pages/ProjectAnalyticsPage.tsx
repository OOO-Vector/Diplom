import { useState } from "react";
import { useParams } from "react-router-dom";
import { useAccount } from "../features/account/useAccount";
import {
  DAY_MS as dayMs,
  dayString as date,
} from "../features/projects/model/analyticsRange";
import { useAnalyticsRange } from "../features/projects/model/useAnalyticsRange";
import { useProjectAnalytics } from "../features/projects/model/projectAnalytics";
import { DateRangePicker } from "../features/projects/ui/DateRangePicker";
import "./ProjectAnalyticsPage.css";

const ratio = (value: number | null) =>
  value === null ? "N/A" : (value * 100).toFixed(1) + "%";
const dailyOutcomes = [
  "completed",
  "failed",
  "accepted",
  "modified",
  "rejected",
] as const;

function Measurement({
  label,
  item,
  duration = false,
}: {
  label: string;
  item: { value: number | null; measuredCount: number; missingCount: number };
  duration?: boolean;
}) {
  return (
    <div>
      <dt>{label}</dt>
      <dd title="Unrecorded measurements are excluded">
        {item.value === null
          ? "N/A"
          : duration
            ? (item.value / 1000).toFixed(2) + " s"
            : item.value}
        <small>
          {" "}
          · {item.measuredCount} measured, {item.missingCount} missing
        </small>
      </dd>
    </div>
  );
}

export default function ProjectAnalyticsPage() {
  const { projectId = "" } = useParams();
  const account = useAccount();
  const { selected, apply } = useAnalyticsRange(account?.id, projectId);
  const [retry, setRetry] = useState(0);
  const state = useProjectAnalytics(
    projectId,
    new Date(selected.start).toISOString(),
    new Date(Date.parse(selected.end) + dayMs).toISOString(),
    retry,
  );
  const data = state.data;
  const operations = data?.operationTotals;
  const reviews = data?.finalReviews;
  const daily = new Map(data?.daily.map((bucket) => [bucket.day, bucket]));
  const maxima = dailyOutcomes.map((key) =>
    (data?.daily ?? []).reduce((max, bucket) => Math.max(max, bucket[key]), 1),
  );
  const days = data
    ? Array.from(
        {
          length:
            (Date.parse(selected.end) - Date.parse(selected.start)) / dayMs + 1,
        },
        (_, index) => date(Date.parse(selected.start) + index * dayMs),
      )
    : [];

  return (
    <section className="project-analytics">
      <header className="analytics-heading">
        <h1 className="page-title">Real-time analytics</h1>
        <p>AI operations and human reviews for this project.</p>
      </header>
      <div className="project-analytics__scroll">
        <DateRangePicker value={selected} onChange={apply} />
        <p
          role="status"
          className="analytics-connection status-pill"
          data-status={state.status}
          data-tone={
            state.status === "live"
              ? "success"
              : state.status === "unavailable"
                ? "danger"
                : state.status === "disconnected"
                  ? "warning"
                  : undefined
          }
        >
          {
            {
              loading: "Loading analytics…",
              connecting: "Connecting to live updates…",
              live: "Live updates connected",
              unavailable: state.error,
              disconnected: data
                ? "Connection lost. Showing the last snapshot. Reconnecting…"
                : "Analytics unavailable. Reconnecting…",
            }[state.status]
          }
        </p>
        {state.status === "disconnected" && !data && (
          <button
            className="button button--secondary"
            onClick={() => setRetry((value) => value + 1)}
          >
            Retry now
          </button>
        )}
        {data && operations && reviews && (
          <>
            {data.revision > 0 && (
              <p>
                Last update{" "}
                <time dateTime={data.asOf}>
                  {new Date(data.asOf).toLocaleString()}
                </time>
              </p>
            )}
            {operations.denominator === 0 && reviews.denominator === 0 && (
              <p className="workspace-empty">
                No AI operations or final reviews in this range.
              </p>
            )}
            <h2>AI operations ({operations.denominator})</h2>
            <dl className="project-analytics__metrics analytics-totals">
              <div>
                <dt>Completed</dt>
                <dd>{operations.completed}</dd>
              </div>
              <div>
                <dt>Failed</dt>
                <dd>{operations.failed}</dd>
              </div>
              <div>
                <dt>Success rate</dt>
                <dd>{ratio(operations.successRate)}</dd>
              </div>
            </dl>
            <dl className="project-analytics__metrics">
              <Measurement
                label="Mean duration"
                item={operations.meanDurationMs}
                duration
              />
              <Measurement
                label="Median duration"
                item={operations.medianDurationMs}
                duration
              />
              <Measurement label="Input tokens" item={operations.inputTokens} />
              <Measurement
                label="Output tokens"
                item={operations.outputTokens}
              />
            </dl>
            {data.operations.length > 0 && (
              <details>
                <summary>Breakdown by operation type</summary>
                {data.operations.map((operation) => (
                  <section key={operation.type}>
                    <h3>{operation.type.replaceAll("_", " ")}</h3>
                    <p>
                      {operation.completed} completed · {operation.failed}{" "}
                      failed
                    </p>
                    <dl className="project-analytics__metrics">
                      <Measurement
                        label="Mean duration"
                        item={operation.meanDurationMs}
                        duration
                      />
                      <Measurement
                        label="Median duration"
                        item={operation.medianDurationMs}
                        duration
                      />
                      <Measurement
                        label="Input tokens"
                        item={operation.inputTokens}
                      />
                      <Measurement
                        label="Output tokens"
                        item={operation.outputTokens}
                      />
                    </dl>
                  </section>
                ))}
              </details>
            )}
            <h2>Final reviews ({reviews.denominator})</h2>
            <p>
              {(["accepted", "modified", "rejected"] as const)
                .map(
                  (key) =>
                    reviews[key].count +
                    " " +
                    key +
                    " (" +
                    ratio(reviews[key].ratio) +
                    ")",
                )
                .join(" · ")}
            </p>
            <dl className="project-analytics__metrics">
              <Measurement
                label="Corrections"
                item={reviews.correctionsCount}
              />
              <Measurement
                label="Mean active review time"
                item={reviews.meanActiveReviewMs}
                duration
              />
            </dl>
            <h2>Daily activity (UTC)</h2>
            <div
              className="analytics-chart"
              role="region"
              aria-label="Daily activity data"
              tabIndex={0}
            >
              <table>
                <thead>
                  <tr>
                    <th scope="col">Date</th>
                    {[
                      "Completed",
                      "Failed",
                      "Accepted",
                      "Modified",
                      "Rejected",
                    ].map((label) => (
                      <th scope="col" key={label}>
                        {label}
                      </th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {days.map((day) => (
                    <tr key={day}>
                      <th scope="row">{day}</th>
                      {dailyOutcomes.map((key, index) => {
                        const value = daily.get(day)?.[key];
                        return (
                          <td key={key}>
                            {value === undefined ? (
                              "—"
                            ) : (
                              <>
                                <meter
                                  min={0}
                                  max={maxima[index]}
                                  value={value}
                                  aria-label={key}
                                />{" "}
                                {value}
                              </>
                            )}
                          </td>
                        );
                      })}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </>
        )}
      </div>
    </section>
  );
}

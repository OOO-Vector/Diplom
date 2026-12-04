import { useState } from "react";
import { useParams } from "react-router-dom";
import { useProjectAnalytics } from "../features/projects/model/projectAnalytics";
import "./ProjectAnalyticsPage.css";

const dayMs = 86_400_000;
const date = (time: number) => new Date(time).toISOString().slice(0, 10);
const ratio = (value: number | null) =>
  value === null ? "N/A" : (value * 100).toFixed(1) + "%";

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
  const [range, setRange] = useState(() => {
    const now = Date.now();
    return { start: date(now - 29 * dayMs), end: date(now) };
  });
  const [selected, setSelected] = useState(range);
  const [retry, setRetry] = useState(0);
  const from = Date.parse(range.start);
  const to = Date.parse(range.end) + dayMs;
  const valid = to > from && to - from <= 366 * dayMs;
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
      <h1>Real-time analytics</h1>
      <div className="project-analytics__scroll">
        <form
          className="analytics-range"
          onSubmit={(event) => {
            event.preventDefault();
            if (valid) setSelected(range);
          }}
        >
          <label>
            From (UTC)
            <input
              type="date"
              required
              value={range.start}
              onChange={(event) =>
                setRange({ ...range, start: event.target.value })
              }
            />
          </label>
          <label>
            Through (UTC)
            <input
              type="date"
              required
              value={range.end}
              onChange={(event) =>
                setRange({ ...range, end: event.target.value })
              }
            />
          </label>
          <button disabled={!valid}>Apply range</button>
          {!valid && <span role="alert">Select a range of 1–366 days.</span>}
        </form>
        <p role="status">
          {
            {
              loading: "Loading analytics…",
              connecting: "Connecting to live updates…",
              live: "● Live updates connected",
              unavailable: state.error,
              disconnected: data
                ? "Connection lost. Showing the last snapshot. Reconnecting…"
                : "Analytics unavailable. Reconnecting…",
            }[state.status]
          }
        </p>
        {state.status === "disconnected" && !data && (
          <button onClick={() => setRetry((value) => value + 1)}>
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
              <p>No AI operations or final reviews in this range.</p>
            )}
            <h2>AI operations ({operations.denominator})</h2>
            <p>
              {operations.completed} completed · {operations.failed} failed ·{" "}
              {ratio(operations.successRate)} succeeded
            </p>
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
            <div className="analytics-chart">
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
                      {(
                        [
                          "completed",
                          "failed",
                          "accepted",
                          "modified",
                          "rejected",
                        ] as const
                      ).map((key) => {
                        const value = daily.get(day)?.[key] ?? 0;
                        const max = Math.max(
                          1,
                          ...data.daily.map((bucket) => bucket[key]),
                        );
                        return (
                          <td key={key}>
                            <meter
                              min={0}
                              max={max}
                              value={value}
                              aria-label={key}
                            />{" "}
                            {value}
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

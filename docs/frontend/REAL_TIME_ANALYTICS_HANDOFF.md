# Real-time analytics frontend handoff

The backend and React frontend implement project analytics. The authenticated SSE client replaces complete snapshots, shows connection loss after a six-second no-bytes watchdog, reconnects with bounded backoff and accepts a full reset. The user/project-scoped UTC date range persists in browser storage and URL state. The API does not expose demo DAG counters or IDE activity. This handoff retains the transfer contract; [final implementation and evidence](../expertise/analytics/submission/REAL_TIME_ANALYTICS_REPORT.md) distinguish fixture tests, production Caddy transport and pending live browser update acceptance.

## Endpoints and authorization

- Load `GET /api/v1/projects/{projectId}/analytics?from=...&to=...` with `Accept: application/json`.
- Subscribe to the same window at `GET /api/v1/projects/{projectId}/analytics/events?from=...&to=...` with `Accept: text/event-stream`.
- Use the existing same-origin API proxy. Send `Authorization: Bearer <access-token>` on every connection and snapshot request. Fetch-based SSE supports this header. Never put the token in the URL or persist it in an analytics cache.
- Owner and Member can read their own project, including archived projects. A foreign or missing project is concealed as 404. On 401 use the existing authentication refresh flow, acquire a new token and reconnect. On 404 clear the dashboard and stop. On 429 use bounded backoff.

Both query parameters are required RFC 3339 instants. Convert calendar selections to UTC and send inclusive `from` and exclusive `to`, at most 366 days apart. For an inclusive end date displayed in the UI, send midnight at the beginning of the following day. Use encoded parameters for offsets containing `+`. Daily buckets use UTC, clipped to the selected interval. Omitted days have zero **counts**. They have no duration, token or ratio measurements.

```text
id: 01234567-89ab-4cde-8012-3456789abcde:0
event: snapshot
retry: 1000
data: {"from":"2026-12-01T00:00:00Z","to":"2026-12-02T00:00:00Z","asOf":"1970-01-01T00:00:00Z","revision":0,"pollAfterSeconds":4,"operations":[],"operationTotals":{"denominator":0,"completed":0,"failed":0,"successRate":null,"meanDurationMs":{"value":null,"measuredCount":0,"missingCount":0},"medianDurationMs":{"value":null,"measuredCount":0,"missingCount":0},"inputTokens":{"value":null,"measuredCount":0,"missingCount":0},"outputTokens":{"value":null,"measuredCount":0,"missingCount":0}},"finalReviews":{"denominator":0,"accepted":{"count":0,"ratio":null},"modified":{"count":0,"ratio":null},"rejected":{"count":0,"ratio":null},"correctionsCount":{"value":null,"measuredCount":0,"missingCount":0},"meanActiveReviewMs":{"value":null,"measuredCount":0,"missingCount":0}},"daily":[]}

:heartbeat
```

All three event types carry the complete REST shape. `snapshot` opens a subscription, `update` replaces its view, and `reset` sends the full current view on reconnect. An ID is `projectId:revision`. Revision is scoped to the project, while the view is also scoped to the selected window. Revisions can coalesce. No raw event history is provided. A valid same-project `Last-Event-ID` at or below the current revision receives `reset`. A malformed, cross-project or ahead-of-server cursor returns 400. Fetch a fresh snapshot and retry without the stale cursor if the server restores older data. Revision zero and the epoch `asOf` mean the project has no projected changes.

Heartbeat comments arrive approximately every two seconds when idle. Treat EOF, fetch failure, or six seconds without bytes as disconnected. Close the prior request, show that the last snapshot may be stale, reconnect with bounded exponential backoff and refresh authentication when needed. The connection also ends on token expiry, revoked access, or a two-minute connection lifetime. The approved first step on reconnect is to accept the full `reset` snapshot, including historic review removals. When switching project or date range, cancel the old request and discard its cursor and data.

Example with a fetch-based SSE parser. Send heartbeat receipt to the watchdog through the parser or stream wrapper.

```js
const query = new URLSearchParams({ from, to });
const snapshotUrl = `/api/v1/projects/${projectId}/analytics?${query}`;
const headers = { Authorization: `Bearer ${accessToken}` };
const initial = await fetch(snapshotUrl, { headers, signal });
if (!initial.ok) throw new Error(`Snapshot HTTP ${initial.status}`);
const state = await initial.json();
render(state);
let revision = BigInt(state.revision);
let cursor = null;
const stream = await fetch(snapshotUrl.replace("?", "/events?"), {
  headers: { ...headers, Accept: "text/event-stream" }, signal
});
if (!stream.ok) throw new Error(`Stream HTTP ${stream.status}`);
await parseSse(stream.body, ({ event, id, data }) => {
  if (!["snapshot", "update", "reset"].includes(event)) return;
  const incoming = BigInt(id.split(":")[1]);
  if (event === "reset" || incoming >= revision) {
    render(JSON.parse(data));
    revision = incoming;
    cursor = id; // Use as Last-Event-ID for this selection when reconnecting.
  }
});
```

Render null measurement values and ratios as N/A. Zero counts, including observed zero token usage, are real values. Operation success is completed divided by all terminal AI operations. Review outcome ratios divide by the number of current effective final reviews. A structural edit can remove a historical review from the selected range. Replace rather than increment cards and charts. Never infer active review time from elapsed wall-clock time.

### UI acceptance checks

- Initial loading resolves into the snapshot without a page reload. A completed operation updates the cards and UTC day bucket over SSE.
- An invalidation removes its prior historical review. A re-review updates its own UTC date. The denominator remains visible.
- An old update never overrides a newer snapshot after a range change. Disconnect shows stale data and reconnect replaces it once.
- Expired credentials or revoked membership interrupt the stream. Navigating away aborts the request.
- Empty datasets, measured zeroes and unavailable measurements render distinctly. Raw prompts, private conversation data, and user identities are absent.

import { useEffect, useState } from "react";
import { z } from "zod";
import { authSession } from "../../account/authSession";
import { ApiError } from "../../../shared/api/requestApi";

const count = z.number().int().nonnegative();
const measurement = z.object({
  value: z.number().nullable(),
  measuredCount: count,
  missingCount: count,
});
const outcome = z.object({ count, ratio: z.number().nullable() });
const metrics = z.object({
  completed: count,
  failed: count,
  meanDurationMs: measurement,
  medianDurationMs: measurement,
  inputTokens: measurement,
  outputTokens: measurement,
});
const snapshot = z.object({
  asOf: z.string(),
  revision: count,
  operations: z.array(metrics.extend({ type: z.string() })),
  operationTotals: metrics.extend({
    denominator: count,
    successRate: z.number().nullable(),
  }),
  finalReviews: z.object({
    denominator: count,
    accepted: outcome,
    modified: outcome,
    rejected: outcome,
    correctionsCount: measurement,
    meanActiveReviewMs: measurement,
  }),
  daily: z.array(
    z.object({
      day: z.string(),
      completed: count,
      failed: count,
      accepted: count,
      modified: count,
      rejected: count,
    }),
  ),
});

type LiveState = {
  status: "loading" | "connecting" | "live" | "disconnected" | "unavailable";
  data?: z.infer<typeof snapshot>;
  error?: string;
};

async function readEvents(
  body: ReadableStream<Uint8Array>,
  onBytes: () => void,
  onEvent: (event: string, id: string, data: string) => void,
) {
  const reader = body.pipeThrough(new TextDecoderStream()).getReader();
  let buffer = "";
  let event = "";
  let id = "";
  let data: string[] = [];
  try {
    for (;;) {
      const chunk = await reader.read();
      if (chunk.done) return;
      onBytes();
      buffer += chunk.value;
      let end: number;
      while ((end = buffer.indexOf("\n")) !== -1) {
        const line = buffer.slice(0, end).replace(/\r$/, "");
        buffer = buffer.slice(end + 1);
        if (!line) {
          if (data.length) onEvent(event, id, data.join("\n"));
          event = "";
          id = "";
          data = [];
          continue;
        }
        const colon = line.indexOf(":");
        const field = colon < 0 ? line : line.slice(0, colon);
        const value = colon < 0 ? "" : line.slice(colon + 1).replace(/^ /, "");
        if (field === "event") event = value;
        if (field === "id") id = value;
        if (field === "data") data.push(value);
      }
    }
  } finally {
    await reader.cancel().catch(() => undefined);
    reader.releaseLock();
  }
}

export function useProjectAnalytics(
  projectId: string,
  from: string,
  to: string,
  retry: number,
): LiveState {
  const path = "/projects/" + encodeURIComponent(projectId) + "/analytics";
  const query = "?" + new URLSearchParams({ from, to });
  const key = path + query + "/" + retry;
  const [view, setView] = useState<{ key: string; state: LiveState }>();
  useEffect(() => {
    const lifecycle = new AbortController();
    let attempt: AbortController | undefined;
    let timer: ReturnType<typeof setTimeout>;
    let cursor: string | null = null;
    let revision = -1n;
    let data: LiveState["data"];
    let failures = 0;
    const publish = (status: LiveState["status"], error?: string) => {
      if (!lifecycle.signal.aborted)
        setView({ key, state: { status, data, error } });
    };

    async function connect() {
      const controller = new AbortController();
      attempt = controller;
      let watchdog: ReturnType<typeof setTimeout> | undefined;
      const touch = () => {
        clearTimeout(watchdog);
        watchdog = setTimeout(() => controller.abort(), 6000);
      };
      let delay = 0;
      try {
        if (!data) {
          data = await authSession.request(snapshot, {
            url: path + query,
            signal: controller.signal,
          });
          revision = BigInt(data.revision);
          publish("connecting");
        }
        touch();
        const response = await authSession.stream(
          path + "/events" + query,
          controller.signal,
          cursor,
        );
        if (
          !response.body ||
          !response.headers.get("Content-Type")?.startsWith("text/event-stream")
        )
          throw new Error("Missing event stream");
        await readEvents(response.body, touch, (event, id, payload) => {
          if (!["snapshot", "update", "reset"].includes(event)) return;
          const [project, number] = id.split(":");
          if (project !== projectId || !number || !/^\d+$/.test(number)) return;
          const incoming = BigInt(number);
          if (event !== "reset" && incoming < revision) return;
          data = snapshot.parse(JSON.parse(payload));
          revision = incoming;
          cursor = id;
          failures = 0;
          publish("live");
        });
      } catch (error) {
        if (lifecycle.signal.aborted) return;
        if (error instanceof ApiError) {
          if ([401, 403, 404].includes(error.status ?? 0)) {
            data = undefined;
            publish("unavailable", error.message);
            return;
          }
          if (error.status === 400 && cursor) {
            cursor = null;
            data = undefined;
          }
          delay = Math.max(0, (error.retryAt ?? 0) - Date.now());
        }
      } finally {
        clearTimeout(watchdog);
        controller.abort();
      }
      if (lifecycle.signal.aborted) return;
      publish("disconnected");
      timer = setTimeout(
        connect,
        Math.max(delay, Math.min(15000, 1000 * 2 ** Math.min(failures++, 4))),
      );
    }

    void connect();
    return () => {
      lifecycle.abort();
      attempt?.abort();
      clearTimeout(timer);
    };
  }, [key, path, projectId, query]);

  return view?.key === key ? view.state : ({ status: "loading" } as const);
}

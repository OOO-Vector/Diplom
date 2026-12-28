import { useEffect, useRef, useState } from "react";
import {
  operationActive,
  type ProjectOperation,
} from "../features/projects/api/projectMemoryApi";
import { LoadingSpinner } from "../shared/ui/LoadingState";

const extractionPreviewMs = 1200;
const validationPreviewMs = 13000;
const completionPreviewMs = 14500;
const failurePreviewMs = 5000;

const operationStatus = {
  queued: "Queued",
  running: "Running",
  completed: "Completed",
  failed: "Failed",
};

export function ServerDecompositionProgress({
  operation,
}: {
  operation: ProjectOperation;
}) {
  const active = operationActive(operation);
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    if (!active) return;
    const timer = window.setInterval(() => setNow(Date.now()), 1000);
    return () => window.clearInterval(timer);
  }, [active]);

  const start = operation.createdAt ?? operation.startedAt;
  const end = operation.finishedAt
    ? Date.parse(operation.finishedAt)
    : active
      ? now
      : undefined;
  const elapsed =
    start && end !== undefined
      ? Math.max(0, end - Date.parse(start))
      : operation.durationMs;
  const seconds = elapsed == null ? null : Math.floor(elapsed / 1000);
  const stage =
    active && operation.stage === "retry_wait"
      ? "Waiting for a scheduled retry"
      : {
          queued: "Waiting for a worker",
          running: "Generating and validating the backlog",
          completed: "Backlog draft created.",
          failed: "Generation stopped",
        }[operation.status];

  return (
    <div className="decomposition-status">
      <div>
        <p role="status">
          <strong
            className="status-pill"
            data-tone={
              operation.status === "completed"
                ? "success"
                : operation.status === "failed"
                  ? "danger"
                  : "warning"
            }
          >
            {operationStatus[operation.status]}
          </strong>
          <span>{stage}</span>
        </p>
        <p role="timer">
          Elapsed{" "}
          {seconds === null
            ? "unavailable"
            : seconds >= 60
              ? `${Math.floor(seconds / 60)} min ${seconds % 60} s`
              : `${seconds} s`}
        </p>
      </div>
      {active && <progress aria-label="Decomposition in progress" />}
    </div>
  );
}

export function DecompositionProgress({
  onComplete,
  ready,
  simulateFailure,
}: {
  ready: boolean;
  simulateFailure: boolean;
  onComplete: (elapsed: number) => void;
}) {
  const [elapsed, setElapsed] = useState(0);
  const [extractedAt, setExtractedAt] = useState<number>();
  const completed = useRef(false);
  useEffect(() => {
    const started = performance.now();
    let timer: number | undefined;
    function schedule() {
      window.clearInterval(timer);
      if (document.hidden) return;
      const tick = () => setElapsed(performance.now() - started);
      tick();
      timer = window.setInterval(tick, 100);
    }
    schedule();
    document.addEventListener("visibilitychange", schedule);
    return () => {
      window.clearInterval(timer);
      document.removeEventListener("visibilitychange", schedule);
    };
  }, []);

  useEffect(() => {
    if (ready && extractedAt === undefined)
      setExtractedAt(Math.max(extractionPreviewMs, elapsed));
  }, [ready, elapsed, extractedAt]);

  const previewTime =
    extractedAt === undefined ? 0 : elapsed - extractedAt + extractionPreviewMs;
  const finished =
    previewTime >= (simulateFailure ? failurePreviewMs : completionPreviewMs);
  useEffect(() => {
    if (finished && !document.hidden && !completed.current) {
      completed.current = true;
      onComplete(elapsed);
    }
  }, [finished, elapsed, onComplete]);

  const extracting = previewTime < extractionPreviewMs;
  return (
    <div className="project-tasks__empty project-tasks__processing">
      <LoadingSpinner />
      <p role="status">
        {extracting ? (
          <>
            Extracting text layer from
            <br />
            specification...
          </>
        ) : previewTime < validationPreviewMs ? (
          "Building a local task draft..."
        ) : (
          <>
            Checking the local draft and
            <br />
            dependency graph...
          </>
        )}
      </p>
      <span role="timer">{(Math.floor(elapsed / 100) / 10).toFixed(1)} s</span>
    </div>
  );
}

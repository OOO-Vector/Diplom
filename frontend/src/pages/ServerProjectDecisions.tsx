import { useEffect, useRef, useState, type FormEvent } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { z } from "zod";
import { authSession } from "../features/account/authSession";
import {
  citationSchema,
  listAll,
  operationActive,
  projectPath,
} from "../features/projects/api/projectMemoryApi";
import {
  useOperationSubmission,
  useProjectOperation,
} from "../features/projects/api/useProjectOperation";
import { useWorkspace } from "../features/projects/model/workspaceContext";
import { MemoryCitation } from "./MemoryCitation";
import "./ReleaseWorkspace.css";

const decisionSchema = z.object({
  id: z.string().uuid(),
  title: z.string(),
  decisionKey: z.string(),
  revision: z.number().int().positive(),
  currentApprovedVersionId: z.string().uuid().nullish(),
  latestVersionId: z.string().uuid().nullable(),
});
const versionSchema = z.object({
  id: z.string().uuid(),
  version: z.number(),
  status: z.string(),
  title: z.string(),
  context: z.string(),
  decision: z.string(),
  rationale: z.string().nullable(),
});
const checkSchema = z.object({
  id: z.string().uuid(),
  operationId: z.string().uuid(),
  checkedAt: z.string(),
  result: z.enum(["possible_conflict", "no_conflict", "insufficient_context"]),
  freshness: z.string(),
  explanationStatus: z.string(),
  explanation: z.string().nullish(),
  explanationError: z.object({ message: z.string() }).optional(),
  evidence: z.array(
    z.object({
      versionId: z.string().uuid(),
      citation: citationSchema,
      predictedClass: z.string(),
      score: z.number().nullable(),
      threshold: z.number(),
      modelVersion: z.string(),
      featureSchemaVersion: z.string(),
    }),
  ),
});
const results = {
  possible_conflict: "Possible conflict",
  no_conflict: "No conflict found among checked evidence",
  insufficient_context: "Insufficient context to assess conflicts",
};
const decisionStatus = (status: string) =>
  status === "accepted" ? "Approved" : status.replaceAll("_", " ");
const reviewSchema = z.object({
  id: z.string().uuid(),
  outcome: z.string(),
  reason: z.string().nullable(),
  createdAt: z.string(),
});

function DecisionReview({
  url,
  revision,
  canReview,
  check,
}: {
  url: string;
  revision: number;
  canReview: boolean;
  check?: z.infer<typeof checkSchema>;
}) {
  const client = useQueryClient();
  const [outcome, setOutcome] = useState("approve");
  const previous = useRef<{ payload: string; key: string }>();
  const history = useQuery({
    queryKey: [url],
    queryFn: ({ signal }) => listAll(reviewSchema, url, signal),
  });
  const refresh = () =>
    client.invalidateQueries({
      predicate: ({ queryKey }) =>
        typeof queryKey[0] === "string" &&
        queryKey[0].startsWith(url.split("/decisions/")[0] + "/decisions"),
    });
  const save = useMutation({
    mutationFn: (fields: FormData) => {
      const rationale = String(fields.get("reason") ?? "").trim();
      const data =
        outcome === "approve" && check
          ? {
              outcome,
              conflictCheckId: check.id,
              ...(check.result === "possible_conflict" && {
                overrideJustification: rationale,
              }),
              ...(check.result === "insufficient_context" && {
                acknowledgeInsufficientContext: fields.has("acknowledge"),
              }),
            }
          : { outcome, reason: rationale };
      const payload = JSON.stringify({ data, revision });
      if (previous.current?.payload !== payload) {
        previous.current = { payload, key: crypto.randomUUID() };
      }
      return authSession.request(versionSchema, {
        url,
        method: "POST",
        data,
        headers: {
          "Idempotency-Key": previous.current.key,
          "If-Match": '"' + revision + '"',
        },
      });
    },
    onSuccess: refresh,
  });
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!save.isPending && (outcome !== "approve" || check)) {
      save.mutate(new FormData(event.currentTarget));
    }
  }
  return (
    <section className="decision-review" aria-label="Decision reviews">
      <h3 className="page-section-title">Review history</h3>
      {history.isPending && <p role="status">Loading reviews…</p>}
      {history.isError && <p role="alert">{history.error.message}</p>}
      {history.data?.length === 0 && <p>No reviews yet.</p>}
      <ul>
        {history.data?.map((record) => (
          <li key={record.id}>
            {record.outcome.replaceAll("_", " ")} ·{" "}
            {new Date(record.createdAt).toLocaleString()}
            {record.reason && <p>{record.reason}</p>}
          </li>
        ))}
      </ul>
      {canReview && (
        <form onSubmit={submit}>
          <fieldset disabled={save.isPending}>
            <legend>Owner review</legend>
            <label>
              Review outcome
              <select
                value={outcome}
                onChange={(event) => setOutcome(event.target.value)}
              >
                <option value="approve">Approve</option>
                <option value="reject">Reject</option>
                <option value="request_revision">Request revision</option>
              </select>
            </label>
            {(outcome !== "approve" ||
              check?.result === "possible_conflict") && (
              <label>
                {outcome === "approve"
                  ? "Conflict override justification"
                  : "Reason"}
                <textarea name="reason" required maxLength={4000} />
              </label>
            )}
            {outcome === "approve" &&
              check?.result === "insufficient_context" && (
                <label className="decision-review__acknowledge">
                  <input name="acknowledge" type="checkbox" required />{" "}
                  Acknowledge insufficient context
                </label>
              )}
            {outcome === "approve" && !check && (
              <p>Run a current conflict check to enable approval.</p>
            )}
            <button
              type="submit"
              className={
                outcome === "reject" ? "button button--danger" : "button"
              }
              disabled={outcome === "approve" && !check}
            >
              Submit review
            </button>
          </fieldset>
          {save.isError && (
            <p role="alert">
              {save.error.message}{" "}
              <button type="button" onClick={() => void refresh()}>
                Reload decision
              </button>
            </p>
          )}
        </form>
      )}
    </section>
  );
}

export default function ServerProjectDecisions({
  projectId,
}: {
  projectId: string;
}) {
  const url = projectPath(projectId) + "/decisions";
  const [params, setParams] = useSearchParams();
  const { archived } = useWorkspace();
  const selectedId = params.get("decision");
  const decisions = useQuery({
    queryKey: [url],
    queryFn: ({ signal }) => listAll(decisionSchema, url, signal),
    retry: false,
  });
  const selected =
    decisions.data?.find((decision) => decision.id === selectedId) ??
    decisions.data?.[0];
  return (
    <section className="project-decisions release-workspace workspace-page">
      <header className="project-decisions__heading">
        <h1 className="page-title">Decisions and ML conflict detection</h1>
        <div className="workspace-actions">
          <Link
            className="button button--secondary"
            to={projectPath(projectId) + "/memory"}
          >
            Project memory
          </Link>
          {!archived && (
            <Link className="button" to={url + "/new"}>
              New proposal
            </Link>
          )}
        </div>
      </header>
      <div className="project-decisions__scroll">
        {decisions.isPending && <p role="status">Loading decisions…</p>}
        {decisions.isError && (
          <p role="alert">
            {decisions.error.message}{" "}
            <button onClick={() => void decisions.refetch()}>Retry</button>
          </p>
        )}
        {decisions.data?.length === 0 && (
          <p className="workspace-empty">
            No server decisions are available to check.
          </p>
        )}
        {selected && (
          <div className="workspace-split">
            <ul
              className="workspace-resource-list"
              aria-label="Architectural decisions"
            >
              {decisions.data?.map((decision) => (
                <li key={decision.id}>
                  <button
                    type="button"
                    className="button button--secondary"
                    aria-pressed={selected.id === decision.id}
                    onClick={() => setParams({ decision: decision.id })}
                  >
                    <strong>{decision.title}</strong>
                    <small>
                      {decision.decisionKey}
                      {decision.currentApprovedVersionId
                        ? " · Has approved version"
                        : ""}
                    </small>
                  </button>
                </li>
              ))}
            </ul>
            <div className="workspace-card decision-detail">
              {!archived && (
                <p className="decision-detail__action">
                  <Link
                    className="button button--secondary"
                    to={url + "/" + selected.id + "/revise"}
                  >
                    New version
                  </Link>
                </p>
              )}
              {selected.latestVersionId ? (
                <DecisionVersions
                  key={selected.id}
                  projectId={projectId}
                  decisionId={selected.id}
                  latest={selected.latestVersionId}
                  revision={selected.revision}
                />
              ) : (
                <p>No recorded versions.</p>
              )}
            </div>
          </div>
        )}
      </div>
    </section>
  );
}

function DecisionVersions({
  projectId,
  decisionId,
  latest,
  revision,
}: {
  projectId: string;
  decisionId: string;
  latest: string;
  revision: number;
}) {
  const url = projectPath(projectId) + "/decisions/" + decisionId + "/versions";
  const [id, setId] = useState(latest);
  const versions = useQuery({
    queryKey: [url],
    queryFn: ({ signal }) => listAll(versionSchema, url, signal),
    retry: false,
  });
  const selected = versions.data?.find((version) => version.id === id);
  return (
    <>
      {versions.isPending && <p role="status">Loading versions…</p>}
      {versions.isError && (
        <p role="alert">
          {versions.error.message}{" "}
          <button onClick={() => void versions.refetch()}>Retry</button>
        </p>
      )}
      {selected && (
        <>
          <label>
            Version{" "}
            <select value={id} onChange={(event) => setId(event.target.value)}>
              {versions.data?.map((version) => (
                <option key={version.id} value={version.id}>
                  Version {version.version} · {decisionStatus(version.status)}
                </option>
              ))}
            </select>
          </label>
          <div className="workspace-section-heading">
            <h2 className="page-section-title">{selected.title}</h2>
            <span
              className="status-pill decision-status"
              data-tone={
                selected.status === "accepted"
                  ? "success"
                  : selected.status === "proposed"
                    ? "warning"
                    : selected.status === "rejected"
                      ? "danger"
                      : undefined
              }
            >
              {decisionStatus(selected.status)}
            </span>
          </div>
          <dl className="decision-detail__content">
            <dt>Context</dt>
            <dd>{selected.context}</dd>
            <dt>Decision</dt>
            <dd>{selected.decision}</dd>
            <dt>Rationale</dt>
            <dd>{selected.rationale ?? "No recorded rationale."}</dd>
          </dl>
          <ConflictChecks
            key={id}
            projectId={projectId}
            url={url + "/" + id + "/conflict-checks"}
            reviewUrl={url + "/" + id + "/reviews"}
            revision={revision}
            proposed={selected.status === "proposed"}
          />
        </>
      )}
    </>
  );
}

function ConflictChecks({
  projectId,
  url,
  reviewUrl,
  revision,
  proposed,
}: {
  projectId: string;
  url: string;
  reviewUrl: string;
  revision: number;
  proposed: boolean;
}) {
  const { archived, isProjectOwner } = useWorkspace();
  const client = useQueryClient();
  const [jobId, setJobId] = useState("");
  const checks = useQuery({
    queryKey: [url],
    queryFn: ({ signal }) => listAll(checkSchema, url, signal),
    retry: false,
  });
  const project = projectPath(projectId);
  const job = useProjectOperation(project, jobId || null);
  const start = useOperationSubmission(setJobId);
  useEffect(() => {
    if (job.data?.status === "completed") {
      void client.invalidateQueries({ queryKey: [url] });
    }
  }, [client, job.data?.id, job.data?.status, url]);
  const pending =
    start.isPending ||
    (Boolean(jobId) &&
      (job.isPending || Boolean(job.data && operationActive(job.data))));
  const currentCheck = checks.data?.find(
    (check) => check.freshness === "current",
  );
  return (
    <section className="decision-checks" aria-label="ML conflict checks">
      <h2 className="page-section-title">ML conflict checks</h2>
      <p>
        Conflict checks compare this proposal with approved architectural
        decisions in this project.
      </p>
      {!archived && (
        <button
          className="button button--secondary"
          type="button"
          disabled={pending || job.isError}
          onClick={() => start.mutate({ url })}
        >
          Check for conflicts
        </button>
      )}
      {pending && (
        <p role="status">
          {job.data?.stage === "retry_wait"
            ? "Waiting for the conflict check to retry…"
            : "Checking for conflicts…"}
        </p>
      )}
      {start.isError && <p role="alert">{start.error.message}</p>}
      {job.isError && (
        <p role="alert">
          {job.error.message}{" "}
          <button onClick={() => void job.refetch()}>
            Check operation status
          </button>
        </p>
      )}
      {job.data?.status === "failed" && (
        <p role="alert">
          {job.data.error?.message ?? "The conflict check failed."}
          {!archived && job.data.error?.retryable && (
            <button
              type="button"
              disabled={pending}
              onClick={() =>
                start.mutate({
                  url: project + "/operations/" + jobId + "/retries",
                })
              }
            >
              Retry conflict check
            </button>
          )}
        </p>
      )}
      {checks.isPending && <p role="status">Loading check history…</p>}
      {checks.isError && (
        <p role="alert">
          {checks.error.message}{" "}
          <button onClick={() => void checks.refetch()}>Retry</button>
        </p>
      )}
      {checks.data?.length === 0 && !pending && (
        <p>No completed checks for this version.</p>
      )}
      {checks.data?.map((check) => (
        <details
          className="conflict-result"
          key={check.id}
          open={check.id === checks.data?.[0]?.id}
        >
          <summary data-result={check.result}>
            <strong>{results[check.result]}</strong>
            <span className="workspace-meta">
              {" "}
              · {check.freshness} · {new Date(check.checkedAt).toLocaleString()}
            </span>
          </summary>
          {check.explanation && <p>{check.explanation}</p>}
          {check.explanationError && (
            <p>Explanation unavailable. {check.explanationError.message}</p>
          )}
          {check.result === "insufficient_context" && (
            <p>
              There is not enough approved, indexed decision evidence to assess
              this proposal. A project without an approved decision can produce
              this result.
            </p>
          )}
          {check.evidence.length > 0 && (
            <p>
              The conflict score is uncalibrated. Use the threshold and evidence
              for human review.
            </p>
          )}
          <ul className="conflict-evidence">
            {check.evidence.map((item) => (
              <li key={item.versionId} data-prediction={item.predictedClass}>
                <p className="workspace-meta">
                  {item.predictedClass.replaceAll("_", " ")} · Score{" "}
                  {item.score?.toFixed(3) ?? "N/A"} · Threshold {item.threshold}
                  {" · "}Model {item.modelVersion} · Features{" "}
                  {item.featureSchemaVersion}
                </p>
                {item.score !== null && (
                  <div
                    className="conflict-scale"
                    aria-label={`Uncalibrated score ${item.score.toFixed(3)}, threshold ${item.threshold}`}
                    role="img"
                  >
                    <meter
                      min={0}
                      max={1}
                      value={item.score}
                      aria-hidden="true"
                    />
                    <span
                      style={{ insetInlineStart: `${item.threshold * 100}%` }}
                      aria-hidden="true"
                    />
                  </div>
                )}
                <MemoryCitation
                  projectId={projectId}
                  citation={item.citation}
                />
              </li>
            ))}
          </ul>
        </details>
      ))}
      <DecisionReview
        url={reviewUrl}
        revision={revision}
        canReview={Boolean(isProjectOwner && !archived && proposed)}
        check={currentCheck}
      />
    </section>
  );
}

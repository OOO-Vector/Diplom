import { useEffect, useRef, useState, type FormEvent } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useSearchParams } from "react-router-dom";
import { z } from "zod";
import { authSession } from "../features/account/authSession";
import {
  backlogDetail,
  backlogSummary,
} from "../features/projects/api/planningApi";
import {
  listAll,
  operationActive,
  projectPath,
} from "../features/projects/api/projectMemoryApi";
import {
  useOperationSubmission,
  useProjectOperation,
} from "../features/projects/api/useProjectOperation";
import { useWorkspace } from "../features/projects/model/workspaceContext";
import { ApiError } from "../shared/api/requestApi";
import "./ReleaseWorkspace.css";

const uuid = z.string().uuid();
const connectionSchema = z.object({
  status: z.enum(["active", "disconnected", "error"]),
  repositoryOwner: z.string(),
  repositoryName: z.string(),
  repositoryId: z.string(),
  revision: z.number().int().positive(),
});
const issue = z.object({
  taskId: uuid,
  connectionId: uuid,
  issueId: z.string().nullable(),
  issueNumber: z.number().int().positive().nullable(),
  issueUrl: z.string().nullable(),
  remoteState: z.enum(["open", "closed", "unknown"]),
  syncState: z.enum(["pending", "synced", "failed", "unknown"]),
});
const publication = z.object({
  id: uuid,
  status: z.string(),
  confirmedTaskCount: z.number().int(),
  publishableTaskCount: z.number().int(),
  confirmedRelationshipCount: z.number().int(),
  requiredRelationshipCount: z.number().int(),
  issues: z.array(issue),
});
const attemptKey = "team-ai.github.authorization";
const attemptSchema = z.object({
  projectId: uuid,
  key: uuid,
  revision: z.number().int().positive().optional(),
  expiresAt: z.string(),
});

export function GitHubCallback() {
  const [params, setParams] = useSearchParams();
  const [attempt] = useState(() => {
    try {
      return attemptSchema.parse(
        JSON.parse(sessionStorage.getItem(attemptKey) ?? "null"),
      );
    } catch {
      return null;
    }
  });
  const [data] = useState(() => ({
    code: params.get("code") ?? "",
    state: params.get("state") ?? "",
  }));
  useEffect(() => {
    if (params.size) setParams({}, { replace: true });
  }, [params, setParams]);
  const connect = useMutation({
    mutationFn: () => {
      if (!attempt || Date.parse(attempt.expiresAt) <= Date.now()) {
        throw new Error(
          "The GitHub authorization expired. Start a new connection.",
        );
      }
      return authSession.request(connectionSchema, {
        url: projectPath(attempt.projectId) + "/github/connection",
        method: attempt.revision === undefined ? "POST" : "PUT",
        headers: {
          "Idempotency-Key": attempt.key,
          ...(attempt.revision === undefined
            ? {}
            : { "If-Match": '"' + attempt.revision + '"' }),
        },
        data,
      });
    },
    onSuccess: () => sessionStorage.removeItem(attemptKey),
  });
  const valid =
    attempt &&
    data.code.length > 0 &&
    data.code.length <= 512 &&
    /^[A-Za-z0-9_-]{43}$/.test(data.state);
  return (
    <section className="project-github release-workspace">
      <h1>GitHub App authorization</h1>
      {valid && !connect.isSuccess ? (
        <button
          type="button"
          disabled={connect.isPending}
          onClick={() => connect.mutate()}
        >
          Confirm repository connection
        </button>
      ) : (
        <p>
          {connect.isSuccess
            ? "Repository connected."
            : "No repository authorization to confirm."}
        </p>
      )}
      {connect.isError && <p role="alert">{connect.error.message}</p>}
      <Link
        to={
          attempt
            ? projectPath(attempt.projectId) + "/settings/github"
            : "/projects"
        }
      >
        Return to project
      </Link>
    </section>
  );
}

export function ServerGitHub({ projectId }: { projectId: string }) {
  const { isProjectOwner, archived } = useWorkspace();
  const project = projectPath(projectId);
  const url = project + "/github";
  const client = useQueryClient();
  const connection = useQuery({
    queryKey: [url, "connection"],
    queryFn: async ({ signal }) => {
      try {
        return await authSession.request(connectionSchema, {
          url: url + "/connection",
          signal,
        });
      } catch (error) {
        if (
          error instanceof ApiError &&
          error.status === 404 &&
          error.code === "NOT_FOUND"
        )
          return null;
        throw error;
      }
    },
  });
  const authorize = useMutation({
    mutationFn: async (data: {
      installationId: string;
      repositoryId: string;
    }) => {
      const revision = connection.data?.revision;
      const result = await authSession.request(
        z.object({ authorizationUrl: z.string().url(), expiresAt: z.string() }),
        {
          url: url + "/authorizations",
          method: "POST",
          headers:
            revision === undefined
              ? undefined
              : { "If-Match": '"' + revision + '"' },
          data: {
            intent: revision === undefined ? "connect" : "replace",
            ...data,
          },
        },
      );
      const destination = new URL(result.authorizationUrl);
      if (
        destination.origin !== "https://github.com" ||
        destination.pathname !== "/login/oauth/authorize"
      ) {
        throw new Error(
          "The server returned an invalid GitHub authorization URL.",
        );
      }
      sessionStorage.setItem(
        attemptKey,
        JSON.stringify({
          projectId,
          revision,
          expiresAt: result.expiresAt,
          key: crypto.randomUUID(),
        }),
      );
      window.location.assign(destination.href);
    },
  });
  const disconnect = useMutation({
    mutationFn: (revision: number) =>
      authSession.request(z.union([connectionSchema, z.undefined()]), {
        url: url + "/connection",
        method: "DELETE",
        headers: { "If-Match": '"' + revision + '"' },
      }),
    onSuccess: () =>
      client.invalidateQueries({ queryKey: [url, "connection"] }),
  });
  const [repositoryUrl, setRepositoryUrl] = useState("");
  const [repositoryId, setRepositoryId] = useState("");
  const lookup = useMutation({
    mutationFn: async (value: string) => {
      const repository = new URL(value.trim());
      if (
        repository.origin !== "https://github.com" ||
        repository.username ||
        repository.password ||
        repository.search ||
        repository.hash ||
        !/^\/[A-Za-z0-9_-]+\/[A-Za-z0-9_.-]+\/?$/.test(repository.pathname)
      ) {
        throw new Error(
          "Enter a GitHub repository URL in the form https://github.com/owner/repository.",
        );
      }
      const path = repository.pathname.replace(/\/$/, "");
      const response = await fetch("https://api.github.com/repos" + path, {
        credentials: "omit",
        redirect: "error",
        referrerPolicy: "no-referrer",
        signal: AbortSignal.timeout(10_000),
        headers: { Accept: "application/vnd.github+json" },
      });
      if (!response.ok)
        throw new Error(
          "Repository lookup is unavailable. Use the repository ID for private repositories or try again later.",
        );
      return z
        .object({
          id: z.number().int().positive().max(Number.MAX_SAFE_INTEGER),
          full_name: z.string(),
        })
        .parse(await response.json());
    },
    onSuccess: ({ id }) => setRepositoryId(String(id)),
  });
  const [confirmDisconnect, setConfirmDisconnect] = useState(false);
  function start(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (authorize.isPending) return;
    const data = new FormData(event.currentTarget);
    authorize.mutate({
      installationId: String(data.get("installationId")),
      repositoryId: String(data.get("repositoryId")),
    });
  }
  return (
    <section className="project-github release-workspace workspace-page github-workspace">
      <h1 className="page-title">GitHub integration</h1>
      {connection.isPending && <p role="status">Loading connection…</p>}
      {connection.isError && (
        <p role="alert">
          {connection.error.message}{" "}
          <button type="button" onClick={() => void connection.refetch()}>
            Retry
          </button>
        </p>
      )}
      {connection.data === null && (
        <p className="workspace-empty">No repository connected.</p>
      )}
      {connection.data && (
        <section
          className="workspace-card workspace-section-heading github-repository-status"
          aria-label="Repository connection"
        >
          <strong>
            {connection.data.repositoryOwner}/{connection.data.repositoryName}
          </strong>
          <span
            className="status-pill"
            data-tone={
              connection.data.status === "active" ? "success" : "warning"
            }
          >
            {connection.data.status}
          </span>
        </section>
      )}
      {isProjectOwner && !archived && connection.isSuccess && (
        <>
          <form className="github-repository-form" onSubmit={start}>
            <fieldset disabled={authorize.isPending || disconnect.isPending}>
              <legend>GitHub App repository</legend>
              <p>
                Choose the repository in your GitHub App installation settings,
                then enter its installation and repository IDs. GitHub verifies
                access during authorization.
              </p>
              <a
                href="https://github.com/settings/installations"
                target="_blank"
                rel="noreferrer"
              >
                Open GitHub App installations
              </a>
              <label>
                Installation ID{" "}
                <input
                  name="installationId"
                  aria-describedby="github-installation-help"
                  inputMode="numeric"
                  pattern="[1-9][0-9]{0,18}"
                  required
                />
              </label>
              <small id="github-installation-help">
                Find this numeric ID at the end of the installation settings
                URL.
              </small>
              <label>
                Public repository URL
                <input
                  type="text"
                  inputMode="url"
                  value={repositoryUrl}
                  disabled={lookup.isPending}
                  onChange={(event) => {
                    setRepositoryUrl(event.target.value);
                    setRepositoryId("");
                    lookup.reset();
                  }}
                  placeholder="https://github.com/owner/repository"
                />
              </label>
              <button
                type="button"
                disabled={!repositoryUrl.trim() || lookup.isPending}
                onClick={() => lookup.mutate(repositoryUrl)}
              >
                {lookup.isPending
                  ? "Looking up repository…"
                  : "Look up public repository"}
              </button>
              {lookup.isSuccess && (
                <p role="status">Found {lookup.data.full_name}.</p>
              )}
              {lookup.isError && <p role="alert">{lookup.error.message}</p>}
              <label>
                Repository ID{" "}
                <input
                  name="repositoryId"
                  aria-describedby="github-repository-help"
                  value={repositoryId}
                  disabled={lookup.isPending}
                  onChange={(event) => {
                    setRepositoryId(event.target.value);
                    lookup.reset();
                  }}
                  inputMode="numeric"
                  pattern="[1-9][0-9]{0,18}"
                  required
                />
              </label>
              <small id="github-repository-help">
                Look up a public repository above. For a private repository,
                enter its numeric ID from an authorized GitHub API response.
              </small>
              <button className="button" type="submit">
                {connection.data
                  ? "Authorize replacement"
                  : "Connect repository"}
              </button>
            </fieldset>
          </form>
          {connection.data?.status === "active" && (
            <div className="workspace-actions">
              <button
                className="button button--danger"
                type="button"
                disabled={disconnect.isPending || authorize.isPending}
                onClick={() => {
                  if (!confirmDisconnect) setConfirmDisconnect(true);
                  else if (connection.data) {
                    disconnect.mutate(connection.data.revision);
                    setConfirmDisconnect(false);
                  }
                }}
              >
                {confirmDisconnect ? "Confirm disconnect" : "Disconnect"}
              </button>
              {confirmDisconnect && (
                <button
                  className="button button--secondary"
                  type="button"
                  onClick={() => setConfirmDisconnect(false)}
                >
                  Cancel
                </button>
              )}
            </div>
          )}
          {(authorize.isError || disconnect.isError) && (
            <p role="alert">
              {authorize.error?.message ?? disconnect.error?.message}
            </p>
          )}
        </>
      )}
      <GitHubPublication
        project={project}
        connected={connection.data?.status === "active"}
      />
    </section>
  );
}

function GitHubPublication({
  project,
  connected,
}: {
  project: string;
  connected: boolean;
}) {
  const { archived } = useWorkspace();
  const url = project + "/github";
  const client = useQueryClient();
  const [params, setParams] = useSearchParams();
  const [selected, setSelected] = useState("");
  const [selectionError, setSelectionError] = useState("");
  const backlogs = useQuery({
    queryKey: [project + "/backlogs"],
    enabled: connected,
    queryFn: ({ signal }) =>
      listAll(backlogSummary, project + "/backlogs", signal),
  });
  const approved = backlogs.data?.filter(
    (item) => item.status === "approved" && item.publicationState !== "pending",
  );
  const backlog = approved?.find(({ id }) => id === selected) ?? approved?.[0];
  const backlogPath = project + "/backlogs/" + backlog?.id;
  const tasks = useQuery({
    queryKey: [backlogPath],
    enabled: Boolean(backlog && !archived),
    queryFn: ({ signal }) =>
      authSession.request(backlogDetail, { url: backlogPath, signal }),
  });
  const mappings = useQuery({
    queryKey: [url, "mappings"],
    queryFn: ({ signal }) => listAll(issue, url + "/issue-mappings", signal),
  });
  const parsed = uuid.safeParse(params.get("operation"));
  const id = parsed.success ? parsed.data : null;
  const job = useProjectOperation(project, id);
  const previousPublication = useRef<string>();
  const submit = useOperationSubmission((operation) => {
    setParams({ operation }, { replace: true });
  });
  const active = Boolean(
    id && (job.isPending || (job.data && operationActive(job.data))),
  );
  const resultPath = job.data?.result;
  const hasPublication = Boolean(
    id &&
    job.data?.status === "completed" &&
    resultPath === "/api/v1" + url + "/publications/" + id,
  );
  const results = useQuery({
    queryKey: [url, "publication", id],
    enabled: hasPublication,
    queryFn: ({ signal }) =>
      authSession.request(publication, {
        url: url + "/publications/" + id,
        signal,
      }),
  });
  const settled =
    job.data?.status === "completed" || job.data?.status === "failed";
  useEffect(() => {
    if (!settled) return;
    void client.invalidateQueries({ queryKey: [url, "mappings"] });
    void client.invalidateQueries({ queryKey: [project + "/backlogs"] });
  }, [client, id, project, settled, url]);
  function publish(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!tasks.data || submit.isPending || active || archived) return;
    const taskIds = new FormData(event.currentTarget)
      .getAll("task")
      .map(String);
    if (!taskIds.length || taskIds.length > 100) {
      setSelectionError("Select 1 to 100 backlog items.");
      return;
    }
    setSelectionError("");
    submit.mutate({
      url: url + "/publications",
      data: { backlogId: tasks.data.id, taskIds },
      revision: tasks.data.revision,
    });
  }
  return (
    <section
      className="workspace-card github-publication"
      aria-label="GitHub publication"
    >
      <h2 className="page-section-title">Publish backlog</h2>
      {backlogs.isError && <p role="alert">{backlogs.error.message}</p>}
      {connected && !archived && approved?.length === 0 && (
        <p>No approved backlog ready for publication.</p>
      )}
      {connected && !archived && backlog && (
        <>
          <label>
            Approved backlog{" "}
            <select
              value={backlog.id}
              onChange={(event) => setSelected(event.target.value)}
            >
              {approved?.map((item) => (
                <option key={item.id} value={item.id}>
                  Version {item.version} · {item.publicationState}
                </option>
              ))}
            </select>
          </label>
          {tasks.isPending && <p role="status">Loading backlog tasks…</p>}
          {tasks.isError && <p role="alert">{tasks.error.message}</p>}
          {tasks.data && (
            <form key={tasks.data.id} onSubmit={publish}>
              <fieldset disabled={submit.isPending || active || job.isError}>
                <legend>Items to publish</legend>
                {tasks.data.tasks.map((task) => (
                  <label key={task.id} className="github-publication__task">
                    <input type="checkbox" name="task" value={task.id} />{" "}
                    {task.title}
                  </label>
                ))}
                <button className="button" type="submit">
                  Publish selected issues
                </button>
              </fieldset>
            </form>
          )}
        </>
      )}
      {selectionError && <p role="alert">{selectionError}</p>}
      {submit.isError && (
        <p role="alert">
          {submit.error.message}{" "}
          <button type="button" onClick={() => void tasks.refetch()}>
            Reload revision
          </button>
        </p>
      )}
      {active && (
        <p role="status">
          GitHub operation{" "}
          {job.data?.stage === "retry_wait"
            ? "waiting to retry"
            : (job.data?.status ?? "queued")}
          .
        </p>
      )}
      {job.isError && (
        <p role="alert">
          {job.error.message}{" "}
          <button type="button" onClick={() => void job.refetch()}>
            Retry status
          </button>
        </p>
      )}
      {job.data?.status === "failed" && (
        <p role="alert">
          {job.data.error?.message ?? "The GitHub operation failed."}
        </p>
      )}
      {hasPublication && results.isPending && (
        <p role="status">Loading publication results…</p>
      )}
      {results.isError && <p role="alert">{results.error.message}</p>}
      {results.data && (
        <>
          <h3>Publication {results.data.status.replaceAll("_", " ")}</h3>
          <p>
            Issues {results.data.confirmedTaskCount}/
            {results.data.publishableTaskCount} · Relationships{" "}
            {results.data.confirmedRelationshipCount}/
            {results.data.requiredRelationshipCount}
          </p>
          <IssueList issues={results.data.issues} />
        </>
      )}
      {connected && !archived && (
        <button
          type="button"
          disabled={submit.isPending || active || job.isError}
          onClick={() => {
            previousPublication.current =
              results.data?.id ?? previousPublication.current;
            submit.mutate({
              url: url + "/reconciliations",
              data: previousPublication.current
                ? { publicationId: previousPublication.current }
                : {},
            });
          }}
        >
          Reconcile GitHub issues
        </button>
      )}
      <h2>Remote issues</h2>
      {mappings.isPending && <p role="status">Loading issue mappings…</p>}
      {mappings.isError && (
        <p role="alert">
          {mappings.error.message}{" "}
          <button type="button" onClick={() => void mappings.refetch()}>
            Retry
          </button>
        </p>
      )}
      {mappings.data?.length === 0 && <p>No remote issue mappings.</p>}
      {mappings.data && <IssueList issues={mappings.data} />}
    </section>
  );
}

function IssueList({ issues }: { issues: z.infer<typeof issue>[] }) {
  return (
    <ul className="github-issue-list">
      {issues.map((item) => {
        const label =
          item.issueNumber === null
            ? "Issue pending"
            : "Issue #" + item.issueNumber;
        const href =
          item.issueUrl &&
          /^https:\/\/github\.com\/[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+\/issues\/\d+$/.test(
            item.issueUrl,
          )
            ? item.issueUrl
            : undefined;
        return (
          <li key={item.connectionId + item.taskId}>
            {href ? <a href={href}>{label}</a> : label}
            <span className="status-pill">{item.remoteState}</span>
            <span
              className="status-pill"
              data-tone={
                item.syncState === "synced"
                  ? "success"
                  : item.syncState === "failed"
                    ? "danger"
                    : "warning"
              }
            >
              {item.syncState}
            </span>
          </li>
        );
      })}
    </ul>
  );
}

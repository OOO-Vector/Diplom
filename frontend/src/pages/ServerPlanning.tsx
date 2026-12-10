import { useEffect, useRef, useState, type FormEvent } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import {
  Link,
  useBeforeUnload,
  useBlocker,
  useSearchParams,
} from "react-router-dom";
import { z } from "zod";
import { workspaceKey } from "../features/account/accountWorkspace";
import { authSession } from "../features/account/authSession";
import { specificationsApi } from "../features/projects/api/specificationsApi";
import {
  backlogDetail,
  backlogSummary,
  taskType,
  type BacklogTask,
  type ServerBacklog,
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
import { checkTaskDocumentFile } from "../features/projects/model/validateTaskDocument";
import { useWorkspace } from "../features/projects/model/workspaceContext";
import { ApiError } from "../shared/api/requestApi";
import { ServerDecompositionProgress } from "./DecompositionProgress";
import { SpecificationUpload } from "./SpecificationUpload";
import "./ReleaseWorkspace.css";

export function ServerPlanning({ projectId }: { projectId: string }) {
  const { archived } = useWorkspace();
  const project = projectPath(projectId);
  const backlogUrl = project + "/backlogs";
  const client = useQueryClient();
  const [params, setParams] = useSearchParams();
  const fileId = params.get("specification") ?? "";
  const [uploadError, setUploadError] = useState("");
  const upload = useRef<AbortController>();
  const specsKey = [project, "specifications"];
  useEffect(() => () => upload.current?.abort(), []);
  const specs = useQuery({
    queryKey: specsKey,
    queryFn: ({ signal }) => specificationsApi.latest(projectId, signal),
  });
  const selectedId = fileId || params.get("decompose");
  const selected =
    specs.data?.find(({ id }) => id === selectedId) ?? specs.data?.[0];
  const backlogs = useQuery({
    queryKey: [backlogUrl],
    queryFn: ({ signal }) => listAll(backlogSummary, backlogUrl, signal),
  });
  const backlogId = params.get("backlog") ?? "";
  const [unsaved, setUnsaved] = useState(false);
  const backlog =
    backlogs.data?.find(({ id }) => id === backlogId) ?? backlogs.data?.[0];
  const [showText, setShowText] = useState(false);
  const text = useQuery({
    queryKey: [project, "specification-text", selected?.id],
    enabled: Boolean(showText && selected),
    queryFn: ({ signal }) =>
      specificationsApi.source(projectId, selected!.id, signal),
  });
  const operationParam = z.string().uuid().safeParse(params.get("operation"));
  const operationStorage = workspaceKey("team-ai.decomposition:" + projectId);
  const [rememberedOperation] = useState(() => {
    try {
      return (
        z.string().uuid().safeParse(sessionStorage.getItem(operationStorage))
          .data ?? null
      );
    } catch {
      return null;
    }
  });
  const operationId = operationParam.data ?? rememberedOperation;
  const job = useProjectOperation(project, operationId);
  const resultPrefix = "/api/v1" + backlogUrl + "/";
  const resultPath = job.data?.result;
  const generatedBacklog =
    job.data?.status === "completed" && resultPath?.startsWith(resultPrefix)
      ? z.string().uuid().safeParse(resultPath.slice(resultPrefix.length)).data
      : undefined;
  const operationMissing =
    job.error instanceof ApiError && job.error.status === 404;
  useEffect(() => {
    if (!operationId) return;
    try {
      if (operationMissing) sessionStorage.removeItem(operationStorage);
      else sessionStorage.setItem(operationStorage, operationId);
    } catch {
      // The URL still restores an operation when tab storage is unavailable.
    }
  }, [operationId, operationMissing, operationStorage]);
  const completedJob = useRef<string>();
  const start = useOperationSubmission((id) => {
    setParams(
      (current) => {
        const next = new URLSearchParams(current);
        next.delete("decompose");
        next.set("operation", id);
        return next;
      },
      { replace: true },
    );
  });
  const active = Boolean(
    operationId && (job.isPending || (job.data && operationActive(job.data))),
  );
  useEffect(() => {
    if (
      job.data?.status === "completed" &&
      completedJob.current !== job.data.id
    ) {
      completedJob.current = job.data.id;
      void client.invalidateQueries({ queryKey: [backlogUrl] });
      if (generatedBacklog && !backlogId)
        setParams(
          (current) => {
            const next = new URLSearchParams(current);
            next.set("backlog", generatedBacklog);
            return next;
          },
          { replace: true },
        );
    }
  }, [backlogId, backlogUrl, client, generatedBacklog, job.data, setParams]);

  const uploadFile = useMutation({
    mutationFn: async (file: File) => {
      const error = checkTaskDocumentFile(file);
      if (error) throw new Error(error.error);
      const controller = new AbortController();
      upload.current = controller;
      return specificationsApi.upload(projectId, file, controller.signal);
    },
    onSuccess: (saved) => {
      setParams(
        (current) => {
          const next = new URLSearchParams(current);
          next.set("specification", saved.id);
          return next;
        },
        { replace: true },
      );
      client.setQueryData<typeof specs.data>(specsKey, (current) => [
        saved,
        ...(current ?? []).filter(({ id }) => id !== saved.id),
      ]);
      void client.invalidateQueries({ queryKey: specsKey });
    },
    onError: (error) => {
      setUploadError(
        error instanceof ApiError &&
          error.code === "SPECIFICATION_TEXT_TOO_LARGE"
          ? "The extracted text exceeds the 200,000-character limit."
          : error.message,
      );
    },
  });
  const confirm = params.get("decompose") === selected?.id && Boolean(selected);
  const decomposeParams = new URLSearchParams(params);
  if (selected) decomposeParams.set("decompose", selected.id);
  return (
    <section className="project-tasks release-workspace workspace-page planning-page">
      <div className="project-tasks__heading">
        <h1 className="page-title">Project tasks</h1>
      </div>
      <section
        className="workspace-card planning-specification"
        aria-labelledby="planning-specifications"
        data-empty={specs.data?.length === 0 || undefined}
      >
        <div className="workspace-section-heading">
          <h2 id="planning-specifications" className="page-section-title">
            Specifications
          </h2>
          {!archived && (
            <SpecificationUpload
              disabled={uploadFile.isPending}
              onChoose={(file) => {
                setUploadError("");
                uploadFile.mutate(file);
              }}
            />
          )}
        </div>
        {uploadFile.isPending && (
          <p role="status">Uploading and extracting text…</p>
        )}
        {uploadError && <p role="alert">{uploadError}</p>}
        {specs.isPending && <p role="status">Loading specifications…</p>}
        {specs.isError && (
          <p role="alert">
            {specs.error.message}{" "}
            <button type="button" onClick={() => void specs.refetch()}>
              Retry
            </button>
          </p>
        )}
        {specs.data?.length === 0 && (
          <p className="workspace-empty">
            {archived
              ? "No specifications uploaded."
              : "Upload a TXT or a text-layer PDF to start a backlog."}
          </p>
        )}
        {selected && (
          <>
            <label>
              Specification
              <select
                value={selected.id}
                onChange={(event) => {
                  const next = new URLSearchParams(params);
                  next.set("specification", event.target.value);
                  setParams(next, { replace: true });
                }}
              >
                {specs.data?.map((item) => (
                  <option key={item.id} value={item.id}>
                    {item.name}
                    {item.version && " · Version " + item.version}
                  </option>
                ))}
              </select>
            </label>
            <p className="workspace-meta" role="status">
              Loaded file: {selected.name}
            </p>
            <div className="workspace-actions">
              <button
                type="button"
                aria-expanded={showText}
                onClick={() => setShowText(!showText)}
              >
                {showText ? "Hide extracted text" : "Show extracted text"}
              </button>
              {!archived &&
                !active &&
                !uploadError &&
                (confirm ? (
                  <button
                    type="button"
                    className="button"
                    disabled={start.isPending}
                    onClick={() =>
                      start.mutate({
                        url:
                          project +
                          "/specifications/" +
                          selected.id +
                          "/decompositions",
                      })
                    }
                  >
                    {start.isPending ? "Submitting…" : "Start AI decomposition"}
                  </button>
                ) : (
                  <Link
                    className="button"
                    to={project + "/tasks?" + decomposeParams}
                  >
                    Decompose into tasks
                  </Link>
                ))}
            </div>
            {showText &&
              (text.isPending ? (
                <p role="status">Loading extracted text…</p>
              ) : text.isError ? (
                <p role="alert">{text.error.message}</p>
              ) : (
                <p className="release-excerpt specification-excerpt">
                  {text.data?.text}
                </p>
              ))}
          </>
        )}
        {start.isError && (
          <p role="alert">
            {start.error instanceof ApiError && start.error.status === 503
              ? "AI decomposition is currently unavailable. Try again later."
              : start.error instanceof ApiError && start.error.status === 400
                ? "The generation request was invalid. Select a specification version and try again."
                : start.error.message}
          </p>
        )}
        {operationId && (
          <section
            className="planning-operation"
            aria-label="Decomposition status"
          >
            {job.isPending && <p role="status">Loading operation…</p>}
            {job.isError && (
              <p role="alert">
                {job.error.message}{" "}
                <button type="button" onClick={() => void job.refetch()}>
                  Retry status
                </button>
              </p>
            )}
            {job.data && <ServerDecompositionProgress operation={job.data} />}
            {generatedBacklog && generatedBacklog !== backlog?.id && (
              <button
                type="button"
                disabled={unsaved}
                onClick={() =>
                  setParams((current) => {
                    const next = new URLSearchParams(current);
                    next.set("backlog", generatedBacklog);
                    return next;
                  })
                }
              >
                Open generated backlog
              </button>
            )}
            {job.data?.status === "failed" && (
              <>
                <p role="alert">
                  {decompositionError(
                    job.data.error?.code,
                    Boolean(job.data.error?.retryable),
                  )}
                </p>
                <p className="decomposition-reference">
                  Operation reference <code>{operationId}</code>
                  {job.data.error?.correlationId && (
                    <>
                      {" "}
                      · Support correlation{" "}
                      <code>{job.data.error.correlationId}</code>
                    </>
                  )}
                </p>
              </>
            )}
            {!archived &&
              job.data?.status === "failed" &&
              job.data.error?.retryable && (
                <button
                  type="button"
                  className="button"
                  disabled={start.isPending}
                  onClick={() =>
                    start.mutate({
                      url: project + "/operations/" + operationId + "/retries",
                    })
                  }
                >
                  {start.isPending
                    ? "Submitting retry…"
                    : "Retry decomposition"}
                </button>
              )}
          </section>
        )}
      </section>
      <section
        className="workspace-card planning-backlogs"
        aria-labelledby="planning-backlogs"
      >
        <div className="workspace-section-heading">
          <h2 id="planning-backlogs" className="page-section-title">
            Backlogs
          </h2>
          {backlog && ["approved", "published"].includes(backlog.status) && (
            <Link
              className="button button--secondary"
              to={project + "/settings/github"}
            >
              GitHub publication
            </Link>
          )}
        </div>
        {backlogs.isPending && <p role="status">Loading backlogs…</p>}
        {backlogs.isError && (
          <p role="alert">
            {backlogs.error.message}{" "}
            <button type="button" onClick={() => void backlogs.refetch()}>
              Retry
            </button>
          </p>
        )}
        {backlogs.data?.length === 0 && (
          <p className="workspace-empty">
            No server backlogs yet. Generated drafts appear here for review.
          </p>
        )}
        {backlog && (
          <>
            <label>
              Backlog version
              <select
                value={backlog.id}
                disabled={unsaved}
                onChange={(event) => {
                  const next = new URLSearchParams(params);
                  next.set("backlog", event.target.value);
                  setParams(next);
                }}
              >
                {backlogs.data?.map((item) => (
                  <option key={item.id} value={item.id}>
                    {" "}
                    Version {item.version} · {item.status}
                  </option>
                ))}
              </select>
            </label>
            <ServerBacklogEditor
              key={backlog.id}
              url={backlogUrl + "/" + backlog.id}
              collection={backlogUrl}
              onDirty={setUnsaved}
            />
          </>
        )}
      </section>
    </section>
  );
}

function decompositionError(code: string | undefined, retryable: boolean) {
  switch (code) {
    case "INVALID_PROVIDER_RESPONSE":
      return retryable
        ? "The generated backlog did not pass validation. Retry from the same specification version."
        : "The generated backlog did not pass validation. Review the specification before starting a new generation.";
    case "PROVIDER_REJECTED":
      return "The AI provider could not process this specification. Check for clear, concise requirements or split a large specification before starting again.";
    case "PROVIDER_UNAVAILABLE":
    case "PROVIDER_RATE_LIMITED":
    case "RETRY_EXHAUSTED":
      return "The AI provider could not complete generation within the allowed attempts. Try again later when retry is available.";
    case "OPERATION_TIMEOUT":
      return "Generation exceeded its time limit. Retry when available, or use a shorter specification.";
    case "OPERATION_ACCESS_REVOKED":
      return "Generation stopped because project access changed. Check your project permissions.";
    default:
      return "The draft could not be saved. Use the operation reference when contacting support.";
  }
}

const validation = z.object({
  valid: z.literal(true),
  revision: z.number().int(),
});
const transitions: Record<string, string[]> = {
  ready: ["in_progress", "cancelled"],
  in_progress: ["in_review", "cancelled"],
  in_review: ["in_progress", "done", "cancelled"],
};

function ServerBacklogEditor({
  url,
  collection,
  onDirty,
}: {
  url: string;
  collection: string;
  onDirty: (dirty: boolean) => void;
}) {
  const { archived, isProjectOwner } = useWorkspace();
  const client = useQueryClient();
  const previous = useRef<{ payload: string; key: string }>();
  const [taskId, setTaskId] = useState<string>();
  const [dirty, setDirty] = useState(false);
  const [editorTab, setEditorTab] = useState<"details" | "dependencies">(
    "details",
  );
  const discardDialog = useRef<HTMLDialogElement>(null);
  const nextSelection = useRef<() => void>();
  const blocker = useBlocker(
    ({ currentLocation, nextLocation }) =>
      dirty &&
      (currentLocation.pathname !== nextLocation.pathname ||
        new URLSearchParams(currentLocation.search).get("backlog") !==
          new URLSearchParams(nextLocation.search).get("backlog")),
  );
  useEffect(() => onDirty(dirty), [dirty, onDirty]);
  useBeforeUnload((event) => {
    if (dirty) {
      event.preventDefault();
      event.returnValue = "";
    }
  });
  useEffect(() => {
    if (blocker.state === "blocked") discardDialog.current?.showModal();
  }, [blocker.state]);

  function selectTask(id: string) {
    if (id === taskId) return;
    const change = () => {
      edit.reset();
      setTaskId(id);
      setDeleteConfirmed(false);
      setEditorTab("details");
    };
    if (dirty) {
      nextSelection.current = change;
      discardDialog.current?.showModal();
    } else change();
  }
  const [deleteConfirmed, setDeleteConfirmed] = useState(false);
  const backlog = useQuery({
    queryKey: [url],
    queryFn: ({ signal }) =>
      authSession.request(backlogDetail, { url, signal }),
  });
  const graph = backlog.data;
  const edit = useMutation({
    mutationFn: ({
      path,
      method,
      data,
      revision,
    }: {
      path: string;
      method: string;
      data?: unknown;
      revision: number;
    }) => {
      const payload = JSON.stringify({ path, data, revision });
      if (previous.current?.payload !== payload)
        previous.current = { payload, key: crypto.randomUUID() };
      return authSession.request(
        path === "/validation" ? validation : backlogDetail,
        {
          url: url + path,
          method,
          data,
          headers: {
            "If-Match": '"' + revision + '"',
            ...(method === "POST" &&
              path !== "/validation" && {
                "Idempotency-Key": previous.current.key,
              }),
          },
        },
      );
    },
    onSuccess: (result, command) => {
      previous.current = undefined;
      if (command.path.startsWith("/tasks") || command.path === "/dependencies")
        setDirty(false);
      if (command.method === "DELETE") {
        setTaskId(undefined);
        setDeleteConfirmed(false);
      }
      if ("tasks" in result) {
        client.setQueryData([url], result);
        void client.invalidateQueries({ queryKey: [collection] });
      }
    },
    onError: (error, command) => {
      if (command.path === "/dependencies" && isDependencyCycle(error))
        setDirty(true);
    },
  });
  if (backlog.isError)
    return (
      <p role="alert">
        {backlog.error.message}{" "}
        <button type="button" onClick={() => void backlog.refetch()}>
          Retry
        </button>
      </p>
    );
  if (!graph) return <p role="status">Loading backlog…</p>;
  const task = graph.tasks.find(({ id }) => id === taskId);
  const taskTransitions = task ? (transitions[task.status] ?? []) : [];
  const locked =
    !["draft", "approved"].includes(graph.status) ||
    graph.publicationState !== "none";
  const cycleError =
    edit.variables?.path === "/dependencies" && isDependencyCycle(edit.error)
      ? edit.error.message
      : undefined;
  const run = (path: string, method: string, data?: unknown) => {
    if (!edit.isPending)
      edit.mutate({ path, method, data, revision: graph.revision });
  };
  const submitReview = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const fields = new FormData(event.currentTarget);
    const reason = String(fields.get("reason") ?? "").trim();
    if (!reason) {
      const field = event.currentTarget.elements.namedItem(
        "reason",
      ) as HTMLInputElement;
      field.setCustomValidity("Enter a rejection reason.");
      field.reportValidity();
      return;
    }
    run("/reviews", "POST", { outcome: "reject", reason });
  };
  return (
    <section className="backlog-editor" aria-label="Backlog details">
      <dialog
        className="workspace-dialog"
        ref={discardDialog}
        onClose={() => {
          nextSelection.current = undefined;
          if (blocker.state === "blocked") blocker.reset();
        }}
        aria-labelledby="discard-task-edits"
      >
        <h3 id="discard-task-edits">Discard unsaved task edits?</h3>
        <div className="workspace-actions">
          <button
            type="button"
            className="button button--secondary"
            onClick={() => discardDialog.current?.close()}
          >
            Keep editing
          </button>
          <button
            type="button"
            className="button button--danger"
            onClick={() => {
              setDirty(false);
              nextSelection.current?.();
              if (blocker.state === "blocked") blocker.proceed();
              discardDialog.current?.close();
            }}
          >
            Discard changes
          </button>
        </div>
      </dialog>
      <header className="release-heading">
        <h3>Backlog editor</h3>
        <dl className="release-status">
          <div>
            <dt>Status</dt>
            <dd>
              <span
                className="status-pill"
                data-tone={
                  graph.status === "published" || graph.status === "approved"
                    ? "success"
                    : graph.status === "rejected"
                      ? "danger"
                      : "warning"
                }
              >
                {graph.status}
              </span>
            </dd>
          </div>
          <div>
            <dt>Revision</dt>
            <dd>{graph.revision}</dd>
          </div>
          <div>
            <dt>Publication</dt>
            <dd>{graph.publicationState.replaceAll("_", " ")}</dd>
          </div>
        </dl>
      </header>
      <div className="release-feedback" aria-live="polite">
        {edit.isPending && <span>Saving backlog action…</span>}
        {edit.isSuccess && (
          <span>
            {"valid" in edit.data
              ? "Backlog is valid."
              : edit.variables?.path === "/reviews"
                ? graph.status === "approved"
                  ? "Backlog approved."
                  : "Backlog rejected."
                : edit.variables?.path === "/dependencies"
                  ? "Dependencies saved."
                  : edit.variables?.method === "DELETE"
                    ? "Task removed."
                    : "Task saved."}
          </span>
        )}
        {edit.isError && !cycleError && (
          <div role="alert">
            {edit.error.message}{" "}
            {edit.error instanceof ApiError && edit.error.fields.join(", ")}{" "}
            <button type="button" onClick={() => void backlog.refetch()}>
              Reload revision
            </button>
          </div>
        )}
      </div>
      <div className="backlog-editor__grid">
        <div className="release-panel backlog-editor__outline">
          <h4>Task hierarchy</h4>
          {graph.tasks.length === 0 && <p>No tasks yet.</p>}
          <TaskHierarchy
            graph={graph}
            selected={taskId}
            onSelect={(id) => {
              if (!edit.isPending) selectTask(id);
            }}
          />
          {graph.dependencies.length > 0 && (
            <ul aria-label="Dependencies">
              {graph.dependencies.map(({ blockingTaskId, blockedTaskId }) => (
                <li key={blockingTaskId + blockedTaskId}>
                  {graph.tasks.find(({ id }) => id === blockingTaskId)?.title}{" "}
                  blocks{" "}
                  {graph.tasks.find(({ id }) => id === blockedTaskId)?.title}
                </li>
              ))}
            </ul>
          )}
        </div>
        <fieldset
          className="release-panel backlog-editor__actions"
          disabled={edit.isPending || archived}
        >
          <legend>Backlog actions</legend>
          {!locked && (
            <>
              <button type="button" onClick={() => selectTask("new")}>
                Add task
              </button>
              {taskId && (taskId === "new" || task) && (
                <section className="task-details" aria-label="Task editor">
                  <h4>{task?.title ?? "New task"}</h4>
                  {task && (
                    <div className="workspace-actions">
                      {(["details", "dependencies"] as const).map((tab) => (
                        <button
                          key={tab}
                          type="button"
                          className="button button--secondary"
                          aria-pressed={editorTab === tab}
                          disabled={dirty && editorTab !== tab}
                          onClick={() => setEditorTab(tab)}
                        >
                          {tab === "details" ? "Task details" : "Dependencies"}
                        </button>
                      ))}
                    </div>
                  )}
                  {graph.status === "approved" && (
                    <p>Saving structural changes invalidates approval.</p>
                  )}
                  {editorTab === "details" && (
                    <TaskForm
                      key={taskId + ":" + graph.revision}
                      task={task}
                      graph={graph}
                      onChange={() => setDirty(true)}
                      onSave={(data) =>
                        run(
                          task ? "/tasks/" + task.id : "/tasks",
                          task ? "PUT" : "POST",
                          data,
                        )
                      }
                    />
                  )}
                </section>
              )}
              {task &&
                !graph.tasks.some(
                  ({ parentTaskId }) => parentTaskId === task.id,
                ) &&
                (deleteConfirmed ? (
                  <>
                    <button
                      className="button button--danger"
                      type="button"
                      onClick={() => run("/tasks/" + task.id, "DELETE")}
                    >
                      Confirm removal
                    </button>
                    <button
                      type="button"
                      onClick={() => setDeleteConfirmed(false)}
                    >
                      Cancel
                    </button>
                  </>
                ) : (
                  <button
                    type="button"
                    disabled={dirty}
                    onClick={() => setDeleteConfirmed(true)}
                  >
                    Remove selected task
                  </button>
                ))}
              {task && editorTab === "dependencies" && (
                <DependencyForm
                  key={task.id + ":" + graph.revision}
                  graph={graph}
                  task={task}
                  cycleError={cycleError}
                  onChange={() => setDirty(true)}
                  onSave={(blockingIds) =>
                    run("/dependencies", "PUT", {
                      dependencies: [
                        ...graph.dependencies.filter(
                          ({ blockedTaskId }) => blockedTaskId !== task.id,
                        ),
                        ...blockingIds.map((blockingTaskId) => ({
                          blockingTaskId,
                          blockedTaskId: task.id,
                        })),
                      ],
                    })
                  }
                />
              )}
            </>
          )}
          {task && taskTransitions.length > 0 && (
            <label>
              Change task status
              <select
                value=""
                disabled={dirty}
                onChange={(event) =>
                  run("/tasks/" + task.id + "/status", "PATCH", {
                    status: event.target.value,
                  })
                }
              >
                <option value="" disabled>
                  {task.status.replaceAll("_", " ")}
                </option>
                {taskTransitions.map((state) => (
                  <option key={state} value={state}>
                    {state.replaceAll("_", " ")}
                  </option>
                ))}
              </select>
            </label>
          )}
          <button type="button" onClick={() => run("/validation", "POST")}>
            Validate backlog
          </button>
          {isProjectOwner && !locked && graph.status === "draft" && (
            <form onSubmit={submitReview}>
              <label>
                Rejection reason{" "}
                <input
                  name="reason"
                  maxLength={2000}
                  onChange={(event) =>
                    event.currentTarget.setCustomValidity("")
                  }
                />
              </label>
              <button
                className="button"
                disabled={dirty}
                type="button"
                onClick={() => run("/reviews", "POST", { outcome: "approve" })}
              >
                Approve backlog
              </button>
              <button
                className="button button--danger"
                type="submit"
                disabled={dirty}
              >
                Reject backlog
              </button>
            </form>
          )}
        </fieldset>
      </div>
    </section>
  );
}

function TaskHierarchy({
  graph,
  selected,
  onSelect,
}: {
  graph: ServerBacklog;
  selected?: string;
  onSelect: (id: string) => void;
}) {
  const [collapsed, setCollapsed] = useState<Set<string>>(() => new Set());
  function branch(parent: string | null, visited: Set<string>) {
    const children = graph.tasks.filter(
      (item) => item.parentTaskId === parent && !visited.has(item.id),
    );
    if (!children.length) return null;
    return (
      <ul className="planning-tree">
        {children
          .sort((first, second) => first.sortOrder - second.sortOrder)
          .map((task) => (
            <li key={task.id}>
              <div className="planning-tree__row">
                {graph.tasks.some(
                  ({ parentTaskId }) => parentTaskId === task.id,
                ) && (
                  <button
                    type="button"
                    className="button button--secondary tree-toggle"
                    aria-expanded={!collapsed.has(task.id)}
                    aria-label={
                      (collapsed.has(task.id) ? "Expand " : "Collapse ") +
                      task.title
                    }
                    onClick={() =>
                      setCollapsed((current) => {
                        const next = new Set(current);
                        if (!next.delete(task.id)) next.add(task.id);
                        return next;
                      })
                    }
                  >
                    {collapsed.has(task.id) ? "▸" : "▾"}
                  </button>
                )}
                <button
                  type="button"
                  className="planning-tree__task"
                  aria-pressed={selected === task.id}
                  onClick={() => onSelect(task.id)}
                >
                  {task.title}
                </button>
                <div className="planning-tree__meta">
                  <span className="status-pill" data-type={task.type}>
                    {task.type}
                  </span>
                  <span>Priority {task.priority}</span>
                  <span
                    className="status-pill"
                    data-tone={task.status === "done" ? "success" : undefined}
                  >
                    {task.status.replaceAll("_", " ")}
                  </span>
                </div>
              </div>
              {!collapsed.has(task.id) &&
                branch(task.id, new Set([...visited, task.id]))}
            </li>
          ))}
      </ul>
    );
  }
  return branch(null, new Set());
}

function TaskForm({
  task,
  graph,
  onChange,
  onSave,
}: {
  task?: BacklogTask;
  graph: ServerBacklog;
  onChange: () => void;
  onSave: (data: unknown) => void;
}) {
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const fields = new FormData(event.currentTarget);
    const title = String(fields.get("title")).trim();
    if (!title) return;
    onSave({
      type: taskType.parse(fields.get("type")),
      title,
      description: String(fields.get("description")).trim() || null,
      acceptanceCriteria:
        String(fields.get("acceptanceCriteria")).trim() || null,
      parentTaskId: fields.get("parent") || null,
      priority: Number(fields.get("priority")),
      sortOrder: Number(fields.get("sortOrder")),
    });
  }
  return (
    <form onSubmit={submit} onChange={onChange}>
      <label>
        Title{" "}
        <input
          name="title"
          defaultValue={task?.title}
          maxLength={250}
          required
        />
      </label>
      <label>
        Type{" "}
        <select name="type" defaultValue={task?.type ?? "task"}>
          {taskType.options.map((type) => (
            <option key={type}>{type}</option>
          ))}
        </select>
      </label>
      <label>
        Parent{" "}
        <select name="parent" defaultValue={task?.parentTaskId ?? ""}>
          <option value="">None</option>
          {graph.tasks
            .filter(({ id }) => id !== task?.id)
            .map(({ id, title }) => (
              <option key={id} value={id}>
                {title}
              </option>
            ))}
        </select>
      </label>
      <label>
        Description{" "}
        <textarea
          name="description"
          defaultValue={task?.description ?? ""}
          maxLength={8000}
        />
      </label>
      <label>
        Acceptance criteria{" "}
        <textarea
          name="acceptanceCriteria"
          defaultValue={task?.acceptanceCriteria ?? ""}
          maxLength={8000}
        />
      </label>
      <label>
        Priority{" "}
        <input
          name="priority"
          type="number"
          defaultValue={task?.priority ?? 3}
          min={1}
          max={5}
          required
        />
      </label>
      <label>
        Order{" "}
        <input
          name="sortOrder"
          type="number"
          defaultValue={task?.sortOrder ?? graph.tasks.length}
          min={0}
          required
        />
      </label>
      <button type="submit">Save task</button>
    </form>
  );
}

function isDependencyCycle(error: unknown): error is ApiError {
  return (
    error instanceof ApiError &&
    error.status === 422 &&
    error.code === "DEPENDENCY_CYCLE"
  );
}

function DependencyForm({
  graph,
  task,
  cycleError,
  onChange,
  onSave,
}: {
  graph: ServerBacklog;
  task: BacklogTask;
  cycleError?: string;
  onChange: () => void;
  onSave: (ids: string[]) => void;
}) {
  const [query, setQuery] = useState("");
  const [blockers, setBlockers] = useState(
    () =>
      new Set(
        graph.dependencies
          .filter(({ blockedTaskId }) => blockedTaskId === task.id)
          .map(({ blockingTaskId }) => blockingTaskId),
      ),
  );
  const options = graph.tasks.filter(
    ({ id, title }) =>
      id !== task.id &&
      (blockers.has(id) ||
        title.toLowerCase().includes(query.trim().toLowerCase())),
  );
  const reachable = new Set([task.id]);
  if (cycleError) {
    const outgoing = new Map<string, string[]>();
    for (const { blockingTaskId, blockedTaskId } of graph.dependencies) {
      const targets = outgoing.get(blockingTaskId) ?? [];
      targets.push(blockedTaskId);
      outgoing.set(blockingTaskId, targets);
    }
    // An added blocker closes a cycle if the edited task already reaches it.
    for (const id of reachable)
      for (const next of outgoing.get(id) ?? []) reachable.add(next);
  }
  const invalid = options.filter(
    ({ id }) => cycleError && blockers.has(id) && reachable.has(id),
  );
  return (
    <form
      onSubmit={(event) => {
        event.preventDefault();
        onSave([...blockers]);
      }}
    >
      <h4>Tasks blocking {task.title}</h4>
      {cycleError && (
        <p id="dependency-cycle-feedback" role="alert">
          {cycleError}
          {invalid.length > 0 && (
            <span className="dependency-cycle-tasks">
              Review blockers for {task.title}:{" "}
              {invalid.map(({ title }) => title).join(", ")}.
            </span>
          )}
        </p>
      )}
      <label>
        Search dependencies{" "}
        <input
          type="search"
          value={query}
          onChange={(event) => setQuery(event.target.value)}
        />
      </label>
      <div className="workspace-choices dependency-choices">
        {options.length === 0 && <p>No matching tasks.</p>}
        {options.map(({ id, title }) => {
          const invalidChoice = invalid.some((item) => item.id === id);
          return (
            <label
              key={id}
              className={invalidChoice ? "dependency-cycle-choice" : undefined}
            >
              <input
                type="checkbox"
                checked={blockers.has(id)}
                aria-invalid={invalidChoice || undefined}
                aria-describedby={
                  invalidChoice ? "dependency-cycle-feedback" : undefined
                }
                onChange={() => {
                  setBlockers((current) => {
                    const next = new Set(current);
                    if (!next.delete(id)) next.add(id);
                    return next;
                  });
                  onChange();
                }}
              />
              {title}
            </label>
          );
        })}
      </div>
      <button type="submit">Save dependencies</button>
    </form>
  );
}

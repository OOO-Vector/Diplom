import { useEffect, useRef, useState, type FormEvent } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useSearchParams } from "react-router-dom";
import { z } from "zod";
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
import { SpecificationUpload } from "./SpecificationUpload";
import "./ReleaseWorkspace.css";

export function ServerPlanning({ projectId }: { projectId: string }) {
  const { archived } = useWorkspace();
  const project = projectPath(projectId);
  const backlogUrl = project + "/backlogs";
  const client = useQueryClient();
  const [params, setParams] = useSearchParams();
  const [fileId, setFileId] = useState("");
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
  const [backlogId, setBacklogId] = useState("");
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
  const operationId = operationParam.success ? operationParam.data : null;
  const job = useProjectOperation(project, operationId);
  const start = useOperationSubmission((id) => {
    setParams({ operation: id }, { replace: true });
  });
  const active = Boolean(
    operationId && (job.isPending || (job.data && operationActive(job.data))),
  );
  useEffect(() => {
    if (job.data?.status === "completed") {
      void client.invalidateQueries({ queryKey: [backlogUrl] });
      const prefix = "/api/v1" + backlogUrl + "/";
      const result = job.data.result;
      if (result?.startsWith(prefix)) {
        const parsed = z.string().uuid().safeParse(result.slice(prefix.length));
        if (parsed.success) setBacklogId(parsed.data);
      }
    }
  }, [backlogUrl, client, job.data?.status, job.data?.result]);

  const uploadFile = useMutation({
    mutationFn: async (file: File) => {
      const error = checkTaskDocumentFile(file);
      if (error) throw new Error(error.error);
      const controller = new AbortController();
      upload.current = controller;
      return specificationsApi.upload(projectId, file, controller.signal);
    },
    onSuccess: (saved) => {
      setFileId(saved.id);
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
  return (
    <section className="project-tasks release-workspace">
      <div className="project-tasks__heading">
        <h1>Project tasks</h1>
      </div>
      <div className="project-decisions__scroll">
        <h2>Specifications</h2>
        {!archived && (
          <SpecificationUpload
            disabled={uploadFile.isPending}
            onChoose={(file) => {
              setUploadError("");
              uploadFile.mutate(file);
            }}
          />
        )}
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
        {specs.data?.length === 0 && <p>No specifications uploaded.</p>}
        {selected && (
          <>
            <label>
              Specification
              <select
                value={selected.id}
                onChange={(event) => setFileId(event.target.value)}
              >
                {specs.data?.map((item) => (
                  <option key={item.id} value={item.id}>
                    {item.name}
                    {item.version && " · Version " + item.version}
                  </option>
                ))}
              </select>
            </label>
            <p role="status">Loaded file: {selected.name}</p>
            <button
              type="button"
              aria-expanded={showText}
              onClick={() => setShowText(!showText)}
            >
              {showText ? "Hide extracted text" : "Show extracted text"}
            </button>
            {showText &&
              (text.isPending ? (
                <p role="status">Loading extracted text…</p>
              ) : text.isError ? (
                <p role="alert">{text.error.message}</p>
              ) : (
                <p style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>
                  {text.data?.text}
                </p>
              ))}
            {!archived &&
              !active &&
              !uploadError &&
              (confirm ? (
                <button
                  type="button"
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
                  Start AI decomposition
                </button>
              ) : (
                <Link to={project + "/tasks?decompose=" + selected.id}>
                  Decompose into tasks
                </Link>
              ))}
          </>
        )}
        {start.isError && <p role="alert">{start.error.message}</p>}
        {operationId && (
          <section aria-label="Decomposition status">
            {job.isPending && <p role="status">Loading operation…</p>}
            {job.isError && (
              <p role="alert">
                {job.error.message}{" "}
                <button type="button" onClick={() => void job.refetch()}>
                  Retry status
                </button>
              </p>
            )}
            {job.data && (
              <p role="status">
                Decomposition{" "}
                {job.data.stage === "retry_wait"
                  ? "waiting to retry"
                  : job.data.status}
                .
              </p>
            )}
            {job.data?.error && <p role="alert">{job.data.error.message}</p>}
            {!archived &&
              job.data?.status === "failed" &&
              job.data.error?.retryable && (
                <button
                  type="button"
                  disabled={start.isPending}
                  onClick={() =>
                    start.mutate({
                      url: project + "/operations/" + operationId + "/retries",
                    })
                  }
                >
                  Retry decomposition
                </button>
              )}
          </section>
        )}
        <h2>Backlogs</h2>
        {backlogs.isPending && <p role="status">Loading backlogs…</p>}
        {backlogs.isError && (
          <p role="alert">
            {backlogs.error.message}{" "}
            <button type="button" onClick={() => void backlogs.refetch()}>
              Retry
            </button>
          </p>
        )}
        {backlogs.data?.length === 0 && <p>No server backlogs yet.</p>}
        {backlog && (
          <>
            <label>
              Backlog version
              <select
                value={backlog.id}
                onChange={(event) => setBacklogId(event.target.value)}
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
            />
          </>
        )}
      </div>
    </section>
  );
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
}: {
  url: string;
  collection: string;
}) {
  const { archived, isProjectOwner } = useWorkspace();
  const client = useQueryClient();
  const previous = useRef<{ payload: string; key: string }>();
  const [taskId, setTaskId] = useState<string>();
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
      if (command.method === "DELETE") {
        setTaskId(undefined);
        setDeleteConfirmed(false);
      }
      if ("tasks" in result) {
        client.setQueryData([url], result);
        void client.invalidateQueries({ queryKey: [collection] });
      }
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
      <header className="release-heading">
        <h3>Backlog editor</h3>
        <dl className="release-status">
          <div>
            <dt>Status</dt>
            <dd>{graph.status.replaceAll("_", " ")}</dd>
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
        {edit.isError && (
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
              setTaskId(id);
              setDeleteConfirmed(false);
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
              <button
                type="button"
                onClick={() => {
                  setTaskId("new");
                  setDeleteConfirmed(false);
                }}
              >
                Add task
              </button>
              {taskId && (taskId === "new" || task) && (
                <TaskForm
                  key={taskId + ":" + graph.revision}
                  task={task}
                  graph={graph}
                  onSave={(data) =>
                    run(
                      task ? "/tasks/" + task.id : "/tasks",
                      task ? "PUT" : "POST",
                      data,
                    )
                  }
                />
              )}
              {task &&
                !graph.tasks.some(
                  ({ parentTaskId }) => parentTaskId === task.id,
                ) &&
                (deleteConfirmed ? (
                  <>
                    <button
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
                    onClick={() => setDeleteConfirmed(true)}
                  >
                    Remove selected task
                  </button>
                ))}
              {task && (
                <DependencyForm
                  key={task.id + ":" + graph.revision}
                  graph={graph}
                  task={task}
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
                type="button"
                onClick={() => run("/reviews", "POST", { outcome: "approve" })}
              >
                Approve backlog
              </button>
              <button type="submit">Reject backlog</button>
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
  function branch(parent: string | null, visited: Set<string>) {
    const children = graph.tasks.filter(
      (item) => item.parentTaskId === parent && !visited.has(item.id),
    );
    if (!children.length) return null;
    return (
      <ul>
        {children
          .sort((first, second) => first.sortOrder - second.sortOrder)
          .map((task) => (
            <li key={task.id}>
              <button
                type="button"
                aria-pressed={selected === task.id}
                onClick={() => onSelect(task.id)}
              >
                {task.title}
              </button>{" "}
              {task.type} · Priority {task.priority} ·{" "}
              {task.status.replaceAll("_", " ")}
              {task.description && <p>{task.description}</p>}
              {task.acceptanceCriteria && (
                <p>Acceptance criteria · {task.acceptanceCriteria}</p>
              )}
              {branch(task.id, new Set([...visited, task.id]))}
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
  onSave,
}: {
  task?: BacklogTask;
  graph: ServerBacklog;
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
    <form onSubmit={submit}>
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

function DependencyForm({
  graph,
  task,
  onSave,
}: {
  graph: ServerBacklog;
  task: BacklogTask;
  onSave: (ids: string[]) => void;
}) {
  return (
    <form
      onSubmit={(event) => {
        event.preventDefault();
        onSave(
          new FormData(event.currentTarget).getAll("blockers").map(String),
        );
      }}
    >
      <label>
        Tasks blocking {task.title}
        <select
          multiple
          name="blockers"
          defaultValue={graph.dependencies
            .filter(({ blockedTaskId }) => blockedTaskId === task.id)
            .map(({ blockingTaskId }) => blockingTaskId)}
        >
          {graph.tasks
            .filter(({ id }) => id !== task.id)
            .map(({ id, title }) => (
              <option key={id} value={id}>
                {title}
              </option>
            ))}
        </select>
      </label>
      <button type="submit">Save dependencies</button>
    </form>
  );
}

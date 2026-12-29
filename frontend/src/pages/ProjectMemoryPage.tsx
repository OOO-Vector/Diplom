import { useEffect, useRef, useState, type FormEvent } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useParams, useSearchParams } from "react-router-dom";
import { z } from "zod";
import { authSession } from "../features/account/authSession";
import {
  listAll,
  operationActive,
  projectPath,
  sourceSchema,
} from "../features/projects/api/projectMemoryApi";
import { useWorkspace } from "../features/projects/model/workspaceContext";
import { useWorkspacePreference } from "../features/projects/model/workspacePreferences";
import {
  useOperationSubmission,
  useProjectOperation,
} from "../features/projects/api/useProjectOperation";
import "./ProjectDecisionsPage.css";
import "./ReleaseWorkspace.css";

const version = z.object({
  id: z.string().uuid(),
  version: z.number().int().positive(),
  title: z.string(),
  indexOperationId: z.string().uuid().nullish(),
  indexStatus: z.enum(["pending", "processing", "indexed", "failed"]),
});
const detail = z.object({ version, text: z.string() });
const status = {
  pending: "Not indexed",
  processing: "Indexing",
  indexed: "Indexed",
  failed: "Indexing failed",
};
const indexTone = (value: string) =>
  value === "indexed"
    ? "success"
    : value === "failed"
      ? "danger"
      : value === "processing"
        ? "warning"
        : undefined;
const sourceTypes = {
  specification: "Specifications",
  task: "Tasks",
  decision: "Decisions",
  manual: "Manual documents",
};

export default function ProjectMemoryPage() {
  const { projectId = "" } = useParams();
  return <ProjectMemory key={projectId} projectId={projectId} />;
}

function ProjectMemory({ projectId }: { projectId: string }) {
  const { archived } = useWorkspace();
  const client = useQueryClient();
  const project = projectPath(projectId);
  const url = project + "/knowledge-sources";
  const [params, setParams] = useSearchParams();
  const linkedSource = z.string().uuid().safeParse(params.get("source")).data;
  const linkedVersion = z.string().uuid().safeParse(params.get("version")).data;
  const [selected, setSelected] = useWorkspacePreference(
    projectId,
    "memory-source",
  );
  const [query, setQuery] = useState("");
  const [kind, setKind] = useWorkspacePreference(projectId, "memory-type");
  const previous = useRef<{ payload: string; key: string }>();
  const sources = useQuery({
    queryKey: [url],
    queryFn: ({ signal }) => listAll(sourceSchema, url, signal),
  });
  const visible =
    sources.data?.filter(
      (item) =>
        item.id === linkedSource ||
        ((!kind || item.sourceType === kind) &&
          item.latestVersion.title
            .toLowerCase()
            .includes(query.trim().toLowerCase())),
    ) ?? [];
  const source =
    visible.find(({ id }) => id === (linkedSource ?? selected)) ??
    (linkedSource ? undefined : visible[0]);
  function chooseSource(id: string) {
    setSelected(id);
    if (linkedSource) setParams({}, { replace: true });
  }
  const create = useMutation({
    mutationFn: (data: { title: string; text: string }) => {
      if (!data.title || !data.text || Array.from(data.text).length > 200000) {
        throw new Error(
          "Enter a title and up to 200,000 Unicode characters of text.",
        );
      }
      const payload = JSON.stringify(data);
      if (previous.current?.payload !== payload) {
        previous.current = { payload, key: crypto.randomUUID() };
      }
      return authSession.request(sourceSchema, {
        url,
        method: "POST",
        headers: { "Idempotency-Key": previous.current.key },
        data,
      });
    },
    onSuccess: (created) => {
      previous.current = undefined;
      client.setQueryData<typeof sources.data>([url], (current) => [
        created,
        ...(current ?? []).filter(({ id }) => id !== created.id),
      ]);
      chooseSource(created.id);
      setKind("");
      setQuery("");
      void client.invalidateQueries({ queryKey: [url] });
    },
  });
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (create.isPending || archived) return;
    const form = event.currentTarget;
    const fields = new FormData(form);
    create.mutate(
      {
        title: String(fields.get("title")).trim(),
        text: String(fields.get("text")).trim(),
      },
      { onSuccess: () => form.reset() },
    );
  }
  return (
    <section className="project-decisions release-workspace workspace-page memory-page">
      <header className="project-decisions__heading">
        <h1 className="page-title">Project memory</h1>
        <div className="workspace-actions">
          <Link
            className="button button--secondary"
            to={project + "/decisions"}
          >
            Decisions
          </Link>
          <Link
            className="button button--secondary"
            to={project + "/chat?view=docs"}
          >
            Assistant sources
          </Link>
        </div>
      </header>
      <div className="project-decisions__scroll">
        {sources.isPending && <p role="status">Loading sources…</p>}
        {sources.isError && (
          <p role="alert">
            {sources.error.message}{" "}
            <button type="button" onClick={() => void sources.refetch()}>
              Retry
            </button>
          </p>
        )}
        {sources.data?.length === 0 && (
          <p className="workspace-empty">No project sources yet.</p>
        )}
        {linkedSource && sources.isSuccess && !source && (
          <p role="alert">
            This cited source is unavailable.{" "}
            <button
              type="button"
              onClick={() => setParams({}, { replace: true })}
            >
              Show available sources
            </button>
          </p>
        )}
        {Boolean(sources.data?.length) && (
          <div className="workspace-actions memory-filters">
            <label>
              Search sources{" "}
              <input
                type="search"
                value={query}
                onChange={(event) => setQuery(event.target.value)}
              />
            </label>
            <label>
              Source type{" "}
              <select
                value={kind}
                onChange={(event) => setKind(event.target.value)}
              >
                <option value="">All sources</option>
                {Object.entries(sourceTypes).map(([id, label]) => (
                  <option key={id} value={id}>
                    {label}
                  </option>
                ))}
              </select>
            </label>
          </div>
        )}
        {Boolean(sources.data?.length) && !visible.length && (
          <p className="workspace-empty">No sources match these filters.</p>
        )}
        {visible.length > 0 && (
          <div className="workspace-split">
            <ul
              className="workspace-resource-list"
              aria-label="Knowledge sources"
            >
              {visible.map((item) => (
                <li key={item.id}>
                  <button
                    type="button"
                    className="button button--secondary"
                    aria-pressed={source?.id === item.id}
                    onClick={() => chooseSource(item.id)}
                  >
                    <strong>{item.latestVersion.title}</strong>
                    <span className="memory-source__badges">
                      {item.sourceType && (
                        <span className="status-pill">
                          {sourceTypes[item.sourceType]}
                        </span>
                      )}
                      <span
                        className="status-pill"
                        data-tone={indexTone(item.latestVersion.indexStatus)}
                      >
                        {status[
                          item.latestVersion.indexStatus as keyof typeof status
                        ] ?? item.latestVersion.indexStatus}
                      </span>
                    </span>
                  </button>
                </li>
              ))}
            </ul>
            {source && (
              <SourceVersions
                key={source.id + "/" + (linkedVersion ?? "")}
                project={project}
                url={url + "/" + source.id + "/versions"}
                latest={source.latestVersion.id}
                initial={linkedVersion}
              />
            )}
          </div>
        )}
        {!archived && (
          <form className="memory-source-form" onSubmit={submit}>
            <fieldset disabled={create.isPending}>
              <legend>Add manual knowledge</legend>
              <label>
                Title <input name="title" required maxLength={250} />
              </label>
              <label>
                Text <textarea name="text" required />
              </label>
              <button className="button" type="submit">
                Add source
              </button>
            </fieldset>
            {create.isPending && <p role="status">Saving source…</p>}
            {create.isError && <p role="alert">{create.error.message}</p>}
          </form>
        )}
      </div>
    </section>
  );
}

function SourceVersions({
  project,
  url,
  latest,
  initial,
}: {
  project: string;
  url: string;
  latest: string;
  initial?: string;
}) {
  const { archived } = useWorkspace();
  const client = useQueryClient();
  const [submitted, setSubmitted] = useState<{
    version: string;
    operation: string;
  }>();
  const [selected, setSelected] = useState(initial);
  const id = selected ?? latest;
  const versions = useQuery({
    queryKey: [url],
    queryFn: ({ signal }) => listAll(version, url, signal),
  });
  const source = useQuery({
    queryKey: [url, id],
    queryFn: ({ signal }) =>
      authSession.request(detail, { url: url + "/" + id, signal }),
    refetchInterval: (query) => {
      const state = query.state.data?.version.indexStatus;
      return id === latest && (state === "pending" || state === "processing")
        ? 4000
        : false;
    },
  });
  const jobId =
    (submitted?.version === id
      ? submitted.operation
      : source.data?.version.indexOperationId) ?? null;
  const job = useProjectOperation(project, jobId);
  const index = useOperationSubmission((operation) =>
    setSubmitted({ version: id, operation }),
  );
  const active = Boolean(
    jobId && (job.isPending || (job.data && operationActive(job.data))),
  );
  useEffect(() => {
    if (job.data?.status === "completed" || job.data?.status === "failed") {
      void client.invalidateQueries({ queryKey: [url] });
      void client.invalidateQueries({
        queryKey: [project + "/knowledge-sources"],
      });
    }
  }, [client, job.data?.id, job.data?.status, project, url]);
  return (
    <section
      className="workspace-card memory-source"
      aria-label="Source versions"
    >
      {versions.isError && <p role="alert">{versions.error.message}</p>}
      {versions.isPending && <p role="status">Loading versions…</p>}
      {versions.data && (
        <label>
          Source version
          <select
            value={id}
            onChange={(event) => setSelected(event.target.value)}
          >
            {versions.data.map((item) => (
              <option key={item.id} value={item.id}>
                Version {item.version}
              </option>
            ))}
          </select>
        </label>
      )}
      {source.isPending && <p role="status">Loading source text…</p>}
      {source.isError && (
        <p role="alert">
          {source.error.message}{" "}
          <button type="button" onClick={() => void source.refetch()}>
            Retry
          </button>
        </p>
      )}
      {source.data && (
        <>
          <div className="workspace-section-heading">
            <h2 className="page-section-title">{source.data.version.title}</h2>
            <div className="memory-source__badges">
              <span className="status-pill">
                Version {source.data.version.version}
              </span>
              <span
                className="status-pill"
                data-tone={indexTone(source.data.version.indexStatus)}
              >
                {status[source.data.version.indexStatus]}
              </span>
            </div>
          </div>
          {!archived && id === latest && (
            <button
              type="button"
              disabled={
                active ||
                index.isPending ||
                (submitted?.version === id && job.isError) ||
                source.data.version.indexStatus === "processing"
              }
              onClick={() =>
                index.mutate({ url: url + "/" + id + "/indexing-operations" })
              }
            >
              {source.data.version.indexStatus === "indexed"
                ? "Reindex source"
                : source.data.version.indexStatus === "failed"
                  ? "Retry indexing"
                  : "Index source"}
            </button>
          )}
          <p className="release-excerpt">{source.data.text}</p>
        </>
      )}
      {active && (
        <p role="status">
          Index operation{" "}
          {job.data?.stage === "retry_wait"
            ? "waiting to retry"
            : (job.data?.status ?? "queued")}
          .
        </p>
      )}
      {index.isError && <p role="alert">{index.error.message}</p>}
      {source.data?.version.indexStatus === "failed" && (
        <p role="alert">
          {job.data?.error?.message ?? "Indexing failed."} Retry this version
          after resolving the indexing error. If the provider rejected the
          request, ask the deployment operator to check its configuration.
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
    </section>
  );
}

import { useEffect, useRef, useState, type FormEvent } from "react";
import "./ReleaseWorkspace.css";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import {
  Link,
  useBeforeUnload,
  useBlocker,
  useNavigate,
} from "react-router-dom";
import { z } from "zod";
import { authSession } from "../features/account/authSession";
import {
  listAll,
  projectPath,
  sourceSchema,
} from "../features/projects/api/projectMemoryApi";

const savedVersion = z.object({ decisionId: z.string().uuid() });
const decision = z.object({ revision: z.number().int() });
const draftFields = ["title", "context", "decision", "rationale", "source"];

export function ServerProposalForm({
  projectId,
  decisionId,
}: {
  projectId: string;
  decisionId?: string;
}) {
  const sourcesPath = projectPath(projectId) + "/knowledge-sources";
  const decisionsPath = projectPath(projectId) + "/decisions";
  const decisionPath = decisionsPath + "/" + decisionId;
  const existing = useQuery({
    queryKey: [decisionPath],
    enabled: Boolean(decisionId),
    queryFn: ({ signal }) =>
      authSession.request(decision, { url: decisionPath, signal }),
  });
  const sourceQuery = useQuery({
    queryKey: [sourcesPath],
    queryFn: ({ signal }) => listAll(sourceSchema, sourcesPath, signal),
    retry: false,
  });
  const navigate = useNavigate();
  const dirty = useRef(false);
  const discardDialog = useRef<HTMLDialogElement>(null);
  const blocker = useBlocker(
    ({ currentLocation, nextLocation }) =>
      dirty.current &&
      (currentLocation.pathname !== nextLocation.pathname ||
        currentLocation.search !== nextLocation.search),
  );
  useBeforeUnload((event) => {
    if (dirty.current) {
      event.preventDefault();
      event.returnValue = "";
    }
  });
  useEffect(() => {
    if (blocker.state === "blocked") discardDialog.current?.showModal();
  }, [blocker.state]);
  const [query, setQuery] = useState("");
  const [sourceId, setSourceId] = useState("");
  const client = useQueryClient();
  const previous = useRef<{
    payload: string;
    key: string;
    revision?: number;
  }>();
  const save = useMutation({
    mutationFn: (fields: FormData) => {
      const source = sourceQuery.data?.find(
        (item) => item.id === fields.get("source"),
      );
      if (!source) throw new Error("Select a project source.");
      const data = {
        title: String(fields.get("title")).trim(),
        context: String(fields.get("context")).trim(),
        decision: String(fields.get("decision")).trim(),
        rationale: String(fields.get("rationale")).trim(),
        sourceReferences: [
          { sourceId: source.id, sourceVersionId: source.latestVersion.id },
        ],
      };
      const payload = JSON.stringify(data);
      const revision = existing.data?.revision;
      if (decisionId && revision === undefined)
        throw new Error("Load the current decision before saving a version.");
      if (
        previous.current?.payload !== payload ||
        previous.current?.revision !== revision
      ) {
        previous.current = { payload, key: crypto.randomUUID(), revision };
      }
      return authSession.request(savedVersion, {
        url: decisionId ? decisionPath + "/versions" : decisionsPath,
        method: "POST",
        data,
        headers: {
          "Idempotency-Key": previous.current.key,
          ...(previous.current.revision === undefined
            ? {}
            : { "If-Match": '"' + previous.current.revision + '"' }),
        },
      });
    },
    onSuccess: (version) => {
      dirty.current = false;
      if (blocker.state === "blocked") blocker.reset();
      discardDialog.current?.close();
      void client.invalidateQueries({ queryKey: [decisionsPath] });
      void client.invalidateQueries({
        queryKey: [decisionsPath + "/" + version.decisionId],
      });
      void client.invalidateQueries({
        queryKey: [decisionsPath + "/" + version.decisionId + "/versions"],
      });
      navigate(decisionsPath + "?decision=" + version.decisionId, {
        replace: true,
      });
    },
  });
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!save.isPending) save.mutate(new FormData(event.currentTarget));
  }
  return (
    <form
      className="project-decisions project-proposal release-workspace workspace-page"
      onChange={(event) => {
        const fields = new FormData(event.currentTarget);
        dirty.current = draftFields.some((name) => Boolean(fields.get(name)));
      }}
      onSubmit={submit}
    >
      <header>
        <h1 className="page-title">
          {decisionId ? "New decision version" : "New proposal"}
        </h1>
        <p id="proposal-source-help" className="workspace-meta">
          Every proposal needs a versioned project source.{" "}
          <Link to={projectPath(projectId) + "/memory"}>
            Open Project Memory
          </Link>
        </p>
        {sourceQuery.data?.length === 0 && (
          <p className="workspace-empty">
            Add a project source before saving a proposal.
          </p>
        )}
      </header>
      <dialog
        className="workspace-dialog"
        ref={discardDialog}
        aria-labelledby="discard-proposal-heading"
        aria-describedby="discard-proposal-message"
        onClose={() => {
          if (blocker.state === "blocked") blocker.reset();
        }}
      >
        <h2 id="discard-proposal-heading">Discard unsaved proposal changes?</h2>
        <p id="discard-proposal-message">Your entries have not been saved.</p>
        <div className="workspace-actions">
          <button type="button" onClick={() => discardDialog.current?.close()}>
            Keep editing
          </button>
          <button
            type="button"
            className="button button--danger"
            disabled={save.isPending}
            onClick={() => {
              if (blocker.state !== "blocked") return;
              dirty.current = false;
              blocker.proceed();
              discardDialog.current?.close();
            }}
          >
            Discard changes
          </button>
        </div>
      </dialog>
      <div className="project-decisions__scroll workspace-card proposal-editor">
        <fieldset className="proposal-editor__fields" disabled={save.isPending}>
          <label>
            Title
            <input name="title" required maxLength={250} />
          </label>
          <label>
            Context
            <textarea name="context" required maxLength={12000} />
          </label>
          <label>
            Decision
            <textarea name="decision" required maxLength={12000} />
          </label>
          <label>
            Rationale
            <textarea name="rationale" required maxLength={12000} />
          </label>
          <label>
            Search project sources{" "}
            <input
              type="search"
              value={query}
              onChange={(event) => setQuery(event.target.value)}
            />
          </label>
          <label>
            Project source
            <select
              name="source"
              aria-describedby="proposal-source-help"
              required
              value={sourceId}
              onChange={(event) => setSourceId(event.target.value)}
            >
              <option value="" disabled>
                Select a source version
              </option>
              {sourceQuery.data
                ?.filter(
                  (source) =>
                    source.id === sourceId ||
                    source.latestVersion.title
                      .toLowerCase()
                      .includes(query.trim().toLowerCase()),
                )
                .map((source) => (
                  <option key={source.id} value={source.id}>
                    {source.latestVersion.title}
                  </option>
                ))}
            </select>
          </label>
          {sourceQuery.isPending && <p role="status">Loading sources…</p>}
          {sourceQuery.isError && (
            <p role="alert">
              {sourceQuery.error.message}{" "}
              <button type="button" onClick={() => void sourceQuery.refetch()}>
                Retry
              </button>
            </p>
          )}
          <div className="workspace-actions">
            <button
              className="button"
              type="submit"
              disabled={
                !sourceQuery.data?.length ||
                Boolean(decisionId && !existing.isSuccess)
              }
            >
              Save proposal
            </button>
            <Link className="button button--secondary" to={decisionsPath}>
              Cancel
            </Link>
          </div>
        </fieldset>
        {save.isPending && <p role="status">Saving proposal…</p>}
        {decisionId && existing.isPending && (
          <p role="status">Loading decision revision…</p>
        )}
        {(save.isError || existing.isError) && (
          <p role="alert">
            {save.error?.message ?? existing.error?.message}{" "}
            {decisionId && (
              <button type="button" onClick={() => void existing.refetch()}>
                Reload revision
              </button>
            )}
          </p>
        )}
      </div>
    </form>
  );
}

import { useRef, useState, type FormEvent } from "react";
import "./ReleaseWorkspace.css";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useNavigate } from "react-router-dom";
import { z } from "zod";
import { authSession } from "../features/account/authSession";
import {
  listAll,
  projectPath,
  sourceSchema,
} from "../features/projects/api/projectMemoryApi";

const savedVersion = z.object({ decisionId: z.string().uuid() });
const decision = z.object({ revision: z.number().int() });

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
      className="project-decisions project-proposal release-workspace"
      onSubmit={submit}
    >
      <h1>{decisionId ? "New decision version" : "New proposal"}</h1>
      <div className="project-decisions__scroll project-proposal__fields">
        <fieldset disabled={save.isPending}>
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
          {sourceQuery.data?.length === 0 && (
            <p>A project knowledge source is required to save a proposal.</p>
          )}
          <button
            type="submit"
            disabled={
              !sourceQuery.data?.length ||
              Boolean(decisionId && !existing.isSuccess)
            }
          >
            Save proposal
          </button>{" "}
          <Link to={decisionsPath}>Cancel</Link>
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

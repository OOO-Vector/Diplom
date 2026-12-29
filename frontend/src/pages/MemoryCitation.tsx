import { useState } from "react";
import { Link } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { z } from "zod";
import { authSession } from "../features/account/authSession";
import {
  citationSchema,
  projectPath,
} from "../features/projects/api/projectMemoryApi";

const detail = z.object({
  version: z.object({ title: z.string(), version: z.number() }),
  chunk: z.object({ text: z.string() }),
});

export function MemoryCitation({
  projectId,
  citation,
}: {
  projectId: string;
  citation: z.infer<typeof citationSchema>;
}) {
  const [open, setOpen] = useState(false);
  const path =
    projectPath(projectId) +
    "/knowledge-sources/" +
    citation.sourceId +
    "/versions/" +
    citation.sourceVersionId;
  const source = useQuery({
    queryKey: ["citation", path, citation.chunkId],
    queryFn: ({ signal }) =>
      authSession.request(detail, {
        url: path,
        params: { chunkId: citation.chunkId },
        signal,
      }),
    enabled: open,
    retry: false,
  });
  return (
    <details
      className="memory-citation"
      onToggle={(event) => setOpen(event.currentTarget.open)}
    >
      <summary>{citation.title}</summary>
      {open && (
        <>
          {source.isPending && <p role="status">Loading cited source…</p>}
          {source.isError && (
            <p role="alert">This source version is unavailable.</p>
          )}
          <blockquote className="release-excerpt">
            {source.data?.chunk.text ?? citation.excerpt}
          </blockquote>
          {source.data && (
            <div className="workspace-actions">
              <span className="workspace-meta">
                Source version {source.data.version.version}
              </span>
              <Link
                to={
                  projectPath(projectId) +
                  "/memory?" +
                  new URLSearchParams({
                    source: citation.sourceId,
                    version: citation.sourceVersionId,
                  })
                }
              >
                Open in Project Memory
              </Link>
            </div>
          )}
        </>
      )}
    </details>
  );
}

import Markdown from "react-markdown";
import "./ReleaseWorkspace.css";
import { operationReadRetry } from "../features/projects/api/useProjectOperation";
import { useEffect, useRef, useState, type FormEvent } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useParams, useSearchParams } from "react-router-dom";
import { authSession } from "../features/account/authSession";
import { ApiError } from "../shared/api/requestApi";
import { useWorkspace } from "../features/projects/model/workspaceContext";
import { useWorkspacePreference } from "../features/projects/model/workspacePreferences";
import {
  listAll,
  messageSchema,
  operationActive,
  operationSchema,
  projectPath,
  sessionSchema,
  sourceSchema,
} from "../features/projects/api/projectMemoryApi";
import { ChatSidebar } from "../widgets/layout/ChatSidebar";
import { MemoryCitation } from "./MemoryCitation";
import "./ProjectChatPage.css";

export default function ProjectChatPage() {
  const { projectId = "" } = useParams();
  return <ProjectChat key={projectId} projectId={projectId} />;
}

function ProjectChat({ projectId }: { projectId: string }) {
  const { archived } = useWorkspace();
  const [params, setParams] = useSearchParams();
  const docsOpen = params.get("view") === "docs";
  const path = projectPath(projectId);
  const sessionsPath = path + "/chat-sessions";
  const client = useQueryClient();
  const sessions = useQuery({
    queryKey: [sessionsPath],
    queryFn: ({ signal }) => listAll(sessionSchema, sessionsPath, signal),
    retry: false,
  });
  const [selected, setSelected] = useWorkspacePreference(
    projectId,
    "conversation",
  );
  const session =
    sessions.data?.find((chat) => chat.id === selected) ?? sessions.data?.[0];
  const [sourceIds, setSourceIds] = useState<string[]>([]);
  const [sourceQuery, setSourceQuery] = useState("");
  const sourcesPath = path + "/knowledge-sources";
  const sources = useQuery({
    queryKey: [sourcesPath],
    enabled: docsOpen,
    queryFn: ({ signal }) => listAll(sourceSchema, sourcesPath, signal),
    retry: false,
  });

  function showDocs(show: boolean) {
    setParams((current) => {
      const next = new URLSearchParams(current);
      if (show) next.set("view", "docs");
      else next.delete("view");
      return next;
    });
  }

  const create = useMutation({
    mutationFn: (title: string) =>
      authSession.request(sessionSchema, {
        url: sessionsPath,
        method: "POST",
        data: title ? { title } : {},
      }),
    onSuccess: (chat) => {
      client.setQueryData<typeof sessions.data>([sessionsPath], (current) => [
        chat,
        ...(current ?? []).filter((item) => item.id !== chat.id),
      ]);
      setSelected(chat.id);
      showDocs(false);
      void client.invalidateQueries({ queryKey: [sessionsPath] });
    },
  });

  return (
    <section
      className="project-chat project-chat--server"
      aria-label="AI Assistant"
    >
      <ChatSidebar
        initiallyCollapsed={
          window.matchMedia?.("(max-width: 42rem)").matches ?? false
        }
        chats={sessions.data?.map((chat) => ({
          id: chat.id,
          name: chat.title || "New chat",
        }))}
        activeChatId={session?.id}
        projectDocsActive={docsOpen}
        onProjectDocsClick={() => showDocs(!docsOpen)}
        onSelectChat={(id) => {
          setSelected(id);
          showDocs(false);
        }}
        onNewChat={
          archived || create.isPending || !sessions.isSuccess
            ? undefined
            : (title) => create.mutate(title)
        }
      />
      <div className="project-chat__body">
        <h1 className="page-title">
          {docsOpen ? "Project docs" : session?.title || "AI Assistant"}
        </h1>
        {create.isPending && <p role="status">Creating chat…</p>}
        {create.isError && <p role="alert">{create.error.message}</p>}
        {sessions.isError && (
          <p role="alert">
            {sessions.error.message}{" "}
            <button onClick={() => void sessions.refetch()}>Retry</button>
          </p>
        )}
        {sessions.isPending && <p role="status">Loading chats…</p>}
        {docsOpen && (
          <div className="project-chat__history">
            <p className="workspace-meta">
              Select up to 20 indexed sources to limit the scope of new
              questions. With no selection, the assistant searches eligible
              project sources.
            </p>
            <div className="workspace-actions">
              <span className="status-pill">{sourceIds.length} selected</span>
              <Link to={path + "/memory"}>Project Memory</Link>
            </div>
            {sources.isPending && <p role="status">Loading sources…</p>}
            {sources.isError && (
              <p role="alert">
                {sources.error.message}{" "}
                <button onClick={() => void sources.refetch()}>Retry</button>
              </p>
            )}
            {sources.data?.length === 0 && <p>No project sources yet.</p>}
            {Boolean(sources.data?.length) && (
              <label>
                Search project sources{" "}
                <input
                  type="search"
                  value={sourceQuery}
                  onChange={(event) => setSourceQuery(event.target.value)}
                />
              </label>
            )}
            <ul className="workspace-choices">
              {sources.data
                ?.filter(
                  (source) =>
                    sourceIds.includes(source.id) ||
                    source.latestVersion.title
                      .toLowerCase()
                      .includes(sourceQuery.trim().toLowerCase()),
                )
                .map((source) => {
                  const checked = sourceIds.includes(source.id);
                  const indexed =
                    source.latestVersion.indexStatus === "indexed";
                  return (
                    <li key={source.id}>
                      <label>
                        <input
                          type="checkbox"
                          checked={checked}
                          disabled={
                            archived ||
                            (!checked && (!indexed || sourceIds.length >= 20))
                          }
                          onChange={() =>
                            setSourceIds((current) =>
                              checked
                                ? current.filter((id) => id !== source.id)
                                : [...current, source.id],
                            )
                          }
                        />{" "}
                        <span>
                          {source.latestVersion.title}{" "}
                          <span
                            className="status-pill"
                            data-tone={indexed ? "success" : undefined}
                          >
                            {source.latestVersion.indexStatus}
                          </span>
                        </span>
                      </label>
                    </li>
                  );
                })}
            </ul>
          </div>
        )}
        {session && (
          <div className="project-chat__conversation" hidden={docsOpen}>
            <Conversation
              key={session.id}
              projectId={projectId}
              sessionId={session.id}
              archived={archived}
              sourceIds={sourceIds}
            />
          </div>
        )}
        {!docsOpen && sessions.isSuccess && !session && (
          <p className="workspace-empty">
            {archived
              ? "No conversations."
              : "Create a chat to ask about this project."}
          </p>
        )}
      </div>
    </section>
  );
}

function Conversation({
  projectId,
  sessionId,
  archived,
  sourceIds,
}: {
  projectId: string;
  sessionId: string;
  archived: boolean;
  sourceIds: string[];
}) {
  const path = projectPath(projectId);
  const url = path + "/chat-sessions/" + sessionId + "/messages";
  const client = useQueryClient();
  const [draft, setDraft] = useState("");
  const [submitted, setSubmitted] = useState<string>();
  const request = useRef<{ question: string; scope: string; key: string }>();
  const history = useQuery({
    queryKey: [url],
    queryFn: ({ signal }) => listAll(messageSchema, url, signal),
    retry: false,
  });
  const messages = [...(history.data ?? [])].sort(
    (first, second) => first.sequence - second.sequence,
  );
  const answered = new Set(messages.map((message) => message.replyToMessageId));
  const unanswered = messages.filter(
    (message) => message.sender === "user" && !answered.has(message.id),
  );
  const pendingId = submitted ?? unanswered.at(-1)?.operationId;
  const operationPath = path + "/operations/" + pendingId;
  const operation = useQuery({
    queryKey: [operationPath],
    enabled: Boolean(pendingId),
    queryFn: ({ signal }) =>
      authSession.request(operationSchema, { url: operationPath, signal }),
    refetchInterval: (query) =>
      query.state.data && operationActive(query.state.data) ? 1000 : false,
    retry: operationReadRetry,
  });
  const refresh = history.refetch;
  useEffect(() => {
    if (
      operation.data?.status === "completed" ||
      operation.data?.status === "failed"
    ) {
      void refresh().then((result) => {
        if (result.isSuccess) setSubmitted(undefined);
      });
    }
  }, [operation.data?.id, operation.data?.status, refresh]);

  const send = useMutation({
    mutationFn: (question: string) => {
      const sortedSources = [...sourceIds].sort();
      const scope = sortedSources.join(",");
      if (
        request.current?.question !== question ||
        request.current.scope !== scope
      )
        request.current = { question, scope, key: crypto.randomUUID() };
      return authSession.request(operationSchema, {
        url,
        method: "POST",
        headers: { "Idempotency-Key": request.current.key },
        data: {
          question,
          ...(sortedSources.length ? { sourceIds: sortedSources } : {}),
        },
      });
    },
    onError: (error) => {
      if (error instanceof ApiError && error.code === "CHAT_ANSWER_PENDING") {
        void client.invalidateQueries({ queryKey: [url] });
      }
    },
    onSuccess: (job) => {
      setSubmitted(job.id);
      setDraft("");
      request.current = undefined;
      void client.invalidateQueries({ queryKey: [url] });
      void client.invalidateQueries({ queryKey: [path + "/chat-sessions"] });
    },
  });
  const retryRequest = useRef<{ id: string; key: string }>();
  const retry = useMutation({
    mutationFn: (id: string) => {
      if (retryRequest.current?.id !== id) {
        retryRequest.current = { id, key: crypto.randomUUID() };
      }
      return authSession.request(operationSchema, {
        url: path + "/operations/" + id + "/retries",
        method: "POST",
        headers: { "Idempotency-Key": retryRequest.current.key },
      });
    },
    onSuccess: (job) => {
      retryRequest.current = undefined;
      setSubmitted(job.id);
      void client.invalidateQueries({ queryKey: [url] });
    },
  });
  const pending =
    Boolean(pendingId) &&
    (operation.isPending ||
      Boolean(operation.data && operationActive(operation.data)));
  const retryAt = Math.max(
    send.error instanceof ApiError ? (send.error.retryAt ?? 0) : 0,
    retry.error instanceof ApiError ? (retry.error.retryAt ?? 0) : 0,
  );
  const [expiredDeadline, setExpiredDeadline] = useState(0);
  const rateLimited = retryAt > expiredDeadline && retryAt > Date.now();
  useEffect(() => {
    if (!rateLimited) return;
    const timer = setTimeout(
      () => setExpiredDeadline(retryAt),
      retryAt - Date.now(),
    );
    return () => clearTimeout(timer);
  }, [rateLimited, retryAt]);
  const tooLong = Array.from(draft.trim()).length > 4000;
  const blocked =
    rateLimited ||
    pending ||
    operation.isError ||
    history.isError ||
    history.isPending ||
    send.isPending ||
    retry.isPending;
  const log = useRef<HTMLDivElement>(null);
  const stickToEnd = useRef(true);
  useEffect(() => {
    if (log.current && stickToEnd.current)
      log.current.scrollTop = log.current.scrollHeight;
  }, [history.data]);

  function submit(event: FormEvent) {
    event.preventDefault();
    if (!archived && !blocked && !tooLong && draft.trim()) {
      send.mutate(draft.trim());
    }
  }

  return (
    <>
      <div
        className="project-chat__history"
        ref={log}
        role="log"
        aria-label="Chat messages"
        tabIndex={0}
        onScroll={(event) => {
          const element = event.currentTarget;
          stickToEnd.current =
            element.scrollHeight - element.scrollTop - element.clientHeight <
            72;
        }}
      >
        {history.isPending && <p role="status">Loading history…</p>}
        {history.isError && (
          <p role="alert">
            {history.error.message}{" "}
            <button onClick={() => void history.refetch()}>
              Retry history
            </button>
          </p>
        )}
        {history.isSuccess && !messages.length && (
          <p className="workspace-empty">Ask a question about this project.</p>
        )}
        <ol>
          {messages.map((message) => (
            <li key={message.id}>
              {message.sender === "user" ? (
                <div className="project-chat__user-row">
                  <div className="project-chat__user-message">
                    <p>{message.content}</p>
                  </div>
                </div>
              ) : message.sender === "system" ? (
                <p>{message.content}</p>
              ) : (
                <div
                  className="project-chat__reply"
                  aria-label="Assistant response"
                >
                  {message.answerStatus === "insufficient_context" && (
                    <strong className="status-pill" data-tone="warning">
                      Insufficient context
                    </strong>
                  )}
                  <div className="release-markdown">
                    <Markdown
                      skipHtml
                      disallowedElements={["a", "img"]}
                      unwrapDisallowed
                    >
                      {message.content}
                    </Markdown>
                  </div>
                  {message.citations.length > 0 && (
                    <div className="chat-sources" aria-label="Sources">
                      {message.citations.map((citation) => (
                        <MemoryCitation
                          key={citation.chunkId}
                          projectId={projectId}
                          citation={citation}
                        />
                      ))}
                    </div>
                  )}
                </div>
              )}
            </li>
          ))}
        </ol>
        {pending && (
          <p className="chat-operation" role="status">
            {operation.data?.stage === "retry_wait"
              ? "Waiting for the server to retry…"
              : operation.data?.status === "running"
                ? "Generating response…"
                : "Response queued…"}
          </p>
        )}
        {operation.isError && (
          <p role="alert">
            {operation.error.message}{" "}
            <button onClick={() => void operation.refetch()}>
              Check response status
            </button>
          </p>
        )}
        {operation.data?.status === "failed" && (
          <p role="alert">
            {operation.data.error?.message ??
              "The assistant could not generate a response."}
            {!archived && operation.data.error?.retryable && (
              <button
                type="button"
                disabled={blocked}
                onClick={() => pendingId && retry.mutate(pendingId)}
              >
                Retry response
              </button>
            )}
          </p>
        )}
        {(send.isError || retry.isError) && (
          <p role="alert">{send.error?.message ?? retry.error?.message}</p>
        )}
        {rateLimited && (
          <p role="status">
            Try again after {new Date(retryAt).toLocaleTimeString()}.
          </p>
        )}
      </div>
      {!archived && (
        <form className="project-chat__composer" onSubmit={submit}>
          <div className="project-chat__input-row">
            <textarea
              rows={2}
              aria-label="Message"
              aria-describedby="chat-keyboard-hint"
              placeholder="Type your message…"
              value={draft}
              readOnly={send.isPending}
              onChange={(event) => setDraft(event.target.value)}
              onKeyDown={(event) => {
                if (
                  event.key === "Enter" &&
                  !event.shiftKey &&
                  !event.nativeEvent.isComposing
                ) {
                  event.preventDefault();
                  event.currentTarget.form?.requestSubmit();
                }
              }}
            />
            <button
              className="button chat-send"
              type="submit"
              disabled={blocked || tooLong || !draft.trim()}
              aria-label="Send message"
            >
              ↑
            </button>
          </div>
          <small id="chat-keyboard-hint">
            Enter to send · Shift + Enter for a new line
          </small>
          {tooLong && <p role="alert">Use up to 4,000 Unicode characters.</p>}
          {sourceIds.length > 0 && (
            <small>{sourceIds.length} project sources selected</small>
          )}
        </form>
      )}
    </>
  );
}

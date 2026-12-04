import type { AxiosRequestConfig } from "axios";
import type { z } from "zod";
import { ApiError, requestApi } from "../../shared/api/requestApi";
import { authApi } from "./authApi";

type Session = Awaited<ReturnType<typeof authApi.login>>;
type Snapshot =
  | { status: "checking" }
  | { status: "guest"; message?: string }
  | { status: "authenticated"; user: Session["user"] };

const sessionChangeKey = "team-ai.auth.session-change";
const signedOutKey = "team-ai.auth.signed-out";

export function createAuthSession(
  api: typeof authApi,
  storage?: Storage,
  publishSessionChange?: (signedOut: boolean) => void,
) {
  let snapshot: Snapshot = { status: "checking" };
  let current: Session | undefined;
  let epoch = 0;
  let started = false;
  let sessionAbort = new AbortController();
  let expiresAt = 0;
  let timer: ReturnType<typeof setTimeout> | undefined;
  let refreshFlight: Promise<void> | undefined;
  let logoutFlight: Promise<void> | undefined;
  const listeners = new Set<() => void>();

  function publish(next: Snapshot) {
    snapshot = next;
    listeners.forEach((listener) => listener());
  }

  function clear(message?: string) {
    sessionAbort.abort();
    sessionAbort = new AbortController();
    clearTimeout(timer);
    current = undefined;
    publish({ status: "guest", message });
  }

  function rememberSignOut(value: boolean) {
    try {
      if (value) storage?.setItem(signedOutKey, "1");
      else storage?.removeItem(signedOutKey);
    } catch {
      // Cookie revocation still runs when browser storage is unavailable.
    }
  }

  function wasSignedOut() {
    try {
      return storage?.getItem(signedOutKey) === "1";
    } catch {
      return false;
    }
  }

  function accept(session: Session) {
    clearTimeout(timer);
    current = session;
    expiresAt = Date.now() + session.expiresIn * 1000;
    timer = setTimeout(() => void refresh(), session.expiresIn * 1000);
    publish({ status: "authenticated", user: session.user });
  }

  function refresh() {
    if (refreshFlight) return refreshFlight;
    if (snapshot.status === "guest") return Promise.resolve();
    const version = epoch;
    refreshFlight = api
      .refresh()
      .then((session) => {
        if (version !== epoch) return;
        if (current && current.user.id !== session.user.id) {
          epoch++;
          clear("Your session changed. Please sign in again.");
          return;
        }
        accept(session);
      })
      .catch((error: unknown) => {
        if (version === epoch) {
          epoch++;
          clear(
            current
              ? "Your session expired. Please sign in again."
              : error instanceof ApiError && error.status === 401
                ? undefined
                : "Could not restore your session. You can try signing in.",
          );
        }
      })
      .finally(() => {
        refreshFlight = undefined;
      });
    return refreshFlight;
  }

  async function authorized<T>(
    send: (token: string) => Promise<T>,
    signal?: AbortSignal,
    safe = true,
  ): Promise<T> {
    const version = epoch;
    const unauthorized = () => new ApiError("Please sign in again.", 401);
    if (snapshot.status !== "authenticated") throw unauthorized();
    if (Date.now() >= expiresAt) await refresh();

    if (epoch !== version || !current) throw unauthorized();
    async function verified(session: Session) {
      const result = await send(session.accessToken);
      if (epoch !== version) throw unauthorized();
      return result;
    }
    const original = current;
    try {
      return await verified(original);
    } catch (error) {
      if (
        !(error instanceof ApiError) ||
        error.status !== 401 ||
        signal?.aborted ||
        epoch !== version
      )
        throw error;
      if (current === original) await refresh();
      if (!safe || !current || epoch !== version || signal?.aborted)
        throw error;
      try {
        return await verified(current);
      } catch (retryError) {
        if (
          retryError instanceof ApiError &&
          retryError.status === 401 &&
          epoch === version &&
          !signal?.aborted
        ) {
          epoch++;
          clear("Your session expired. Please sign in again.");
        }
        throw retryError;
      }
    }
  }

  return {
    snapshot: () => snapshot,
    subscribe(listener: () => void) {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    invalidateOtherTab(signedOut: boolean) {
      epoch++;
      rememberSignOut(signedOut);
      clear();
    },
    start() {
      if (started) return;
      started = true;
      if (wasSignedOut()) clear();
      else void refresh();
    },
    async login(data: Parameters<typeof api.login>[0], signal?: AbortSignal) {
      await logoutFlight;
      const version = ++epoch;
      const session = await api.login(data, signal);
      if (version !== epoch || signal?.aborted) return;
      rememberSignOut(false);
      accept(session);
      publishSessionChange?.(false);
    },
    logout() {
      if (logoutFlight) return logoutFlight;
      epoch++;
      rememberSignOut(true);
      clear();
      publishSessionChange?.(true);
      logoutFlight = Promise.resolve(refreshFlight)
        .then(() => api.logout())
        .catch(() =>
          clear(
            "Signed out in this tab. Server sign-out could not be confirmed.",
          ),
        )
        .finally(() => {
          logoutFlight = undefined;
        });
      return logoutFlight;
    },
    async request<S extends z.ZodType>(
      schema: S,
      config: AxiosRequestConfig & { url: string; signal?: AbortSignal },
    ): Promise<z.output<S>> {
      if (
        !/^\/(?!\/)[^\\]*$/.test(config.url) ||
        !new URL(
          "/api/v1" + config.url,
          "https://api.invalid",
        ).pathname.startsWith("/api/v1/")
      )
        throw new ApiError("Invalid API request path.");
      const signal = config.signal
        ? AbortSignal.any([config.signal, sessionAbort.signal])
        : sessionAbort.signal;
      return authorized(
        (token) =>
          requestApi(schema, {
            ...config,
            signal,
            headers: { ...config.headers, Authorization: `Bearer ${token}` },
          }),
        signal,
        ["GET", "HEAD"].includes((config.method ?? "GET").toUpperCase()),
      );
    },
    async stream(path: string, callerSignal: AbortSignal, cursor: string | null) {
      const signal = AbortSignal.any([callerSignal, sessionAbort.signal]);
      return authorized(async (token) => {
        const headers = new Headers({
          Accept: "text/event-stream",
          Authorization: `Bearer ${token}`,
        });
        if (cursor) headers.set("Last-Event-ID", cursor);
        const response = await fetch(
          new URL("/api/v1" + path, window.location.origin),
          {
            signal,
            headers,
            redirect: "error",
            cache: "no-store",
          },
        );
        if (response.ok) return response;
        void response.body?.cancel().catch(() => undefined);
        const retryAfter = response.headers.get("Retry-After");
        const retryAt =
          retryAfter && /^\d+$/.test(retryAfter)
            ? Date.now() + Number(retryAfter) * 1000
            : Date.parse(retryAfter ?? "");
        throw new ApiError(
          "Could not connect to live analytics.",
          response.status,
          undefined,
          Number.isFinite(retryAt) ? retryAt : undefined,
        );
      }, signal);
    },
  };
}

function browserSessionStorage() {
  try {
    return typeof window === "undefined" ? undefined : window.sessionStorage;
  } catch {
    return undefined;
  }
}

export const authSession = createAuthSession(
  authApi,
  browserSessionStorage(),
  (signedOut) => {
    try {
      // Only a state-change marker crosses tabs. Bearer tokens stay in memory.
      window.localStorage.setItem(
        sessionChangeKey,
        (signedOut ? "out:" : "in:") + crypto.randomUUID(),
      );
    } catch {
      // The Web Lock still coordinates cookie writes if storage is unavailable.
    }
  },
);
if (typeof window !== "undefined") {
  window.addEventListener("storage", (event) => {
    if (event.key === sessionChangeKey && event.newValue)
      authSession.invalidateOtherTab(event.newValue.startsWith("out:"));
  });
}

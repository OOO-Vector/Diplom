import { useEffect, useMemo } from "react";
import { useLocation, useSearchParams } from "react-router-dom";
import { type AnalyticsRange, presetRange, validRange } from "./analyticsRange";

function fromSearch(params: URLSearchParams) {
  return { start: params.get("start") ?? "", end: params.get("end") ?? "" };
}

function fromStorage(scope: string) {
  try {
    return fromSearch(new URLSearchParams(localStorage.getItem(scope) ?? ""));
  } catch {
    return { start: "", end: "" };
  }
}

export function useAnalyticsRange(
  accountId: string | undefined,
  projectId: string,
) {
  const scope =
    accountId && `team-ai.analytics.range:${accountId}:${projectId}`;
  const location = useLocation();
  const [params, setParams] = useSearchParams();
  const locationScope = (location.state as { analyticsScope?: string } | null)
    ?.analyticsScope;
  const selected = useMemo(() => {
    const url = fromSearch(params);
    if ((!locationScope || locationScope === scope) && validRange(url))
      return url;
    const stored = scope ? fromStorage(scope) : null;
    return stored && validRange(stored) ? stored : presetRange(30);
  }, [locationScope, params, scope]);

  useEffect(() => {
    if (!scope) return;
    const next = new URLSearchParams(params);
    next.set("start", selected.start);
    next.set("end", selected.end);
    try {
      localStorage.setItem(scope, new URLSearchParams(selected).toString());
    } catch {
      // The URL remains the fallback when browser storage is unavailable.
    }
    if (locationScope !== scope || next.toString() !== params.toString()) {
      setParams(next, { replace: true, state: { analyticsScope: scope } });
    }
  }, [locationScope, params, scope, selected, setParams]);

  function apply(range: AnalyticsRange) {
    if (
      !validRange(range) ||
      (range.start === selected.start && range.end === selected.end)
    )
      return;
    const next = new URLSearchParams(params);
    next.set("start", range.start);
    next.set("end", range.end);
    setParams(next, { state: { analyticsScope: scope } });
  }

  return { selected, apply };
}

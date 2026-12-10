import { act, cleanup, render, screen } from "@testing-library/react";
import { afterEach, expect, it, vi } from "vitest";
import { ServerDecompositionProgress } from "../src/pages/DecompositionProgress";

afterEach(() => {
  cleanup();
  vi.useRealTimers();
});

it("uses the authoritative creation time and freezes elapsed time on settlement", () => {
  vi.useFakeTimers();
  vi.setSystemTime(new Date("2026-12-09T14:01:04Z"));
  const operation = {
    id: "10000000-0000-4000-8000-000000000001",
    status: "running" as const,
    stage: "execute",
    createdAt: "2026-12-09T14:00:00Z",
    startedAt: "2026-12-09T14:00:20Z",
  };
  const view = render(<ServerDecompositionProgress operation={operation} />);
  expect(screen.getByRole("timer").textContent).toBe("Elapsed 1 min 4 s");
  expect(screen.getByRole("progressbar").getAttribute("value")).toBeNull();
  act(() => vi.advanceTimersByTime(2000));
  expect(screen.getByRole("timer").textContent).toBe("Elapsed 1 min 6 s");

  view.rerender(
    <ServerDecompositionProgress
      operation={{
        ...operation,
        status: "failed",
        stage: "failed",
        finishedAt: "2026-12-09T14:01:05Z",
      }}
    />,
  );
  act(() => vi.advanceTimersByTime(2000));
  expect(screen.getByRole("timer").textContent).toBe("Elapsed 1 min 5 s");
  expect(screen.queryByRole("progressbar")).toBeNull();
});

import { describe, expect, it } from "vitest";
import { presetRange, validRange } from "./analyticsRange";

describe("UTC analytics range", () => {
  it("includes the intended last day even across the UTC year boundary", () => {
    const now = Date.parse("2027-01-01T00:02:00Z");
    expect(presetRange(7, 0, now)).toEqual({
      start: "2026-12-26",
      end: "2027-01-01",
    });
    expect(presetRange(1, 1, now)).toEqual({
      start: "2026-12-31",
      end: "2026-12-31",
    });
  });

  it("rejects normalized invalid dates, reversed intervals and more than 366 days", () => {
    expect(validRange({ start: "2025-02-29", end: "2025-03-01" })).toBe(false);
    expect(validRange({ start: "2026-12-04", end: "2026-12-03" })).toBe(false);
    expect(validRange({ start: "2024-01-01", end: "2024-12-31" })).toBe(true);
    expect(validRange({ start: "2024-01-01", end: "2025-01-01" })).toBe(false);
  });
});

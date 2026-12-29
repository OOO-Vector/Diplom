export const DAY_MS = 86_400_000;
export const dayString = (time: number) =>
  new Date(time).toISOString().slice(0, 10);

export type AnalyticsRange = { start: string; end: string };

export function validDay(value: string) {
  return (
    /^\d{4}-\d{2}-\d{2}$/.test(value) &&
    Number.isFinite(Date.parse(value)) &&
    dayString(Date.parse(value)) === value
  );
}

export function validRange({ start, end }: AnalyticsRange) {
  if (!validDay(start) || !validDay(end)) return false;
  const days = (Date.parse(end) - Date.parse(start)) / DAY_MS + 1;
  return days >= 1 && days <= 366;
}

export const analyticsPresets = [
  { label: "Today", offset: 0, days: 1 },
  { label: "Yesterday", offset: 1, days: 1 },
  { label: "Last 7 days", offset: 0, days: 7 },
  { label: "Last 30 days", offset: 0, days: 30 },
  { label: "Last 90 days", offset: 0, days: 90 },
];

export function presetRange(
  days: number,
  offset = 0,
  now = Date.now(),
): AnalyticsRange {
  return {
    start: dayString(now - (offset + days - 1) * DAY_MS),
    end: dayString(now - offset * DAY_MS),
  };
}

export function dateLabel(value: string) {
  return new Intl.DateTimeFormat(undefined, {
    year: "numeric",
    month: "short",
    day: "numeric",
    timeZone: "UTC",
  }).format(new Date(value));
}

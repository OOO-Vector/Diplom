import { useRef, useState } from "react";
import {
  analyticsPresets,
  type AnalyticsRange,
  dateLabel,
  DAY_MS,
  dayString,
  presetRange,
  validRange,
} from "../model/analyticsRange";

const monthFormat = new Intl.DateTimeFormat(undefined, {
  month: "long",
  year: "numeric",
  timeZone: "UTC",
});
const weekdays = ["Mo", "Tu", "We", "Th", "Fr", "Sa", "Su"];

export function DateRangePicker({
  value,
  onChange,
}: {
  value: AnalyticsRange;
  onChange: (range: AnalyticsRange) => void;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [month, setMonth] = useState(value.start.slice(0, 7));
  const [draft, setDraft] = useState(value);
  const [pickingEnd, setPickingEnd] = useState(false);
  const first = new Date(month + "-01T00:00:00Z");
  const offset = (first.getUTCDay() + 6) % 7;

  function moveMonth(by: number) {
    first.setUTCMonth(first.getUTCMonth() + by);
    setMonth(dayString(first.getTime()).slice(0, 7));
  }

  function choose(day: string) {
    if (!pickingEnd) {
      setDraft({ start: day, end: "" });
    } else {
      setDraft(
        day >= draft.start
          ? { ...draft, end: day }
          : { start: day, end: draft.start },
      );
    }
    setPickingEnd(!pickingEnd);
  }

  return (
    <div className="analytics-range">
      <div className="analytics-range__summary">
        <strong>
          {dateLabel(value.start)} – {dateLabel(value.end)}
        </strong>
        <small>UTC · inclusive dates</small>
      </div>
      <div
        className="analytics-range__actions"
        aria-label="Analytics date presets"
      >
        {analyticsPresets.map(({ label, offset, days }) => {
          const range = presetRange(days, offset);
          return (
            <button
              key={label}
              type="button"
              className="button button--secondary"
              aria-pressed={
                range.start === value.start && range.end === value.end
              }
              onClick={() => onChange(range)}
            >
              {label}
            </button>
          );
        })}
        <button
          type="button"
          className="button button--secondary"
          aria-haspopup="dialog"
          onClick={() => {
            setMonth(value.start.slice(0, 7));
            setDraft(value);
            setPickingEnd(false);
            dialog.current?.showModal();
          }}
        >
          Custom range
        </button>
      </div>
      <dialog
        className="analytics-calendar"
        ref={dialog}
        aria-labelledby="analytics-calendar-title"
      >
        <h2 id="analytics-calendar-title">Custom date range</h2>
        <p aria-live="polite">
          {pickingEnd
            ? `Start: ${dateLabel(draft.start)}. Choose an end date.`
            : "Choose a start date, then an end date."}
        </p>
        <div className="analytics-calendar__toolbar">
          <button
            type="button"
            className="button button--secondary"
            onClick={() => moveMonth(-1)}
            aria-label="Previous month"
          >
            ‹
          </button>
          <strong aria-live="polite">{monthFormat.format(first)}</strong>
          <button
            type="button"
            className="button button--secondary"
            onClick={() => moveMonth(1)}
            aria-label="Next month"
          >
            ›
          </button>
        </div>
        <div
          className="analytics-calendar__grid"
          aria-label={monthFormat.format(first)}
        >
          {weekdays.map((day) => (
            <span aria-hidden="true" key={day}>
              {day}
            </span>
          ))}
          {Array.from({ length: 42 }, (_, index) => {
            const day = dayString(first.getTime() + (index - offset) * DAY_MS);
            const endpoint = day === draft.start || day === draft.end;
            const inRange = endpoint || (day > draft.start && day < draft.end);
            return (
              <button
                type="button"
                key={day}
                aria-label={dateLabel(day)}
                aria-pressed={endpoint}
                data-outside={day.slice(0, 7) !== month}
                data-in-range={inRange}
                onClick={() => choose(day)}
              >
                {Number(day.slice(-2))}
              </button>
            );
          })}
        </div>
        {draft.end && !validRange(draft) && (
          <p role="alert">Select a range of 1–366 days.</p>
        )}
        <div className="analytics-range__actions">
          <button
            type="button"
            className="button button--secondary"
            onClick={() => dialog.current?.close()}
          >
            Cancel
          </button>
          <button
            type="button"
            className="button"
            disabled={!validRange(draft)}
            onClick={() => {
              onChange(draft);
              dialog.current?.close();
            }}
          >
            Apply range
          </button>
        </div>
      </dialog>
    </div>
  );
}

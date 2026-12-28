import { SectionHeader } from "./FieldLabel";
import { words } from "../lib/backend";
import type { WorkoutImportChange, WorkoutImportWorkoutPreview } from "../lib/workoutImport";

export function WorkoutDiffView({
  preview,
  currentLabel = "Current workout",
  incomingLabel = "Imported workout",
  subtitle,
}: {
  preview: WorkoutImportWorkoutPreview;
  currentLabel?: string;
  incomingLabel?: string;
  subtitle?: string;
}) {
  const replacing = preview.action === "replace";
  const defaultSubtitle = replacing
    ? `Replaces "${preview.existingName ?? preview.name}". ${words("Publishing", "Saving")} writes the whole ${incomingLabel.toLowerCase()}.`
    : words("New workout. Publishing adds it to the library.", "New workout. Saving adds it to the library.");

  return (
    <section className="space-y-3 rounded-card border border-[var(--erv-outline-variant)] p-3">
      <div>
        <h4 className="font-semibold text-heading">{preview.name}</h4>
        <p className="text-sm text-muted">{subtitle ?? defaultSubtitle}</p>
      </div>
      {preview.segments.map((segment, index) => (
        <div key={`${segment.currentKey ?? ""}-${segment.incomingKey ?? ""}-${index}`} className="space-y-2">
          <div className="flex flex-wrap items-center gap-2">
            <p className="text-sm font-semibold text-heading">{segment.heading}</p>
            {replacing ? <ChangeChip change={segment.change} /> : null}
          </div>
          {replacing ? (
            <div className="space-y-2">
              <div className="hidden gap-3 md:grid md:grid-cols-2">
                <SectionHeader>{currentLabel}</SectionHeader>
                <SectionHeader>{incomingLabel}</SectionHeader>
              </div>
              {segment.rows.length === 0 ? (
                <p className="text-sm text-muted">No exercises in this segment</p>
              ) : (
                segment.rows.map((row, rowIndex) => (
                  <div
                    key={`${row.currentKey ?? ""}-${row.incomingKey ?? ""}-${rowIndex}`}
                    className="grid gap-2 md:grid-cols-2"
                  >
                    <ExerciseCell
                      caption={currentLabel}
                      label={row.currentLabel}
                      detail={row.currentDetail}
                      change={row.change}
                      emptyLabel={`Not in the ${currentLabel.toLowerCase()}`}
                      showChange={row.currentLabel != null}
                    />
                    <ExerciseCell
                      caption={incomingLabel}
                      label={row.incomingLabel}
                      detail={row.incomingDetail}
                      change={row.change}
                      emptyLabel={`Not in the ${incomingLabel.toLowerCase()}`}
                      showChange={row.incomingLabel != null}
                    />
                  </div>
                ))
              )}
            </div>
          ) : (
            <ExerciseColumn
              rows={segment.rows}
              side="incoming"
              emptyLabel="No exercises in this segment"
              showChange={false}
            />
          )}
        </div>
      ))}
    </section>
  );
}

function ExerciseCell({
  caption,
  label,
  detail,
  change,
  emptyLabel,
  showChange,
}: {
  caption?: string;
  label: string | null;
  detail: string | null;
  change: WorkoutImportChange;
  emptyLabel: string;
  showChange: boolean;
}) {
  if (!label) {
    return (
      <div className="rounded-card border border-dashed border-[var(--erv-outline-variant)] p-2">
        {caption ? (
          <SectionHeader className="mb-1 text-xs font-semibold text-muted md:hidden">{caption}</SectionHeader>
        ) : null}
        <p className="text-sm text-muted">{emptyLabel}</p>
      </div>
    );
  }
  return (
    <div className="rounded-card border border-[var(--erv-outline-variant)] bg-[var(--erv-input-bg)] p-2">
      {caption ? (
        <SectionHeader className="mb-1 text-xs font-semibold text-muted md:hidden">{caption}</SectionHeader>
      ) : null}
      <div className="flex items-start justify-between gap-2">
        <p className="text-sm font-medium text-heading">{label}</p>
        {showChange ? <ChangeChip change={change} /> : null}
      </div>
      {detail ? <p className="mt-1 text-xs text-muted">{detail}</p> : null}
    </div>
  );
}

function ExerciseColumn({
  rows,
  side,
  emptyLabel,
  showChange = true,
}: {
  rows: WorkoutImportWorkoutPreview["segments"][number]["rows"];
  side: "current" | "incoming";
  emptyLabel: string;
  showChange?: boolean;
}) {
  const visible = rows.filter((row) => (side === "current" ? row.currentLabel : row.incomingLabel));
  if (visible.length === 0) {
    return <p className="text-sm text-muted">{emptyLabel}</p>;
  }
  return (
    <ul className="space-y-2">
      {visible.map((row, index) => {
        const label = side === "current" ? row.currentLabel : row.incomingLabel;
        const detail = side === "current" ? row.currentDetail : row.incomingDetail;
        const key = side === "current" ? row.currentKey : row.incomingKey;
        return (
          <li
            key={`${key ?? "row"}-${index}`}
            className="rounded-card border border-[var(--erv-outline-variant)] bg-[var(--erv-input-bg)] p-2"
          >
            <div className="flex items-start justify-between gap-2">
              <p className="text-sm font-medium text-heading">{label}</p>
              {showChange ? <ChangeChip change={row.change} /> : null}
            </div>
            {detail ? <p className="mt-1 text-xs text-muted">{detail}</p> : null}
          </li>
        );
      })}
    </ul>
  );
}

function ChangeChip({ change }: { change: WorkoutImportChange }) {
  if (change === "same") return null;
  const label =
    change === "added" ? "Added" : change === "removed" ? "Removed" : "Changed";
  const className =
    change === "removed"
      ? "text-error"
      : "text-heading bg-[var(--erv-primary-container)]/50";
  return (
    <span className={`shrink-0 rounded-pill px-2 py-0.5 text-xs font-medium ${className}`}>
      {label}
    </span>
  );
}

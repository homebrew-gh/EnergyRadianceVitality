import type { ComponentProps } from "react";
import type { WorkoutSegment } from "../../lib/workoutTraining";
import { WorkoutPreviewCard } from "../WorkoutPreviewCard";

type Version = { name: string; segments: WorkoutSegment[] };

/** A workout changed both here and somewhere else: both versions side by side, and the person picks. */
export function WorkoutClash({
  mine,
  theirs,
  onKeepMine,
  onUseTheirs,
  onKeepBoth,
  ...shared
}: {
  mine: Version;
  /** Null when it was deleted. */
  theirs: Version | null;
  onKeepMine: () => void;
  onUseTheirs: () => void;
  onKeepBoth: () => void;
} & Omit<ComponentProps<typeof WorkoutPreviewCard>, "name" | "segments">) {
  return (
    <section className="card space-y-4 border-[var(--erv-error)] p-4" role="alert">
      <div>
        <h2 className="font-semibold text-heading">{theirs ? "This workout was also changed somewhere else" : "This workout was deleted somewhere else"}</h2>
        <p className="text-sm text-muted">
          {theirs
            ? "Neither version is lost. Choose which one to keep, or keep both."
            : "Your changes are still here. Save them to bring the workout back, or let it go."}
        </p>
      </div>
      <div className="flex flex-wrap gap-2">
        <button type="button" className="btn-primary text-sm" onClick={onKeepMine}>
          {theirs ? "Keep Mine" : "Save Mine Again"}
        </button>
        <button type="button" className="btn-ghost text-sm" onClick={onUseTheirs}>
          {theirs ? "Use the Saved One" : "Drop My Changes"}
        </button>
        {theirs ? (
          <button type="button" className="btn-ghost text-sm" onClick={onKeepBoth}>
            Keep Both
          </button>
        ) : null}
      </div>
      <div className="grid gap-4 xl:grid-cols-2">
        <div className="min-w-0 space-y-2">
          <h3 className="text-sm font-semibold text-heading">My Version</h3>
          <WorkoutPreviewCard {...shared} {...mine} />
        </div>
        {theirs ? (
          <div className="min-w-0 space-y-2">
            <h3 className="text-sm font-semibold text-heading">The Saved Version</h3>
            <WorkoutPreviewCard {...shared} name={theirs.name} segments={theirs.segments} />
          </div>
        ) : null}
      </div>
    </section>
  );
}

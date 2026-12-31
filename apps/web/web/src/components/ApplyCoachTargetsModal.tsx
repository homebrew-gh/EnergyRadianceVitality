import { useEffect, useId, useMemo, useState } from "react";
import { Link } from "react-router-dom";
import { words } from "../lib/backend";
import type { CoachTargetAction } from "../lib/coachReview";
import type { CoachTargetApplyPlan, CoachTargetItemChange, CoachTargetWorkoutPlan } from "../lib/coachTargetApply";
import { SectionHeader } from "./FieldLabel";

type ApplyCoachTargetsModalProps = {
  plan: CoachTargetApplyPlan;
  reviewLabel: string;
  busy: boolean;
  error: string | null;
  onPublish: (selectedKeys: Set<string>) => void;
  onSaveDrafts: (selectedKeys: Set<string>) => void;
  onClose: () => void;
};

function actionLabel(action: CoachTargetAction): string {
  switch (action) {
    case "progress":
      return "Progress";
    case "add_reps":
      return "Add Reps";
    case "deload":
      return "Deload";
    default:
      return "Hold";
  }
}

function actionClass(action: CoachTargetAction): string {
  switch (action) {
    case "progress":
      return "text-success border-outline";
    case "add_reps":
      return "text-primary border-outline";
    case "deload":
      return "text-amber-600 border-outline";
    default:
      return "text-muted border-outline";
  }
}

function initialSelection(plan: CoachTargetApplyPlan): Set<string> {
  const next = new Set<string>();
  for (const workoutPlan of plan.workouts) {
    for (const item of workoutPlan.items) {
      if (item.defaultSelected) next.add(item.key);
    }
  }
  return next;
}

function allReadySelection(plan: CoachTargetApplyPlan): Set<string> {
  const next = new Set<string>();
  for (const workoutPlan of plan.workouts) {
    for (const item of workoutPlan.items) {
      if (item.status === "ready") next.add(item.key);
    }
  }
  return next;
}

export function ApplyCoachTargetsModal({
  plan,
  reviewLabel,
  busy,
  error,
  onPublish,
  onSaveDrafts,
  onClose,
}: ApplyCoachTargetsModalProps) {
  const titleId = useId();
  const [selectedKeys, setSelectedKeys] = useState<Set<string>>(() => initialSelection(plan));

  useEffect(() => {
    setSelectedKeys(initialSelection(plan));
  }, [plan]);

  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape" && !busy) onClose();
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [busy, onClose]);

  const affectedWorkoutCount = useMemo(() => {
    let count = 0;
    for (const workoutPlan of plan.workouts) {
      if (workoutPlan.items.some((item) => selectedKeys.has(item.key))) count += 1;
    }
    return count;
  }, [plan.workouts, selectedKeys]);

  const toggleItem = (key: string) => {
    setSelectedKeys((prev) => {
      const next = new Set(prev);
      if (next.has(key)) next.delete(key);
      else next.add(key);
      return next;
    });
  };

  const activeWorkouts = plan.hasActiveProgram
    ? plan.workouts.filter((w) => w.inActiveProgram)
    : plan.workouts;
  const otherWorkouts = plan.hasActiveProgram
    ? plan.workouts.filter((w) => !w.inActiveProgram)
    : [];

  const renderWorkoutCard = (workoutPlan: CoachTargetWorkoutPlan) => (
    <div
      key={workoutPlan.workout.id}
      className="space-y-2 rounded-card border border-[var(--erv-outline-variant)] bg-[var(--erv-input-bg)]/50 p-3"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex flex-wrap items-center gap-2 min-w-0">
          <span className="font-semibold text-heading">{workoutPlan.workout.name}</span>
          {workoutPlan.scheduledDays.map((day) => (
            <span
              key={day}
              className="rounded-pill border border-outline px-2 py-0.5 text-[11px] font-medium text-muted"
            >
              {day}
            </span>
          ))}
        </div>
        <Link
          to={`/app/workouts/${workoutPlan.workout.id}/edit`}
          className="text-xs font-medium text-primary hover:underline"
          onClick={onClose}
        >
          Open in Editor
        </Link>
      </div>

      {workoutPlan.hasUnpublishedDraft ? (
        <p className="text-xs text-amber-600">
          This workout has unpublished edits in the Workout Editor. Review before including it.
        </p>
      ) : null}

      {workoutPlan.items.length > 0 ? (
        <ul className="divide-y divide-[var(--erv-outline-variant)]">
          {workoutPlan.items.map((item) => (
            <ItemRow
              key={item.key}
              item={item}
              checked={selectedKeys.has(item.key)}
              disabled={busy || item.status === "unchanged" || item.status === "blocked_hold"}
              onToggle={() => toggleItem(item.key)}
            />
          ))}
        </ul>
      ) : null}

      {workoutPlan.excludedOtherWorkoutCount > 0 ? (
        <p className="text-xs italic text-muted">
          {workoutPlan.excludedOtherWorkoutCount}{" "}
          {workoutPlan.excludedOtherWorkoutCount === 1 ? "lift" : "lifts"} skipped here because the
          target is scoped to another workout.
        </p>
      ) : null}
    </div>
  );

  const selectedCount = selectedKeys.size;
  const primaryLabel = busy
    ? words("Publishing…", "Saving…")
    : `${words("Publish", "Save")} ${selectedCount} ${selectedCount === 1 ? "Change" : "Changes"} to Workouts`;

  return (
    <div
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/40 p-4"
      role="dialog"
      aria-modal="true"
      aria-labelledby={titleId}
      onMouseDown={(event) => {
        if (event.target === event.currentTarget && !busy) onClose();
      }}
    >
      <div className="card max-h-[90vh] w-full max-w-3xl space-y-4 overflow-y-auto p-5">
        <div className="flex items-start justify-between gap-3">
          <div className="min-w-0">
            <h3 id={titleId} className="text-lg font-semibold text-heading">
              Apply Coach Targets to Workouts
            </h3>
            <p className="mt-1 text-sm text-muted">
              From {reviewLabel}
              {plan.activeProgramName ? ` · Active plan: ${plan.activeProgramName}` : ""}. Warm-up
              sets are kept intact and lifts with no new logged session are blocked from load
              changes.
            </p>
          </div>
          <button
            type="button"
            className="btn-ghost px-2 py-1 text-sm"
            disabled={busy}
            onClick={onClose}
          >
            Close
          </button>
        </div>

        {plan.workouts.length === 0 ? (
          <div className="space-y-3 rounded-card border border-[var(--erv-outline-variant)] p-4">
            <p className="text-sm text-heading">
              None of the lifts in this review match any of your saved workouts.
            </p>
            {plan.unmatchedLifts.length > 0 ? (
              <ul className="space-y-1 text-xs text-muted">
                {plan.unmatchedLifts.map((lift) => (
                  <li key={`${lift.name}:${lift.next}`}>
                    <span className="font-medium text-heading">{lift.name}</span> ({lift.next}) —{" "}
                    {lift.reason}
                  </li>
                ))}
              </ul>
            ) : null}
          </div>
        ) : (
          <>
            <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-muted">
              <span>
                {selectedCount} {selectedCount === 1 ? "change" : "changes"} selected across{" "}
                {affectedWorkoutCount} {affectedWorkoutCount === 1 ? "workout" : "workouts"}
              </span>
              <div className="flex flex-wrap items-center gap-1">
                <button
                  type="button"
                  className="btn-ghost px-2 py-1 text-xs"
                  disabled={busy}
                  onClick={() => setSelectedKeys(initialSelection(plan))}
                >
                  Select Recommended
                </button>
                <button
                  type="button"
                  className="btn-ghost px-2 py-1 text-xs"
                  disabled={busy}
                  onClick={() => setSelectedKeys(allReadySelection(plan))}
                >
                  Select All Ready
                </button>
                <button
                  type="button"
                  className="btn-ghost px-2 py-1 text-xs"
                  disabled={busy || selectedCount === 0}
                  onClick={() => setSelectedKeys(new Set())}
                >
                  Clear
                </button>
              </div>
            </div>

            <div className="space-y-4">
              {activeWorkouts.length > 0 ? (
                <div className="space-y-2">
                  <SectionHeader>
                    {plan.hasActiveProgram ? "Upcoming in active plan" : "Saved workouts"}
                  </SectionHeader>
                  <div className="space-y-3">{activeWorkouts.map(renderWorkoutCard)}</div>
                </div>
              ) : null}

              {otherWorkouts.length > 0 ? (
                <div className="space-y-2">
                  <SectionHeader>Other saved workouts</SectionHeader>
                  <div className="space-y-3">{otherWorkouts.map(renderWorkoutCard)}</div>
                </div>
              ) : null}
            </div>

            {plan.unmatchedLifts.length > 0 ? (
              <details className="rounded-card border border-[var(--erv-outline-variant)] p-3 text-xs">
                <summary className="cursor-pointer font-medium text-heading">
                  {plan.unmatchedLifts.length} unmatched{" "}
                  {plan.unmatchedLifts.length === 1 ? "lift" : "lifts"}
                </summary>
                <ul className="mt-2 space-y-1 text-muted">
                  {plan.unmatchedLifts.map((lift) => (
                    <li key={`${lift.name}:${lift.next}`}>
                      <span className="font-medium text-heading">{lift.name}</span> ({lift.next}) —{" "}
                      {lift.reason}
                    </li>
                  ))}
                </ul>
              </details>
            ) : null}
          </>
        )}

        {error ? (
          <p className="text-sm text-error" role="alert">
            {error}
          </p>
        ) : null}

        <div className="flex flex-wrap items-center gap-2 border-t border-outline pt-3">
          {plan.workouts.length > 0 ? (
            <>
              <button
                type="button"
                className="btn-primary"
                disabled={selectedCount === 0 || busy}
                onClick={() => onPublish(new Set(selectedKeys))}
              >
                {primaryLabel}
              </button>
              <button
                type="button"
                className="btn-ghost border border-outline"
                disabled={selectedCount === 0 || busy}
                onClick={() => onSaveDrafts(new Set(selectedKeys))}
              >
                Save as Drafts
              </button>
            </>
          ) : null}
          <button type="button" className="btn-ghost" disabled={busy} onClick={onClose}>
            Cancel
          </button>
        </div>
      </div>
    </div>
  );
}

function ItemRow({
  item,
  checked,
  disabled,
  onToggle,
}: {
  item: CoachTargetItemChange;
  checked: boolean;
  disabled: boolean;
  onToggle: () => void;
}) {
  const locked = item.status === "unchanged" || item.status === "blocked_hold";
  const warnTone = item.status === "dup_mismatch" || item.status === "blocked_hold";
  const notes = [item.note, item.liftTarget.guardrailNote].filter(
    (value, idx, arr): value is string => Boolean(value) && arr.indexOf(value) === idx,
  );
  const action = item.liftTarget.target?.action ?? null;

  return (
    <li className="flex items-start gap-3 py-2.5 text-sm">
      <input
        type="checkbox"
        className="mt-1 shrink-0"
        aria-label={`Apply target for ${item.exerciseName} in ${item.workoutName}`}
        checked={checked}
        disabled={disabled}
        onChange={onToggle}
      />
      <div className="min-w-0 flex-1 space-y-1">
        <div className="flex flex-wrap items-center gap-1.5">
          <span className={`font-medium ${locked ? "text-muted" : "text-heading"}`}>
            {item.exerciseName}
          </span>
          {item.segmentTitle ? (
            <span className="text-xs text-muted">· {item.segmentTitle}</span>
          ) : null}
          {action ? (
            <span
              className={`rounded-pill border px-1.5 py-0.5 text-[11px] font-medium leading-none ${actionClass(action)}`}
            >
              {actionLabel(action)}
            </span>
          ) : null}
          {item.scopedByWorkoutName ? (
            <span className="rounded-pill bg-[var(--erv-surface-variant)] px-2 py-0.5 text-[11px] text-heading">
              Scoped to Workout
            </span>
          ) : null}
        </div>

        <div className="flex flex-wrap items-center gap-1.5 text-xs tabular-nums">
          <span className="text-muted">{item.beforeSummary}</span>
          <span className={locked ? "text-muted" : "font-semibold text-primary"}>→</span>
          <span className={locked ? "text-muted" : "font-medium text-heading"}>
            {item.afterSummary}
          </span>
          {item.warmupCount > 0 ? (
            <span className="rounded-pill bg-[var(--erv-surface-variant)] px-1.5 py-0.5 text-[11px] text-muted">
              +{item.warmupCount} warm-up{item.warmupCount === 1 ? "" : "s"} kept
            </span>
          ) : null}
        </div>

        {notes.length > 0 ? (
          <p className={`text-xs ${warnTone ? "text-amber-600" : "italic text-muted"}`}>
            {notes.join(" · ")}
          </p>
        ) : null}
      </div>
    </li>
  );
}

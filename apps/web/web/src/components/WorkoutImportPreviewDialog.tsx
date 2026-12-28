import { words } from "../lib/backend";
import { useEffect, useId, useState } from "react";
import { FieldLabel } from "./FieldLabel";
import { WorkoutDiffView } from "./WorkoutDiffView";
import type { CardioCatalogActivity, StretchCatalogEntry, WeightCatalogExercise } from "../lib/catalog";
import {
  parseWorkoutImportEnvelope,
  previewWorkoutImport,
  workoutImportHasErrors,
  type WorkoutImportIssue,
  type WorkoutImportWorkoutPreview,
} from "../lib/workoutImport";
import type { Workout } from "../lib/workoutTraining";
import { phoneCompatibilityWarnings } from "../lib/phoneCompatibility";
import {
  formatWeightLoadNumber,
  weightLoadUnitSuffix,
} from "../lib/weightLoadUnit";
import type { BodyWeightUnit } from "../lib/fitnessEquipment";

type WorkoutImportPreviewDialogProps = {
  current: Workout[];
  exercises: WeightCatalogExercise[];
  stretchCatalog: StretchCatalogEntry[];
  cardioCatalog: CardioCatalogActivity[];
  weightLoadUnit: BodyWeightUnit;
  saving: boolean;
  onClose: () => void;
  onPublish: (workouts: Workout[]) => Promise<void>;
};

const PLACEHOLDER = `{
  "ervWorkoutImportVersion": 1,
  "workouts": [
    {
      "name": "Push day",
      "segments": [
        {
          "kind": "straight_sets",
          "title": "Main work",
          "items": [
            {
              "type": "weight",
              "exerciseId": "erv-weight-exercise-bench-v1",
              "prescription": { "setCount": 3, "targetReps": 8 }
            }
          ]
        }
      ]
    }
  ]
}`;

export function WorkoutImportPreviewDialog({
  current,
  exercises,
  stretchCatalog,
  cardioCatalog,
  weightLoadUnit,
  saving,
  onClose,
  onPublish,
}: WorkoutImportPreviewDialogProps) {
  const titleId = useId();
  const fieldId = useId();
  const [raw, setRaw] = useState("");
  const [issues, setIssues] = useState<WorkoutImportIssue[]>([]);
  const [imported, setImported] = useState<Workout[]>([]);
  const [previews, setPreviews] = useState<WorkoutImportWorkoutPreview[]>([]);
  const [previewed, setPreviewed] = useState(false);
  const [publishError, setPublishError] = useState<string | null>(null);

  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape" && !saving) onClose();
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [onClose, saving]);

  const catalogs = { exercises, stretchCatalog, cardioCatalog };
  const canPublish = previewed && imported.length > 0 && !workoutImportHasErrors(issues) && !saving;

  const onPreview = () => {
    const formatWeight = (kg: number) =>
      `${formatWeightLoadNumber(kg, weightLoadUnit)} ${weightLoadUnitSuffix(weightLoadUnit)}`;
    const parsed = parseWorkoutImportEnvelope(raw, catalogs);
    const exerciseName = (id: string) => exercises.find((exercise) => exercise.id === id)?.name;
    // Phone check: things the phone runs differently, flagged before the import is published.
    const phoneIssues: WorkoutImportIssue[] = parsed.workouts.flatMap((workout) =>
      phoneCompatibilityWarnings(workout.segments, { exerciseName }).map((warning) => ({
        severity: "warning" as const,
        path: `${workout.name} › phone check`,
        message: warning.message,
      })),
    );
    setIssues([...parsed.issues, ...phoneIssues]);
    setImported(parsed.workouts);
    setPreviews(
      parsed.workouts.length > 0
        ? previewWorkoutImport(current, parsed.workouts, catalogs, formatWeight)
        : [],
    );
    setPreviewed(true);
    setPublishError(null);
  };

  const onConfirm = async () => {
    setPublishError(null);
    try {
      await onPublish(imported);
    } catch (error) {
      setPublishError(error instanceof Error ? error.message : words("Could not publish the import.", "Could not save the import."));
    }
  };

  return (
    <div
      className="fixed inset-0 z-50 flex items-center justify-center p-4 bg-black/40"
      role="dialog"
      aria-modal="true"
      aria-labelledby={titleId}
      onMouseDown={(event) => {
        if (event.target === event.currentTarget && !saving) onClose();
      }}
    >
      <div className="card w-full max-w-4xl max-h-[90vh] overflow-y-auto p-4 space-y-4">
        <div className="flex items-start justify-between gap-3">
          <div>
            <h3 id={titleId} className="text-lg font-semibold text-heading">
              Import workouts
            </h3>
            <p className="mt-1 text-sm text-muted">
              {words("Paste an envelope, preview the diff, then publish.", "Paste an envelope, preview the diff, then save.")} A matching id replaces the saved
              workout.
            </p>
          </div>
          <button type="button" className="btn-ghost text-sm py-1 px-2" onClick={onClose} disabled={saving}>
            Close
          </button>
        </div>

        <label className="block space-y-1" htmlFor={fieldId}>
          <FieldLabel className="text-sm font-medium">Workout envelope</FieldLabel>
          <textarea
            id={fieldId}
            className="input w-full min-h-40 font-mono text-xs"
            value={raw}
            placeholder={PLACEHOLDER}
            spellCheck={false}
            onChange={(event) => {
              setRaw(event.target.value);
              setPreviewed(false);
              setIssues([]);
              setImported([]);
              setPreviews([]);
              setPublishError(null);
            }}
          />
        </label>

        {exercises.length === 0 ? (
          <p className="text-sm text-muted">
            The weight catalog has not loaded yet. Lift ids will fail validation until you sync.
          </p>
        ) : null}

        <div className="flex flex-wrap gap-2">
          <button type="button" className="btn-primary" onClick={onPreview} disabled={saving || !raw.trim()}>
            Preview import
          </button>
          <button type="button" className="btn-ghost" onClick={() => void onConfirm()} disabled={!canPublish}>
            {saving ? words("Publishing…", "Saving…") : words("Publish import", "Save import")}
          </button>
        </div>

        {previewed && issues.length > 0 ? (
          <ul className="space-y-1 text-sm">
            {issues.map((issue, index) => (
              <li
                key={`${issue.path}-${index}`}
                className={issue.severity === "error" ? "text-error" : "text-muted"}
              >
                {issue.path ? <span className="font-mono text-xs">{issue.path}: </span> : null}
                {issue.message}
              </li>
            ))}
          </ul>
        ) : null}

        {publishError ? <p className="text-sm text-error">{publishError}</p> : null}

        {previews.map((preview) => (
          <WorkoutDiffView
            key={preview.id}
            preview={preview}
            subtitle={
              preview.action === "replace"
                ? `Replaces "${preview.existingName ?? preview.name}". ${words("Publishing", "Saving")} writes the whole imported workout.`
                : words("New workout. Publishing adds it to the library.", "New workout. Saving adds it to the library.")
            }
          />
        ))}
      </div>
    </div>
  );
}

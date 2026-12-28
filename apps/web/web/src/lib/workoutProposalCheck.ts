import type { CardioCatalogActivity, StretchCatalogEntry, WeightCatalogExercise } from "./catalog";
import type { OwnedEquipmentItem } from "./fitnessEquipment";
import { phoneCompatibilityWarnings } from "./phoneCompatibility";
import { entryOf, type Entry, type Row } from "./server/entries";
import type { DraftRow } from "./server/drafts";
import {
  previewWorkoutImport,
  SEGMENT_KINDS,
  type WorkoutImportCatalogs,
  type WorkoutImportWorkoutPreview,
} from "./workoutImport";
import type { Workout, WorkoutSegment } from "./workoutTraining";

export type WorkoutProposalIssue = {
  severity: "error" | "warning";
  path: string;
  message: string;
};

export type WorkoutProposalCheckContext = {
  exercises: WeightCatalogExercise[];
  stretchCatalog: StretchCatalogEntry[];
  cardioCatalog: CardioCatalogActivity[];
  equipment: OwnedEquipmentItem[];
  gymMembership: boolean;
  enabledWeightExercisePackIds: string[];
};

const VALID_SEGMENT_KINDS = new Set<string>(SEGMENT_KINDS);
const VALID_ITEM_TYPES = new Set(["weight", "cardio", "mobility", "note", "rest"]);
const VALID_WEIGHT_MODES = new Set(["straight", "interval", "time_based", "max_reps"]);
const VALID_CARDIO_MODES = new Set(["steady", "interval_template", "sprint_intervals"]);

function isRecord(v: unknown): v is Record<string, unknown> {
  return v !== null && typeof v === "object" && !Array.isArray(v);
}

function isPosInt(v: unknown): boolean {
  return typeof v === "number" && Number.isInteger(v) && v > 0;
}

function isNonNegInt(v: unknown): boolean {
  return typeof v === "number" && Number.isInteger(v) && v >= 0;
}

function isNonNegNum(v: unknown): boolean {
  return typeof v === "number" && Number.isFinite(v) && v >= 0;
}

function requiredCatalogKind(equipment: string): string | null {
  switch (equipment.toLowerCase()) {
    case "barbell":
      return "BARBELL";
    case "dumbbell":
      return "DUMBBELLS";
    case "kettlebell":
      return "KETTLEBELLS";
    case "machine":
      return "CABLE_STATION";
    default:
      return null;
  }
}

export function validateWorkoutProposal(
  workout: Entry,
  ctx: WorkoutProposalCheckContext,
): { errors: WorkoutProposalIssue[]; warnings: WorkoutProposalIssue[] } {
  const errors: WorkoutProposalIssue[] = [];
  const warnings: WorkoutProposalIssue[] = [];

  const exById = new Map(ctx.exercises.map((e) => [e.id, e]));
  const stretchIds = new Set(ctx.stretchCatalog.map((s) => s.id));
  const cardioIds = new Set(ctx.cardioCatalog.map((c) => c.id.toLowerCase()));
  const ownedKinds = new Set(ctx.equipment.map((item) => item.catalogKind));
  const enabledPacks = new Set(ctx.enabledWeightExercisePackIds);
  const checkHomeGear = !ctx.gymMembership && ctx.equipment.length > 0;

  const name = typeof workout.name === "string" ? workout.name.trim() : "";
  if (!name) {
    errors.push({ severity: "error", path: "name", message: "Workout name is required." });
  } else if (name.length > 200) {
    errors.push({ severity: "error", path: "name", message: "Workout name must be at most 200 characters." });
  }

  const segs = workout.segments;
  if (!Array.isArray(segs) || segs.length === 0) {
    errors.push({ severity: "error", path: "segments", message: "At least one segment is required." });
    return { errors, warnings };
  }

  segs.forEach((seg, si) => {
    const sp = `segments[${si}]`;
    if (!isRecord(seg)) {
      errors.push({ severity: "error", path: sp, message: "Segment must be an object." });
      return;
    }
    if (typeof seg.kind !== "string" || !VALID_SEGMENT_KINDS.has(seg.kind)) {
      errors.push({ severity: "error", path: `${sp}.kind`, message: `Unknown segment kind "${String(seg.kind ?? "")}".` });
    }
    if (seg.rounds !== undefined && seg.rounds !== null && !isPosInt(seg.rounds)) {
      errors.push({ severity: "error", path: `${sp}.rounds`, message: "rounds must be a positive integer." });
    }
    if (!Array.isArray(seg.items)) {
      errors.push({ severity: "error", path: `${sp}.items`, message: "items must be an array." });
      return;
    }
    seg.items.forEach((item, ii) => {
      const ip = `${sp}.items[${ii}]`;
      if (!isRecord(item)) {
        errors.push({ severity: "error", path: ip, message: "Item must be an object." });
        return;
      }
      const itype = typeof item.type === "string" ? item.type : "";
      if (!VALID_ITEM_TYPES.has(itype)) {
        errors.push({ severity: "error", path: `${ip}.type`, message: `Unknown item type "${itype}".` });
        return;
      }
      if (itype === "weight") {
        const exId = typeof item.exerciseId === "string" ? item.exerciseId.trim() : "";
        const ex = exId ? exById.get(exId) : undefined;
        if (!exId) {
          errors.push({ severity: "error", path: `${ip}.exerciseId`, message: "exerciseId is required." });
        } else if (!ex && ctx.exercises.length > 0) {
          errors.push({ severity: "error", path: `${ip}.exerciseId`, message: `Unknown exercise "${exId}".` });
        } else if (ex) {
          if (checkHomeGear) {
            const needed = requiredCatalogKind(ex.equipment);
            if (needed && !ownedKinds.has(needed as OwnedEquipmentItem["catalogKind"])) {
              warnings.push({
                severity: "warning",
                path: `${ip}.exerciseId`,
                message: `${ex.name} uses ${ex.equipment} equipment, which is not in your listed home gear.`,
              });
            }
          }
          if (ex.exercisePackId && !enabledPacks.has(ex.exercisePackId)) {
            warnings.push({
              severity: "warning",
              path: `${ip}.exerciseId`,
              message: `${ex.name} belongs to specialty pack "${ex.exercisePackId}", which is not enabled.`,
            });
          }
        }
        if (Array.isArray(item.alternativeExerciseIds) && ctx.exercises.length > 0) {
          item.alternativeExerciseIds.forEach((alt, ai) => {
            if (typeof alt !== "string" || !exById.has(alt)) {
              errors.push({
                severity: "error",
                path: `${ip}.alternativeExerciseIds[${ai}]`,
                message: `Unknown alternative exercise "${String(alt ?? "")}".`,
              });
            }
          });
        }
        if (item.prescription !== undefined && item.prescription !== null) {
          if (!isRecord(item.prescription)) {
            errors.push({ severity: "error", path: `${ip}.prescription`, message: "prescription must be an object." });
          } else {
            const p = item.prescription;
            const pp = `${ip}.prescription`;
            if (typeof p.mode === "string" && !VALID_WEIGHT_MODES.has(p.mode)) {
              errors.push({ severity: "error", path: `${pp}.mode`, message: `Unknown mode "${p.mode}".` });
            }
            if (p.setCount != null && !isPosInt(p.setCount)) {
              errors.push({ severity: "error", path: `${pp}.setCount`, message: "setCount must be a positive integer." });
            }
            if (p.targetReps != null && !isPosInt(p.targetReps)) {
              errors.push({ severity: "error", path: `${pp}.targetReps`, message: "targetReps must be a positive integer." });
            }
            if (p.repRangeMin != null && !isPosInt(p.repRangeMin)) {
              errors.push({ severity: "error", path: `${pp}.repRangeMin`, message: "repRangeMin must be a positive integer." });
            }
            if (p.repRangeMax != null && !isPosInt(p.repRangeMax)) {
              errors.push({ severity: "error", path: `${pp}.repRangeMax`, message: "repRangeMax must be a positive integer." });
            }
            if (typeof p.repRangeMin === "number" && typeof p.repRangeMax === "number" && p.repRangeMin > p.repRangeMax) {
              errors.push({ severity: "error", path: `${pp}.repRangeMin`, message: "repRangeMin cannot exceed repRangeMax." });
            }
            if (p.targetWeightKg != null && !isNonNegNum(p.targetWeightKg)) {
              errors.push({ severity: "error", path: `${pp}.targetWeightKg`, message: "targetWeightKg must be a non-negative number." });
            }
            if (p.targetRir != null && !isNonNegInt(p.targetRir)) {
              errors.push({ severity: "error", path: `${pp}.targetRir`, message: "targetRir must be a non-negative integer." });
            }
            if (p.durationSeconds != null && !isPosInt(p.durationSeconds)) {
              errors.push({ severity: "error", path: `${pp}.durationSeconds`, message: "durationSeconds must be a positive integer." });
            }
            if (p.restBetweenSetsSeconds != null && !isNonNegInt(p.restBetweenSetsSeconds)) {
              errors.push({ severity: "error", path: `${pp}.restBetweenSetsSeconds`, message: "restBetweenSetsSeconds must be a non-negative integer." });
            }
            if (p.restAfterExerciseSeconds != null && !isNonNegInt(p.restAfterExerciseSeconds)) {
              errors.push({ severity: "error", path: `${pp}.restAfterExerciseSeconds`, message: "restAfterExerciseSeconds must be a non-negative integer." });
            }
            if (p.sets != null) {
              if (!Array.isArray(p.sets)) {
                errors.push({ severity: "error", path: `${pp}.sets`, message: "sets must be an array." });
              } else {
                p.sets.forEach((s, setIdx) => {
                  const setPath = `${pp}.sets[${setIdx}]`;
                  if (!isRecord(s)) {
                    errors.push({ severity: "error", path: setPath, message: "Set entry must be an object." });
                    return;
                  }
                  if (s.warmup != null && typeof s.warmup !== "boolean") {
                    errors.push({ severity: "error", path: `${setPath}.warmup`, message: "warmup must be a boolean." });
                  }
                  for (const k of ["reps", "targetReps", "durationSeconds", "targetDurationSeconds", "rir"]) {
                    if (s[k] != null && !isNonNegInt(s[k])) {
                      errors.push({ severity: "error", path: `${setPath}.${k}`, message: `${k} must be a non-negative integer.` });
                    }
                  }
                  for (const k of ["weightKg", "targetWeightKg"]) {
                    if (s[k] != null && !isNonNegNum(s[k])) {
                      errors.push({ severity: "error", path: `${setPath}.${k}`, message: `${k} must be a non-negative number.` });
                    }
                  }
                });
              }
            }
          }
        }
      } else if (itype === "cardio") {
        if (!isRecord(item.cardio)) {
          errors.push({ severity: "error", path: `${ip}.cardio`, message: "cardio object is required." });
        } else {
          const act = typeof item.cardio.activity === "string" ? item.cardio.activity.trim() : "";
          if (!act) {
            errors.push({ severity: "error", path: `${ip}.cardio.activity`, message: "activity is required." });
          } else if (ctx.cardioCatalog.length > 0 && !cardioIds.has(act.toLowerCase())) {
            errors.push({ severity: "error", path: `${ip}.cardio.activity`, message: `Unknown cardio activity "${act}".` });
          }
          if (typeof item.cardio.mode === "string" && !VALID_CARDIO_MODES.has(item.cardio.mode)) {
            errors.push({ severity: "error", path: `${ip}.cardio.mode`, message: `Unknown cardio mode "${item.cardio.mode}".` });
          }
          if (item.cardio.durationMinutes != null && !isPosInt(item.cardio.durationMinutes)) {
            errors.push({ severity: "error", path: `${ip}.cardio.durationMinutes`, message: "durationMinutes must be a positive integer." });
          }
          if (item.cardio.durationSeconds != null && !isPosInt(item.cardio.durationSeconds)) {
            errors.push({ severity: "error", path: `${ip}.cardio.durationSeconds`, message: "durationSeconds must be a positive integer." });
          }
        }
      } else if (itype === "mobility") {
        const cid = typeof item.catalogId === "string" ? item.catalogId.trim() : "";
        if (!cid) {
          errors.push({ severity: "error", path: `${ip}.catalogId`, message: "catalogId is required." });
        } else if (ctx.stretchCatalog.length > 0 && !stretchIds.has(cid)) {
          errors.push({ severity: "error", path: `${ip}.catalogId`, message: `Unknown stretch "${cid}".` });
        }
        if (item.holdSeconds != null && !isPosInt(item.holdSeconds)) {
          errors.push({ severity: "error", path: `${ip}.holdSeconds`, message: "holdSeconds must be a positive integer." });
        }
      } else if (itype === "rest") {
        if (!isPosInt(item.durationSeconds)) {
          errors.push({ severity: "error", path: `${ip}.durationSeconds`, message: "durationSeconds must be a positive integer." });
        }
      } else if (itype === "note") {
        if (typeof item.text !== "string" || !item.text.trim()) {
          errors.push({ severity: "error", path: `${ip}.text`, message: "Note text is required." });
        }
      }
    });
  });

  if (errors.length === 0) {
    const phoneWarnings = phoneCompatibilityWarnings(segs as WorkoutSegment[], {
      exerciseName: (id) => exById.get(id)?.name,
    });
    for (const w of phoneWarnings) {
      warnings.push({ severity: "warning", path: `segments[${w.segmentIndex}]`, message: w.message });
    }
  }

  return { errors, warnings };
}

export function buildWorkoutProposalDiff(
  draft: DraftRow,
  existingRow: Row | undefined,
  catalogs: WorkoutImportCatalogs,
  formatWeight: (kg: number) => string = (kg) => `${kg} kg`,
): WorkoutImportWorkoutPreview | null {
  if (draft.record_type !== "workout" || !existingRow) return null;
  const currentEntry = entryOf(existingRow);
  const incomingEntry: Entry = { ...currentEntry, ...draft.content };
  const id = String(currentEntry.id ?? existingRow.id);
  const current: Workout = {
    id,
    name: typeof currentEntry.name === "string" ? currentEntry.name : "",
    segments: Array.isArray(currentEntry.segments) ? (currentEntry.segments as WorkoutSegment[]) : [],
  };
  const incoming: Workout = {
    id,
    name: typeof incomingEntry.name === "string" ? incomingEntry.name : current.name,
    segments: Array.isArray(incomingEntry.segments) ? (incomingEntry.segments as WorkoutSegment[]) : [],
  };
  return previewWorkoutImport([current], [incoming], catalogs, formatWeight)[0] ?? null;
}

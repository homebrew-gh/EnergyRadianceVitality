import type { AppDataRecord } from "./api";
import type { CardioRoutine } from "./cardioTraining";
import type { CardioCatalogActivity, StretchCatalogEntry, WeightCatalogExercise } from "./catalog";
import { parseCoachReviewJson, type CoachReviewJson } from "./coachReview";
import {
  COACH_REVIEW_D_TAG,
  liftTargets as matchLiftTargets,
  type CoachLiftTarget,
} from "./coachReviewSync";
import { lbToKg, type BodyWeightUnit, type OwnedEquipmentItem } from "./fitnessEquipment";
import type { TrainingProfilePayload } from "./trainingProfile";
import { isWarmupSet, splitPrescriptionSets } from "./warmupSets";
import { roundWeightKg } from "./workoutPrescriptionHints";
import { buildWorkoutPreview } from "./workoutPreview";
import { validateWorkoutProposal, type WorkoutProposalIssue } from "./workoutProposalCheck";
import { segmentItems, type Workout, type WorkoutWeightPrescription } from "./workoutTraining";

const STALE_REVIEW_SECONDS = 10 * 24 * 60 * 60;

export type LatestCoachReview = {
  generatedAtEpochSeconds: number;
  periodLabel: string;
  weightUnit: "lb" | "kg";
  model: string;
  headline: string;
  nextWeek: CoachReviewJson["nextWeek"];
  liftTargets: CoachLiftTarget[];
  byExerciseId: Map<string, CoachLiftTarget>;
  isStale: boolean;
};

export type ParsedCoachTarget = {
  weightKg: number | null;
  targetReps: number | null;
  repRangeMin: number | null;
  repRangeMax: number | null;
  setCount: number | null;
};

/** Reads the newest approved/published coach review (`erv/coach/review`) and indexes lift targets by exerciseId. */
export function parseLatestCoachReview(
  relayRecords: AppDataRecord[],
  exercises: WeightCatalogExercise[],
  nowMs = Date.now(),
): LatestCoachReview | null {
  const rec = relayRecords.find((r) => r.d_tag === COACH_REVIEW_D_TAG);
  if (!rec?.plaintext) return null;
  try {
    const raw = JSON.parse(rec.plaintext) as Record<string, unknown>;
    const parsed = parseCoachReviewJson(JSON.stringify(raw.review ?? null));
    const review = parsed.ok ? parsed.review : null;
    const generatedAtEpochSeconds =
      typeof raw.generatedAtEpochSeconds === "number" && Number.isFinite(raw.generatedAtEpochSeconds)
        ? raw.generatedAtEpochSeconds
        : 0;
    const weightUnit: "lb" | "kg" = raw.weightUnit === "kg" ? "kg" : "lb";
    const storedTargets = Array.isArray(raw.liftTargets)
      ? (raw.liftTargets as unknown[])
          .filter((item): item is CoachLiftTarget => {
            if (!item || typeof item !== "object") return false;
            const o = item as Record<string, unknown>;
            return typeof o.exerciseId === "string" && o.exerciseId.trim().length > 0 && typeof o.next === "string";
          })
          .map((t) => ({
            exerciseId: t.exerciseId,
            name: t.name ?? t.exerciseId,
            trend: t.trend ?? "flat",
            next: t.next,
            why: t.why ?? "",
          }))
      : [];
    const targets = storedTargets.length > 0 ? storedTargets : review ? matchLiftTargets(review, exercises) : [];
    const headline = review?.headline ?? (typeof raw.headline === "string" ? raw.headline : "");
    const nextWeek = review?.nextWeek ?? [];
    if (!headline && targets.length === 0 && nextWeek.length === 0) return null;
    const byExerciseId = new Map<string, CoachLiftTarget>();
    for (const t of targets) {
      if (!byExerciseId.has(t.exerciseId)) byExerciseId.set(t.exerciseId, t);
    }
    const nowSec = Math.floor(nowMs / 1000);
    const isStale = generatedAtEpochSeconds > 0 && nowSec - generatedAtEpochSeconds > STALE_REVIEW_SECONDS;
    return {
      generatedAtEpochSeconds,
      periodLabel: typeof raw.periodLabel === "string" ? raw.periodLabel : "Latest review",
      weightUnit,
      model: typeof raw.model === "string" ? raw.model : "",
      headline,
      nextWeek,
      liftTargets: targets,
      byExerciseId,
      isStale,
    };
  } catch {
    return null;
  }
}

/**
 * Parses coach prescription strings like `"185 × 8, 8, 8"`, `"80 kg x 3x5"`,
 * `"135 x 8-10"`, or `"Bodyweight × 12, 12, 12"` into structured targets.
 */
export function parseCoachTargetPrescription(
  next: string,
  unit: "lb" | "kg",
): ParsedCoachTarget | null {
  const cleaned = next.trim().replace(/[×✕]/g, "x");
  if (!cleaned) return null;

  const sep = cleaned.match(/^(.+?)\s*x\s*(.+)$/i);
  if (!sep) return null;

  const left = sep[1]!.trim();
  const right = sep[2]!.trim();

  let weightKg: number | null = null;
  if (/^(bw|body\s*weight)$/i.test(left)) {
    weightKg = null;
  } else {
    const wMatch = left.match(/^(\d+(?:\.\d+)?)\s*(lb|lbs|kg)?$/i);
    if (!wMatch) return null;
    const num = Number(wMatch[1]);
    if (!Number.isFinite(num) || num <= 0) return null;
    const parsedUnit = (wMatch[2] ?? unit).toLowerCase();
    weightKg = parsedUnit === "kg" ? num : lbToKg(num);
  }

  let setCount: number | null = null;
  let targetReps: number | null = null;
  let repRangeMin: number | null = null;
  let repRangeMax: number | null = null;

  // Format: "3x5" or "3x8-10"
  const setsReps = right.match(/^(\d+)\s*x\s*(\d+)(?:\s*[-–]\s*(\d+))?/i);
  if (setsReps) {
    const s = Number(setsReps[1]);
    const r1 = Number(setsReps[2]);
    const r2 = setsReps[3] ? Number(setsReps[3]) : null;
    if (s > 0) setCount = s;
    if (r1 > 0) {
      targetReps = r1;
      if (r2 != null && r2 >= r1) {
        repRangeMin = r1;
        repRangeMax = r2;
      }
    }
  } else if (/^\d+(?:\s*,\s*\d+)+/.test(right)) {
    // Format: "8, 8, 8"
    const repList = right
      .split(",")
      .map((part) => Number(part.trim().match(/^\d+/)?.[0] ?? "0"))
      .filter((n) => n > 0);
    if (repList.length > 0) {
      setCount = repList.length;
      const min = Math.min(...repList);
      const max = Math.max(...repList);
      targetReps = repList[0]!;
      if (min !== max) {
        repRangeMin = min;
        repRangeMax = max;
      }
    }
  } else {
    // Format: "8-10" or "8" or "8 reps"
    const single = right.match(/^(\d+)(?:\s*[-–]\s*(\d+))?/);
    if (single) {
      const r1 = Number(single[1]);
      const r2 = single[2] ? Number(single[2]) : null;
      if (r1 > 0) {
        targetReps = r1;
        if (r2 != null && r2 >= r1) {
          repRangeMin = r1;
          repRangeMax = r2;
        }
      }
    }
  }

  if (weightKg == null && targetReps == null && setCount == null) return null;
  return { weightKg, targetReps, repRangeMin, repRangeMax, setCount };
}

/** Applies a parsed coach target to a weight prescription while preserving leading warm-up sets. */
export function applyCoachTargetToPrescription(
  prescription: WorkoutWeightPrescription | undefined,
  target: ParsedCoachTarget,
  displayUnit: BodyWeightUnit,
): WorkoutWeightPrescription {
  const base: WorkoutWeightPrescription = { ...(prescription ?? {}) };
  const nextKg = target.weightKg != null ? roundWeightKg(target.weightKg, displayUnit) : base.targetWeightKg;
  if (target.weightKg != null && nextKg != null) {
    base.targetWeightKg = nextKg;
  }
  if (target.targetReps != null) {
    base.targetReps = target.targetReps;
  }
  if (target.repRangeMin != null && target.repRangeMax != null) {
    base.repRangeMin = target.repRangeMin;
    base.repRangeMax = target.repRangeMax;
  } else if (target.targetReps != null) {
    delete base.repRangeMin;
    delete base.repRangeMax;
  }

  const { warmups, working } = splitPrescriptionSets(base);
  const desiredWorking = target.setCount ?? (working.length > 0 ? working.length : base.setCount ?? 3);

  if (warmups.length > 0 || (base.sets && base.sets.length > 0)) {
    const nextWorking = Array.from({ length: desiredWorking }, (_, idx) => {
      const existing = working[idx] ?? working[working.length - 1] ?? {};
      const updated = { ...existing };
      if (target.weightKg != null && nextKg != null) {
        updated.targetWeightKg = nextKg;
        updated.weightKg = nextKg;
      }
      if (target.targetReps != null) {
        updated.targetReps = target.targetReps;
        updated.reps = target.targetReps;
      }
      delete updated.warmup;
      return updated;
    });
    base.sets = [...warmups.filter((s) => isWarmupSet(s)), ...nextWorking];
    base.setCount = base.sets.length;
  } else if (target.setCount != null) {
    base.setCount = target.setCount;
  }

  return base;
}

function avoidedPatternMatch(pattern: string, nameLower: string): boolean {
  switch (pattern) {
    case "heavy_overhead":
      return ["overhead press", "military press", "arnold press", "push press", "shoulder press"].some((p) =>
        nameLower.includes(p),
      );
    case "deep_knee_flexion":
      return ["squat", "lunge", "pistol"].some((p) => nameLower.includes(p));
    case "spinal_axial_loading":
      return (
        [
          "back squat",
          "front squat",
          "barbell deadlift",
          "conventional deadlift",
          "sumo deadlift",
          "good morning",
        ].some((p) => nameLower.includes(p)) || nameLower === "deadlift"
      );
    case "high_impact_plyo":
      return ["box jump", "jump squat", "burpee", "plyo"].some((p) => nameLower.includes(p));
    default:
      return false;
  }
}

export type BuilderCoachCheckContext = {
  exercises: WeightCatalogExercise[];
  stretchCatalog: StretchCatalogEntry[];
  cardioCatalog: CardioCatalogActivity[];
  cardioRoutines?: CardioRoutine[];
  equipment: OwnedEquipmentItem[];
  gymMembership: boolean;
  enabledWeightExercisePackIds: string[];
  profile: TrainingProfilePayload;
};

/** Live deterministic coach checks for the Workout Editor (equipment, packs, avoided patterns, duration). */
export function evaluateBuilderCoachChecks(
  workout: Workout,
  ctx: BuilderCoachCheckContext,
): { errors: WorkoutProposalIssue[]; warnings: WorkoutProposalIssue[] } {
  const result = validateWorkoutProposal(workout as unknown as Record<string, unknown>, ctx);
  const warnings = [...result.warnings];
  const exById = new Map(ctx.exercises.map((e) => [e.id, e]));
  const avoidPatterns = ctx.profile.avoidMovementPatterns ?? [];

  if (avoidPatterns.length > 0) {
    workout.segments.forEach((seg, si) => {
      segmentItems(seg).forEach((item, ii) => {
        if (item.type !== "weight") return;
        const ex = exById.get(item.exerciseId);
        if (!ex) return;
        const lower = ex.name.toLowerCase();
        for (const pattern of avoidPatterns) {
          if (avoidedPatternMatch(pattern, lower)) {
            warnings.push({
              severity: "warning",
              path: `segments[${si}].items[${ii}].exerciseId`,
              message: `${ex.name} may conflict with avoided movement pattern "${pattern}".`,
            });
          }
        }
      });
    });
  }

  const typicalMinutes = ctx.profile.typicalSessionMinutes;
  if (typicalMinutes && typicalMinutes > 0 && workout.segments.length > 0) {
    const preview = buildWorkoutPreview(workout.segments, {
      exercises: ctx.exercises,
      stretchCatalog: ctx.stretchCatalog,
      cardioCatalog: ctx.cardioCatalog,
      cardioRoutines: ctx.cardioRoutines ?? [],
    });
    const estimatedMinutes = Math.ceil(preview.estimatedSeconds / 60);
    if (estimatedMinutes > typicalMinutes + 15) {
      warnings.push({
        severity: "warning",
        path: "segments",
        message: `Estimated duration (${estimatedMinutes} min) exceeds your typical ${typicalMinutes} min session by more than 15 min.`,
      });
    }
  }

  return { errors: result.errors, warnings };
}

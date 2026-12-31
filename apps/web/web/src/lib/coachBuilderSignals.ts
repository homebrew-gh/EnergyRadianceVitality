import type { AppDataRecord } from "./api";
import type { CardioRoutine } from "./cardioTraining";
import type { CardioCatalogActivity, StretchCatalogEntry, WeightCatalogExercise } from "./catalog";
import { parseCoachReviewJson, type CoachReviewJson, type CoachStructuredTarget } from "./coachReview";
import {
  COACH_REVIEW_D_TAG,
  liftTargets as matchLiftTargets,
  normalizeLiftKey,
  parseCoachTargetPrescription,
  type CoachLiftTarget,
  type ParsedCoachTarget,
} from "./coachReviewSync";
import { lbToKg, type BodyWeightUnit, type OwnedEquipmentItem } from "./fitnessEquipment";
import type { TrainingProfilePayload } from "./trainingProfile";
import { effectiveWorkingWeightKg, isWarmupSet, splitPrescriptionSets } from "./warmupSets";
import { roundWeightKg } from "./workoutPrescriptionHints";
import { buildWorkoutPreview } from "./workoutPreview";
import { validateWorkoutProposal, type WorkoutProposalIssue } from "./workoutProposalCheck";
import { segmentItems, type Workout, type WorkoutWeightPrescription } from "./workoutTraining";

export { parseCoachTargetPrescription, type ParsedCoachTarget };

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
  targetsByExerciseId: Map<string, CoachLiftTarget[]>;
  isStale: boolean;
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
          .map((t): CoachLiftTarget => ({
            exerciseId: t.exerciseId,
            name: t.name ?? t.exerciseId,
            trend: t.trend ?? "flat",
            next: t.next,
            why: t.why ?? "",
            ...(t.target ? { target: t.target } : {}),
            ...(t.guardrailNote ? { guardrailNote: t.guardrailNote } : {}),
            ...(t.basedOnSessionDate !== undefined ? { basedOnSessionDate: t.basedOnSessionDate } : {}),
            ...(typeof t.hasNewData === "boolean" ? { hasNewData: t.hasNewData } : {}),
          }))
      : [];
    const targets = storedTargets.length > 0 ? storedTargets : review ? matchLiftTargets(review, exercises) : [];
    const headline = review?.headline ?? (typeof raw.headline === "string" ? raw.headline : "");
    const nextWeek = review?.nextWeek ?? [];
    if (!headline && targets.length === 0 && nextWeek.length === 0) return null;
    const byExerciseId = new Map<string, CoachLiftTarget>();
    const targetsByExerciseId = new Map<string, CoachLiftTarget[]>();
    for (const t of targets) {
      if (!byExerciseId.has(t.exerciseId)) byExerciseId.set(t.exerciseId, t);
      const list = targetsByExerciseId.get(t.exerciseId) ?? [];
      list.push(t);
      targetsByExerciseId.set(t.exerciseId, list);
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
      targetsByExerciseId,
      isStale,
    };
  } catch {
    return null;
  }
}

export function structuredTargetToParsed(
  target: CoachStructuredTarget,
  unit: "lb" | "kg",
): ParsedCoachTarget | null {
  const weightKg =
    typeof target.weight === "number" && Number.isFinite(target.weight) && target.weight > 0
      ? unit === "kg"
        ? target.weight
        : lbToKg(target.weight)
      : null;
  const perSetReps =
    Array.isArray(target.perSetReps) && target.perSetReps.length > 0
      ? target.perSetReps.filter((n) => typeof n === "number" && Number.isFinite(n) && n > 0)
      : null;
  const setCount =
    typeof target.sets === "number" && target.sets > 0
      ? Math.round(target.sets)
      : perSetReps && perSetReps.length > 0
        ? perSetReps.length
        : null;
  const targetReps =
    typeof target.reps === "number" && target.reps > 0
      ? Math.round(target.reps)
      : perSetReps && perSetReps.length > 0
        ? perSetReps[0]!
        : null;
  const repRangeMin =
    typeof target.repRangeMin === "number" &&
    typeof target.repRangeMax === "number" &&
    target.repRangeMin > 0 &&
    target.repRangeMax >= target.repRangeMin
      ? Math.round(target.repRangeMin)
      : null;
  const repRangeMax =
    repRangeMin != null && typeof target.repRangeMax === "number"
      ? Math.round(target.repRangeMax)
      : null;
  const targetRir =
    typeof target.rir === "number" && Number.isFinite(target.rir) && target.rir >= 0 && target.rir <= 5
      ? target.rir
      : null;
  const durationSeconds =
    typeof target.durationSeconds === "number" && target.durationSeconds > 0
      ? Math.round(target.durationSeconds)
      : null;

  if (
    weightKg == null &&
    targetReps == null &&
    setCount == null &&
    durationSeconds == null &&
    repRangeMin == null
  ) {
    return null;
  }
  return {
    weightKg,
    targetReps,
    repRangeMin,
    repRangeMax,
    setCount,
    ...(perSetReps && perSetReps.length > 0 ? { perSetReps } : {}),
    ...(targetRir != null ? { targetRir } : {}),
    ...(durationSeconds != null ? { durationSeconds } : {}),
  };
}

/** Prefers structured target metadata; falls back to parsing the display text `next`. */
export function resolveCoachTarget(
  liftTarget: CoachLiftTarget,
  unit: "lb" | "kg",
): ParsedCoachTarget | null {
  if (liftTarget.target) {
    const parsed = structuredTargetToParsed(liftTarget.target, unit);
    if (parsed) return parsed;
  }
  return parseCoachTargetPrescription(liftTarget.next, unit);
}

export function workoutNamesMatch(
  a: string | null | undefined,
  b: string | null | undefined,
): boolean {
  const ta = a?.trim() ?? "";
  const tb = b?.trim() ?? "";
  if (!ta || !tb) return false;
  if (ta.toLowerCase() === tb.toLowerCase()) return true;
  const na = normalizeLiftKey(ta);
  return Boolean(na && na === normalizeLiftKey(tb));
}

export type WorkoutTargetMatch =
  | {
      kind: "matched";
      target: CoachLiftTarget;
      parsed: ParsedCoachTarget;
      scopedByWorkoutName: boolean;
      dupMismatch: boolean;
      mismatchReason?: string;
    }
  | {
      kind: "excluded_other_workout";
      target: CoachLiftTarget;
      targetWorkoutName: string;
    }
  | { kind: "none" };

function currentRepCenterOf(prescription: WorkoutWeightPrescription | undefined): number | null {
  if (!prescription) return null;
  if (
    prescription.repRangeMin != null &&
    prescription.repRangeMax != null &&
    prescription.repRangeMin > 0 &&
    prescription.repRangeMax >= prescription.repRangeMin
  ) {
    return (prescription.repRangeMin + prescription.repRangeMax) / 2;
  }
  if (prescription.targetReps != null && prescription.targetReps > 0) {
    return prescription.targetReps;
  }
  const { working } = splitPrescriptionSets(prescription);
  const firstReps = working[0]?.targetReps ?? working[0]?.reps ?? null;
  return firstReps != null && firstReps > 0 ? firstReps : null;
}

function targetRepCenterOf(parsed: ParsedCoachTarget): number | null {
  if (
    parsed.repRangeMin != null &&
    parsed.repRangeMax != null &&
    parsed.repRangeMin > 0 &&
    parsed.repRangeMax >= parsed.repRangeMin
  ) {
    return (parsed.repRangeMin + parsed.repRangeMax) / 2;
  }
  return parsed.targetReps != null && parsed.targetReps > 0 ? parsed.targetReps : null;
}

export function pickCoachTargetForWorkoutItem(options: {
  candidates: CoachLiftTarget[];
  workoutName: string;
  prescription: WorkoutWeightPrescription | undefined;
  supportsWeight: boolean;
  weightUnit: "lb" | "kg";
}): WorkoutTargetMatch {
  const { candidates, workoutName, prescription, supportsWeight, weightUnit } = options;
  if (candidates.length === 0) return { kind: "none" };

  const resolveForItem = (candidate: CoachLiftTarget): ParsedCoachTarget | null => {
    const raw = resolveCoachTarget(candidate, weightUnit);
    if (!raw) return null;
    if (supportsWeight) return raw;
    return raw.targetReps != null || raw.setCount != null || raw.durationSeconds != null
      ? { ...raw, weightKg: null }
      : null;
  };

  // Priority 1: explicit workoutName match
  for (const candidate of candidates) {
    if (!workoutNamesMatch(candidate.target?.workoutName, workoutName)) continue;
    const parsed = resolveForItem(candidate);
    if (parsed) {
      return {
        kind: "matched",
        target: candidate,
        parsed,
        scopedByWorkoutName: true,
        dupMismatch: false,
      };
    }
  }

  // Priority 2: all candidates explicitly scoped to OTHER workouts
  const allScoped = candidates.every((c) => Boolean(c.target?.workoutName?.trim()));
  if (allScoped) {
    const first = candidates[0]!;
    return {
      kind: "excluded_other_workout",
      target: first,
      targetWorkoutName: first.target!.workoutName!.trim(),
    };
  }

  // Priority 3: unscoped candidate(s) evaluated for DUP compatibility
  const unscoped = candidates
    .filter((c) => !c.target?.workoutName?.trim())
    .map((candidate) => ({ candidate, parsed: resolveForItem(candidate) }))
    .filter((entry): entry is { candidate: CoachLiftTarget; parsed: ParsedCoachTarget } => entry.parsed != null);
  if (unscoped.length === 0) return { kind: "none" };

  const currentRepCenter = currentRepCenterOf(prescription);
  const currentWeightKg = supportsWeight ? effectiveWorkingWeightKg(prescription) : null;

  const evaluated = unscoped.map(({ candidate, parsed }) => {
    const targetRepCenter = targetRepCenterOf(parsed);
    const repDiff =
      currentRepCenter != null && targetRepCenter != null
        ? Math.abs(currentRepCenter - targetRepCenter)
        : 0;
    const repMismatch = currentRepCenter != null && targetRepCenter != null && repDiff > 3;

    const weightRelDiff =
      supportsWeight &&
      currentWeightKg != null &&
      currentWeightKg > 0 &&
      parsed.weightKg != null &&
      parsed.weightKg > 0
        ? Math.abs(parsed.weightKg - currentWeightKg) / currentWeightKg
        : 0;
    const weightThreshold = candidate.target?.action === "deload" ? 0.22 : 0.15;
    const weightMismatch = weightRelDiff > weightThreshold;
    const dupMismatch = repMismatch || weightMismatch;

    let mismatchReason: string | undefined;
    if (repMismatch && weightMismatch) {
      mismatchReason =
        "Target rep scheme and load differ significantly from this workout's current prescription — review before applying.";
    } else if (repMismatch) {
      mismatchReason =
        "Target rep range differs significantly from this workout's current rep scheme — review before applying.";
    } else if (weightMismatch) {
      mismatchReason = `Target load differs by more than ${Math.round(weightRelDiff * 100)}% from this workout's current load — review before applying.`;
    }

    return {
      candidate,
      parsed,
      dupMismatch,
      mismatchReason,
      score: weightRelDiff * 10 + repDiff,
    };
  });

  evaluated.sort((a, b) => {
    if (a.dupMismatch !== b.dupMismatch) return a.dupMismatch ? 1 : -1;
    return a.score - b.score;
  });

  const best = evaluated[0]!;
  return {
    kind: "matched",
    target: best.candidate,
    parsed: best.parsed,
    scopedByWorkoutName: false,
    dupMismatch: best.dupMismatch,
    ...(best.mismatchReason ? { mismatchReason: best.mismatchReason } : {}),
  };
}

/** Applies a parsed coach target to a weight prescription while preserving leading warm-up sets and matching rep ranges. */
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
  if (target.durationSeconds != null && target.targetReps == null) {
    base.durationSeconds = target.durationSeconds;
  }
  if (target.targetRir != null) {
    base.targetRir = target.targetRir;
  }
  if (target.repRangeMin != null && target.repRangeMax != null) {
    base.repRangeMin = target.repRangeMin;
    base.repRangeMax = target.repRangeMax;
  } else if (target.targetReps != null) {
    const hasRange = base.repRangeMin != null && base.repRangeMax != null;
    const inRange =
      hasRange && target.targetReps >= base.repRangeMin! && target.targetReps <= base.repRangeMax!;
    if (!inRange) {
      delete base.repRangeMin;
      delete base.repRangeMax;
    }
  }

  const { warmups, working } = splitPrescriptionSets(base);
  const desiredWorking = target.setCount ?? (working.length > 0 ? working.length : base.setCount ?? 3);
  const hasVaryingReps = Boolean(
    target.perSetReps &&
      target.perSetReps.length > 1 &&
      new Set(target.perSetReps).size > 1,
  );

  if (warmups.length > 0 || (base.sets && base.sets.length > 0) || hasVaryingReps) {
    const nextWorking = Array.from({ length: desiredWorking }, (_, idx) => {
      const existing = working[idx] ?? working[working.length - 1] ?? {};
      const updated = { ...existing };
      if (target.weightKg != null && nextKg != null) {
        updated.targetWeightKg = nextKg;
        updated.weightKg = nextKg;
      }
      const setReps = target.perSetReps?.[idx] ?? target.targetReps;
      if (setReps != null) {
        updated.targetReps = setReps;
        updated.reps = setReps;
      }
      if (target.targetRir != null) {
        updated.rir = target.targetRir;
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

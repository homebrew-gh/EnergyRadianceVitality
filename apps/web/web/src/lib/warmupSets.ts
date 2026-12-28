import { kgToLb, lbToKg, type BodyWeightUnit } from "./fitnessEquipment";
import { formatWeightLoadNumber, weightLoadUnitSuffix } from "./weightLoadUnit";
import type { WeightExercise } from "./weightTraining";
import type { WorkoutPrescriptionSet, WorkoutWeightPrescription } from "./workoutTraining";

/** Warm-up rests stay shorter than heavy working rests; capped by working rest if shorter. */
export const WARMUP_REST_MAX_SECONDS = 60;

export function warmupRestSeconds(workingRestSeconds: number): number {
  if (!Number.isFinite(workingRestSeconds) || workingRestSeconds <= 0) return 0;
  return Math.min(Math.round(workingRestSeconds), WARMUP_REST_MAX_SECONDS);
}

const BIG_LIFT_IDS = new Set([
  "erv-weight-exercise-bench-v1",
  "erv-weight-exercise-squat-v1",
  "erv-weight-exercise-deadlift-v1",
  "erv-weight-exercise-bb-incline-bench-v1",
  "erv-weight-exercise-bb-front-squat-v1",
  "erv-weight-exercise-bb-sumo-deadlift-v1",
  "erv-weight-exercise-bb-rdl-v1",
  "erv-weight-exercise-ohp-v1",
]);

const BIG_LIFT_NAME_PATTERN = /\b(bench press|squat|deadlift|overhead press)\b/i;

export function isWarmupSet(set: WorkoutPrescriptionSet | null | undefined): boolean {
  return set?.warmup === true;
}

export function splitPrescriptionSets(
  p: WorkoutWeightPrescription | undefined,
): { warmups: WorkoutPrescriptionSet[]; working: WorkoutPrescriptionSet[] } {
  const sets = p?.sets ?? [];
  const warmups: WorkoutPrescriptionSet[] = [];
  const working: WorkoutPrescriptionSet[] = [];
  for (const s of sets) {
    if (isWarmupSet(s)) warmups.push(s);
    else working.push(s);
  }
  return { warmups, working };
}

export function warmupSetCount(p: WorkoutWeightPrescription | undefined): number {
  return (p?.sets ?? []).filter(isWarmupSet).length;
}

export function workingSetCount(p: WorkoutWeightPrescription | undefined): number {
  const sets = p?.sets ?? [];
  if (sets.length > 0) {
    return sets.filter((s) => !isWarmupSet(s)).length;
  }
  return Math.max(1, p?.setCount ?? 3);
}

export function isBigLiftExercise(exercise: WeightExercise | null | undefined): boolean {
  if (!exercise) return false;
  if (BIG_LIFT_IDS.has(exercise.id)) return true;
  if (exercise.equipment?.toLowerCase() === "barbell") return true;
  return BIG_LIFT_NAME_PATTERN.test(exercise.name ?? "");
}

export function defaultBarWeightKg(
  exercise: WeightExercise | null | undefined,
  unit: BodyWeightUnit,
): number | null {
  if (exercise?.equipment?.toLowerCase() !== "barbell") return null;
  return unit === "LB" ? lbToKg(45) : 20;
}

export function effectiveWorkingWeightKg(
  p: WorkoutWeightPrescription | undefined,
): number | null {
  if (!p) return null;
  const working = splitPrescriptionSets(p).working;
  for (const s of working) {
    const w = s.targetWeightKg ?? s.weightKg;
    if (w != null && w > 0) return w;
  }
  if (p.targetWeightKg != null && p.targetWeightKg > 0) return p.targetWeightKg;
  return null;
}

function setWeightKgOf(set: WorkoutPrescriptionSet | undefined): number | null {
  const w = set?.targetWeightKg ?? set?.weightKg;
  return w != null && w > 0 ? w : null;
}

export function roundWarmupWeightKg(
  rawKg: number,
  workingWeightKg: number,
  unit: BodyWeightUnit,
  barWeightKg: number | null = null,
): number | null {
  if (!Number.isFinite(rawKg) || !Number.isFinite(workingWeightKg) || workingWeightKg <= 0) {
    return null;
  }
  if (barWeightKg != null && workingWeightKg <= barWeightKg + 0.01) {
    return null;
  }

  let stepKg: number;
  let roundedKg: number;
  if (unit === "LB") {
    const rawLb = kgToLb(rawKg);
    const stepLb = rawLb < 25 ? 2.5 : 5;
    stepKg = lbToKg(stepLb);
    roundedKg = lbToKg(Math.round(rawLb / stepLb) * stepLb);
  } else {
    const step = rawKg < 15 ? 1 : 2.5;
    stepKg = step;
    roundedKg = Math.round(rawKg / step) * step;
  }

  if (barWeightKg != null && roundedKg < barWeightKg) {
    roundedKg = barWeightKg;
  }
  if (roundedKg >= workingWeightKg - 0.01) {
    const steppedDown = roundedKg - stepKg;
    const floor = barWeightKg ?? 0;
    if (steppedDown > 0 && steppedDown >= floor - 0.01 && steppedDown < workingWeightKg - 0.01) {
      roundedKg = steppedDown;
    } else {
      return null;
    }
  }
  return roundedKg > 0 ? roundedKg : null;
}

export function buildWarmupSets(opts: {
  workingWeightKg: number | null;
  unit: BodyWeightUnit;
  existingWarmups: WorkoutPrescriptionSet[];
  addCount: 1 | 2;
  barWeightKg?: number | null;
}): WorkoutPrescriptionSet[] {
  const { workingWeightKg, unit, existingWarmups, addCount, barWeightKg = null } = opts;
  const existingCount = existingWarmups.length;
  const targets: Array<{ rawKg: number | null; reps: number }> = [];

  const kgFromFraction = (fraction: number): number | null =>
    workingWeightKg != null && workingWeightKg > 0 ? workingWeightKg * fraction : null;

  if (addCount === 2 && existingCount === 0) {
    targets.push({ rawKg: kgFromFraction(0.5), reps: 5 });
    targets.push({ rawKg: kgFromFraction(0.75), reps: 3 });
  } else if (addCount === 2) {
    targets.push({ rawKg: kgFromFraction(0.65), reps: 4 });
    targets.push({ rawKg: kgFromFraction(0.8), reps: 2 });
  } else if (existingCount === 0) {
    targets.push({ rawKg: kgFromFraction(0.6), reps: 5 });
  } else if (existingCount === 1) {
    const wPrev = setWeightKgOf(existingWarmups[0]);
    const rawKg =
      wPrev != null && workingWeightKg != null && workingWeightKg > 0 && wPrev >= workingWeightKg * 0.72
        ? (wPrev + workingWeightKg) / 2
        : kgFromFraction(0.75);
    targets.push({ rawKg, reps: 3 });
  } else {
    const wPrev = setWeightKgOf(existingWarmups[existingCount - 1]);
    const rawKg =
      wPrev != null && workingWeightKg != null && workingWeightKg > 0 && wPrev >= workingWeightKg * 0.82
        ? (wPrev + workingWeightKg) / 2
        : kgFromFraction(0.85);
    targets.push({ rawKg, reps: 2 });
  }

  return targets.map(({ rawKg, reps }) => {
    const weightKg =
      rawKg != null && workingWeightKg != null
        ? roundWarmupWeightKg(rawKg, workingWeightKg, unit, barWeightKg)
        : null;
    return {
      warmup: true,
      reps,
      targetReps: reps,
      ...(weightKg != null ? { weightKg, targetWeightKg: weightKg } : {}),
    };
  });
}

function materializeWorkingSets(p: WorkoutWeightPrescription): WorkoutPrescriptionSet[] {
  if ((p.sets ?? []).length > 0) {
    return (p.sets ?? []).filter((s) => !isWarmupSet(s)).map((s) => ({ ...s }));
  }
  const count = Math.max(1, p.setCount ?? 3);
  return Array.from({ length: count }, () => ({}));
}

function workingSetHasPerSetFields(set: WorkoutPrescriptionSet): boolean {
  return (
    set.reps != null ||
    set.targetReps != null ||
    set.weightKg != null ||
    set.targetWeightKg != null ||
    set.rir != null ||
    set.repsPerSide != null ||
    set.side != null ||
    set.durationSeconds != null ||
    set.targetDurationSeconds != null
  );
}

function collapseIfNoWarmups(
  p: WorkoutWeightPrescription,
  working: WorkoutPrescriptionSet[],
): WorkoutWeightPrescription {
  const safeWorking = working.length > 0 ? working : [{}];
  if (safeWorking.every((s) => !workingSetHasPerSetFields(s))) {
    return { ...p, setCount: safeWorking.length, sets: undefined };
  }
  return { ...p, setCount: safeWorking.length, sets: safeWorking };
}

export function addWarmupSetsToPrescription(
  p: WorkoutWeightPrescription,
  opts: {
    addCount: 1 | 2;
    workingWeightKg: number | null;
    unit: BodyWeightUnit;
    barWeightKg?: number | null;
  },
): WorkoutWeightPrescription {
  const warmups = (p.sets ?? []).filter(isWarmupSet).map((s) => ({ ...s }));
  const working = materializeWorkingSets(p);
  const added = buildWarmupSets({
    workingWeightKg: opts.workingWeightKg,
    unit: opts.unit,
    existingWarmups: warmups,
    addCount: opts.addCount,
    barWeightKg: opts.barWeightKg,
  });
  const sets = [...warmups, ...added, ...working];
  return { ...p, setCount: sets.length, sets };
}

export function recalculateWarmupSets(
  p: WorkoutWeightPrescription,
  workingWeightKg: number | null,
  unit: BodyWeightUnit,
  barWeightKg: number | null = null,
): WorkoutWeightPrescription {
  const { warmups, working } = splitPrescriptionSets(p);
  if (warmups.length === 0) return p;
  let rebuilt: WorkoutPrescriptionSet[] = [];
  if (warmups.length === 1) {
    rebuilt = buildWarmupSets({ workingWeightKg, unit, existingWarmups: [], addCount: 1, barWeightKg });
  } else if (warmups.length === 2) {
    rebuilt = buildWarmupSets({ workingWeightKg, unit, existingWarmups: [], addCount: 2, barWeightKg });
  } else {
    rebuilt = buildWarmupSets({ workingWeightKg, unit, existingWarmups: [], addCount: 2, barWeightKg });
    while (rebuilt.length < warmups.length) {
      rebuilt = [
        ...rebuilt,
        ...buildWarmupSets({ workingWeightKg, unit, existingWarmups: rebuilt, addCount: 1, barWeightKg }),
      ];
    }
  }
  const sets = [...rebuilt, ...working.map((s) => ({ ...s }))];
  return { ...p, setCount: sets.length, sets };
}

export function updateWarmupSetAt(
  p: WorkoutWeightPrescription,
  warmupIndex: number,
  patch: Partial<WorkoutPrescriptionSet>,
): WorkoutWeightPrescription {
  let seen = 0;
  const sets = (p.sets ?? []).map((s) => {
    if (!isWarmupSet(s)) return s;
    if (seen++ !== warmupIndex) return s;
    const next: WorkoutPrescriptionSet = { ...s, ...patch, warmup: true };
    if ("reps" in patch || "targetReps" in patch) {
      const r = patch.reps ?? patch.targetReps ?? null;
      next.reps = r;
      next.targetReps = r;
    }
    if ("weightKg" in patch || "targetWeightKg" in patch) {
      const w = patch.weightKg ?? patch.targetWeightKg ?? null;
      next.weightKg = w;
      next.targetWeightKg = w;
    }
    return next;
  });
  return { ...p, setCount: sets.length, sets };
}

export function removeWarmupSetAt(
  p: WorkoutWeightPrescription,
  warmupIndex: number,
): WorkoutWeightPrescription {
  let seen = 0;
  const remaining = (p.sets ?? []).filter((s) => {
    if (!isWarmupSet(s)) return true;
    return seen++ !== warmupIndex;
  });
  if (!remaining.some(isWarmupSet)) {
    return collapseIfNoWarmups(p, remaining);
  }
  return { ...p, setCount: remaining.length, sets: remaining };
}

export function clearWarmupSets(p: WorkoutWeightPrescription): WorkoutWeightPrescription {
  const working = (p.sets ?? []).filter((s) => !isWarmupSet(s));
  if ((p.sets ?? []).length === working.length) return p;
  return collapseIfNoWarmups(p, working);
}

export function formatWarmupSummary(
  p: WorkoutWeightPrescription | undefined,
  unit: BodyWeightUnit,
): string {
  const warmups = splitPrescriptionSets(p).warmups;
  if (warmups.length === 0) return "";
  const suffix = weightLoadUnitSuffix(unit);
  const anyWeight = warmups.some((s) => setWeightKgOf(s) != null);
  if (!anyWeight) {
    return warmups
      .map((s) => {
        const reps = s.targetReps ?? s.reps ?? null;
        return reps != null && reps > 0 ? `${reps} reps` : "—";
      })
      .join(", ");
  }
  const formatted = warmups.map((s) => {
    const kg = setWeightKgOf(s);
    const reps = s.targetReps ?? s.reps ?? null;
    if (kg != null && reps != null && reps > 0) return `${formatWeightLoadNumber(kg, unit)} × ${reps}`;
    if (kg != null) return formatWeightLoadNumber(kg, unit);
    if (reps != null && reps > 0) return `${reps} reps`;
    return "—";
  });
  return `${formatted.join(", ")} ${suffix}`;
}

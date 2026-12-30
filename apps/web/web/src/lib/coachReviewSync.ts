/**
 * Latest coach review for the phone: kind 30078, NIP-44 encrypt-to-self, d-tag `erv/coach/review`
 * (replaceable, so the relay keeps only the newest). Web publishes; Android reads it read-only.
 * Weekly updates are also kept one per week under `erv/coach/review/week/<Monday>` (see coachWeekly.ts).
 */

import type { LiftGuardrailMeta, WorkoutPlannedPrescriptionMeta } from "./coachFacts";
import { kgToLb, lbToKg, type BodyWeightUnit } from "./fitnessEquipment";
import type { CoachLiftTrend, CoachReviewJson, CoachStructuredTarget } from "./coachReview";
import type { WeightExercise } from "./weightTraining";
import { exerciseLabel } from "./weightTraining";

export const COACH_REVIEW_D_TAG = "erv/coach/review";
export const COACH_REVIEW_SYNC_VERSION = 1;

const SEND_TO_PHONE_KEY = "erv-coach-review-send-to-phone";

export type ParsedCoachTarget = {
  weightKg: number | null;
  targetReps: number | null;
  repRangeMin: number | null;
  repRangeMax: number | null;
  setCount: number | null;
  perSetReps?: number[] | null;
  targetRir?: number | null;
  durationSeconds?: number | null;
};

const LEADING_ADVISORY_PREFIX =
  /^(?:hold|stay at|keep|try|target:?|drop(?:\s+to(?:\s+about)?)?|reset(?:\s+to(?:\s+about)?)?|add\s+\d+(?:\.\d+)?\s*(?:lb|lbs|kg)?\s*:?)\s+/i;

function parseWeightSide(
  raw: string,
  fallbackUnit: "lb" | "kg",
): { ok: true; weightKg: number | null } | { ok: false } {
  const trimmed = raw.trim();
  if (/^(bw|body\s*weight)$/i.test(trimmed)) {
    return { ok: true, weightKg: null };
  }
  const wMatch = trimmed.match(/^(\d+(?:\.\d+)?)\s*(lb|lbs|kg)?$/i);
  if (!wMatch) return { ok: false };
  const num = Number(wMatch[1]);
  if (!Number.isFinite(num) || num <= 0) return { ok: false };
  const parsedUnit = (wMatch[2] ?? fallbackUnit).toLowerCase();
  return { ok: true, weightKg: parsedUnit === "kg" ? num : lbToKg(num) };
}

/**
 * Parses coach prescription strings like `"185 × 8, 8, 8"`, `"80 kg x 4x5"`,
 * `"3 × 8–10 @ 185 lb"`, `"Hold 185 lb × 8, 8, 8"`, `"185 × 9, 8, 8"`,
 * or `"Bodyweight × 12, 12, 12"` into structured targets.
 */
export function parseCoachTargetPrescription(
  next: string,
  unit: "lb" | "kg",
): ParsedCoachTarget | null {
  let cleaned = next.trim().replace(/[×✕]/g, "x").replace(/[–—]/g, "-");
  if (!cleaned) return null;

  cleaned = cleaned.replace(/\s*\([^)]*\)\s*$/g, "").trim();
  cleaned = cleaned.replace(/,?\s*(?:@|at)?\s*rpe\s*\d+(?:\.\d+)?(?:\s*-\s*\d+(?:\.\d+)?)?\s*$/i, "").trim();
  cleaned = cleaned.replace(/,?\s*(?:@|at)?\s*~?\d+\s*rir\s*$/i, "").trim();
  cleaned = cleaned.replace(LEADING_ADVISORY_PREFIX, "").trim();
  if (!cleaned) return null;

  // Sets-first format: "3 x 8 @ 185 lb", "3 x 8-10 @ 185 lb", "4x5 at 80 kg", "3 x 12 @ bodyweight"
  const setsFirstAt = cleaned.match(/^(\d+)\s*x\s*(\d+)(?:\s*-\s*(\d+))?\s*(?:reps?)?\s*(?:@|at)\s*(.+)$/i);
  if (setsFirstAt) {
    const s = Number(setsFirstAt[1]);
    const r1 = Number(setsFirstAt[2]);
    const r2 = setsFirstAt[3] ? Number(setsFirstAt[3]) : null;
    const weightParsed = parseWeightSide(setsFirstAt[4]!, unit);
    if (!weightParsed.ok || s <= 0 || r1 <= 0) return null;
    return {
      weightKg: weightParsed.weightKg,
      setCount: s,
      targetReps: r1,
      repRangeMin: r2 != null && r2 >= r1 ? r1 : null,
      repRangeMax: r2 != null && r2 >= r1 ? r2 : null,
    };
  }

  // Sets-first bodyweight format: "3 x 12 bodyweight", "3 x 8-10 bw"
  const setsFirstBw = cleaned.match(/^(\d+)\s*x\s*(\d+)(?:\s*-\s*(\d+))?\s*(?:reps?)?\s*(?:bw|body\s*weight)$/i);
  if (setsFirstBw) {
    const s = Number(setsFirstBw[1]);
    const r1 = Number(setsFirstBw[2]);
    const r2 = setsFirstBw[3] ? Number(setsFirstBw[3]) : null;
    if (s <= 0 || r1 <= 0) return null;
    return {
      weightKg: null,
      setCount: s,
      targetReps: r1,
      repRangeMin: r2 != null && r2 >= r1 ? r1 : null,
      repRangeMax: r2 != null && r2 >= r1 ? r2 : null,
    };
  }

  const sep = cleaned.match(/^(.+?)\s*x\s*(.+)$/i);
  if (!sep) return null;

  const left = sep[1]!.trim();
  let right = sep[2]!.trim();
  let effectiveUnit: "lb" | "kg" = unit;

  // Capture trailing unit after rep list, e.g. "185 x 8, 8, 8 lb" or "80 x 8, 8, 8 kg".
  const trailingUnit = right.match(/^(.*?)\s*(lb|lbs|kg)$/i);
  if (trailingUnit && trailingUnit[1]!.trim()) {
    right = trailingUnit[1]!.trim();
    if (!/(?:lb|lbs|kg)$/i.test(left)) {
      effectiveUnit = trailingUnit[2]!.toLowerCase() === "kg" ? "kg" : "lb";
    }
  }

  const weightParsed = parseWeightSide(left, effectiveUnit);
  if (!weightParsed.ok) return null;
  const weightKg = weightParsed.weightKg;

  let setCount: number | null = null;
  let targetReps: number | null = null;
  let repRangeMin: number | null = null;
  let repRangeMax: number | null = null;
  let perSetReps: number[] | null = null;

  // Explicit "<weight> x <reps> x <sets> sets"
  const repsBySets = right.match(/^(\d+)\s*x\s*(\d+)\s*sets?$/i);
  // Format: "4x5" or "3x8-10"
  const setsReps = !repsBySets ? right.match(/^(\d+)\s*x\s*(\d+)(?:\s*-\s*(\d+))?/i) : null;
  if (repsBySets) {
    const r = Number(repsBySets[1]);
    const s = Number(repsBySets[2]);
    if (r > 0) targetReps = r;
    if (s > 0) setCount = s;
  } else if (setsReps) {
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
    // Format: "8, 8, 8" or "9, 8, 8" (do not manufacture a rep range from per-set drop-off)
    const repList = right
      .split(",")
      .map((part) => Number(part.trim().match(/^\d+/)?.[0] ?? "0"))
      .filter((n) => n > 0);
    if (repList.length > 0) {
      setCount = repList.length;
      targetReps = repList[0]!;
      perSetReps = repList;
    }
  } else {
    // Format: "8-10" or "8" or "8 reps"
    const single = right.match(/^(\d+)(?:\s*-\s*(\d+))?/);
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
  return {
    weightKg,
    targetReps,
    repRangeMin,
    repRangeMax,
    setCount,
    ...(perSetReps ? { perSetReps } : {}),
  };
}

export type CoachLiftTarget = {
  /** Catalog or custom exercise id, so Android can match the lift in a live workout. */
  exerciseId: string;
  name: string;
  trend: CoachLiftTrend;
  next: string;
  why: string;
  target?: CoachStructuredTarget | null;
  guardrailNote?: string | null;
  basedOnSessionDate?: string | null;
  hasNewData?: boolean;
};

export type CoachReviewSyncPayload = {
  ervCoachReviewVersion: number;
  generatedAtEpochSeconds: number;
  periodLabel: string;
  periodStart: string | null;
  periodEnd: string;
  weightUnit: "lb" | "kg";
  model: string;
  promptVersion: string;
  review: CoachReviewJson;
  liftTargets: CoachLiftTarget[];
  /** "weekly" for the automatic Monday to Sunday update; "review" for a run from the Progress card. */
  kind: CoachReviewKind;
  /** Monday of the reviewed week, for weekly updates only. */
  weekStart: string | null;
};

export type CoachReviewKind = "weekly" | "review";

export function normalizeLiftKey(name: string): string {
  return name
    .toLowerCase()
    .replace(/\([^)]*\)/g, " ")
    .replace(/[^a-z0-9]+/g, " ")
    .trim();
}

function buildNameLookup<T>(
  items: T[],
  nameOf: (item: T) => string,
): { exact: Map<string, T>; normalized: Map<string, T | null> } {
  const exact = new Map<string, T>();
  const normalized = new Map<string, T | null>();
  for (const item of items) {
    const label = nameOf(item).trim();
    if (!label) continue;
    const lower = label.toLowerCase();
    if (!exact.has(lower)) exact.set(lower, item);
    const norm = normalizeLiftKey(label);
    if (!norm) continue;
    if (!normalized.has(norm)) normalized.set(norm, item);
    else if (normalized.get(norm) !== item) normalized.set(norm, null);
  }
  return { exact, normalized };
}

function matchByName<T>(
  name: string,
  lookup: { exact: Map<string, T>; normalized: Map<string, T | null> },
): T | undefined {
  const exact = lookup.exact.get(name.trim().toLowerCase());
  if (exact) return exact;
  const norm = normalizeLiftKey(name);
  if (!norm) return undefined;
  return lookup.normalized.get(norm) ?? undefined;
}

function roundDisplayLoad(value: number): number {
  return Math.round(value * 2) / 2;
}

function parsedToStructuredTarget(
  parsed: ParsedCoachTarget | null,
  unit: BodyWeightUnit,
): CoachStructuredTarget {
  if (!parsed) return {};
  const out: CoachStructuredTarget = {};
  if (parsed.weightKg === null) {
    out.weight = null;
  } else if (parsed.weightKg > 0) {
    out.weight = roundDisplayLoad(unit === "KG" ? parsed.weightKg : kgToLb(parsed.weightKg));
  }
  if (parsed.setCount != null) out.sets = parsed.setCount;
  if (parsed.targetReps != null) out.reps = parsed.targetReps;
  if (parsed.repRangeMin != null && parsed.repRangeMax != null) {
    out.repRangeMin = parsed.repRangeMin;
    out.repRangeMax = parsed.repRangeMax;
  }
  if (parsed.perSetReps?.length) out.perSetReps = [...parsed.perSetReps];
  if (parsed.targetRir != null) out.rir = parsed.targetRir;
  if (parsed.durationSeconds != null) out.durationSeconds = parsed.durationSeconds;
  return out;
}

function formatStructuredTarget(
  target: CoachStructuredTarget,
  unit: "lb" | "kg",
  fallback: string,
): string {
  const prefix = target.weight != null ? `${target.weight} ${unit}` : "Bodyweight";
  let repsPart = "";
  if (target.perSetReps && target.perSetReps.length > 0) {
    repsPart = target.perSetReps.join(", ");
  } else if (
    target.sets != null &&
    target.repRangeMin != null &&
    target.repRangeMax != null &&
    target.repRangeMin !== target.repRangeMax
  ) {
    repsPart = `${target.sets}×${target.repRangeMin}–${target.repRangeMax}`;
  } else if (target.sets != null && target.reps != null) {
    repsPart = `${target.sets}×${target.reps}`;
  } else if (target.repRangeMin != null && target.repRangeMax != null) {
    repsPart = `${target.repRangeMin}–${target.repRangeMax}`;
  } else if (target.reps != null) {
    repsPart = `${target.reps}`;
  } else if (target.durationSeconds != null) {
    repsPart = `${target.durationSeconds}s`;
  } else {
    return fallback;
  }
  return `${prefix} × ${repsPart}`;
}

function findWorkoutPlanMeta(
  meta: LiftGuardrailMeta,
  workoutName: string | null | undefined,
): WorkoutPlannedPrescriptionMeta | undefined {
  const list = meta.plannedByWorkout;
  const trimmed = workoutName?.trim();
  if (!list || list.length === 0 || !trimmed) return undefined;
  const lookup = buildNameLookup(list, (entry) => entry.workoutName);
  return matchByName(trimmed, lookup);
}

/**
 * Deterministic post-processing guardrails over the LLM's review.
 * Ensures missed workouts never bump or penalize targets, missed rep targets never increase load,
 * planned loads already ahead of logs aren't double-bumped, long layoffs hold weight, and huge jumps are capped.
 */
export function applyCoachReviewGuardrails(
  review: CoachReviewJson,
  liftMeta: LiftGuardrailMeta[],
  unit: BodyWeightUnit,
): CoachReviewJson {
  if (liftMeta.length === 0) return review;
  const unitSuffix: "lb" | "kg" = unit === "KG" ? "kg" : "lb";
  const lookup = buildNameLookup(liftMeta, (m) => m.name);

  const lifts = review.lifts.map((lift) => {
    const meta = matchByName(lift.name, lookup);
    if (!meta) return lift;

    const target: CoachStructuredTarget = lift.target
      ? { ...lift.target }
      : parsedToStructuredTarget(parseCoachTargetPrescription(lift.next, unitSuffix), unit);
    let next = lift.next;
    let guardrailNote = lift.guardrailNote;

    const scopedPlan = findWorkoutPlanMeta(meta, target.workoutName);
    const effPlannedWeight = scopedPlan ? scopedPlan.plannedWeight : meta.plannedWeight;
    const effPlannedSets = scopedPlan ? scopedPlan.plannedSets : meta.plannedSets;
    const effPlannedReps = scopedPlan ? scopedPlan.plannedReps : meta.plannedReps;
    const effPlannedRepRangeMin = scopedPlan ? scopedPlan.plannedRepRangeMin : meta.plannedRepRangeMin;
    const effPlannedRepRangeMax = scopedPlan ? scopedPlan.plannedRepRangeMax : meta.plannedRepRangeMax;
    const effPlannedTargetRir = scopedPlan ? scopedPlan.plannedTargetRir : meta.plannedTargetRir;

    // 1. Weightless exercise
    if (!meta.supportsWeight) {
      target.weight = null;
    }

    // 2. Preserve planned rep range & RIR
    if (
      effPlannedRepRangeMin != null &&
      effPlannedRepRangeMax != null &&
      target.repRangeMin == null &&
      target.repRangeMax == null &&
      target.reps != null &&
      target.reps >= effPlannedRepRangeMin &&
      target.reps <= effPlannedRepRangeMax
    ) {
      target.repRangeMin = effPlannedRepRangeMin;
      target.repRangeMax = effPlannedRepRangeMax;
    }
    if (target.rir == null && effPlannedTargetRir != null) {
      target.rir = effPlannedTargetRir;
    }

    // 3. Rule A — No new session logged
    if (!meta.hasNewData) {
      const holdWeight =
        meta.supportsWeight && meta.loaded ? (effPlannedWeight ?? meta.lastLoggedWeight) : null;
      const weightChanged =
        holdWeight != null && target.weight != null && Math.abs(target.weight - holdWeight) > 0.25;
      const actionChanged = target.action === "progress" || target.action === "deload";

      if (weightChanged || actionChanged) {
        if (holdWeight != null) target.weight = holdWeight;
        else if (!meta.supportsWeight) target.weight = null;
        if (effPlannedSets != null) target.sets = effPlannedSets;
        const resetReps = effPlannedReps ?? effPlannedRepRangeMin;
        if (resetReps != null) target.reps = resetReps;
        if (effPlannedRepRangeMin != null) target.repRangeMin = effPlannedRepRangeMin;
        if (effPlannedRepRangeMax != null) target.repRangeMax = effPlannedRepRangeMax;
        delete target.perSetReps;
        target.action = "hold";
        guardrailNote = "Held current target — no new session logged";
        next = formatStructuredTarget(target, meta.unit, lift.next);
      } else {
        target.action = "hold";
        if (holdWeight != null) target.weight = holdWeight;
      }
    } else if (
      // 4. Rule B — Planned load already ahead of logs
      meta.plannedAheadOfLogs &&
      effPlannedWeight != null &&
      target.weight != null &&
      target.weight > effPlannedWeight + 0.25
    ) {
      target.weight = effPlannedWeight;
      target.action = "hold";
      guardrailNote = `Held upcoming target (${effPlannedWeight} ${meta.unit}) until logged`;
      next = formatStructuredTarget(target, meta.unit, lift.next);
    } else if (
      // 5. Rule C — Long layoff (> 14 days)
      meta.daysSince > 14 &&
      meta.lastLoggedWeight != null &&
      target.weight != null &&
      target.weight > meta.lastLoggedWeight + 0.25
    ) {
      target.weight = meta.lastLoggedWeight;
      target.action = "hold";
      guardrailNote = `Held load after ${meta.daysSince}-day gap`;
      next = formatStructuredTarget(target, meta.unit, lift.next);
    } else if (
      // 6. Rule D — Missed rep target last session (deloads remain allowed)
      meta.missedLatest &&
      meta.lastLoggedWeight != null &&
      target.weight != null &&
      target.weight > meta.lastLoggedWeight + 0.25
    ) {
      target.weight = meta.lastLoggedWeight;
      target.action = "hold";
      guardrailNote = "Held load — rep target missed last session";
      next = formatStructuredTarget(target, meta.unit, lift.next);
    } else if (
      // 7. Rule E — Single-session jump cap
      meta.lastLoggedWeight != null &&
      target.weight != null &&
      target.weight > meta.lastLoggedWeight + meta.maxSingleJump + 0.25
    ) {
      target.weight = roundDisplayLoad(meta.lastLoggedWeight + meta.maxSingleJump);
      guardrailNote = `Capped load jump to +${meta.maxSingleJump} ${meta.unit}`;
      next = formatStructuredTarget(target, meta.unit, lift.next);
    }

    return {
      ...lift,
      next,
      ...(Object.keys(target).length > 0 ? { target } : {}),
      ...(guardrailNote ? { guardrailNote } : {}),
    };
  });

  return { ...review, lifts };
}

export function buildCoachReviewSyncPayload(options: {
  review: CoachReviewJson;
  exercises: WeightExercise[];
  generatedAt: Date;
  periodLabel: string;
  periodStart: string | null;
  periodEnd: string;
  unit: BodyWeightUnit;
  model: string;
  promptVersion: string;
  kind?: CoachReviewKind;
  weekStart?: string | null;
  liftMeta?: LiftGuardrailMeta[];
}): CoachReviewSyncPayload {
  const review = options.liftMeta
    ? applyCoachReviewGuardrails(options.review, options.liftMeta, options.unit)
    : options.review;
  return {
    ervCoachReviewVersion: COACH_REVIEW_SYNC_VERSION,
    generatedAtEpochSeconds: Math.floor(options.generatedAt.getTime() / 1000),
    periodLabel: options.periodLabel,
    periodStart: options.periodStart,
    periodEnd: options.periodEnd,
    weightUnit: options.unit === "KG" ? "kg" : "lb",
    model: options.model,
    promptVersion: options.promptVersion,
    review,
    liftTargets: liftTargets(review, options.exercises, options.liftMeta),
    kind: options.kind ?? "review",
    weekStart: options.weekStart ?? null,
  };
}

/** Match review lift names back to exercise ids. Unmatched lifts stay in the review only. */
export function liftTargets(
  review: CoachReviewJson,
  exercises: WeightExercise[],
  liftMeta?: LiftGuardrailMeta[],
): CoachLiftTarget[] {
  const exerciseLookup = buildNameLookup(exercises, (exercise) => exerciseLabel(exercise.id, exercises));
  const metaLookup = liftMeta ? buildNameLookup(liftMeta, (m) => m.name) : null;
  const metaById = liftMeta ? new Map(liftMeta.map((m) => [m.exerciseId, m])) : null;
  const out: CoachLiftTarget[] = [];
  for (const lift of review.lifts) {
    const matchedMeta = metaLookup ? matchByName(lift.name, metaLookup) : undefined;
    const matchedExercise = matchByName(lift.name, exerciseLookup);
    const exerciseId = matchedMeta?.exerciseId ?? matchedExercise?.id;
    if (!exerciseId) continue;
    const meta = matchedMeta ?? metaById?.get(exerciseId);
    out.push({
      exerciseId,
      name: lift.name,
      trend: lift.trend,
      next: lift.next,
      why: lift.why,
      ...(lift.target ? { target: lift.target } : {}),
      ...(lift.guardrailNote ? { guardrailNote: lift.guardrailNote } : {}),
      ...(meta ? { basedOnSessionDate: meta.lastSessionDate, hasNewData: meta.hasNewData } : {}),
    });
  }
  return out;
}

export function readSendToPhone(): boolean {
  try {
    return window.localStorage.getItem(SEND_TO_PHONE_KEY) !== "0";
  } catch {
    return true;
  }
}

export function writeSendToPhone(value: boolean): void {
  try {
    window.localStorage.setItem(SEND_TO_PHONE_KEY, value ? "1" : "0");
  } catch {
    // The toggle resets to on next visit; nothing else depends on it.
  }
}

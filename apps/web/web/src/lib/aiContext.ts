import type { ProgressionGuardrailContext } from "./aiProgressionGuardrails";
import type { AiContextLevel, AppDataRecord } from "./api";
import { cardioActivityLabel, stretchLabel } from "./catalog";
import { stripOpaqueIds } from "./coachReview";
import { COACH_REVIEW_D_TAG, type CoachReviewSyncPayload } from "./coachReviewSync";
import {
  displayEquipmentTitle,
  equipmentSummaryLine,
  kgToLb,
  lbToKg,
  type BodyWeightUnit,
  type FitnessEquipmentPayload,
} from "./fitnessEquipment";
import {
  buildBodyWeightTrend,
  buildLiftFactsWithMeta,
  buildWeeklySetsByMuscle,
  buildWeeklyTraining,
  type LiftGuardrailMeta,
} from "./coachFacts";
import { ISO_WEEK_DAYS, type FitnessProgram } from "./programTraining";
import {
  buildTrainingContextJson,
  STYLE_PRESET_AI_HINTS,
  type TrainingContextBundleInput,
} from "./trainingContextBundle";
import {
  addDays,
  formatIsoDate,
  parseIsoDate,
  summarizeCardioSession,
  summarizeWeightSession,
  type CardioDayLog,
  type WeightDayLog,
} from "./trainingHistory";
import {
  avoidPatternLabel,
  CARDIO_BIAS_OPTIONS,
  EXPERIENCE_LEVEL_OPTIONS,
  HEART_RATE_ZONE_METHOD_OPTIONS,
  isTrainingProfileBlank,
  PRIMARY_GOAL_OPTIONS,
  PROGRESSION_STYLE_OPTIONS,
  stylePresetLabel,
  TRAINING_STYLE_PRESETS,
  type TrainingProfilePayload,
} from "./trainingProfile";
import { buildWellnessSummary, wellnessForCoach } from "./wellness";
import { exerciseLabel } from "./weightTraining";
import { segmentItems, type Workout, type WorkoutItem } from "./workoutTraining";

/**
 * How much detail the review gets. Totals (weeklyTraining, weeklySetsByMuscle, lift trend and best
 * e1RM) always use every session in the period; these limits only cap the per-session rows.
 */
const LIFT_LIMITS = {
  STANDARD: { lifts: 10, sessions: 6, recentSessions: 30 },
  FULL: { lifts: 25, sessions: 12, recentSessions: 80 },
} as const;

export type AnalysisContext = {
  context: Record<string, unknown>;
  json: string;
  hash: string;
  byteLength: number;
  /** Deterministic guardrail metadata kept client-side (never included in JSON sent to the model). */
  liftGuardrails: LiftGuardrailMeta[];
};

const MAX_PREVIOUS_REVIEW_AGE_DAYS = 60;

/** Compact active weekly schedule using names only (zero opaque IDs). */
export function activeProgramForReview(
  program: FitnessProgram | null | undefined,
  workouts: Workout[],
): Record<string, unknown> | null {
  if (!program) return null;
  const workoutNameById = new Map(workouts.map((w) => [w.id, stripOpaqueIds(w.name)]));
  const days = ISO_WEEK_DAYS.map((meta) => {
    const day = program.weeklySchedule.find((d) => d.dayOfWeek === meta.value);
    const names = (day?.blocks ?? [])
      .filter((b) => b.kind === "workout")
      .map((b) => {
        const resolved = b.workoutId ? workoutNameById.get(b.workoutId) : undefined;
        return (resolved ?? stripOpaqueIds(b.title ?? "")).trim();
      })
      .filter((n) => n.length > 0);
    return { day: meta.label, workouts: names };
  });
  if (days.every((d) => d.workouts.length === 0)) return null;
  return { name: stripOpaqueIds(program.name), days };
}

function extractStoredCoachReviewPayload(
  records: AppDataRecord[] | undefined,
): CoachReviewSyncPayload | null {
  const rec = (records ?? []).find((r) => r.d_tag === COACH_REVIEW_D_TAG);
  if (!rec?.plaintext) return null;
  try {
    const parsed = JSON.parse(rec.plaintext) as CoachReviewSyncPayload;
    if (!parsed?.review?.headline) return null;
    return parsed;
  } catch {
    return null;
  }
}

function previousReviewForAnalysis(
  payload: CoachReviewSyncPayload | null | undefined,
  today: string,
  unit: BodyWeightUnit,
): Record<string, unknown> | null {
  if (!payload?.review?.headline) return null;
  let prevDate: string | null = null;
  if (typeof payload.periodEnd === "string" && /^\d{4}-\d{2}-\d{2}$/.test(payload.periodEnd)) {
    prevDate = payload.periodEnd;
  } else if (payload.generatedAtEpochSeconds > 0) {
    prevDate = formatIsoDate(new Date(payload.generatedAtEpochSeconds * 1000));
  }
  if (!prevDate || prevDate >= today) return null;
  const ageDays = Math.round(
    (parseIsoDate(today).getTime() - parseIsoDate(prevDate).getTime()) / 86_400_000,
  );
  if (ageDays > MAX_PREVIOUS_REVIEW_AGE_DAYS) return null;

  const prevUnit: BodyWeightUnit = payload.weightUnit === "kg" ? "KG" : "LB";
  const sameUnit = prevUnit === unit;
  const oppositeUnitPattern = unit === "LB" ? /\bkg\b/i : /\blbs?\b/i;
  const targetSuffix = unitSuffix(unit);
  const keepText = (text: string): string | null => {
    const cleaned = stripOpaqueIds(text).trim();
    if (!cleaned) return null;
    if (!sameUnit && oppositeUnitPattern.test(cleaned)) return null;
    return cleaned;
  };

  const headline = keepText(payload.review.headline);
  const lifts = payload.review.lifts.slice(0, 8).map((lift) => {
    let next: string | null = null;
    if (sameUnit && !oppositeUnitPattern.test(lift.next)) {
      next = stripOpaqueIds(lift.next).trim() || null;
    } else if (lift.target) {
      const converted =
        lift.target.weight != null && lift.target.weight > 0
          ? loadInUnit(prevUnit === "KG" ? lift.target.weight : lbToKg(lift.target.weight), unit)
          : null;
      const loadPart = converted != null ? `${converted} ${targetSuffix}` : "Bodyweight";
      const sets = lift.target.sets;
      const reps = lift.target.reps;
      const repRange =
        lift.target.repRangeMin != null && lift.target.repRangeMax != null
          ? lift.target.repRangeMin === lift.target.repRangeMax
            ? `${lift.target.repRangeMin}`
            : `${lift.target.repRangeMin}–${lift.target.repRangeMax}`
          : reps != null
            ? `${reps}`
            : lift.target.durationSeconds != null
              ? `${lift.target.durationSeconds}s`
              : null;
      const volumePart =
        sets != null && repRange != null ? `${sets}×${repRange}` : repRange ?? null;
      next = volumePart ? `${loadPart} × ${volumePart}` : converted != null ? loadPart : null;
    }
    const workoutName = lift.target?.workoutName ? stripOpaqueIds(lift.target.workoutName).trim() : "";
    return {
      name: stripOpaqueIds(lift.name).trim(),
      trend: lift.trend,
      ...(next ? { next } : {}),
      ...(lift.target?.action ? { action: lift.target.action } : {}),
      ...(workoutName ? { workoutName } : {}),
    };
  });

  const nextWeek = payload.review.nextWeek
    .slice(0, 3)
    .map((item) => keepText(item.action))
    .filter((s): s is string => s != null);

  return {
    date: prevDate,
    periodLabel: stripOpaqueIds(payload.periodLabel || "Previous review"),
    ...(headline ? { headline } : {}),
    lifts,
    ...(nextWeek.length > 0 ? { nextWeek } : {}),
  };
}

/**
 * Review context uses names only. Ids stay in the library for later workout edits.
 * Loads are converted to the athlete's unit (pounds by default) and rounded, so the model
 * never sees stored kilograms.
 */
export function buildAnalysisContext(
  input: TrainingContextBundleInput,
  options: {
    contextLevel: AiContextLevel;
    periodWeeks: number | null;
    todayIso?: string;
    newDataSince?: string | null;
    previousReview?: CoachReviewSyncPayload | null;
  },
): AnalysisContext {
  const base = JSON.parse(buildTrainingContextJson(input)) as Record<string, unknown>;
  const level = options.contextLevel;
  const unit: BodyWeightUnit = input.equipmentUnit ?? "LB";
  const today = options.todayIso ?? todayFromSnapshot(input);
  let liftGuardrails: LiftGuardrailMeta[] = [];
  const context: Record<string, unknown> = {
    ervTrainingContextVersion: base.ervTrainingContextVersion,
    contextLevel: level,
    units: { weight: unitSuffix(unit), distance: unit === "KG" ? "km" : "mi" },
    today,
    periodWeeks: options.periodWeeks,
    periodStart: periodStart(today, options.periodWeeks, input),
    periodEnd: today,
    profile: profileForReview(input.profile),
    savedWorkouts: input.workouts.map((workout) => ({
      name: workout.name,
      exercises: workoutExerciseNames(workout, input),
    })),
    savedWeightRoutines: input.weightRoutines.map((routine) => ({
      name: routine.name,
      exercises: routine.exerciseIds
        .map((id) => namedExercise(id, null, input.exercises))
        .filter((name) => name.length > 0),
    })),
  };

  if (level === "MINIMAL") {
    context.snapshot = snapshotAggregates(base.snapshot);
  } else {
    const weightLogs = input.weightLogs ?? [];
    const cardioLogs = input.cardioLogs ?? [];
    const start = context.periodStart as string | null;
    const inPeriod = (log: { date: string }) => log.date <= today && (!start || log.date >= start);
    const limits = LIFT_LIMITS[level];
    context.snapshot = snapshotForReview(base.snapshot);
    const liftResult = buildLiftFactsWithMeta({
      weightLogs,
      exercises: input.exercises,
      workouts: input.workouts,
      unit,
      today,
      periodStart: start,
      newDataSince: options.newDataSince ?? null,
      progressionStyle: input.profile.progressionStyle ?? null,
      liftLimit: limits.lifts,
      sessionsPerLift: limits.sessions,
    });
    context.liftTrends = liftResult.facts;
    liftGuardrails = liftResult.meta;
    context.weeklyTraining = buildWeeklyTraining({
      weightLogs,
      cardioLogs,
      today,
      periodStart: start,
      plannedDaysPerWeek: input.profile.typicalTrainingDaysPerWeek ?? null,
    });
    context.weeklySetsByMuscle = buildWeeklySetsByMuscle({
      weightLogs,
      exercises: input.exercises,
      today,
      periodStart: start,
    });
    const bodyWeight = buildBodyWeightTrend({
      entries: input.bodyWeights ?? [],
      today,
      periodStart: start,
      unit,
    });
    if (bodyWeight) context.bodyWeight = bodyWeight;
    const wellness = wellnessForCoach(
      buildWellnessSummary(input.wellnessRecords ?? [], { today, periodStart: start, weightUnit: unit }),
    );
    if (wellness) context.wellness = wellness;
    const activeProgram = activeProgramForReview(input.activeProgram, input.workouts);
    if (activeProgram) context.activeProgram = activeProgram;
    const prevPayload =
      options.previousReview !== undefined
        ? options.previousReview
        : extractStoredCoachReviewPayload(input.wellnessRecords);
    const previousReview = previousReviewForAnalysis(prevPayload, today, unit);
    if (previousReview) context.previousReview = previousReview;
    context.equipment = equipmentForReview(input.equipment, unit);
    context.progressionGuardrails = guardrailsForReview(
      base.progressionGuardrails as ProgressionGuardrailContext | undefined,
    );
    context.recentSessionSummaries = recentSessionSummaries(
      weightLogs.filter(inPeriod),
      cardioLogs.filter(inPeriod),
      input.workouts,
      limits.recentSessions,
    );
  }

  const json = JSON.stringify(context);
  return {
    context,
    json,
    hash: hashTrainingContext(context),
    byteLength: new TextEncoder().encode(json).length,
    liftGuardrails,
  };
}

/** Weight in the athlete's unit, rounded to the nearest 0.5. */
export function loadInUnit(kg: number, unit: BodyWeightUnit): number {
  const value = unit === "KG" ? kg : kgToLb(kg);
  const rounded = Math.round(value * 2) / 2;
  return Object.is(rounded, -0) ? 0 : rounded;
}

function unitSuffix(unit: BodyWeightUnit): "lb" | "kg" {
  return unit === "KG" ? "kg" : "lb";
}

function todayFromSnapshot(input: TrainingContextBundleInput): string {
  const seconds = input.snapshot.computedAtEpochSeconds;
  return formatIsoDate(new Date(seconds > 0 ? seconds * 1000 : Date.now()));
}

function periodStart(
  today: string,
  periodWeeks: number | null,
  input: TrainingContextBundleInput,
): string | null {
  if (periodWeeks != null && periodWeeks > 0) return addDays(today, -(periodWeeks * 7) + 1);
  const dates = [
    ...(input.weightLogs ?? []).map((log) => log.date),
    ...(input.cardioLogs ?? []).map((log) => log.date),
  ].sort();
  return dates[0] ?? null;
}

function optionLabel<T extends string>(
  value: T | null | undefined,
  options: { value: T; label: string }[],
): string | null {
  if (!value) return null;
  return options.find((option) => option.value === value)?.label ?? value;
}

/** Readable profile: labels instead of enum codes, plus the coaching hints for each style preset. */
export function profileForReview(
  profile: TrainingProfilePayload,
): Record<string, unknown> | null {
  if (isTrainingProfileBlank(profile)) return null;
  const out: Record<string, unknown> = {};
  const put = (key: string, value: unknown) => {
    if (value == null) return;
    if (typeof value === "string" && value.trim() === "") return;
    if (Array.isArray(value) && value.length === 0) return;
    out[key] = value;
  };
  put("primaryGoal", optionLabel(profile.primaryGoal, PRIMARY_GOAL_OPTIONS));
  put("experience", optionLabel(profile.experienceLevel, EXPERIENCE_LEVEL_OPTIONS));
  put("typicalSessionMinutes", profile.typicalSessionMinutes || null);
  put("trainingDaysPerWeek", profile.typicalTrainingDaysPerWeek || null);
  put("progressionStyle", optionLabel(profile.progressionStyle, PROGRESSION_STYLE_OPTIONS));
  put("cardioBias", optionLabel(profile.cardioBias, CARDIO_BIAS_OPTIONS));
  put("ageYears", profile.ageYears || null);
  put(
    "trainingStyles",
    profile.stylePresetIds.map((id) => ({
      name: stylePresetLabel(id),
      coachingHints:
        STYLE_PRESET_AI_HINTS[id] ??
        [TRAINING_STYLE_PRESETS.find((preset) => preset.id === id)?.description].filter(
          (hint): hint is string => Boolean(hint),
        ),
    })),
  );
  put("styleNotes", profile.styleNotes?.trim());
  put("movementsToAvoid", profile.avoidMovementPatterns.map((id) => avoidPatternLabel(id)));
  put("limitationNotes", profile.customAvoidNotes?.trim());
  put("maxHeartRateBpm", profile.heartRateMaxBpm || null);
  put("restingHeartRateBpm", profile.heartRateRestingBpm || null);
  put(
    "heartRateZoneMethod",
    optionLabel(profile.heartRateZoneMethod, HEART_RATE_ZONE_METHOD_OPTIONS),
  );
  return Object.keys(out).length > 0 ? out : null;
}

/** Equipment as readable lines in the athlete's unit, the same text the Equipment page shows. */
export function equipmentForReview(
  equipment: FitnessEquipmentPayload,
  unit: BodyWeightUnit,
): Record<string, unknown> {
  const items = equipment.equipment
    .slice()
    .sort((a, b) => displayEquipmentTitle(a, unit).localeCompare(displayEquipmentTitle(b, unit)))
    .map((item) => {
      const title = displayEquipmentTitle(item, unit);
      const detail = equipmentSummaryLine(item, unit);
      return detail ? `${title}: ${detail}` : title;
    });
  const out: Record<string, unknown> = { gymMembership: equipment.gymMembership, items };
  if (equipment.enabledWeightExercisePackIds.length > 0) {
    out.specialtyPacks = [...equipment.enabledWeightExercisePackIds].sort();
  }
  return out;
}

/** Heart-rate rules only matter when there is heart-rate data. */
function guardrailsForReview(
  guardrails: ProgressionGuardrailContext | undefined,
): Record<string, unknown> | null {
  if (!guardrails) return null;
  if (guardrails.heartRate.status === "missing") {
    return {
      progressionPolicy: guardrails.policyLabel,
      heartRate: "No heart-rate data in this period.",
    };
  }
  const hr = guardrails.heartRate;
  return {
    progressionPolicy: guardrails.policyLabel,
    heartRate: {
      status: hr.status,
      confidence: hr.confidence,
      sessionsWithHr: hr.sessionsWithHr,
      sessionsWithZoneLoad: hr.sessionsWithZoneLoad,
      currentWeekZ4Z5Minutes: Math.round(hr.currentWeekHighIntensitySeconds / 60),
      baselineWeeklyZ4Z5Minutes: Math.round(hr.baselineWeeklyHighIntensitySeconds / 60),
      highIntensityRatioVsBaseline:
        hr.highIntensityDeltaRatio != null ? Math.round(hr.highIntensityDeltaRatio * 10) / 10 : null,
      notes: hr.notes,
    },
    rules: guardrails.rules,
  };
}

export function hashTrainingContext(context: Record<string, unknown>): string {
  const stable = { ...context };
  delete stable.exportedAtEpochSeconds;
  return fnvPair(stableStringify(stable));
}

function workoutExerciseNames(
  workout: Workout,
  input: TrainingContextBundleInput,
): string[] {
  const names: string[] = [];
  for (const segment of workout.segments) {
    for (const item of segmentItems(segment)) {
      const name = itemName(item, input);
      if (name) names.push(name);
    }
  }
  return names;
}

function itemName(item: WorkoutItem, input: TrainingContextBundleInput): string {
  switch (item.type) {
    case "weight":
      return namedExercise(item.exerciseId, item.title, input.exercises);
    case "mobility":
      return namedCatalogEntry(item.mobility.catalogId, item.title, (id) =>
        stretchLabel(id, input.stretchCatalog),
      );
    case "cardio":
      return namedCatalogEntry(item.cardio.activity, item.title, (id) =>
        cardioActivityLabel(id, input.cardioCatalog),
      );
    case "note":
    case "rest":
      return "";
  }
}

function namedExercise(
  id: string,
  title: string | null | undefined,
  exercises: TrainingContextBundleInput["exercises"],
): string {
  return namedCatalogEntry(id, title, (exerciseId) => exerciseLabel(exerciseId, exercises));
}

function namedCatalogEntry(
  id: string,
  title: string | null | undefined,
  labelFor: (id: string) => string,
): string {
  const titled = title?.trim();
  if (titled && !isOpaqueId(titled)) return titled;
  const label = labelFor(id);
  if (!label || label === id && isOpaqueId(id)) return "";
  if (isOpaqueId(label)) return "";
  return label;
}

function isOpaqueId(value: string): boolean {
  return /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(value.trim());
}

/** Period totals only. Per-lift detail lives in liftTrends and weekly sets in weeklySetsByMuscle. */
export function snapshotForReview(snapshot: unknown): unknown {
  if (!snapshot || typeof snapshot !== "object") return snapshot;
  const source = { ...(snapshot as Record<string, unknown>) };
  delete source.snapshotVersion;
  delete source.computedAtEpochSeconds;
  delete source.workingWeights;
  delete source.muscleGroupVolume;
  return source;
}

function snapshotAggregates(snapshot: unknown): Record<string, unknown> | null {
  if (!snapshot || typeof snapshot !== "object") return null;
  const source = snapshot as Record<string, unknown>;
  return {
    strengthSessions: source.strengthSessions ?? 0,
    cardioSessions: source.cardioSessions ?? 0,
    lastStrengthDate: source.lastStrengthDate ?? null,
    lastCardioDate: source.lastCardioDate ?? null,
    cardioTotalMinutes: source.cardioTotalMinutes ?? 0,
  };
}

function recentSessionSummaries(
  weightLogs: WeightDayLog[],
  cardioLogs: CardioDayLog[],
  workouts: Workout[],
  limit: number,
) {
  const workoutNames = new Map(workouts.map((workout) => [workout.id, workout.name]));
  const rows: {
    date: string;
    kind: "strength" | "cardio";
    summary: string;
    savedWorkout?: string;
    avgRpe?: number;
    minutes?: number;
  }[] = [];
  for (const day of weightLogs) {
    for (const session of day.workouts) {
      const row: (typeof rows)[number] = {
        date: day.date,
        kind: "strength",
        summary: summarizeWeightSession(session),
      };
      const saved = session.workoutLink ? workoutNames.get(session.workoutLink.workoutId) : undefined;
      if (saved) row.savedWorkout = saved;
      const rpes = session.entries
        .flatMap((entry) => entry.sets.map((set) => set.rpe))
        .filter((rpe): rpe is number => typeof rpe === "number" && rpe > 0);
      if (rpes.length > 0) {
        row.avgRpe = Math.round((rpes.reduce((sum, rpe) => sum + rpe, 0) / rpes.length) * 10) / 10;
      }
      if (session.durationSeconds && session.durationSeconds > 0) {
        row.minutes = Math.round(session.durationSeconds / 60);
      }
      rows.push(row);
    }
  }
  for (const day of cardioLogs) {
    for (const session of day.sessions) {
      const hr = session.heartRate?.avgBpm;
      const summary = hr ? `${summarizeCardioSession(session)} · avg ${hr} bpm` : summarizeCardioSession(session);
      const row: (typeof rows)[number] = { date: day.date, kind: "cardio", summary };
      const saved = session.workoutLink ? workoutNames.get(session.workoutLink.workoutId) : undefined;
      if (saved) row.savedWorkout = saved;
      rows.push(row);
    }
  }
  return rows
    .sort((a, b) => b.date.localeCompare(a.date))
    .slice(0, limit);
}

/** Set-by-set text such as "185×8, 185×7, 185×6" in the athlete's unit. */
export function setDetail(
  sets: { reps: number; weightKg?: number | null; durationSeconds?: number | null }[],
  unit: BodyWeightUnit,
): string {
  if (sets.length === 0) return "no sets";
  const parts = sets.map((set) => {
    if (set.reps <= 0 && (set.durationSeconds ?? 0) > 0) return `${set.durationSeconds}s hold`;
    const kg = set.weightKg ?? 0;
    if (kg > 0) return `${loadInUnit(kg, unit)}×${set.reps}`;
    return `${set.reps} reps`;
  });
  const loaded = sets.some((set) => (set.weightKg ?? 0) > 0);
  return loaded ? `${parts.join(", ")} ${unitSuffix(unit)}` : parts.join(", ");
}

function stableStringify(value: unknown): string {
  if (Array.isArray(value)) return `[${value.map(stableStringify).join(",")}]`;
  if (value && typeof value === "object") {
    const entries = Object.entries(value as Record<string, unknown>).sort(([a], [b]) =>
      a.localeCompare(b),
    );
    return `{${entries.map(([key, child]) => `${JSON.stringify(key)}:${stableStringify(child)}`).join(",")}}`;
  }
  return JSON.stringify(value) ?? "null";
}

function fnvPair(text: string): string {
  return `${fnv1a(text, 0x811c9dc5)}-${fnv1a(text, 0x01000193)}`;
}

function fnv1a(text: string, seed: number): string {
  let hash = seed >>> 0;
  for (let index = 0; index < text.length; index += 1) {
    hash ^= text.charCodeAt(index);
    hash = Math.imul(hash, 0x01000193);
  }
  return (hash >>> 0).toString(16).padStart(8, "0");
}

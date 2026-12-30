import { completeAi } from "./aiClient";
import { activeProgramForReview, equipmentForReview, profileForReview } from "./aiContext";
import { isCustomWeightCatalogExercise } from "./catalog";
import { evaluateBuilderCoachChecks, type LatestCoachReview } from "./coachBuilderSignals";
import { buildLiftFacts, buildWeeklySetsByMuscle, buildWeeklyTraining } from "./coachFacts";
import { stripThinking } from "./coachReview";
import type { BodyWeightUnit } from "./fitnessEquipment";
import { ISO_WEEK_DAYS, type FitnessProgram } from "./programTraining";
import type { TrainingContextBundleInput } from "./trainingContextBundle";
import { addDays, formatIsoDate } from "./trainingHistory";
import type { TrainingProfilePayload } from "./trainingProfile";
import { isExerciseAvailableForEquipment } from "./weightExerciseAvailability";
import {
  parseWorkoutImportEnvelope,
  workoutImportHasErrors,
  type WorkoutImportCatalogs,
} from "./workoutImport";
import { roundWeightKg } from "./workoutPrescriptionHints";
import { buildWorkoutPreview } from "./workoutPreview";
import { validateWorkoutProposal } from "./workoutProposalCheck";
import { segmentItems, type Workout } from "./workoutTraining";

const AI_META_PREFIX = "erv-ai-draft-meta:";

export type AiDraftMeta = {
  modelId: string;
  promptVersion: string;
  generatedAtIso: string;
  sourceLabel: string;
  rationale?: string[];
  changes?: string[];
};

export function readAiDraftMeta(workoutId: string): AiDraftMeta | null {
  try {
    const raw = window.localStorage.getItem(`${AI_META_PREFIX}${workoutId}`);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as Partial<AiDraftMeta>;
    if (!parsed.modelId || !parsed.sourceLabel) return null;
    return {
      modelId: parsed.modelId,
      promptVersion: parsed.promptVersion ?? "",
      generatedAtIso: parsed.generatedAtIso ?? "",
      sourceLabel: parsed.sourceLabel,
      rationale: Array.isArray(parsed.rationale) ? parsed.rationale : [],
      changes: Array.isArray(parsed.changes) ? parsed.changes : [],
    };
  } catch {
    return null;
  }
}

export function writeAiDraftMeta(workoutId: string, meta: AiDraftMeta): void {
  try {
    window.localStorage.setItem(`${AI_META_PREFIX}${workoutId}`, JSON.stringify(meta));
  } catch {
    // Non-critical web-only sidecar.
  }
}

export function clearAiDraftMeta(workoutId: string): void {
  try {
    window.localStorage.removeItem(`${AI_META_PREFIX}${workoutId}`);
  } catch {
    // Ignore storage failures.
  }
}

export type AuthoringContextBundle = {
  context: Record<string, unknown>;
  json: string;
  byteLength: number;
};

function extractJsonObjectText(raw: string): string {
  const unfenced = stripThinking(raw).replace(/```(?:json)?/gi, "").trim();
  const start = unfenced.indexOf("{");
  const end = unfenced.lastIndexOf("}");
  if (start >= 0 && end > start) {
    return unfenced.slice(start, end + 1);
  }
  return unfenced;
}

function collectUsedExerciseIds(input: TrainingContextBundleInput): Set<string> {
  const used = new Set<string>();
  for (const workout of input.workouts) {
    for (const seg of workout.segments) {
      for (const item of segmentItems(seg)) {
        if (item.type === "weight") {
          used.add(item.exerciseId);
          for (const alt of item.alternativeExerciseIds ?? []) used.add(alt);
        }
      }
    }
  }
  for (const day of input.weightLogs ?? []) {
    for (const session of day.workouts) {
      for (const entry of session.entries) {
        used.add(entry.exerciseId);
      }
    }
  }
  return used;
}

function collectSubjectIds(workout: Workout | null | undefined): {
  exerciseIds: Set<string>;
  stretchIds: Set<string>;
  cardioIds: Set<string>;
} {
  const exerciseIds = new Set<string>();
  const stretchIds = new Set<string>();
  const cardioIds = new Set<string>();
  if (!workout) return { exerciseIds, stretchIds, cardioIds };
  for (const seg of workout.segments) {
    for (const item of segmentItems(seg)) {
      if (item.type === "weight") {
        exerciseIds.add(item.exerciseId);
        for (const alt of item.alternativeExerciseIds ?? []) exerciseIds.add(alt);
      } else if (item.type === "mobility") {
        stretchIds.add(item.mobility.catalogId);
      } else if (item.type === "cardio") {
        cardioIds.add(item.cardio.activity);
      }
    }
  }
  return { exerciseIds, stretchIds, cardioIds };
}

function toBundle(context: Record<string, unknown>): AuthoringContextBundle {
  const json = JSON.stringify(context);
  return {
    context,
    json,
    byteLength: new TextEncoder().encode(json).length,
  };
}

export function summarizeCoachReviewForAuthoring(
  review: LatestCoachReview | null | undefined,
  options: { includeExerciseIds: boolean },
): Record<string, unknown> | null {
  if (!review || review.isStale) return null;
  return {
    ...(review.generatedAtEpochSeconds > 0
      ? { date: formatIsoDate(new Date(review.generatedAtEpochSeconds * 1000)) }
      : {}),
    periodLabel: review.periodLabel,
    weightUnit: review.weightUnit,
    ...(review.headline ? { headline: review.headline } : {}),
    ...(review.nextWeek.length > 0
      ? { nextWeek: review.nextWeek.slice(0, 3).map((item) => item.action) }
      : {}),
    ...(review.liftTargets.length > 0
      ? {
          liftTargets: review.liftTargets.slice(0, 10).map((t) => ({
            ...(options.includeExerciseIds ? { exerciseId: t.exerciseId } : {}),
            name: t.name,
            trend: t.trend,
            next: t.next,
            ...(t.target?.action ? { action: t.target.action } : {}),
            ...(t.target?.workoutName ? { workoutName: t.target.workoutName } : {}),
            ...(typeof t.hasNewData === "boolean" ? { hasNewData: t.hasNewData } : {}),
          })),
        }
      : {}),
  };
}

/**
 * Compact workout-authoring context with valid catalog IDs, equipment, profile, and lift facts.
 * Stays well below the server's 64 KiB cap.
 */
export function buildWorkoutAuthoringContext(
  input: TrainingContextBundleInput,
  options: {
    subjectWorkout?: Workout | null;
    todayIso?: string;
    latestCoachReview?: LatestCoachReview | null;
  } = {},
): AuthoringContextBundle {
  const unit: BodyWeightUnit = input.equipmentUnit ?? "LB";
  const today = options.todayIso ?? formatIsoDate(new Date());
  const used = collectSubjectIds(options.subjectWorkout);
  const recentOrSaved = collectUsedExerciseIds(input);

  const exerciseRank = (exId: string): number => {
    if (used.exerciseIds.has(exId)) return 0;
    if (isCustomWeightCatalogExercise(exId)) return 1;
    if (recentOrSaved.has(exId)) return 2;
    return 3;
  };

  const exercises = input.exercises
    .filter((ex) => {
      if (used.exerciseIds.has(ex.id)) return true;
      return isExerciseAvailableForEquipment(ex, input.equipment);
    })
    .slice()
    .sort((a, b) => {
      const rankDiff = exerciseRank(a.id) - exerciseRank(b.id);
      if (rankDiff !== 0) return rankDiff;
      return a.name.localeCompare(b.name);
    })
    .slice(0, 140)
    .map((ex) => ({
      id: ex.id,
      name: ex.name,
      muscle: ex.muscleGroup,
      eq: ex.equipment,
    }));

  const stretches = input.stretchCatalog
    .filter((s, idx) => used.stretchIds.has(s.id) || idx < 45)
    .map((s) => ({
      id: s.id,
      name: s.name,
      cat: s.category,
    }));

  const cardio = input.cardioCatalog.map((c) => ({
    id: c.id,
    name: c.displayName,
  }));

  const lifts = buildLiftFacts({
    weightLogs: input.weightLogs ?? [],
    exercises: input.exercises,
    workouts: input.workouts,
    unit,
    today,
    liftLimit: 12,
    sessionsPerLift: 3,
  });

  const activeProgram = activeProgramForReview(input.activeProgram, input.workouts);
  const latestCoachReview = summarizeCoachReviewForAuthoring(options.latestCoachReview, {
    includeExerciseIds: true,
  });

  const context: Record<string, unknown> = {
    ervTrainingContextVersion: 1,
    contextLevel: "STANDARD",
    units: { weight: unit === "KG" ? "kg" : "lb", storageWeight: "kg" },
    today,
    profile: profileForReview(input.profile),
    equipment: equipmentForReview(input.equipment, unit),
    savedWorkouts: input.workouts.slice(0, 20).map((w) => ({ id: w.id, name: w.name, tags: w.tags ?? [] })),
    ...(activeProgram ? { activeProgram } : {}),
    ...(latestCoachReview ? { latestCoachReview } : {}),
    liftTrends: lifts,
    catalogs: {
      exercises,
      stretches,
      cardio,
    },
  };

  let bundle = toBundle(context);
  if (bundle.byteLength > 55_000) {
    // Trim recent lift sessions first so catalog IDs stay intact.
    const slim: Record<string, unknown> = {
      ...context,
      liftTrends: lifts.slice(0, 6),
    };
    bundle = toBundle(slim);
    if (bundle.byteLength > 55_000 && latestCoachReview && Array.isArray(latestCoachReview.liftTargets)) {
      slim.latestCoachReview = {
        ...latestCoachReview,
        liftTargets: latestCoachReview.liftTargets.slice(0, 4),
      };
      bundle = toBundle(slim);
    }
  }
  return bundle;
}

/** Compact weekly-plan authoring context listing only saved workouts (with ids) and volume/schedule signals. */
export function buildPlanAuthoringContext(
  input: TrainingContextBundleInput,
  activeProgram: FitnessProgram | null,
  options: { todayIso?: string; latestCoachReview?: LatestCoachReview | null } = {},
): AuthoringContextBundle {
  const unit: BodyWeightUnit = input.equipmentUnit ?? "LB";
  const today = options.todayIso ?? formatIsoDate(new Date());
  const periodStart = addDays(today, -27);
  const exById = new Map(input.exercises.map((e) => [e.id, e]));

  const savedWorkouts = input.workouts.map((w) => {
    const preview = buildWorkoutPreview(w.segments, {
      exercises: input.exercises,
      stretchCatalog: input.stretchCatalog,
      cardioCatalog: input.cardioCatalog,
      cardioRoutines: input.cardioRoutines,
    });
    const muscles = new Set<string>();
    for (const seg of w.segments) {
      for (const item of segmentItems(seg)) {
        if (item.type === "weight") {
          const mg = exById.get(item.exerciseId)?.muscleGroup;
          if (mg) muscles.add(mg);
        }
      }
    }
    return {
      id: w.id,
      name: w.name,
      tags: w.tags ?? [],
      estimatedMinutes: Math.ceil(preview.estimatedSeconds / 60),
      muscleGroups: [...muscles],
    };
  });

  const latestCoachReview = summarizeCoachReviewForAuthoring(options.latestCoachReview, {
    includeExerciseIds: false,
  });

  const context: Record<string, unknown> = {
    ervTrainingContextVersion: 1,
    contextLevel: "STANDARD",
    units: { weight: unit === "KG" ? "kg" : "lb" },
    today,
    profile: profileForReview(input.profile),
    equipment: equipmentForReview(input.equipment, unit),
    savedWorkouts,
    activeProgram: activeProgram
      ? {
          id: activeProgram.id,
          name: activeProgram.name,
          days: activeProgram.weeklySchedule.map((d) => ({
            dayOfWeek: d.dayOfWeek,
            workoutIds: d.blocks
              .filter((b) => b.kind === "workout" && b.workoutId)
              .map((b) => b.workoutId!),
          })),
        }
      : null,
    ...(latestCoachReview ? { latestCoachReview } : {}),
    weeklyTraining: buildWeeklyTraining({
      weightLogs: input.weightLogs ?? [],
      cardioLogs: input.cardioLogs ?? [],
      today,
      periodStart,
      plannedDaysPerWeek: input.profile.typicalTrainingDaysPerWeek ?? null,
    }),
    weeklySetsByMuscle: buildWeeklySetsByMuscle({
      weightLogs: input.weightLogs ?? [],
      exercises: input.exercises,
      today,
      periodStart,
    }),
  };

  return toBundle(context);
}

export type MapleWorkoutResult = {
  workout: Workout;
  rationale: string[];
  changes: string[];
  warnings: string[];
  model: string;
  promptVersion: string;
  generatedAtIso: string;
};

function readStringArray(raw: unknown): string[] {
  if (!Array.isArray(raw)) return [];
  return raw.filter((x): x is string => typeof x === "string" && x.trim().length > 0).map((s) => s.trim());
}

function roundWorkoutWeights(workout: Workout, unit: BodyWeightUnit): Workout {
  return {
    ...workout,
    segments: workout.segments.map((seg) => ({
      ...seg,
      items: segmentItems(seg).map((item) => {
        if (item.type !== "weight" || !item.prescription) return item;
        const p = { ...item.prescription };
        if (p.targetWeightKg != null && p.targetWeightKg > 0) {
          p.targetWeightKg = roundWeightKg(p.targetWeightKg, unit);
        }
        if (Array.isArray(p.sets)) {
          p.sets = p.sets.map((s) => {
            const nextSet = { ...s };
            if (nextSet.targetWeightKg != null && nextSet.targetWeightKg > 0) {
              nextSet.targetWeightKg = roundWeightKg(nextSet.targetWeightKg, unit);
            }
            if (nextSet.weightKg != null && nextSet.weightKg > 0) {
              nextSet.weightKg = roundWeightKg(nextSet.weightKg, unit);
            }
            return nextSet;
          });
        }
        return { ...item, prescription: p };
      }),
    })),
  };
}

export function parseMapleWorkoutResponse(
  rawText: string,
  catalogs: WorkoutImportCatalogs,
  options: {
    expectedWorkoutId?: string;
    equipment: TrainingContextBundleInput["equipment"];
    subjectWorkout?: Workout | null;
    profile?: TrainingProfilePayload;
    weightLoadUnit?: BodyWeightUnit;
  },
): { ok: true; workout: Workout; rationale: string[]; changes: string[]; warnings: string[] } | { ok: false; errors: string[] } {
  const cleaned = extractJsonObjectText(rawText);
  let rawObj: Record<string, unknown> | null = null;
  try {
    const parsed = JSON.parse(cleaned);
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
      rawObj = parsed as Record<string, unknown>;
    }
  } catch {
    return { ok: false, errors: ["Model response was not valid JSON."] };
  }
  if (!rawObj) {
    return { ok: false, errors: ["Model response must be a JSON object."] };
  }

  const envelope = parseWorkoutImportEnvelope(cleaned, catalogs);
  if (workoutImportHasErrors(envelope.issues) || envelope.workouts.length === 0) {
    const msgs = envelope.issues
      .filter((i) => i.severity === "error")
      .map((i) => (i.path ? `${i.path}: ${i.message}` : i.message));
    return { ok: false, errors: msgs.length ? msgs : ["Response did not contain a valid workout."] };
  }

  const workout = envelope.workouts[0]!;
  if (options.expectedWorkoutId && workout.id !== options.expectedWorkoutId) {
    return {
      ok: false,
      errors: [`workouts[0].id must equal "${options.expectedWorkoutId}" (got "${workout.id}").`],
    };
  }

  const checkCtx = {
    ...catalogs,
    equipment: options.equipment.equipment,
    gymMembership: options.equipment.gymMembership,
    enabledWeightExercisePackIds: options.equipment.enabledWeightExercisePackIds,
  };
  const check = options.profile
    ? evaluateBuilderCoachChecks(workout, { ...checkCtx, profile: options.profile })
    : validateWorkoutProposal(workout as unknown as Record<string, unknown>, checkCtx);
  const hardErrors = check.errors.map((e) => (e.path ? `${e.path}: ${e.message}` : e.message));

  const subjectIds = collectSubjectIds(options.subjectWorkout);
  const exById = new Map(catalogs.exercises.map((e) => [e.id, e]));
  workout.segments.forEach((seg, si) => {
    segmentItems(seg).forEach((item, ii) => {
      if (item.type !== "weight") return;
      const ip = `segments[${si}].items[${ii}]`;
      if (!subjectIds.exerciseIds.has(item.exerciseId)) {
        const ex = exById.get(item.exerciseId);
        if (ex && !isExerciseAvailableForEquipment(ex, options.equipment)) {
          hardErrors.push(
            `${ip}.exerciseId: ${ex.name} requires ${ex.equipment} equipment or an enabled specialty pack not available in your setup. Choose an exercise from context.catalogs.`,
          );
        }
      }
      (item.alternativeExerciseIds ?? []).forEach((altId, ai) => {
        if (subjectIds.exerciseIds.has(altId)) return;
        const alt = exById.get(altId);
        if (alt && !isExerciseAvailableForEquipment(alt, options.equipment)) {
          hardErrors.push(
            `${ip}.alternativeExerciseIds[${ai}]: ${alt.name} requires ${alt.equipment} equipment or an enabled specialty pack not available in your setup. Choose an exercise from context.catalogs.`,
          );
        }
      });
    });
  });

  const remainingWarnings: string[] = [];
  for (const w of check.warnings) {
    if (w.message.includes("avoided movement pattern")) {
      const m = /^segments\[(\d+)\]\.items\[(\d+)\]\.exerciseId$/.exec(w.path);
      const si = m ? Number(m[1]) : -1;
      const ii = m ? Number(m[2]) : -1;
      const seg = si >= 0 ? workout.segments[si] : undefined;
      const item = seg && ii >= 0 ? segmentItems(seg)[ii] : undefined;
      if (item?.type === "weight" && !subjectIds.exerciseIds.has(item.exerciseId)) {
        hardErrors.push(w.path ? `${w.path}: ${w.message}` : w.message);
        continue;
      }
    }
    remainingWarnings.push(w.message);
  }

  if (hardErrors.length > 0) {
    return {
      ok: false,
      errors: [...new Set(hardErrors)],
    };
  }

  const roundedWorkout = roundWorkoutWeights(workout, options.weightLoadUnit ?? "LB");
  const rationale = readStringArray(rawObj.rationale);
  const changes = readStringArray(rawObj.changes);
  const warnings = [
    ...envelope.issues.filter((i) => i.severity === "warning").map((i) => i.message),
    ...remainingWarnings,
  ];
  return { ok: true, workout: roundedWorkout, rationale, changes, warnings };
}

export async function runMapleWorkoutSuggestion(options: {
  task: "workout_suggest_changes" | "workout_generate";
  context: Record<string, unknown>;
  subjectWorkout?: Workout | null;
  userPrompt: string;
  modelId?: string;
  catalogs: WorkoutImportCatalogs;
  equipment: TrainingContextBundleInput["equipment"];
  profile?: TrainingProfilePayload;
  weightLoadUnit?: BodyWeightUnit;
  onStatus?: (message: string) => void;
}): Promise<MapleWorkoutResult> {
  const subject = options.subjectWorkout ? { workout: options.subjectWorkout } : undefined;
  let prompt = options.userPrompt.trim();
  let lastErrors: string[] = [];

  for (let attempt = 0; attempt < 2; attempt += 1) {
    options.onStatus?.(attempt === 0 ? "Asking Maple…" : "Fixing validation issues and retrying once…");
    const completion = await completeAi({
      task: options.task,
      model_id: options.modelId || undefined,
      context: options.context,
      subject,
      user_prompt: prompt,
      response_format: "json",
    });
    const parsed = parseMapleWorkoutResponse(completion.content, options.catalogs, {
      expectedWorkoutId: options.task === "workout_suggest_changes" ? options.subjectWorkout?.id : undefined,
      equipment: options.equipment,
      subjectWorkout: options.subjectWorkout,
      profile: options.profile,
      weightLoadUnit: options.weightLoadUnit,
    });
    if (parsed.ok) {
      return {
        workout:
          options.task === "workout_generate"
            ? { ...parsed.workout, sourceLabel: parsed.workout.sourceLabel ?? "AI · Maple" }
            : parsed.workout,
        rationale: parsed.rationale,
        changes: parsed.changes,
        warnings: parsed.warnings,
        model: completion.model,
        promptVersion: completion.prompt_version,
        generatedAtIso: new Date().toISOString(),
      };
    }
    lastErrors = parsed.errors;
    prompt = `${options.userPrompt.trim()}\n\nYour previous JSON had these validation errors. Fix all of them and reply with the corrected JSON object only:\n- ${parsed.errors.join("\n- ")}`.slice(0, 2000);
  }

  throw new Error(`Could not produce a valid workout: ${lastErrors.join(" · ")}`);
}

export type MaplePlanResult = {
  program: FitnessProgram;
  rationale: string[];
  dayNotes: Record<number, string>;
  warnings: string[];
  model: string;
  promptVersion: string;
  generatedAtIso: string;
};

export function parseMaplePlanResponse(
  rawText: string,
  savedWorkouts: Workout[],
  fallbackProgram?: FitnessProgram | null,
): { ok: true; program: FitnessProgram; rationale: string[]; dayNotes: Record<number, string>; warnings: string[] } | { ok: false; errors: string[] } {
  const cleaned = extractJsonObjectText(rawText);
  let raw: Record<string, unknown> | null = null;
  try {
    const parsed = JSON.parse(cleaned);
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
      raw = parsed as Record<string, unknown>;
    }
  } catch {
    return { ok: false, errors: ["Model response was not valid JSON."] };
  }
  if (!raw || !Array.isArray(raw.days)) {
    return { ok: false, errors: ["Response must include a days array with 7 days (dayOfWeek 1..7)."] };
  }

  const byId = new Map(savedWorkouts.map((w) => [w.id, w]));
  const warnings: string[] = [];
  const dayNotes: Record<number, string> = {};
  const byDay = new Map<number, string[]>();

  for (const d of raw.days) {
    if (!d || typeof d !== "object") continue;
    const obj = d as Record<string, unknown>;
    const dow = typeof obj.dayOfWeek === "number" ? Math.round(obj.dayOfWeek) : 0;
    if (dow < 1 || dow > 7) continue;
    if (typeof obj.note === "string" && obj.note.trim()) dayNotes[dow] = obj.note.trim();
    const rawIds = Array.isArray(obj.workoutIds) ? obj.workoutIds : [];
    const validIds: string[] = [];
    for (const id of rawIds) {
      if (typeof id !== "string") continue;
      if (byId.has(id)) {
        validIds.push(id);
      } else {
        warnings.push(`Dropped unknown workout id "${id}" on day ${dow}.`);
      }
    }
    byDay.set(dow, validIds);
  }

  const totalValid = [...byDay.values()].reduce((sum, list) => sum + list.length, 0);
  if (totalValid === 0) {
    return { ok: false, errors: ["Suggested plan had no valid workoutIds matching your saved workouts."] };
  }

  const now = Math.floor(Date.now() / 1000);
  const program: FitnessProgram = {
    id: fallbackProgram?.id ?? crypto.randomUUID(),
    name: typeof raw.name === "string" && raw.name.trim() ? raw.name.trim() : fallbackProgram?.name ?? "Weekly Plan",
    description:
      typeof raw.description === "string" && raw.description.trim()
        ? raw.description.trim()
        : fallbackProgram?.description ?? null,
    sourceLabel: "AI · Maple",
    weeklySchedule: ISO_WEEK_DAYS.map((day) => ({
      dayOfWeek: day.value,
      blocks: (byDay.get(day.value) ?? []).map((wid, idx) => ({
        id: `ai-d${day.value}-${idx + 1}`,
        kind: "workout" as const,
        workoutId: wid,
        title: byId.get(wid)?.name ?? wid,
        notes: dayNotes[day.value] ?? null,
      })),
    })),
    createdAtEpochSeconds: fallbackProgram?.createdAtEpochSeconds ?? now,
    lastModifiedEpochSeconds: now,
  };

  return {
    ok: true,
    program,
    rationale: readStringArray(raw.rationale),
    dayNotes,
    warnings,
  };
}

export async function runMaplePlanSuggestion(options: {
  context: Record<string, unknown>;
  activeProgram?: FitnessProgram | null;
  savedWorkouts: Workout[];
  userPrompt: string;
  modelId?: string;
  onStatus?: (message: string) => void;
}): Promise<MaplePlanResult> {
  const subject = options.activeProgram ? { program: options.activeProgram } : undefined;
  let prompt = options.userPrompt.trim();
  let lastErrors: string[] = [];

  for (let attempt = 0; attempt < 2; attempt += 1) {
    options.onStatus?.(attempt === 0 ? "Asking Maple for a weekly plan…" : "Fixing plan format and retrying once…");
    const completion = await completeAi({
      task: "plan_suggest",
      model_id: options.modelId || undefined,
      context: options.context,
      subject,
      user_prompt: prompt,
      response_format: "json",
    });
    const parsed = parseMaplePlanResponse(completion.content, options.savedWorkouts, options.activeProgram);
    if (parsed.ok) {
      return {
        program: parsed.program,
        rationale: parsed.rationale,
        dayNotes: parsed.dayNotes,
        warnings: parsed.warnings,
        model: completion.model,
        promptVersion: completion.prompt_version,
        generatedAtIso: new Date().toISOString(),
      };
    }
    lastErrors = parsed.errors;
    prompt = `${options.userPrompt.trim()}\n\nPrevious response had these errors. Fix them using only savedWorkouts[].id values:\n- ${parsed.errors.join("\n- ")}`.slice(0, 2000);
  }

  throw new Error(`Could not produce a valid weekly plan: ${lastErrors.join(" · ")}`);
}

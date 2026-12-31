import {
  applyCoachTargetToPrescription,
  pickCoachTargetForWorkoutItem,
  type ParsedCoachTarget,
} from "./coachBuilderSignals";
import type { LiftGuardrailMeta } from "./coachFacts";
import type { CoachReviewJson } from "./coachReview";
import { liftTargets, normalizeLiftKey, type CoachLiftTarget } from "./coachReviewSync";
import type { BodyWeightUnit } from "./fitnessEquipment";
import { ISO_WEEK_DAYS, type ProgramMasterPayload } from "./programTraining";
import { effectiveWorkingWeightKg, splitPrescriptionSets, warmupSetCount } from "./warmupSets";
import { formatWeightLoadNumber, weightLoadUnitSuffix } from "./weightLoadUnit";
import type { WeightExercise } from "./weightTraining";
import { exerciseLabel } from "./weightTraining";
import { draftDiffersFromPublished, type WorkoutDrafts } from "./workoutDraftStorage";
import {
  exerciseSupportsTargetWeight,
  segmentItems,
  type Workout,
  type WorkoutWeightPrescription,
} from "./workoutTraining";

export type CoachTargetChangeStatus = "ready" | "unchanged" | "blocked_hold" | "dup_mismatch";

export type CoachTargetItemChange = {
  key: string;
  workoutId: string;
  workoutName: string;
  segmentIndex: number;
  segmentTitle: string;
  itemIndex: number;
  exerciseId: string;
  exerciseName: string;
  liftTarget: CoachLiftTarget;
  parsedTarget: ParsedCoachTarget;
  beforePrescription: WorkoutWeightPrescription | undefined;
  afterPrescription: WorkoutWeightPrescription;
  beforeSummary: string;
  afterSummary: string;
  warmupCount: number;
  status: CoachTargetChangeStatus;
  defaultSelected: boolean;
  note?: string;
  scopedByWorkoutName: boolean;
};

export type CoachTargetWorkoutPlan = {
  workout: Workout;
  inActiveProgram: boolean;
  scheduledDays: string[];
  hasUnpublishedDraft: boolean;
  items: CoachTargetItemChange[];
  excludedOtherWorkoutCount: number;
};

export type CoachTargetApplyPlan = {
  activeProgramName: string | null;
  hasActiveProgram: boolean;
  workouts: CoachTargetWorkoutPlan[];
  unmatchedLifts: { name: string; next: string; reason: string }[];
  totalActionableCount: number;
  defaultSelectedCount: number;
};

export type BuildCoachTargetApplyPlanInput = {
  review: CoachReviewJson;
  liftTargets?: CoachLiftTarget[];
  liftMeta?: LiftGuardrailMeta[];
  reviewUnit: "lb" | "kg";
  displayUnit: BodyWeightUnit;
  workouts: Workout[];
  exercises: WeightExercise[];
  programMaster?: ProgramMasterPayload | null;
  drafts?: WorkoutDrafts;
};

function workingSetRepsList(prescription: WorkoutWeightPrescription | undefined): number[] | null {
  const { working } = splitPrescriptionSets(prescription);
  if (working.length <= 1) return null;
  const reps = working.map((s) => s.targetReps ?? s.reps ?? null);
  if (reps.some((r) => r == null || r <= 0)) return null;
  return reps as number[];
}

function hasVaryingWorkingReps(reps: number[] | null): reps is number[] {
  return reps != null && reps.length > 1 && new Set(reps).size > 1;
}

function workingSetCountOf(prescription: WorkoutWeightPrescription | undefined): number | null {
  const { working } = splitPrescriptionSets(prescription);
  if (working.length > 0) return working.length;
  return prescription?.setCount ?? null;
}

export function formatPrescriptionDiffSummary(
  prescription: WorkoutWeightPrescription | undefined,
  displayUnit: BodyWeightUnit,
  supportsWeight = true,
): string {
  if (!prescription) return "Not set";
  const sets = workingSetCountOf(prescription);
  const perSetReps = workingSetRepsList(prescription);
  let repsPart = "";

  if (hasVaryingWorkingReps(perSetReps)) {
    repsPart = perSetReps.join(", ");
  } else if (
    prescription.mode === "time_based" ||
    (prescription.durationSeconds != null &&
      prescription.durationSeconds > 0 &&
      prescription.targetReps == null &&
      prescription.repRangeMin == null)
  ) {
    const dur = prescription.durationSeconds;
    repsPart = dur ? (sets ? `${sets} × ${dur}s` : `${dur}s`) : "";
  } else if (prescription.mode === "max_reps") {
    repsPart = sets ? `${sets} × max reps` : "max reps";
  } else if (
    prescription.repRangeMin != null &&
    prescription.repRangeMax != null &&
    prescription.repRangeMin !== prescription.repRangeMax
  ) {
    repsPart = sets
      ? `${sets} × ${prescription.repRangeMin}–${prescription.repRangeMax}`
      : `${prescription.repRangeMin}–${prescription.repRangeMax}`;
  } else {
    const { working } = splitPrescriptionSets(prescription);
    const reps = prescription.targetReps ?? prescription.repRangeMin ?? working[0]?.targetReps ?? working[0]?.reps ?? null;
    if (reps != null && reps > 0) {
      repsPart = sets ? `${sets} × ${reps}` : `${reps}`;
    } else if (sets != null && sets > 0) {
      repsPart = `${sets} sets`;
    }
  }

  let out = repsPart;
  const weightKg = supportsWeight ? effectiveWorkingWeightKg(prescription) : null;
  if (weightKg != null && weightKg > 0) {
    const weightText = `${formatWeightLoadNumber(weightKg, displayUnit)} ${weightLoadUnitSuffix(displayUnit)}`;
    out = out ? `${out} @ ${weightText}` : weightText;
  }
  if (prescription.targetRir != null) {
    out = out ? `${out} · ${prescription.targetRir} RIR` : `${prescription.targetRir} RIR`;
  }
  return out.trim() || "Not set";
}

function normalizedSetSignature(
  prescription: WorkoutWeightPrescription | undefined,
  displayUnit: BodyWeightUnit,
  supportsWeight: boolean,
): string | null {
  const { working } = splitPrescriptionSets(prescription);
  if (working.length <= 1) return null;
  const sigs = working.map((s) => {
    const reps = s.targetReps ?? s.reps ?? "";
    const wKg = supportsWeight ? (s.targetWeightKg ?? s.weightKg ?? null) : null;
    const w = wKg != null && wKg > 0 ? formatWeightLoadNumber(wKg, displayUnit) : "";
    const rir = s.rir ?? "";
    return `${reps}:${w}:${rir}`;
  });
  return new Set(sigs).size > 1 ? sigs.join("|") : null;
}

export function prescriptionsEquivalent(
  a: WorkoutWeightPrescription | undefined,
  b: WorkoutWeightPrescription | undefined,
  displayUnit: BodyWeightUnit,
  supportsWeight = true,
): boolean {
  const weightKey = (p: WorkoutWeightPrescription | undefined) => {
    if (!supportsWeight) return "";
    const kg = effectiveWorkingWeightKg(p);
    return kg != null && kg > 0 ? formatWeightLoadNumber(kg, displayUnit) : "";
  };
  if (weightKey(a) !== weightKey(b)) return false;
  if (workingSetCountOf(a) !== workingSetCountOf(b)) return false;

  const repsOf = (p: WorkoutWeightPrescription | undefined) => {
    const { working } = splitPrescriptionSets(p);
    return p?.targetReps ?? p?.repRangeMin ?? working[0]?.targetReps ?? working[0]?.reps ?? null;
  };
  if (repsOf(a) !== repsOf(b)) return false;
  if ((a?.repRangeMin ?? null) !== (b?.repRangeMin ?? null)) return false;
  if ((a?.repRangeMax ?? null) !== (b?.repRangeMax ?? null)) return false;
  if ((a?.durationSeconds ?? null) !== (b?.durationSeconds ?? null)) return false;
  if ((a?.targetRir ?? null) !== (b?.targetRir ?? null)) return false;

  const sigA = normalizedSetSignature(a, displayUnit, supportsWeight);
  const sigB = normalizedSetSignature(b, displayUnit, supportsWeight);
  return sigA === sigB;
}

function liftKeyOf(target: CoachLiftTarget): string {
  return `${target.exerciseId}:${target.target?.workoutName?.trim().toLowerCase() ?? ""}`;
}

export function buildCoachTargetApplyPlan(input: BuildCoachTargetApplyPlanInput): CoachTargetApplyPlan {
  const resolvedTargets =
    input.liftTargets && input.liftTargets.length > 0
      ? input.liftTargets
      : liftTargets(input.review, input.exercises, input.liftMeta);

  const targetsByExerciseId = new Map<string, CoachLiftTarget[]>();
  for (const target of resolvedTargets) {
    const list = targetsByExerciseId.get(target.exerciseId) ?? [];
    list.push(target);
    targetsByExerciseId.set(target.exerciseId, list);
  }

  const activeProgram = input.programMaster?.activeProgramId
    ? input.programMaster.programs.find((p) => p.id === input.programMaster!.activeProgramId) ?? null
    : null;
  const scheduledDaysByWorkoutId = new Map<string, { labels: string[]; firstDay: number }>();
  if (activeProgram) {
    const dayLabelByValue = new Map<number, string>(
      ISO_WEEK_DAYS.map((day) => [day.value, day.shortLabel]),
    );
    for (const day of activeProgram.weeklySchedule) {
      const label = dayLabelByValue.get(day.dayOfWeek);
      if (!label) continue;
      for (const block of day.blocks) {
        if (block.kind !== "workout" || !block.workoutId) continue;
        const entry = scheduledDaysByWorkoutId.get(block.workoutId) ?? {
          labels: [],
          firstDay: day.dayOfWeek,
        };
        if (!entry.labels.includes(label)) entry.labels.push(label);
        if (day.dayOfWeek < entry.firstDay) entry.firstDay = day.dayOfWeek;
        scheduledDaysByWorkoutId.set(block.workoutId, entry);
      }
    }
  }
  const hasActiveProgram = activeProgram != null && scheduledDaysByWorkoutId.size > 0;
  const matchedLiftKeys = new Set<string>();
  const exerciseById = new Map(input.exercises.map((e) => [e.id, e]));

  const workoutPlans: { plan: CoachTargetWorkoutPlan; firstDay: number }[] = [];

  for (const workout of input.workouts) {
    const scheduleInfo = scheduledDaysByWorkoutId.get(workout.id);
    const inActiveProgram = scheduleInfo != null;
    const scheduledDays = scheduleInfo?.labels ?? [];
    const draft = input.drafts?.[workout.id];
    const hasUnpublishedDraft = Boolean(draft && draftDiffersFromPublished(draft, workout));
    const items: CoachTargetItemChange[] = [];
    let excludedOtherWorkoutCount = 0;

    workout.segments.forEach((segment, segmentIndex) => {
      const segTitle = segment.title?.trim() ?? "";
      segmentItems(segment).forEach((item, itemIndex) => {
        if (item.type !== "weight") return;
        const candidates = targetsByExerciseId.get(item.exerciseId) ?? [];
        if (candidates.length === 0) return;

        const exercise = exerciseById.get(item.exerciseId);
        const supportsWeight = exercise ? exerciseSupportsTargetWeight(exercise) : true;
        const match = pickCoachTargetForWorkoutItem({
          candidates,
          workoutName: workout.name,
          prescription: item.prescription,
          supportsWeight,
          weightUnit: input.reviewUnit,
        });

        if (match.kind === "excluded_other_workout") {
          excludedOtherWorkoutCount += 1;
          return;
        }
        if (match.kind === "none") return;

        matchedLiftKeys.add(liftKeyOf(match.target));

        const afterPrescription = applyCoachTargetToPrescription(
          item.prescription,
          match.parsed,
          input.displayUnit,
        );
        const beforeSummary = formatPrescriptionDiffSummary(
          item.prescription,
          input.displayUnit,
          supportsWeight,
        );
        const afterSummary = formatPrescriptionDiffSummary(
          afterPrescription,
          input.displayUnit,
          supportsWeight,
        );
        const warmupCount = warmupSetCount(item.prescription);

        let status: CoachTargetChangeStatus;
        let defaultSelected: boolean;
        let note: string | undefined;

        if (prescriptionsEquivalent(item.prescription, afterPrescription, input.displayUnit, supportsWeight)) {
          status = "unchanged";
          defaultSelected = false;
          note = "Already matches coach target";
        } else if (match.target.hasNewData === false && supportsWeight) {
          const beforeKg = effectiveWorkingWeightKg(item.prescription);
          const afterKg = effectiveWorkingWeightKg(afterPrescription);
          if (beforeKg != null && afterKg != null && Math.abs(afterKg - beforeKg) > 0.1) {
            status = "blocked_hold";
            defaultSelected = false;
            note = "Blocked — no new session logged since last review (holding current target)";
          } else {
            status = "ready";
            defaultSelected = (!hasActiveProgram || inActiveProgram) && !hasUnpublishedDraft;
            note = match.target.guardrailNote ?? "No new session logged — filling baseline target";
          }
        } else if (match.dupMismatch) {
          status = "dup_mismatch";
          defaultSelected = false;
          note = match.mismatchReason;
        } else {
          status = "ready";
          defaultSelected = (!hasActiveProgram || inActiveProgram) && !hasUnpublishedDraft;
          if (hasUnpublishedDraft) {
            note = "Has unpublished edits in the Workout Editor — check to include";
          } else if (!inActiveProgram && hasActiveProgram) {
            note = "Not in your active weekly plan";
          } else if (match.target.guardrailNote) {
            note = match.target.guardrailNote;
          }
        }

        items.push({
          key: `${workout.id}:${segmentIndex}:${itemIndex}`,
          workoutId: workout.id,
          workoutName: workout.name,
          segmentIndex,
          segmentTitle: segTitle,
          itemIndex,
          exerciseId: item.exerciseId,
          exerciseName: exerciseLabel(item.exerciseId, input.exercises),
          liftTarget: match.target,
          parsedTarget: match.parsed,
          beforePrescription: item.prescription,
          afterPrescription,
          beforeSummary,
          afterSummary,
          warmupCount,
          status,
          defaultSelected,
          ...(note ? { note } : {}),
          scopedByWorkoutName: match.scopedByWorkoutName,
        });
      });
    });

    if (items.length > 0 || excludedOtherWorkoutCount > 0) {
      workoutPlans.push({
        plan: {
          workout,
          inActiveProgram,
          scheduledDays,
          hasUnpublishedDraft,
          items,
          excludedOtherWorkoutCount,
        },
        firstDay: scheduleInfo?.firstDay ?? 99,
      });
    }
  }

  workoutPlans.sort((a, b) => {
    if (a.plan.inActiveProgram !== b.plan.inActiveProgram) {
      return a.plan.inActiveProgram ? -1 : 1;
    }
    if (a.firstDay !== b.firstDay) return a.firstDay - b.firstDay;
    return a.plan.workout.name.localeCompare(b.plan.workout.name);
  });

  const unmatchedLifts: { name: string; next: string; reason: string }[] = [];
  for (const lift of input.review.lifts) {
    const liftNorm = normalizeLiftKey(lift.name);
    const liftWorkout = lift.target?.workoutName?.trim().toLowerCase() ?? "";
    const matchingTargets = resolvedTargets.filter((t) => {
      const sameName =
        t.name.trim().toLowerCase() === lift.name.trim().toLowerCase() ||
        (Boolean(liftNorm) && normalizeLiftKey(t.name) === liftNorm);
      if (!sameName) return false;
      const targetWorkout = t.target?.workoutName?.trim().toLowerCase() ?? "";
      return targetWorkout === liftWorkout;
    });
    if (matchingTargets.length === 0) {
      unmatchedLifts.push({
        name: lift.target?.workoutName ? `${lift.name} (${lift.target.workoutName})` : lift.name,
        next: lift.next,
        reason: "Exercise not found in library",
      });
      continue;
    }
    if (!matchingTargets.some((t) => matchedLiftKeys.has(liftKeyOf(t)))) {
      unmatchedLifts.push({
        name: lift.target?.workoutName ? `${lift.name} (${lift.target.workoutName})` : lift.name,
        next: lift.next,
        reason: "Not in any saved workout",
      });
    }
  }

  let totalActionableCount = 0;
  let defaultSelectedCount = 0;
  for (const { plan } of workoutPlans) {
    for (const item of plan.items) {
      if (item.status === "ready" || item.status === "dup_mismatch") totalActionableCount += 1;
      if (item.defaultSelected) defaultSelectedCount += 1;
    }
  }

  return {
    activeProgramName: activeProgram?.name ?? null,
    hasActiveProgram,
    workouts: workoutPlans.map((entry) => entry.plan),
    unmatchedLifts,
    totalActionableCount,
    defaultSelectedCount,
  };
}

export function applyCoachTargetPlan(options: {
  workouts: Workout[];
  plan: CoachTargetApplyPlan;
  selectedKeys: ReadonlySet<string>;
  nowEpochSeconds?: number;
}): {
  updatedWorkouts: Workout[];
  modifiedWorkouts: Workout[];
  appliedChangeCount: number;
} {
  const { workouts, plan, selectedKeys } = options;
  const now = options.nowEpochSeconds ?? Math.floor(Date.now() / 1000);
  const changesByWorkoutId = new Map<string, CoachTargetItemChange[]>();
  let appliedChangeCount = 0;

  for (const workoutPlan of plan.workouts) {
    const selected = workoutPlan.items.filter(
      (item) =>
        selectedKeys.has(item.key) &&
        item.status !== "unchanged" &&
        item.status !== "blocked_hold",
    );
    if (selected.length === 0) continue;
    changesByWorkoutId.set(workoutPlan.workout.id, selected);
    appliedChangeCount += selected.length;
  }

  if (changesByWorkoutId.size === 0) {
    return { updatedWorkouts: workouts, modifiedWorkouts: [], appliedChangeCount: 0 };
  }

  const modifiedWorkouts: Workout[] = [];
  const updatedWorkouts = workouts.map((workout) => {
    const changes = changesByWorkoutId.get(workout.id);
    if (!changes) return workout;

    const bySegment = new Map<number, Map<number, WorkoutWeightPrescription>>();
    for (const change of changes) {
      const segMap = bySegment.get(change.segmentIndex) ?? new Map<number, WorkoutWeightPrescription>();
      segMap.set(change.itemIndex, change.afterPrescription);
      bySegment.set(change.segmentIndex, segMap);
    }

    const nextSegments = workout.segments.map((segment, segIdx) => {
      const segMap = bySegment.get(segIdx);
      if (!segMap) return segment;
      const nextItems = segmentItems(segment).map((item, itemIdx) => {
        const nextPrescription = segMap.get(itemIdx);
        if (!nextPrescription || item.type !== "weight") return item;
        return { ...item, prescription: nextPrescription };
      });
      return { ...segment, items: nextItems };
    });

    const updated: Workout = {
      ...workout,
      segments: nextSegments,
      lastModifiedEpochSeconds: now,
    };
    modifiedWorkouts.push(updated);
    return updated;
  });

  return { updatedWorkouts, modifiedWorkouts, appliedChangeCount };
}

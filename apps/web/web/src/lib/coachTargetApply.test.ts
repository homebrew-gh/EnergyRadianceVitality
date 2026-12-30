import { describe, expect, it } from "vitest";
import type { CoachReviewJson } from "./coachReview";
import type { CoachLiftTarget } from "./coachReviewSync";
import {
  applyCoachTargetPlan,
  buildCoachTargetApplyPlan,
  formatPrescriptionDiffSummary,
} from "./coachTargetApply";
import { lbToKg } from "./fitnessEquipment";
import type { ProgramMasterPayload } from "./programTraining";
import type { WeightExercise } from "./weightTraining";
import type { Workout } from "./workoutTraining";

const bench: WeightExercise = {
  id: "ex-bench",
  name: "Bench Press",
  muscleGroup: "chest",
  pushOrPull: "push",
  equipment: "barbell",
};
const pushup: WeightExercise = {
  id: "ex-pushup",
  name: "Push-Up",
  muscleGroup: "chest",
  pushOrPull: "push",
  equipment: "bodyweight",
};
const plank: WeightExercise = {
  id: "ex-plank",
  name: "Plank",
  muscleGroup: "core",
  pushOrPull: "push",
  equipment: "bodyweight",
};

const baseReview = (lifts: CoachReviewJson["lifts"]): CoachReviewJson => ({
  headline: "Update next week targets.",
  status: { consistency: "on_track", progress: "improving", recovery: "ok" },
  lifts,
  nextWeek: [{ action: "Hit targets.", why: "Consistent." }],
  wins: [],
  watchOuts: [],
  bodyWeight: null,
  confidence: "high",
  missingData: null,
});

function makeProgram(workoutIdsByDay: Record<number, string[]>): ProgramMasterPayload {
  return {
    activeProgramId: "prog-1",
    strategy: { mode: "MANUAL" },
    masterUpdatedAtEpochSeconds: 1,
    programs: [
      {
        id: "prog-1",
        name: "Upper / Lower",
        createdAtEpochSeconds: 1,
        lastModifiedEpochSeconds: 1,
        weeklySchedule: [1, 2, 3, 4, 5, 6, 7].map((dayOfWeek) => ({
          dayOfWeek,
          blocks: (workoutIdsByDay[dayOfWeek] ?? []).map((workoutId, idx) => ({
            id: `b-${dayOfWeek}-${idx}`,
            kind: "workout" as const,
            workoutId,
          })),
        })),
      },
    ],
  };
}

describe("coachTargetApply", () => {
  it("prioritizes active program workouts with day labels and defaults unscheduled workouts unchecked", () => {
    const activeWorkout: Workout = {
      id: "w-active",
      name: "Upper A",
      segments: [
        {
          id: "s1",
          kind: "straight_sets",
          title: "Main",
          items: [
            {
              id: "i1",
              type: "weight",
              exerciseId: "ex-bench",
              prescription: { setCount: 3, repRangeMin: 8, repRangeMax: 10, targetWeightKg: lbToKg(185) },
            },
          ],
        },
      ],
    };
    const extraWorkout: Workout = {
      id: "w-extra",
      name: "Arm & Chest Bonus",
      segments: [
        {
          id: "s2",
          kind: "straight_sets",
          title: "Main",
          items: [
            {
              id: "i2",
              type: "weight",
              exerciseId: "ex-bench",
              prescription: { setCount: 3, repRangeMin: 8, repRangeMax: 10, targetWeightKg: lbToKg(185) },
            },
          ],
        },
      ],
    };

    const review = baseReview([
      {
        name: "Bench Press",
        trend: "up",
        next: "190 × 3×8–10",
        why: "Hit top of range.",
        target: { weight: 190, sets: 3, reps: 8, repRangeMin: 8, repRangeMax: 10, action: "progress" },
      },
    ]);

    const withProgram = buildCoachTargetApplyPlan({
      review,
      reviewUnit: "lb",
      displayUnit: "LB",
      workouts: [extraWorkout, activeWorkout],
      exercises: [bench],
      programMaster: makeProgram({ 1: ["w-active"], 4: ["w-active"] }),
    });
    expect(withProgram.hasActiveProgram).toBe(true);
    expect(withProgram.activeProgramName).toBe("Upper / Lower");
    expect(withProgram.workouts.map((w) => w.workout.id)).toEqual(["w-active", "w-extra"]);
    expect(withProgram.workouts[0]?.scheduledDays).toEqual(["Mon", "Thu"]);
    expect(withProgram.workouts[0]?.items[0]?.defaultSelected).toBe(true);
    expect(withProgram.workouts[1]?.items[0]?.defaultSelected).toBe(false);
    expect(withProgram.workouts[1]?.items[0]?.note).toBe("Not in your active weekly plan");

    const withoutProgram = buildCoachTargetApplyPlan({
      review,
      reviewUnit: "lb",
      displayUnit: "LB",
      workouts: [extraWorkout, activeWorkout],
      exercises: [bench],
      programMaster: null,
    });
    expect(withoutProgram.hasActiveProgram).toBe(false);
    expect(withoutProgram.defaultSelectedCount).toBe(2);
  });

  it("scopes explicit DUP targets by workoutName and counts excluded workouts", () => {
    const heavy: Workout = {
      id: "w-heavy",
      name: "Upper Heavy",
      segments: [
        {
          id: "s1",
          kind: "straight_sets",
          title: "Heavy",
          items: [
            {
              id: "i1",
              type: "weight",
              exerciseId: "ex-bench",
              prescription: { setCount: 3, targetReps: 5, targetWeightKg: lbToKg(205) },
            },
          ],
        },
      ],
    };
    const volume: Workout = {
      id: "w-vol",
      name: "Upper Volume",
      segments: [
        {
          id: "s2",
          kind: "straight_sets",
          title: "Volume",
          items: [
            {
              id: "i2",
              type: "weight",
              exerciseId: "ex-bench",
              prescription: { setCount: 3, repRangeMin: 8, repRangeMax: 12, targetWeightKg: lbToKg(165) },
            },
          ],
        },
      ],
    };

    const twoTargets = buildCoachTargetApplyPlan({
      review: baseReview([
        {
          name: "Bench Press",
          trend: "up",
          next: "210 × 3×5",
          why: "Hit 205.",
          target: { weight: 210, sets: 3, reps: 5, action: "progress", workoutName: "Upper Heavy" },
        },
        {
          name: "Bench Press",
          trend: "up",
          next: "170 × 3×8–12",
          why: "Hit 165.",
          target: { weight: 170, sets: 3, reps: 8, repRangeMin: 8, repRangeMax: 12, action: "progress", workoutName: "Upper Volume" },
        },
      ]),
      reviewUnit: "lb",
      displayUnit: "LB",
      workouts: [heavy, volume],
      exercises: [bench],
    });

    const heavyPlan = twoTargets.workouts.find((w) => w.workout.id === "w-heavy")!;
    const volPlan = twoTargets.workouts.find((w) => w.workout.id === "w-vol")!;
    expect(heavyPlan.items[0]?.scopedByWorkoutName).toBe(true);
    expect(heavyPlan.items[0]?.afterSummary).toBe("3 × 5 @ 210 lb");
    expect(volPlan.items[0]?.scopedByWorkoutName).toBe(true);
    expect(volPlan.items[0]?.afterSummary).toBe("3 × 8–12 @ 170 lb");

    const oneScoped = buildCoachTargetApplyPlan({
      review: baseReview([
        {
          name: "Bench Press",
          trend: "up",
          next: "210 × 3×5",
          why: "Heavy day only.",
          target: { weight: 210, sets: 3, reps: 5, action: "progress", workoutName: "Upper Heavy" },
        },
      ]),
      reviewUnit: "lb",
      displayUnit: "LB",
      workouts: [heavy, volume],
      exercises: [bench],
    });
    const volExcluded = oneScoped.workouts.find((w) => w.workout.id === "w-vol")!;
    expect(volExcluded.items).toHaveLength(0);
    expect(volExcluded.excludedOtherWorkoutCount).toBe(1);
  });

  it("flags implicit DUP mismatches unchecked while allowing valid deloads", () => {
    const volume: Workout = {
      id: "w-vol",
      name: "Upper Volume",
      segments: [
        {
          id: "s1",
          kind: "straight_sets",
          title: "Volume",
          items: [
            {
              id: "i1",
              type: "weight",
              exerciseId: "ex-bench",
              prescription: { setCount: 3, targetReps: 10, targetWeightKg: lbToKg(165) },
            },
          ],
        },
      ],
    };

    const mismatch = buildCoachTargetApplyPlan({
      review: baseReview([
        {
          name: "Bench Press",
          trend: "up",
          next: "210 × 3×5",
          why: "Heavy bump.",
          target: { weight: 210, sets: 3, reps: 5, action: "progress" },
        },
      ]),
      reviewUnit: "lb",
      displayUnit: "LB",
      workouts: [volume],
      exercises: [bench],
    });
    expect(mismatch.workouts[0]?.items[0]?.status).toBe("dup_mismatch");
    expect(mismatch.workouts[0]?.items[0]?.defaultSelected).toBe(false);

    const deload = buildCoachTargetApplyPlan({
      review: baseReview([
        {
          name: "Bench Press",
          trend: "down",
          next: "145 × 3×10",
          why: "Planned deload.",
          target: { weight: 145, sets: 3, reps: 10, action: "deload" },
        },
      ]),
      reviewUnit: "lb",
      displayUnit: "LB",
      workouts: [volume],
      exercises: [bench],
    });
    expect(deload.workouts[0]?.items[0]?.status).toBe("ready");
    expect(deload.workouts[0]?.items[0]?.defaultSelected).toBe(true);
  });

  it("blocks load changes when hasNewData is false, allows unchanged hold and baseline fill", () => {
    const weighted: Workout = {
      id: "w-1",
      name: "Push",
      segments: [
        {
          id: "s1",
          kind: "straight_sets",
          items: [
            {
              id: "i1",
              type: "weight",
              exerciseId: "ex-bench",
              prescription: { setCount: 3, targetReps: 8, targetWeightKg: lbToKg(185) },
            },
          ],
        },
      ],
    };
    const baselineMissing: Workout = {
      id: "w-2",
      name: "Push New",
      segments: [
        {
          id: "s2",
          kind: "straight_sets",
          items: [
            {
              id: "i2",
              type: "weight",
              exerciseId: "ex-bench",
              prescription: { setCount: 3, targetReps: 8 },
            },
          ],
        },
      ],
    };

    const alteredTarget: CoachLiftTarget[] = [
      {
        exerciseId: "ex-bench",
        name: "Bench Press",
        trend: "flat",
        next: "190 × 3×8",
        why: "No new session.",
        hasNewData: false,
        target: { weight: 190, sets: 3, reps: 8, action: "progress" },
      },
    ];
    const blockedPlan = buildCoachTargetApplyPlan({
      review: baseReview([{ name: "Bench Press", trend: "flat", next: "190 × 3×8", why: "No new session." }]),
      liftTargets: alteredTarget,
      reviewUnit: "lb",
      displayUnit: "LB",
      workouts: [weighted, baselineMissing],
      exercises: [bench],
    });
    const w1Item = blockedPlan.workouts.find((w) => w.workout.id === "w-1")!.items[0]!;
    const w2Item = blockedPlan.workouts.find((w) => w.workout.id === "w-2")!.items[0]!;
    expect(w1Item.status).toBe("blocked_hold");
    expect(w1Item.defaultSelected).toBe(false);
    expect(w2Item.status).toBe("ready");
    expect(w2Item.defaultSelected).toBe(true);

    // Even if forced into selectedKeys, applyCoachTargetPlan refuses blocked_hold items.
    const forced = applyCoachTargetPlan({
      workouts: [weighted, baselineMissing],
      plan: blockedPlan,
      selectedKeys: new Set([w1Item.key]),
      nowEpochSeconds: 1234,
    });
    expect(forced.appliedChangeCount).toBe(0);
    expect(forced.modifiedWorkouts).toHaveLength(0);

    const holdPlan = buildCoachTargetApplyPlan({
      review: baseReview([{ name: "Bench Press", trend: "flat", next: "185 × 3×8", why: "Holding." }]),
      liftTargets: [
        {
          exerciseId: "ex-bench",
          name: "Bench Press",
          trend: "flat",
          next: "185 × 3×8",
          why: "Holding.",
          hasNewData: false,
          target: { weight: 185, sets: 3, reps: 8, action: "hold" },
        },
      ],
      reviewUnit: "lb",
      displayUnit: "LB",
      workouts: [weighted],
      exercises: [bench],
    });
    expect(holdPlan.workouts[0]?.items[0]?.status).toBe("unchanged");
  });

  it("preserves warm-up sets, handles bodyweight/timed lifts, detects drafts, and reports unmatched lifts", () => {
    const workoutWithWarmups: Workout = {
      id: "w-wu",
      name: "Strength",
      segments: [
        {
          id: "s1",
          kind: "straight_sets",
          title: "Main",
          items: [
            {
              id: "i1",
              type: "weight",
              exerciseId: "ex-bench",
              prescription: {
                setCount: 5,
                targetReps: 8,
                targetWeightKg: lbToKg(185),
                sets: [
                  { warmup: true, reps: 5, targetReps: 5, weightKg: lbToKg(95), targetWeightKg: lbToKg(95) },
                  { warmup: true, reps: 3, targetReps: 3, weightKg: lbToKg(135), targetWeightKg: lbToKg(135) },
                  { reps: 8, targetReps: 8, weightKg: lbToKg(185), targetWeightKg: lbToKg(185) },
                  { reps: 8, targetReps: 8, weightKg: lbToKg(185), targetWeightKg: lbToKg(185) },
                  { reps: 8, targetReps: 8, weightKg: lbToKg(185), targetWeightKg: lbToKg(185) },
                ],
              },
            },
            {
              id: "i2",
              type: "weight",
              exerciseId: "ex-pushup",
              prescription: { setCount: 3, targetReps: 12 },
            },
            {
              id: "i3",
              type: "weight",
              exerciseId: "ex-plank",
              prescription: { mode: "time_based", setCount: 3, durationSeconds: 45 },
            },
          ],
        },
      ],
    };
    const untouched: Workout = {
      id: "w-other",
      name: "Cardio",
      segments: [{ id: "sc", kind: "cardio", items: [{ id: "n1", type: "note", text: "Easy walk" }] }],
    };

    const plan = buildCoachTargetApplyPlan({
      review: baseReview([
        {
          name: "Bench Press",
          trend: "up",
          next: "190 × 3×8",
          why: "Bump.",
          target: { weight: 190, sets: 3, reps: 8, action: "progress" },
        },
        {
          name: "Push-Up",
          trend: "up",
          next: "Bodyweight × 3×15",
          why: "More reps.",
          target: { weight: null, sets: 3, reps: 15, action: "add_reps" },
        },
        {
          name: "Plank",
          trend: "up",
          next: "Bodyweight × 3×60s",
          why: "Longer hold.",
          target: { weight: null, sets: 3, durationSeconds: 60, action: "add_reps" },
        },
        { name: "Mystery Exercise", trend: "new", next: "50 × 10", why: "Not in catalog." },
      ]),
      reviewUnit: "lb",
      displayUnit: "LB",
      workouts: [workoutWithWarmups, untouched],
      exercises: [bench, pushup, plank],
      drafts: {
        "w-wu": {
          id: "w-wu",
          name: "Strength (edited)",
          segments: workoutWithWarmups.segments,
          savedAtMs: 1,
        },
      },
    });

    const wPlan = plan.workouts[0]!;
    expect(wPlan.hasUnpublishedDraft).toBe(true);
    expect(wPlan.items.every((i) => !i.defaultSelected)).toBe(true);
    expect(wPlan.items[0]?.warmupCount).toBe(2);
    expect(wPlan.items[0]?.beforeSummary).toBe("3 × 8 @ 185 lb");
    expect(wPlan.items[0]?.afterSummary).toBe("3 × 8 @ 190 lb");
    expect(wPlan.items[0]?.afterPrescription.sets?.slice(0, 2).every((s) => s.warmup === true)).toBe(true);
    expect(wPlan.items[1]?.afterSummary).toBe("3 × 15");
    expect(wPlan.items[1]?.afterPrescription.targetWeightKg).toBeUndefined();
    expect(wPlan.items[2]?.afterSummary).toBe("3 × 60s");
    expect(plan.unmatchedLifts).toEqual([
      { name: "Mystery Exercise", next: "50 × 10", reason: "Exercise not found in library" },
    ]);

    const applied = applyCoachTargetPlan({
      workouts: [workoutWithWarmups, untouched],
      plan,
      selectedKeys: new Set([wPlan.items[0]!.key]),
      nowEpochSeconds: 9999,
    });
    expect(applied.appliedChangeCount).toBe(1);
    expect(applied.modifiedWorkouts).toHaveLength(1);
    expect(applied.updatedWorkouts[0]?.lastModifiedEpochSeconds).toBe(9999);
    expect(applied.updatedWorkouts[1]).toBe(untouched);
  });

  it("formats varying working sets and time-based summaries without warm-ups", () => {
    expect(
      formatPrescriptionDiffSummary(
        {
          setCount: 4,
          targetWeightKg: lbToKg(185),
          targetRir: 2,
          sets: [
            { warmup: true, reps: 5, weightKg: lbToKg(95) },
            { targetReps: 9, targetWeightKg: lbToKg(185) },
            { targetReps: 8, targetWeightKg: lbToKg(185) },
            { targetReps: 8, targetWeightKg: lbToKg(185) },
          ],
        },
        "LB",
      ),
    ).toBe("9, 8, 8 @ 185 lb · 2 RIR");
  });
});

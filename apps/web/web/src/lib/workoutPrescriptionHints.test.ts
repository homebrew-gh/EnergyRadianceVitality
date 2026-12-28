import { describe, expect, it } from "vitest";
import { lbToKg } from "./fitnessEquipment";
import { phoneCompatibilityWarnings } from "./phoneCompatibility";
import type { TrainingSnapshot } from "./trainingSnapshot";
import { buildWorkoutPreview } from "./workoutPreview";
import {
  applyBaselineLoadsToWorkout,
  duplicateWorkoutWithProgression,
  loggedWeightKgForExercise,
  setPrescriptionTargetWeightKg,
} from "./workoutPrescriptionHints";
import { prescriptionSummary, type Workout, type WorkoutItem, type WorkoutSegment } from "./workoutTraining";

const emptySnapshot: TrainingSnapshot = {
  snapshotVersion: 1,
  windowDays: 28,
  computedAtEpochSeconds: 0,
  strengthSessions: 1,
  cardioSessions: 0,
  lastStrengthDate: "2026-12-20",
  lastCardioDate: null,
  workingWeights: [
    {
      exerciseId: "erv-weight-exercise-bench-v1",
      lastDate: "2026-12-20",
      reps: 5,
      weightKg: 100,
      estimatedOneRepMaxKg: 116.7,
      sessionCount: 1,
    },
  ],
  muscleGroupRecency: [],
  muscleGroupVolume: [],
  cardioTotalMinutes: 0,
  cardioByActivity: [],
};

const warmupBenchWorkout: Workout = {
  id: "w-bench",
  name: "Bench Day",
  tags: [],
  segments: [
    {
      id: "seg-1",
      kind: "straight_sets",
      items: [
        {
          id: "item-bench",
          type: "weight",
          exerciseId: "erv-weight-exercise-bench-v1",
          prescription: {
            setCount: 5,
            targetReps: 5,
            targetWeightKg: 80,
            restBetweenSetsSeconds: 180,
            sets: [
              { warmup: true, reps: 5, targetReps: 5, weightKg: 40, targetWeightKg: 40 },
              { warmup: true, reps: 3, targetReps: 3, weightKg: 60, targetWeightKg: 60 },
              {},
              {},
              {},
            ],
          },
        },
      ],
    },
  ],
  createdAtEpochSeconds: 0,
  lastModifiedEpochSeconds: 0,
};

describe("warm-up handling in workoutPrescriptionHints", () => {
  it("ignores warm-up sets when picking a representative logged weight", () => {
    expect(
      loggedWeightKgForExercise([
        { warmup: true, reps: 5, weightKg: 120 },
        { reps: 5, weightKg: 100 },
        { reps: 5, weightKg: 95 },
      ]),
    ).toBe(100);
    expect(loggedWeightKgForExercise([{ warmup: true, reps: 5, weightKg: 60 }])).toBeNull();
  });

  it("leaves warm-up sets untouched when setting target or baseline loads", () => {
    const p = (warmupBenchWorkout.segments[0]!.items![0] as Extract<
      WorkoutItem,
      { type: "weight" }
    >).prescription!;
    const updated = setPrescriptionTargetWeightKg(p, 90);
    expect(updated.targetWeightKg).toBe(90);
    expect(updated.sets![0]).toEqual({ warmup: true, reps: 5, targetReps: 5, weightKg: 40, targetWeightKg: 40 });
    expect(updated.sets![1]).toEqual({ warmup: true, reps: 3, targetReps: 3, weightKg: 60, targetWeightKg: 60 });
    expect(updated.sets!.slice(2).every((s) => s.targetWeightKg === 90 && s.weightKg === 90)).toBe(true);

    const baselined = applyBaselineLoadsToWorkout(warmupBenchWorkout, emptySnapshot, 0, "KG");
    const bp = (baselined.segments[0]!.items![0] as Extract<
      WorkoutItem,
      { type: "weight" }
    >).prescription!;
    expect(bp.sets![0]!.weightKg).toBe(40);
    expect(bp.sets![1]!.weightKg).toBe(60);
    expect(bp.sets!.slice(2).every((s) => s.targetWeightKg === 100)).toBe(true);
  });

  it("computes progression from working weight and preserves warm-up rows", () => {
    // No snapshot entry, working set weight is 80 kg, warm-ups are 40/60 kg.
    const noSnapshot: TrainingSnapshot = { ...emptySnapshot, workingWeights: [] };
    const noTopLevel: Workout = {
      ...warmupBenchWorkout,
      segments: [
        {
          ...warmupBenchWorkout.segments[0]!,
          items: [
            {
              id: "item-bench",
              type: "weight",
              exerciseId: "erv-weight-exercise-bench-v1",
              prescription: {
                setCount: 5,
                sets: [
                  { warmup: true, reps: 5, targetReps: 5, weightKg: 40, targetWeightKg: 40 },
                  { warmup: true, reps: 3, targetReps: 3, weightKg: 60, targetWeightKg: 60 },
                  { reps: 5, weightKg: 80, targetWeightKg: 80 },
                  { reps: 5, weightKg: 80, targetWeightKg: 80 },
                  { reps: 5, weightKg: 80, targetWeightKg: 80 },
                ],
              },
            },
          ],
        },
      ],
    };
    const progressed = duplicateWorkoutWithProgression(noTopLevel, {
      snapshot: noSnapshot,
      profile: {
        profileVersion: 1,
        stylePresetIds: [],
        avoidMovementPatterns: [],
        progressionStyle: "moderate",
        lastModifiedEpochSeconds: 0,
      },
      weightLoadUnit: "KG",
    });
    const pp = (progressed.segments[0]!.items![0] as Extract<
      WorkoutItem,
      { type: "weight" }
    >).prescription!;
    expect(pp.sets![0]).toMatchObject({ warmup: true, weightKg: 40, targetWeightKg: 40 });
    expect(pp.sets![1]).toMatchObject({ warmup: true, weightKg: 60, targetWeightKg: 60 });
    expect(pp.sets!.slice(2).every((s) => s.targetWeightKg === 82.5)).toBe(true);
  });
});

describe("prescriptionSummary, preview rest cap, and phone compatibility", () => {
  it("separates warm-up and working counts in prescriptionSummary without changing non-warmup output", () => {
    expect(
      prescriptionSummary({ setCount: 3, targetReps: 5, targetWeightKg: 100 }),
    ).toBe("3 sets · 5 reps · 100 kg");

    expect(
      prescriptionSummary({
        setCount: 5,
        targetReps: 5,
        targetWeightKg: 100,
        sets: [
          { warmup: true, reps: 5, targetReps: 5, weightKg: 50, targetWeightKg: 50 },
          { warmup: true, reps: 3, targetReps: 3, weightKg: 75, targetWeightKg: 75 },
          {},
          {},
          {},
        ],
      }),
    ).toBe("2 warm-up + 3 sets · 5 reps · 100 kg");
  });

  it("caps warm-up rest at 60 s in buildWorkoutPreview while keeping full working rest", () => {
    const baseSegment: WorkoutSegment = {
      id: "seg-1",
      kind: "straight_sets",
      items: [
        {
          id: "item-bench",
          type: "weight",
          exerciseId: "erv-weight-exercise-bench-v1",
          prescription: {
            setCount: 5,
            targetReps: 5,
            targetWeightKg: lbToKg(225),
            restBetweenSetsSeconds: 180,
            sets: [
              { warmup: true, reps: 5, targetReps: 5, weightKg: lbToKg(115), targetWeightKg: lbToKg(115) },
              { warmup: true, reps: 3, targetReps: 3, weightKg: lbToKg(170), targetWeightKg: lbToKg(170) },
              {},
              {},
              {},
            ],
          },
        },
      ],
    };
    const noWarmups: WorkoutSegment = {
      ...baseSegment,
      items: [
        {
          id: "item-bench",
          type: "weight",
          exerciseId: "erv-weight-exercise-bench-v1",
          prescription: {
            setCount: 5,
            targetReps: 5,
            targetWeightKg: lbToKg(225),
            restBetweenSetsSeconds: 180,
          },
        },
      ],
    };
    const catalogs = { exercises: [], stretchCatalog: [], cardioCatalog: [], cardioRoutines: [] };
    const withW = buildWorkoutPreview([baseSegment], catalogs).estimatedSeconds;
    const withoutW = buildWorkoutPreview([noWarmups], catalogs).estimatedSeconds;
    // 2 warm-up rests save 2 * (180 - 60) = 240 s versus 5 working sets with 180 s rest each.
    expect(withoutW - withW).toBe(240);
  });

  it("warns when warm-up sets appear in a superset or circuit, and not in straight sets", () => {
    const item = {
      id: "item-bench",
      type: "weight" as const,
      exerciseId: "erv-weight-exercise-bench-v1",
      prescription: {
        setCount: 3,
        targetReps: 5,
        sets: [
          { warmup: true, reps: 5, targetReps: 5, weightKg: 50, targetWeightKg: 50 },
          {},
          {},
        ],
      },
    };
    const supersetWarnings = phoneCompatibilityWarnings(
      [{ id: "s1", kind: "superset", rounds: 2, items: [item] }],
      { exerciseName: () => "Bench Press" },
    );
    expect(supersetWarnings.some((w) => w.key.endsWith(":warmups"))).toBe(true);

    const circuitWarnings = phoneCompatibilityWarnings(
      [{ id: "c1", kind: "circuit", rounds: 2, items: [item] }],
      { exerciseName: () => "Bench Press" },
    );
    expect(circuitWarnings.some((w) => w.key.endsWith(":warmups"))).toBe(true);

    const straightWarnings = phoneCompatibilityWarnings([
      { id: "st", kind: "straight_sets", items: [item] },
    ]);
    expect(straightWarnings.some((w) => w.key.endsWith(":warmups"))).toBe(false);
  });
});

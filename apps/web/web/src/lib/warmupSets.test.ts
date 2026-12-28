import { describe, expect, it } from "vitest";
import { kgToLb, lbToKg } from "./fitnessEquipment";
import type { WeightExercise } from "./weightTraining";
import type { WorkoutWeightPrescription } from "./workoutTraining";
import {
  addWarmupSetsToPrescription,
  buildWarmupSets,
  clearWarmupSets,
  formatWarmupSummary,
  isBigLiftExercise,
  recalculateWarmupSets,
  removeWarmupSetAt,
  updateWarmupSetAt,
  warmupRestSeconds,
} from "./warmupSets";

const bench: WeightExercise = {
  id: "erv-weight-exercise-bench-v1",
  name: "Barbell Bench Press",
  muscleGroup: "chest",
  pushOrPull: "push",
  equipment: "barbell",
};

const squat: WeightExercise = {
  id: "erv-weight-exercise-squat-v1",
  name: "Barbell Back Squat",
  muscleGroup: "legs",
  pushOrPull: "push",
  equipment: "barbell",
};

const dbCurl: WeightExercise = {
  id: "erv-weight-exercise-db-curl-v1",
  name: "Dumbbell Bicep Curl",
  muscleGroup: "biceps",
  pushOrPull: "pull",
  equipment: "dumbbell",
};

describe("warmupRestSeconds", () => {
  it("caps warm-up rest at 60 s and respects shorter or zero working rests", () => {
    expect(warmupRestSeconds(180)).toBe(60);
    expect(warmupRestSeconds(60)).toBe(60);
    expect(warmupRestSeconds(45)).toBe(45);
    expect(warmupRestSeconds(0)).toBe(0);
    expect(warmupRestSeconds(-30)).toBe(0);
  });
});

describe("isBigLiftExercise", () => {
  it("identifies built-in big lifts, barbell lifts, and matching names", () => {
    expect(isBigLiftExercise(bench)).toBe(true);
    expect(isBigLiftExercise(squat)).toBe(true);
    expect(
      isBigLiftExercise({
        id: "erv-weight-exercise-deadlift-v1",
        name: "Deadlift",
        muscleGroup: "back",
        pushOrPull: "pull",
        equipment: "barbell",
      }),
    ).toBe(true);
    expect(
      isBigLiftExercise({
        id: "erv-weight-exercise-ohp-v1",
        name: "Overhead Press",
        muscleGroup: "shoulders",
        pushOrPull: "push",
        equipment: "barbell",
      }),
    ).toBe(true);
    expect(
      isBigLiftExercise({
        id: "custom-smith-squat",
        name: "Smith Squat",
        muscleGroup: "legs",
        pushOrPull: "push",
        equipment: "machine",
      }),
    ).toBe(true);
    expect(
      isBigLiftExercise({
        id: "custom-bb-row",
        name: "Pendlay Row",
        muscleGroup: "back",
        pushOrPull: "pull",
        equipment: "barbell",
      }),
    ).toBe(true);
    expect(isBigLiftExercise(dbCurl)).toBe(false);
    expect(isBigLiftExercise(null)).toBe(false);
  });
});

describe("buildWarmupSets ramp math", () => {
  it("builds 2 ascending warm-up sets in LB for 225 lb bench press", () => {
    const sets = buildWarmupSets({
      workingWeightKg: lbToKg(225),
      unit: "LB",
      existingWarmups: [],
      addCount: 2,
      barWeightKg: lbToKg(45),
    });
    expect(sets).toHaveLength(2);
    expect(sets.every((s) => s.warmup === true)).toBe(true);
    expect(sets.map((s) => s.targetReps)).toEqual([5, 3]);
    expect(Math.round(kgToLb(sets[0]!.targetWeightKg!))).toBe(115);
    expect(Math.round(kgToLb(sets[1]!.targetWeightKg!))).toBe(170);
  });

  it("builds 2 ascending warm-up sets in KG for 100 kg squat", () => {
    const sets = buildWarmupSets({
      workingWeightKg: 100,
      unit: "KG",
      existingWarmups: [],
      addCount: 2,
      barWeightKg: 20,
    });
    expect(sets.map((s) => s.targetReps)).toEqual([5, 3]);
    expect(sets[0]!.targetWeightKg).toBeCloseTo(50, 5);
    expect(sets[1]!.targetWeightKg).toBeCloseTo(75, 5);
  });

  it("floors light barbell warm-ups at bar weight and leaves empty-bar working loads blank", () => {
    const light = buildWarmupSets({
      workingWeightKg: lbToKg(65),
      unit: "LB",
      existingWarmups: [],
      addCount: 2,
      barWeightKg: lbToKg(45),
    });
    expect(Math.round(kgToLb(light[0]!.targetWeightKg!))).toBe(45);
    expect(Math.round(kgToLb(light[1]!.targetWeightKg!))).toBe(50);

    const emptyBar = buildWarmupSets({
      workingWeightKg: lbToKg(45),
      unit: "LB",
      existingWarmups: [],
      addCount: 2,
      barWeightKg: lbToKg(45),
    });
    expect(emptyBar[0]!.targetWeightKg).toBeUndefined();
    expect(emptyBar[1]!.targetWeightKg).toBeUndefined();

    const emptyKgBar = buildWarmupSets({
      workingWeightKg: 20,
      unit: "KG",
      existingWarmups: [],
      addCount: 2,
      barWeightKg: 20,
    });
    expect(emptyKgBar[0]!.targetWeightKg).toBeUndefined();
    expect(emptyKgBar[1]!.targetWeightKg).toBeUndefined();
  });

  it("creates rep-only warm-ups when working weight is blank", () => {
    const sets = buildWarmupSets({
      workingWeightKg: null,
      unit: "LB",
      existingWarmups: [],
      addCount: 2,
      barWeightKg: lbToKg(45),
    });
    expect(sets.map((s) => s.targetReps)).toEqual([5, 3]);
    expect(sets[0]!.targetWeightKg).toBeUndefined();
    expect(sets[1]!.targetWeightKg).toBeUndefined();
  });

  it("builds ascending loads across sequential +1 taps and midpoints after a heavy W1", () => {
    const workingKg = lbToKg(225);
    const barKg = lbToKg(45);
    const first = buildWarmupSets({ workingWeightKg: workingKg, unit: "LB", existingWarmups: [], addCount: 1, barWeightKg: barKg });
    expect(first[0]!.targetReps).toBe(5);
    expect(Math.round(kgToLb(first[0]!.targetWeightKg!))).toBe(135);

    const second = buildWarmupSets({ workingWeightKg: workingKg, unit: "LB", existingWarmups: first, addCount: 1, barWeightKg: barKg });
    expect(second[0]!.targetReps).toBe(3);
    expect(Math.round(kgToLb(second[0]!.targetWeightKg!))).toBe(170);

    const third = buildWarmupSets({ workingWeightKg: workingKg, unit: "LB", existingWarmups: [...first, ...second], addCount: 1, barWeightKg: barKg });
    expect(third[0]!.targetReps).toBe(2);
    expect(Math.round(kgToLb(third[0]!.targetWeightKg!))).toBe(190);

    // If W1 was manually edited to 80% (180 lb), W2 takes the midpoint (~202.5 -> 205 lb).
    const heavyFirst = [{ warmup: true, reps: 5, targetReps: 5, weightKg: lbToKg(180), targetWeightKg: lbToKg(180) }];
    const midpointSecond = buildWarmupSets({
      workingWeightKg: workingKg,
      unit: "LB",
      existingWarmups: heavyFirst,
      addCount: 1,
      barWeightKg: barKg,
    });
    expect(Math.round(kgToLb(midpointSecond[0]!.targetWeightKg!))).toBe(205);
  });
});

describe("prescription warm-up mutations and formatting", () => {
  it("adds, updates, recalculates, removes, and clears warm-ups cleanly", () => {
    const base: WorkoutWeightPrescription = { setCount: 3, targetReps: 5, targetWeightKg: 100 };
    const withTwo = addWarmupSetsToPrescription(base, {
      addCount: 2,
      workingWeightKg: 100,
      unit: "KG",
      barWeightKg: 20,
    });
    expect(withTwo.sets).toHaveLength(5);
    expect(withTwo.setCount).toBe(5);
    expect(withTwo.sets!.filter((s) => s.warmup === true)).toHaveLength(2);
    expect(withTwo.sets!.filter((s) => s.warmup !== true)).toHaveLength(3);

    const edited = updateWarmupSetAt(withTwo, 0, { reps: 8, weightKg: 40 });
    expect(edited.sets![0]).toMatchObject({ warmup: true, reps: 8, targetReps: 8, weightKg: 40, targetWeightKg: 40 });
    expect(edited.sets![1]!.targetWeightKg).toBeCloseTo(75, 5);

    const recalc = recalculateWarmupSets(edited, 120, "KG", 20);
    expect(recalc.sets![0]).toMatchObject({ warmup: true, targetReps: 5, targetWeightKg: 60 });
    expect(recalc.sets![1]).toMatchObject({ warmup: true, targetReps: 3, targetWeightKg: 90 });

    const removedOne = removeWarmupSetAt(recalc, 0);
    expect(removedOne.sets!.filter((s) => s.warmup === true)).toHaveLength(1);
    expect(removedOne.sets).toHaveLength(4);

    // Removing the last warm-up collapses empty working sets back to sets: undefined.
    const collapsed = removeWarmupSetAt(removedOne, 0);
    expect(collapsed.sets).toBeUndefined();
    expect(collapsed.setCount).toBe(3);

    // Clearing preserves working sets when they carry per-set fields.
    const withPerSetWorking = addWarmupSetsToPrescription(
      { sets: [{ reps: 5, targetWeightKg: 100 }, { reps: 5, targetWeightKg: 105 }] },
      { addCount: 1, workingWeightKg: 100, unit: "KG", barWeightKg: 20 },
    );
    const cleared = clearWarmupSets(withPerSetWorking);
    expect(cleared.setCount).toBe(2);
    expect(cleared.sets).toEqual([
      { reps: 5, targetWeightKg: 100 },
      { reps: 5, targetWeightKg: 105 },
    ]);
  });

  it("formats warm-up summary strings with and without weights", () => {
    expect(formatWarmupSummary({ setCount: 3 }, "LB")).toBe("");

    const withWeights = addWarmupSetsToPrescription(
      { setCount: 3, targetReps: 5, targetWeightKg: lbToKg(225) },
      { addCount: 2, workingWeightKg: lbToKg(225), unit: "LB", barWeightKg: lbToKg(45) },
    );
    expect(formatWarmupSummary(withWeights, "LB")).toBe("115 × 5, 170 × 3 lb");

    const repOnly = addWarmupSetsToPrescription(
      { setCount: 3, targetReps: 5 },
      { addCount: 2, workingWeightKg: null, unit: "KG", barWeightKg: 20 },
    );
    expect(formatWarmupSummary(repOnly, "KG")).toBe("5 reps, 3 reps");
  });
});

import { describe, expect, it } from "vitest";
import {
  buildWorkoutDiffModel,
  composeSelectedWorkout,
  countDiffChanges,
  countSelectedDiffChanges,
  initialWorkoutDiffSelection,
  isAllChangesSelected,
} from "./workoutDiffMerge";
import type { Workout } from "./workoutTraining";

const catalogs = {
  exercises: [
    { id: "ex-bench", name: "Bench Press", muscleGroup: "Chest", pushOrPull: "push" as const, equipment: "barbell" },
    { id: "ex-row", name: "Barbell Row", muscleGroup: "Back", pushOrPull: "pull" as const, equipment: "barbell" },
    { id: "ex-dip", name: "Dip", muscleGroup: "Chest", pushOrPull: "push" as const, equipment: "other" },
  ],
  stretchCatalog: [],
  cardioCatalog: [],
};

const current: Workout = {
  id: "w1",
  name: "Upper A",
  segments: [
    {
      id: "seg-main",
      kind: "straight_sets",
      title: "Main",
      items: [
        { id: "i-bench", type: "weight", exerciseId: "ex-bench", prescription: { setCount: 3, targetReps: 5, targetWeightKg: 80 } },
        { id: "i-row", type: "weight", exerciseId: "ex-row", prescription: { setCount: 3, targetReps: 8, targetWeightKg: 60 } },
      ],
    },
  ],
};

const incoming: Workout = {
  id: "w1",
  name: "Upper A v2",
  segments: [
    {
      id: "seg-main",
      kind: "straight_sets",
      title: "Main",
      items: [
        { id: "i-bench", type: "weight", exerciseId: "ex-bench", prescription: { setCount: 4, targetReps: 5, targetWeightKg: 82.5 } },
        { id: "i-dip", type: "weight", exerciseId: "ex-dip", prescription: { setCount: 3, targetReps: 10 } },
      ],
    },
  ],
};

describe("workoutDiffMerge", () => {
  it("defaults to keep_current for Maple and composes selective cherry-picks", () => {
    const model = buildWorkoutDiffModel(current, incoming, catalogs);
    expect(model.nameChanged).toBe(true);
    expect(countDiffChanges(model)).toBe(4); // name + bench changed + row removed + dip added

    const keep = initialWorkoutDiffSelection(model, "keep_current");
    expect(countSelectedDiffChanges(model, keep)).toBe(0);
    expect(composeSelectedWorkout(model, keep)).toEqual(current);

    const benchRow = model.segments[0]!.rows.find((r) => r.currentItem?.id === "i-bench")!;
    const dipRow = model.segments[0]!.rows.find((r) => r.incomingItem?.id === "i-dip")!;
    const partial = {
      acceptName: false,
      removeRowIds: new Set<string>(), // keep row
      addRowIds: new Set([dipRow.id]), // add dip
      acceptChangeRowIds: new Set([benchRow.id]), // accept bench change
    };
    expect(isAllChangesSelected(model, partial)).toBe(false);
    const merged = composeSelectedWorkout(model, partial);
    expect(merged.name).toBe("Upper A");
    expect(merged.segments[0]!.items?.map((i) => i.id)).toEqual(["i-bench", "i-row", "i-dip"]);
    expect((merged.segments[0]!.items?.[0] as { prescription?: { setCount?: number } }).prescription?.setCount).toBe(4);
  });

  it("defaults to accept_incoming for Approvals and matches incoming workout", () => {
    const model = buildWorkoutDiffModel(current, incoming, catalogs);
    const all = initialWorkoutDiffSelection(model, "accept_incoming");
    expect(isAllChangesSelected(model, all)).toBe(true);
    const merged = composeSelectedWorkout(model, all);
    expect(merged.name).toBe("Upper A v2");
    expect(merged.segments[0]!.items?.map((i) => i.id)).toEqual(["i-bench", "i-dip"]);
  });
});

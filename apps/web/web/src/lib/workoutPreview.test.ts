import { describe, expect, it } from "vitest";
import type { WeightCatalogExercise } from "./catalog";
import { workoutOverviewStats } from "./workoutPreview";
import type { WorkoutSegment } from "./workoutTraining";

const exercises: WeightCatalogExercise[] = [
  { id: "bench", name: "Bench Press", muscleGroup: "Chest", equipment: "Barbell", pushOrPull: "push" },
  { id: "row", name: "Barbell Row", muscleGroup: "Back", equipment: "Barbell", pushOrPull: "pull" },
  { id: "curl", name: "DB Curl", muscleGroup: "Arms", equipment: "Dumbbell", pushOrPull: "pull" },
  { id: "ohp", name: "Overhead Press", muscleGroup: "Shoulders", equipment: "Barbell", pushOrPull: "push" },
];

describe("workoutOverviewStats", () => {
  it("counts working and warm-up sets separately, multiplies rounds, and orders muscles by volume", () => {
    const segments: WorkoutSegment[] = [
      {
        id: "s1",
        kind: "straight_sets",
        items: [
          {
            type: "weight",
            id: "i1",
            exerciseId: "bench",
            prescription: {
              setCount: 5,
              sets: [
                { warmup: true, reps: 5 },
                { warmup: true, reps: 3 },
                { reps: 8 },
                { reps: 8 },
                { reps: 8 },
              ],
            },
          },
          {
            type: "weight",
            id: "i2",
            exerciseId: "ohp",
            prescription: { setCount: 4 },
          },
        ],
      },
      {
        id: "s2",
        kind: "superset",
        rounds: 3,
        items: [
          { type: "weight", id: "i3", exerciseId: "row", prescription: { setCount: 1 } },
          { type: "weight", id: "i4", exerciseId: "curl", prescription: { setCount: 1 } },
        ],
      },
      {
        id: "s3",
        kind: "composite",
        items: [
          { type: "cardio", id: "i5", cardio: { activity: "RUN", targetMinutes: 15 } },
          { type: "mobility", id: "i6", mobility: { catalogId: "hip_flexor", holdSeconds: 60 } },
        ],
      },
    ];

    const stats = workoutOverviewStats(segments, exercises);
    expect(stats.workingSets).toBe(3 + 4 + 3 + 3);
    expect(stats.warmupSets).toBe(2);
    expect(stats.muscleGroups).toEqual(["Shoulders", "Arms", "Back", "Chest"]);
    expect(stats.equipmentKinds).toEqual(["Barbell", "Dumbbell"]);
    expect(stats.cardioCount).toBe(1);
    expect(stats.mobilityCount).toBe(1);
  });

  it("returns zeroes and empty arrays for an empty workout", () => {
    expect(workoutOverviewStats([], exercises)).toEqual({
      workingSets: 0,
      warmupSets: 0,
      muscleGroups: [],
      equipmentKinds: [],
      cardioCount: 0,
      mobilityCount: 0,
    });
  });
});

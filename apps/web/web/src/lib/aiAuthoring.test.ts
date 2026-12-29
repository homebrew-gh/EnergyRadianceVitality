import { describe, expect, it } from "vitest";
import {
  buildPlanAuthoringContext,
  buildWorkoutAuthoringContext,
  parseMaplePlanResponse,
  parseMapleWorkoutResponse,
} from "./aiAuthoring";
import { emptyTrainingProfile } from "./trainingProfile";
import { buildTrainingSnapshot } from "./trainingSnapshot";
import type { Workout } from "./workoutTraining";

const exercises = [
  { id: "erv-weight-exercise-bench-v1", name: "Barbell Bench Press", muscleGroup: "Chest", pushOrPull: "push" as const, equipment: "barbell" },
  { id: "erv-weight-exercise-squat-v1", name: "Barbell Back Squat", muscleGroup: "Legs", pushOrPull: "push" as const, equipment: "barbell" },
];

const workouts: Workout[] = [
  {
    id: "w-1",
    name: "Push Day",
    segments: [
      {
        id: "seg-1",
        kind: "straight_sets",
        title: "Main",
        items: [{ id: "item-1", type: "weight", exerciseId: "erv-weight-exercise-bench-v1", prescription: { setCount: 3, targetReps: 5, targetWeightKg: 80 } }],
      },
    ],
  },
];

describe("aiAuthoring", () => {
  it("builds compact workout and plan authoring contexts under 64 KiB", () => {
    const input = {
      profile: { ...emptyTrainingProfile(), primaryGoal: "strength" as const, typicalTrainingDaysPerWeek: 3 },
      snapshot: buildTrainingSnapshot({ weightLogs: [], cardioLogs: [], exercises }),
      equipment: { gymMembership: true, equipment: [], enabledWeightExercisePackIds: [] },
      exercises,
      stretchCatalog: [],
      cardioCatalog: [{ id: "running", displayName: "Running", section: "steady", offersHiitIntervalTemplate: false, supportsTreadmillModality: true }],
      workouts,
      weightRoutines: [],
      cardioRoutines: [],
      stretchRoutines: [],
    };
    const wBundle = buildWorkoutAuthoringContext(input, { subjectWorkout: workouts[0], todayIso: "2026-12-28" });
    expect(wBundle.byteLength).toBeLessThan(64 * 1024);
    expect(wBundle.context.catalogs).toBeDefined();

    const pBundle = buildPlanAuthoringContext(input, null, { todayIso: "2026-12-28" });
    expect(pBundle.byteLength).toBeLessThan(64 * 1024);
    expect(Array.isArray(pBundle.context.savedWorkouts)).toBe(true);
  });

  it("validates workout edit response id matching and parses fenced JSON", () => {
    const catalogs = { exercises, stretchCatalog: [], cardioCatalog: [] };
    const equipment = { gymMembership: true, equipment: [], enabledWeightExercisePackIds: [] };
    const bad = parseMapleWorkoutResponse(
      JSON.stringify({
        ervWorkoutImportVersion: 1,
        workouts: [{ id: "wrong-id", name: "Push", segments: workouts[0]!.segments }],
      }),
      catalogs,
      { expectedWorkoutId: "w-1", equipment },
    );
    expect(bad.ok).toBe(false);

    const good = parseMapleWorkoutResponse(
      "```json\n" +
        JSON.stringify({
          ervWorkoutImportVersion: 1,
          workouts: [{ id: "w-1", name: "Push Day", segments: workouts[0]!.segments }],
          rationale: ["Kept main bench work."],
          changes: ["No changes needed."],
        }) +
        "\n```",
      catalogs,
      { expectedWorkoutId: "w-1", equipment },
    );
    expect(good.ok).toBe(true);
    if (good.ok) {
      expect(good.rationale).toEqual(["Kept main bench work."]);
    }
  });

  it("parses plan_suggest response and warns on dropped unknown workout ids", () => {
    const parsed = parseMaplePlanResponse(
      JSON.stringify({
        name: "3-Day Plan",
        description: "Balanced week",
        rationale: ["Placed rest days between sessions."],
        days: [
          { dayOfWeek: 1, workoutIds: ["w-1"], note: "Fresh start" },
          { dayOfWeek: 3, workoutIds: ["w-unknown"], note: "Bad id" },
        ],
      }),
      workouts,
    );
    expect(parsed.ok).toBe(true);
    if (parsed.ok) {
      expect(parsed.program.weeklySchedule[0]!.blocks).toHaveLength(1);
      expect(parsed.program.weeklySchedule[2]!.blocks).toHaveLength(0);
      expect(parsed.warnings[0]).toContain("w-unknown");
    }
  });
});

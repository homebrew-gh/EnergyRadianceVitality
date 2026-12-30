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

  it("filters authoring catalog by home equipment while keeping cable, dumbbell, bodyweight, and custom lifts", () => {
    const richExercises = [
      { id: "erv-weight-exercise-bench-v1", name: "Barbell Bench Press", muscleGroup: "Chest", pushOrPull: "push" as const, equipment: "barbell" },
      { id: "erv-weight-exercise-m-leg-press-v1", name: "Leg Press", muscleGroup: "Legs", pushOrPull: "push" as const, equipment: "machine" },
      { id: "erv-weight-exercise-m-lat-pulldown-v1", name: "Lat Pulldown", muscleGroup: "Back", pushOrPull: "pull" as const, equipment: "machine" },
      { id: "erv-weight-exercise-db-press-v1", name: "Dumbbell Press", muscleGroup: "Chest", pushOrPull: "push" as const, equipment: "dumbbell" },
      { id: "erv-weight-exercise-bw-pushup-v1", name: "Push-Up", muscleGroup: "Chest", pushOrPull: "push" as const, equipment: "other" },
      { id: "erv-weight-exercise-web-landmine", name: "Custom Row", muscleGroup: "Back", pushOrPull: "pull" as const, equipment: "other" },
    ];
    const bundle = buildWorkoutAuthoringContext(
      {
        profile: emptyTrainingProfile(),
        snapshot: buildTrainingSnapshot({ weightLogs: [], cardioLogs: [], exercises: richExercises }),
        equipment: {
          gymMembership: false,
          equipment: [
            { id: "eq-db", name: "Dumbbells", catalogKind: "DUMBBELLS", modalities: ["WEIGHT_TRAINING"] },
            { id: "eq-cable", name: "Cable", catalogKind: "CABLE_STATION", modalities: ["WEIGHT_TRAINING"] },
          ],
          enabledWeightExercisePackIds: [],
        },
        exercises: richExercises,
        stretchCatalog: [],
        cardioCatalog: [],
        workouts: [],
        weightRoutines: [],
        cardioRoutines: [],
        stretchRoutines: [],
      },
      { todayIso: "2026-12-28" },
    );
    const ids = ((bundle.context.catalogs as { exercises: { id: string }[] }).exercises).map((e) => e.id);
    expect(ids).toContain("erv-weight-exercise-m-lat-pulldown-v1");
    expect(ids).toContain("erv-weight-exercise-db-press-v1");
    expect(ids).toContain("erv-weight-exercise-bw-pushup-v1");
    expect(ids).toContain("erv-weight-exercise-web-landmine");
    expect(ids).not.toContain("erv-weight-exercise-bench-v1");
    expect(ids).not.toContain("erv-weight-exercise-m-leg-press-v1");
  });

  it("strips think blocks, enforces equipment and avoided-pattern errors on new lifts, keeps subject warnings, and rounds weights", () => {
    const testExercises = [
      { id: "erv-weight-exercise-bench-v1", name: "Barbell Bench Press", muscleGroup: "Chest", pushOrPull: "push" as const, equipment: "barbell" },
      { id: "erv-weight-exercise-db-press-v1", name: "Dumbbell Press", muscleGroup: "Chest", pushOrPull: "push" as const, equipment: "dumbbell" },
      { id: "erv-weight-exercise-db-ohp-v1", name: "Dumbbell Shoulder Press", muscleGroup: "Shoulders", pushOrPull: "push" as const, equipment: "dumbbell" },
    ];
    const catalogs = { exercises: testExercises, stretchCatalog: [], cardioCatalog: [] };
    const homeDb = {
      gymMembership: false,
      equipment: [{ id: "eq-db", name: "Dumbbells", catalogKind: "DUMBBELLS" as const, modalities: ["WEIGHT_TRAINING" as const] }],
      enabledWeightExercisePackIds: [],
    };
    const profile = { ...emptyTrainingProfile(), avoidMovementPatterns: ["heavy_overhead"] };

    // New workout with barbell lift -> hard error
    const badGear = parseMapleWorkoutResponse(
      `<think>Let's pick bench {yes}</think>Here:\n\`\`\`json\n${JSON.stringify({
        ervWorkoutImportVersion: 1,
        workouts: [
          {
            id: "gen-1",
            name: "Home Push",
            segments: [
              { id: "s1", kind: "straight_sets", items: [{ id: "i1", type: "weight", exerciseId: "erv-weight-exercise-bench-v1", prescription: { setCount: 3, targetReps: 8 } }] },
            ],
          },
        ],
      })}\n\`\`\``,
      catalogs,
      { equipment: homeDb, profile, weightLoadUnit: "LB" },
    );
    expect(badGear.ok).toBe(false);
    if (!badGear.ok) expect(badGear.errors.join(" ")).toContain("barbell");

    // Existing subject workout keeping barbell lift -> warning only, weights rounded to 2.5 lb step
    const subject: Workout = {
      id: "w-1",
      name: "Old Push",
      segments: [
        {
          id: "s1",
          kind: "straight_sets",
          items: [{ id: "i1", type: "weight", exerciseId: "erv-weight-exercise-bench-v1", prescription: { setCount: 3, targetReps: 5, targetWeightKg: 80 } }],
        },
      ],
    };
    const keptOk = parseMapleWorkoutResponse(
      `<think>Keeping existing lift</think>${JSON.stringify({
        ervWorkoutImportVersion: 1,
        workouts: [
          {
            id: "w-1",
            name: "Old Push",
            segments: [
              {
                id: "s1",
                kind: "straight_sets",
                items: [
                  {
                    id: "i1",
                    type: "weight",
                    exerciseId: "erv-weight-exercise-bench-v1",
                    prescription: { setCount: 3, targetReps: 5, targetWeightKg: 84.1 },
                  },
                ],
              },
            ],
          },
        ],
      })}`,
      catalogs,
      { expectedWorkoutId: "w-1", subjectWorkout: subject, equipment: homeDb, profile, weightLoadUnit: "LB" },
    );
    expect(keptOk.ok).toBe(true);
    if (keptOk.ok) {
      expect(keptOk.warnings.some((w) => w.includes("barbell"))).toBe(true);
      const item = keptOk.workout.segments[0]!.items![0]!;
      expect(item.type).toBe("weight");
      if (item.type === "weight") {
        const lb = item.prescription!.targetWeightKg! * 2.2046226218;
        expect(Math.abs(lb - Math.round(lb / 2.5) * 2.5)).toBeLessThan(0.01);
      }
    }

    // Newly added avoided movement pattern -> hard error
    const badPattern = parseMapleWorkoutResponse(
      JSON.stringify({
        ervWorkoutImportVersion: 1,
        workouts: [
          {
            id: "gen-2",
            name: "Shoulders",
            segments: [
              { id: "s1", kind: "straight_sets", items: [{ id: "i1", type: "weight", exerciseId: "erv-weight-exercise-db-ohp-v1", prescription: { setCount: 3, targetReps: 8 } }] },
            ],
          },
        ],
      }),
      catalogs,
      { equipment: homeDb, profile, weightLoadUnit: "LB" },
    );
    expect(badPattern.ok).toBe(false);
    if (!badPattern.ok) expect(badPattern.errors.join(" ")).toContain("heavy_overhead");
  });

  it("includes fresh latestCoachReview in workout and plan contexts and omits stale reviews", () => {
    const input = {
      profile: emptyTrainingProfile(),
      snapshot: buildTrainingSnapshot({ weightLogs: [], cardioLogs: [], exercises }),
      equipment: { gymMembership: true, equipment: [], enabledWeightExercisePackIds: [] },
      exercises,
      stretchCatalog: [],
      cardioCatalog: [],
      workouts,
      weightRoutines: [],
      cardioRoutines: [],
      stretchRoutines: [],
    };
    const freshReview = {
      generatedAtEpochSeconds: Math.floor(Date.parse("2026-12-27T12:00:00Z") / 1000),
      periodLabel: "Last 4 weeks",
      weightUnit: "lb" as const,
      model: "maple",
      headline: "Hold bench while recovering.",
      nextWeek: [{ action: "Keep bench at 185 lb.", why: "Soreness." }],
      liftTargets: [
        {
          exerciseId: "erv-weight-exercise-bench-v1",
          name: "Barbell Bench Press",
          trend: "flat" as const,
          next: "185 lb × 3×5",
          why: "Hold.",
          hasNewData: false,
          target: { weight: 185, sets: 3, reps: 5, action: "hold" as const },
        },
      ],
      byExerciseId: new Map(),
      targetsByExerciseId: new Map(),
      isStale: false,
    };

    const wBundle = buildWorkoutAuthoringContext(input, {
      subjectWorkout: workouts[0],
      todayIso: "2026-12-28",
      latestCoachReview: freshReview,
    });
    expect(wBundle.byteLength).toBeLessThan(64 * 1024);
    expect(wBundle.context.latestCoachReview).toMatchObject({
      date: "2026-12-27",
      headline: "Hold bench while recovering.",
      liftTargets: [
        {
          exerciseId: "erv-weight-exercise-bench-v1",
          action: "hold",
          hasNewData: false,
        },
      ],
    });

    const pBundle = buildPlanAuthoringContext(input, null, {
      todayIso: "2026-12-28",
      latestCoachReview: freshReview,
    });
    expect(pBundle.byteLength).toBeLessThan(64 * 1024);
    const planTargets = (pBundle.context.latestCoachReview as { liftTargets: Record<string, unknown>[] }).liftTargets;
    expect(planTargets[0]).not.toHaveProperty("exerciseId");

    const staleBundle = buildWorkoutAuthoringContext(input, {
      subjectWorkout: workouts[0],
      todayIso: "2026-12-28",
      latestCoachReview: { ...freshReview, isStale: true },
    });
    expect(staleBundle.context).not.toHaveProperty("latestCoachReview");
  });
});

import { describe, expect, it } from "vitest";
import { parseBodyWeightLogs } from "./bodyWeight";
import {
  buildBodyWeightTrend,
  buildLiftFacts,
  buildLiftFactsWithMeta,
  buildWeeklySetsByMuscle,
  buildWeeklyTraining,
} from "./coachFacts";
import { lbToKg } from "./fitnessEquipment";
import type { WeightDayLog, WeightSet } from "./trainingHistory";
import type { WeightExercise } from "./weightTraining";
import type { Workout } from "./workoutTraining";

const bench: WeightExercise = {
  id: "bench",
  name: "Bench Press",
  muscleGroup: "chest",
  pushOrPull: "push",
  equipment: "barbell",
};
const squat: WeightExercise = {
  id: "squat",
  name: "Back Squat",
  muscleGroup: "legs",
  pushOrPull: "push",
  equipment: "barbell",
};

function sets(lb: number, reps: number[], rpe?: number): WeightSet[] {
  return reps.map((r) => ({ reps: r, weightKg: lbToKg(lb), rpe: rpe ?? null }));
}

function day(date: string, entries: { exerciseId: string; sets: WeightSet[] }[]): WeightDayLog {
  return { date, workouts: [{ id: date, source: "LIVE", routineName: "Day", entries }] };
}

const plan: Workout = {
  id: "w1",
  name: "Push Day",
  segments: [
    {
      kind: "straight_sets",
      items: [
        {
          type: "weight",
          exerciseId: "bench",
          prescription: { setCount: 3, repRangeMin: 8, repRangeMax: 10, targetWeightKg: lbToKg(185), restBetweenSetsSeconds: 120 },
        },
        {
          type: "weight",
          exerciseId: "squat",
          prescription: { setCount: 3, repRangeMin: 5, repRangeMax: 6 },
        },
      ],
    },
  ],
};

const logs: WeightDayLog[] = [
  day("2026-11-20", [
    { exerciseId: "bench", sets: sets(185, [8, 7, 6], 9.5) },
    { exerciseId: "squat", sets: sets(225, [6, 6, 6]) },
  ]),
  day("2026-11-13", [
    { exerciseId: "bench", sets: sets(185, [8, 8, 6]) },
    { exerciseId: "squat", sets: sets(215, [6, 6, 6]) },
  ]),
  day("2026-11-06", [{ exerciseId: "bench", sets: sets(185, [9, 8, 8]) }]),
];

function facts() {
  return buildLiftFacts({
    weightLogs: logs,
    exercises: [bench, squat],
    workouts: [plan],
    unit: "LB",
    today: "2026-11-24",
    liftLimit: 8,
    sessionsPerLift: 3,
  });
}

describe("buildLiftFacts", () => {
  it("ranks lifts by how often they were done and shows the plan in pounds", () => {
    const [first] = facts();
    expect(first.name).toBe("Bench Press");
    expect(first.planned).toBe("3 × 8–10 @ 185 lb, rest 2:00");
    expect(first.plannedIn).toEqual(["Push Day"]);
    expect(first.recentSessions[0]).toMatchObject({ date: "2026-11-20", sets: "185×8, 185×7, 185×6 lb", avgRpe: 9.5 });
  });

  it("flags a stalled lift that missed its rep target twice and suggests a reset", () => {
    const benchFact = facts()[0];
    expect(benchFact.trend).toBe("down");
    expect(benchFact.flags).toContain("no new best for 2 sessions");
    expect(benchFact.flags).toContain("missed rep target last session (planned 8+)");
    expect(benchFact.flags).toContain("RPE 9.5 last session");
    expect(benchFact.ruleSuggestion).toBe("missed reps twice: drop to about 165 lb and build back up");
  });

  it("adds 10 lb to a lower-body lift that hit the top of its range", () => {
    const squatFact = facts()[1];
    expect(squatFact.trend).toBe("up");
    expect(squatFact.flags).toContain("new best in period");
    expect(squatFact.flags).toContain("hit top of rep range on every set");
    expect(squatFact.ruleSuggestion).toBe("add 10 lb: 235 lb × 5");
  });

  it("marks a lift with one session as new and flags a long gap", () => {
    const [only] = buildLiftFacts({
      weightLogs: [day("2026-10-01", [{ exerciseId: "bench", sets: sets(135, [10, 10]) }])],
      exercises: [bench],
      workouts: [],
      unit: "LB",
      today: "2026-11-24",
      liftLimit: 8,
      sessionsPerLift: 3,
    });
    expect(only.trend).toBe("new");
    expect(only.flags).toContain("last done 54 days ago");
    expect(only.ruleSuggestion).toBe("hold 135 lb and add a rep per set");
  });

  it("respects periodStart when supplied", () => {
    const oldLog = day("2026-08-01", [{ exerciseId: "bench", sets: sets(205, [5, 5, 5]) }]);
    const res = buildLiftFacts({
      weightLogs: [...logs, oldLog],
      exercises: [bench, squat],
      workouts: [plan],
      unit: "LB",
      today: "2026-11-24",
      periodStart: "2026-10-28",
      liftLimit: 8,
      sessionsPerLift: 3,
    });
    expect(res[0].sessionsInPeriod).toBe(3);
    expect(res[0].recentSessions.some((s) => s.date === "2026-08-01")).toBe(false);
  });

  it("holds planned load when no new session was logged since newDataSince", () => {
    const [benchFact] = buildLiftFacts({
      weightLogs: [day("2026-11-18", [{ exerciseId: "bench", sets: sets(180, [10, 10, 10]) }])],
      exercises: [bench],
      workouts: [plan],
      unit: "LB",
      today: "2026-11-24",
      newDataSince: "2026-11-20",
      liftLimit: 8,
      sessionsPerLift: 3,
    });
    expect(benchFact.hasNewData).toBe(false);
    expect(benchFact.flags).toContain("no new session since last review — hold current target");
    expect(benchFact.ruleSuggestion).toBe("no new session logged: hold 185 lb (do not increase or penalize)");
  });

  it("holds planned load when upcoming workout is already progressed ahead of logs", () => {
    const [benchFact] = buildLiftFacts({
      weightLogs: [day("2026-11-22", [{ exerciseId: "bench", sets: sets(175, [10, 10, 10]) }])],
      exercises: [bench],
      workouts: [plan],
      unit: "LB",
      today: "2026-11-24",
      liftLimit: 8,
      sessionsPerLift: 3,
    });
    expect(benchFact.flags).toContain("upcoming workout already progressed to 185 lb");
    expect(benchFact.ruleSuggestion).toBe("hold planned 185 lb until logged");
  });

  it("detects hitTop on top-set plus back-off sets", () => {
    const [squatFact] = buildLiftFacts({
      weightLogs: [
        day("2026-11-22", [
          {
            exerciseId: "squat",
            sets: [
              { reps: 6, weightKg: lbToKg(225) },
              { reps: 6, weightKg: lbToKg(195) },
              { reps: 6, weightKg: lbToKg(195) },
            ],
          },
        ]),
      ],
      exercises: [squat],
      workouts: [plan],
      unit: "LB",
      today: "2026-11-24",
      liftLimit: 8,
      sessionsPerLift: 3,
    });
    expect(squatFact.flags).toContain("hit top of rep range on every set");
    expect(squatFact.ruleSuggestion).toBe("add 10 lb: 235 lb × 5");
  });

  it("suppresses load bump on hitTop when RPE is too high or RIR is far below target", () => {
    const [highRpe] = buildLiftFacts({
      weightLogs: [day("2026-11-22", [{ exerciseId: "squat", sets: sets(225, [6, 6, 6], 9.5) }])],
      exercises: [squat],
      workouts: [plan],
      unit: "LB",
      today: "2026-11-24",
      liftLimit: 8,
      sessionsPerLift: 3,
    });
    expect(highRpe.ruleSuggestion).toBe("hold 225 lb and repeat reps with lower effort before adding weight");

    const rirPlan: Workout = {
      id: "w-rir",
      name: "Strength",
      segments: [
        {
          kind: "straight_sets",
          items: [
            {
              type: "weight",
              exerciseId: "squat",
              prescription: { setCount: 3, repRangeMin: 5, repRangeMax: 6, targetRir: 2 },
            },
          ],
        },
      ],
    };
    const [lowRir] = buildLiftFacts({
      weightLogs: [
        day("2026-11-22", [
          {
            exerciseId: "squat",
            sets: [6, 6, 6].map((reps) => ({ reps, weightKg: lbToKg(225), rir: 0 })),
          },
        ]),
      ],
      exercises: [squat],
      workouts: [rirPlan],
      unit: "LB",
      today: "2026-11-24",
      liftLimit: 8,
      sessionsPerLift: 3,
    });
    expect(lowRir.recentSessions[0]?.avgRir).toBe(0);
    expect(lowRir.ruleSuggestion).toBe("hold 225 lb and repeat reps with lower effort before adding weight");
  });

  it("uses smaller steps for conservative progression and caps light lifts at +2.5 lb", () => {
    const curl: WeightExercise = {
      id: "curl",
      name: "Dumbbell Curl",
      muscleGroup: "arms",
      pushOrPull: "pull",
      equipment: "dumbbell",
    };
    const workouts: Workout[] = [
      {
        id: "w-cons",
        name: "Full Body",
        segments: [
          {
            kind: "straight_sets",
            items: [
              { type: "weight", exerciseId: "squat", prescription: { setCount: 3, repRangeMin: 5, repRangeMax: 6 } },
              { type: "weight", exerciseId: "curl", prescription: { setCount: 3, repRangeMin: 10, repRangeMax: 12 } },
            ],
          },
        ],
      },
    ];
    const [consSquat] = buildLiftFacts({
      weightLogs: [day("2026-11-22", [{ exerciseId: "squat", sets: sets(225, [6, 6, 6]) }])],
      exercises: [squat],
      workouts,
      unit: "LB",
      today: "2026-11-24",
      progressionStyle: "conservative",
      liftLimit: 8,
      sessionsPerLift: 3,
    });
    expect(consSquat.ruleSuggestion).toBe("add 5 lb: 230 lb × 5");

    const [lightCurl] = buildLiftFacts({
      weightLogs: [day("2026-11-22", [{ exerciseId: "curl", sets: sets(25, [12, 12, 12]) }])],
      exercises: [curl],
      workouts,
      unit: "LB",
      today: "2026-11-24",
      progressionStyle: "moderate",
      liftLimit: 8,
      sessionsPerLift: 3,
    });
    expect(lightCurl.ruleSuggestion).toBe("add 2.5 lb: 27.5 lb × 10");
  });

  it("suggests rep progression for bodyweight lifts", () => {
    const pushup: WeightExercise = {
      id: "pushup",
      name: "Push-Up",
      muscleGroup: "chest",
      pushOrPull: "push",
      equipment: "bodyweight",
    };
    const [bw] = buildLiftFacts({
      weightLogs: [day("2026-11-22", [{ exerciseId: "pushup", sets: [{ reps: 10 }, { reps: 10 }, { reps: 10 }] }])],
      exercises: [pushup],
      workouts: [
        {
          id: "w-bw",
          name: "BW Day",
          segments: [
            {
              kind: "straight_sets",
              items: [{ type: "weight", exerciseId: "pushup", prescription: { setCount: 3, repRangeMin: 8, repRangeMax: 12 } }],
            },
          ],
        },
      ],
      unit: "LB",
      today: "2026-11-24",
      liftLimit: 8,
      sessionsPerLift: 3,
    });
    expect(bw.ruleSuggestion).toBe("add reps toward 12 on every set");
  });

  it("records plannedByWorkout when two workouts prescribe different loads or reps", () => {
    const wA: Workout = {
      id: "wa",
      name: "Upper Heavy",
      segments: [
        {
          kind: "straight_sets",
          items: [{ type: "weight", exerciseId: "bench", prescription: { setCount: 3, targetReps: 5, targetWeightKg: lbToKg(205) } }],
        },
      ],
    };
    const wB: Workout = {
      id: "wb",
      name: "Upper Volume",
      segments: [
        {
          kind: "straight_sets",
          items: [{ type: "weight", exerciseId: "bench", prescription: { setCount: 3, repRangeMin: 8, repRangeMax: 12, targetWeightKg: lbToKg(165) } }],
        },
      ],
    };
    const [benchFact] = buildLiftFacts({
      weightLogs: [day("2026-11-22", [{ exerciseId: "bench", sets: sets(205, [5, 5, 5]) }])],
      exercises: [bench],
      workouts: [wA, wB],
      unit: "LB",
      today: "2026-11-24",
      liftLimit: 8,
      sessionsPerLift: 3,
    });
    expect(benchFact.plannedByWorkout).toEqual([
      { workoutName: "Upper Heavy", prescription: "3 × 5 @ 205 lb" },
      { workoutName: "Upper Volume", prescription: "3 × 8–12 @ 165 lb" },
    ]);
  });

  it("excludes warm-up sets from plannedSets and planned text", () => {
    const warmupWorkout: Workout = {
      id: "w-wu",
      name: "Bench Day",
      segments: [
        {
          kind: "straight_sets",
          items: [
            {
              type: "weight",
              exerciseId: "bench",
              prescription: {
                setCount: 5,
                targetReps: 8,
                targetWeightKg: lbToKg(185),
                sets: [
                  { warmup: true, reps: 5, weightKg: lbToKg(95) },
                  { warmup: true, reps: 3, weightKg: lbToKg(135) },
                  { targetReps: 8, targetWeightKg: lbToKg(185) },
                  { targetReps: 8, targetWeightKg: lbToKg(185) },
                  { targetReps: 8, targetWeightKg: lbToKg(185) },
                ],
              },
            },
          ],
        },
      ],
    };
    const { facts: outFacts, meta } = buildLiftFactsWithMeta({
      weightLogs: [day("2026-11-22", [{ exerciseId: "bench", sets: sets(185, [8, 8, 8]) }])],
      exercises: [bench],
      workouts: [warmupWorkout],
      unit: "LB",
      today: "2026-11-24",
      liftLimit: 8,
      sessionsPerLift: 3,
    });
    expect(outFacts[0]?.planned).toBe("3 × 8 @ 185 lb");
    expect(meta[0]?.plannedSets).toBe(3);
  });

  it("populates plannedByWorkout on meta and avoids false plannedAheadOfLogs on DUP splits", () => {
    const wA: Workout = {
      id: "wa",
      name: "Upper Heavy",
      segments: [
        {
          kind: "straight_sets",
          items: [{ type: "weight", exerciseId: "bench", prescription: { setCount: 3, targetReps: 5, targetWeightKg: lbToKg(205) } }],
        },
      ],
    };
    const wB: Workout = {
      id: "wb",
      name: "Upper Volume",
      segments: [
        {
          kind: "straight_sets",
          items: [{ type: "weight", exerciseId: "bench", prescription: { setCount: 3, repRangeMin: 8, repRangeMax: 12, targetWeightKg: lbToKg(165) } }],
        },
      ],
    };
    const { meta } = buildLiftFactsWithMeta({
      weightLogs: [day("2026-11-22", [{ exerciseId: "bench", sets: sets(165, [10, 10, 10]) }])],
      exercises: [bench],
      workouts: [wA, wB],
      unit: "LB",
      today: "2026-11-24",
      liftLimit: 8,
      sessionsPerLift: 3,
    });
    expect(meta[0]?.plannedAheadOfLogs).toBe(false);
    expect(meta[0]?.plannedByWorkout).toEqual([
      {
        workoutId: "wa",
        workoutName: "Upper Heavy",
        plannedWeight: 205,
        plannedSets: 3,
        plannedReps: 5,
        plannedRepRangeMin: null,
        plannedRepRangeMax: null,
        plannedTargetRir: null,
      },
      {
        workoutId: "wb",
        workoutName: "Upper Volume",
        plannedWeight: 165,
        plannedSets: 3,
        plannedReps: 8,
        plannedRepRangeMin: 8,
        plannedRepRangeMax: 12,
        plannedTargetRir: null,
      },
    ]);
  });
});

describe("weekly facts", () => {
  it("counts training days per week against the plan", () => {
    const weekly = buildWeeklyTraining({
      weightLogs: logs,
      cardioLogs: [],
      today: "2026-11-24",
      periodStart: "2026-10-28",
      plannedDaysPerWeek: 4,
    });
    expect(weekly.weeks).toHaveLength(4);
    expect(weekly.weeks[0]).toMatchObject({ weekStart: "2026-11-18", weekEnd: "2026-11-24", trainingDays: 1 });
    expect(weekly.averageTrainingDaysPerWeek).toBe(0.8);
  });

  it("averages sets per muscle group per week", () => {
    const rows = buildWeeklySetsByMuscle({
      weightLogs: logs,
      exercises: [bench, squat],
      today: "2026-11-24",
      periodStart: "2026-10-28",
    });
    expect(rows).toEqual([
      { muscleGroup: "Chest", setsPerWeek: 2.3 },
      { muscleGroup: "Legs", setsPerWeek: 1.5 },
    ]);
  });

  it("ignores logs before periodStart so all-time sets never inflate weekly averages", () => {
    const oldLog = day("2026-08-01", [
      { exerciseId: "bench", sets: sets(185, [8, 8, 8, 8, 8, 8]) },
    ]);
    const rows = buildWeeklySetsByMuscle({
      weightLogs: [...logs, oldLog],
      exercises: [bench, squat],
      today: "2026-11-24",
      periodStart: "2026-10-28",
    });
    expect(rows).toEqual([
      { muscleGroup: "Chest", setsPerWeek: 2.3 },
      { muscleGroup: "Legs", setsPerWeek: 1.5 },
    ]);
  });
});

describe("buildBodyWeightTrend", () => {
  it("reports the latest weight, change and weekly averages in pounds", () => {
    const trend = buildBodyWeightTrend({
      entries: [
        { date: "2026-10-01", weightKg: lbToKg(190) },
        { date: "2026-11-01", weightKg: lbToKg(186) },
        { date: "2026-11-19", weightKg: lbToKg(184) },
        { date: "2026-11-23", weightKg: lbToKg(183) },
      ],
      today: "2026-11-24",
      periodStart: "2026-10-28",
      unit: "LB",
    });
    expect(trend).toMatchObject({
      unit: "lb",
      latest: { date: "2026-11-23", weight: 183 },
      entriesInPeriod: 3,
      changeOverPeriod: -3,
    });
    expect(trend?.weeklyAverages[0]).toEqual({ weekEnd: "2026-11-24", average: 183.5, entries: 2 });
  });

  it("returns null when nothing was logged in the period", () => {
    expect(
      buildBodyWeightTrend({ entries: [], today: "2026-11-24", periodStart: null, unit: "LB" }),
    ).toBeNull();
  });
});

describe("parseBodyWeightLogs", () => {
  it("reads weights from body tracker day logs only", () => {
    const parsed = parseBodyWeightLogs([
      { event_id: "1", d_tag: "erv/body_tracker/2026-11-23", ciphertext: "", plaintext: JSON.stringify({ date: "2026-11-23", weightKg: 83 }) },
      { event_id: "2", d_tag: "erv/body_tracker/2026-11-22", ciphertext: "", plaintext: JSON.stringify({ date: "2026-11-22", weightKg: null }) },
      { event_id: "3", d_tag: "erv/body_tracker/settings", ciphertext: "", plaintext: "{}" },
    ]);
    expect(parsed).toEqual([{ date: "2026-11-23", weightKg: 83 }]);
  });
});

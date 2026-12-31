import { describe, expect, it } from "vitest";
import { buildAnalysisContext } from "./aiContext";
import {
  coachWeekLabel,
  coachWeeklyDTag,
  hasRecentTraining,
  hasWeeklyUpdate,
  lastCompletedWeek,
  weeklyBundleInput,
  weeklyUpdatesFromRecords,
} from "./coachWeekly";
import type { TrainingContextBundleInput } from "./trainingContextBundle";
import type { WeightDayLog } from "./trainingHistory";
import { emptyTrainingProfile } from "./trainingProfile";
import { buildTrainingSnapshot } from "./trainingSnapshot";

function day(date: string): WeightDayLog {
  return {
    date,
    workouts: [
      {
        id: `s-${date}`,
        source: "LIVE",
        routineName: "Push Day",
        entries: [{ exerciseId: "bench", sets: [{ reps: 8, weightKg: 80 }] }],
      },
    ],
  };
}

function input(weightLogs: WeightDayLog[]): TrainingContextBundleInput {
  return {
    profile: emptyTrainingProfile(),
    snapshot: buildTrainingSnapshot({ weightLogs, cardioLogs: [], exercises: [], computedAtMs: 0 }),
    equipment: { gymMembership: true, equipment: [], enabledWeightExercisePackIds: [] },
    exercises: [],
    stretchCatalog: [],
    cardioCatalog: [],
    workouts: [],
    weightRoutines: [],
    cardioRoutines: [],
    stretchRoutines: [],
    weightLogs,
    cardioLogs: [],
    bodyWeights: [
      { date: "2026-11-20", weightKg: 90 },
      { date: "2026-11-25", weightKg: 89 },
    ],
  };
}

describe("lastCompletedWeek", () => {
  it("is the Monday to Sunday week before today", () => {
    // 2026-11-25 is a Wednesday.
    expect(lastCompletedWeek("2026-11-25")).toEqual({ weekStart: "2026-11-16", weekEnd: "2026-11-22" });
  });

  it("on a Monday is the week that ended yesterday", () => {
    expect(lastCompletedWeek("2026-11-23")).toEqual({ weekStart: "2026-11-16", weekEnd: "2026-11-22" });
  });

  it("on a Sunday is still the week before, since today is not over", () => {
    expect(lastCompletedWeek("2026-11-29")).toEqual({ weekStart: "2026-11-16", weekEnd: "2026-11-22" });
  });

  it("labels the week in short dates", () => {
    expect(coachWeekLabel({ weekStart: "2026-11-30", weekEnd: "2026-12-06" })).toBe("Nov 30 to Dec 6");
  });
});

describe("weeklyBundleInput", () => {
  const week = { weekStart: "2026-11-16", weekEnd: "2026-11-22" };

  it("drops logs and weights after the reviewed Sunday", () => {
    const result = weeklyBundleInput(input([day("2026-11-18"), day("2026-11-24")]), week);
    expect(result.weightLogs?.map((log) => log.date)).toEqual(["2026-11-18"]);
    expect(result.bodyWeights?.map((entry) => entry.date)).toEqual(["2026-11-20"]);
  });

  it("puts the reviewed week first in weeklyTraining", () => {
    const result = weeklyBundleInput(input([day("2026-11-18"), day("2026-11-10")]), week);
    const context = buildAnalysisContext(result, {
      contextLevel: "STANDARD",
      periodWeeks: 4,
      todayIso: week.weekEnd,
    }).context as { weeklyTraining: { weeks: { weekStart: string; strengthSessions: number }[] } };
    expect(context.weeklyTraining.weeks[0]).toMatchObject({ weekStart: "2026-11-16", strengthSessions: 1 });
    expect(context.weeklyTraining.weeks).toHaveLength(4);
  });

  it("knows when there is nothing recent to review", () => {
    expect(hasRecentTraining(input([day("2026-09-01")]), week)).toBe(false);
    expect(hasRecentTraining(input([day("2026-10-27")]), week)).toBe(true);
  });

  it("drops logs older than the 4-week window so weeklySetsByMuscle is not inflated", () => {
    const base = input([day("2026-08-15"), day("2026-08-22"), day("2026-11-18")]);
    base.exercises = [
      { id: "bench", name: "Bench Press", muscleGroup: "chest", pushOrPull: "push", equipment: "barbell" },
    ];
    const result = weeklyBundleInput(base, week);
    expect(result.weightLogs?.map((log) => log.date)).toEqual(["2026-11-18"]);
    const context = buildAnalysisContext(result, {
      contextLevel: "STANDARD",
      periodWeeks: 4,
      todayIso: week.weekEnd,
    }).context as { weeklySetsByMuscle: { muscleGroup: string; setsPerWeek: number }[] };
    expect(context.weeklySetsByMuscle).toEqual([{ muscleGroup: "Chest", setsPerWeek: 0.3 }]);
  });
});

describe("weeklyUpdatesFromRecords", () => {
  it("lists readable weekly records newest first and skips others", () => {
    const payload = (headline: string) =>
      JSON.stringify({ review: { headline }, kind: "weekly", weekStart: "x" });
    const records = [
      { event_id: "1", ciphertext: "", d_tag: coachWeeklyDTag("2026-11-09"), plaintext: payload("Older") },
      { event_id: "2", ciphertext: "", d_tag: coachWeeklyDTag("2026-11-16"), plaintext: payload("Newer") },
      { event_id: "3", ciphertext: "", d_tag: "erv/coach/review", plaintext: payload("Latest") },
      { event_id: "4", ciphertext: "", d_tag: coachWeeklyDTag("2026-11-02"), plaintext: "not json" },
    ];
    const updates = weeklyUpdatesFromRecords(records);
    expect(updates.map((update) => update.payload.review.headline)).toEqual(["Newer", "Older"]);
    expect(hasWeeklyUpdate(records, "2026-11-16")).toBe(true);
    expect(hasWeeklyUpdate(records, "2026-11-23")).toBe(false);
  });
});

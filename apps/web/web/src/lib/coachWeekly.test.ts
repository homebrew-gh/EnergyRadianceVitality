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

  it("preserves activeProgram and accepts explicit prior weekly review without leaking IDs", () => {
    const workoutId = "22222222-3333-4444-5555-666666666666";
    const programId = "bbbbbbbb-cccc-dddd-eeee-ffffffffffff";
    const base = input([day("2026-11-18")]);
    base.workouts = [{ id: workoutId, name: "Push Day", segments: [] }];
    base.activeProgram = {
      id: programId,
      name: "PPL",
      createdAtEpochSeconds: 1,
      lastModifiedEpochSeconds: 1,
      weeklySchedule: [{ dayOfWeek: 1, blocks: [{ id: "b1", kind: "workout", workoutId }] }],
    };
    const week = { weekStart: "2026-11-16", weekEnd: "2026-11-22" };
    const bundled = weeklyBundleInput(base, week);
    expect(bundled.activeProgram?.id).toBe(programId);

    const prior = {
      ervCoachReviewVersion: 1,
      generatedAtEpochSeconds: Math.floor(Date.parse("2026-11-16T08:00:00Z") / 1000),
      periodLabel: "Week of Nov 9 to Nov 15",
      periodStart: "2026-11-09",
      periodEnd: "2026-11-15",
      weightUnit: "lb" as const,
      model: "maple",
      promptVersion: "5",
      kind: "weekly" as const,
      weekStart: "2026-11-09",
      liftTargets: [],
      review: {
        headline: "Consistent week; hold bench.",
        status: { consistency: "on_track" as const, progress: "flat" as const, recovery: "ok" as const },
        lifts: [{ name: "Bench Press", trend: "flat" as const, next: "185 lb × 3×8", why: "Steady." }],
        nextWeek: [{ action: "Repeat 185 lb on Push Day.", why: "Build reps." }],
        wins: [],
        watchOuts: [],
        bodyWeight: null,
        confidence: "medium" as const,
        missingData: null,
      },
    };
    const { context, json } = buildAnalysisContext(bundled, {
      contextLevel: "STANDARD",
      periodWeeks: 4,
      todayIso: week.weekEnd,
      previousReview: prior,
    });
    expect(context.activeProgram).toMatchObject({ name: "PPL" });
    expect(context.previousReview).toMatchObject({
      date: "2026-11-15",
      headline: "Consistent week; hold bench.",
    });
    expect(json).not.toContain(workoutId);
    expect(json).not.toContain(programId);
  });
});

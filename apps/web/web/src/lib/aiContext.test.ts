import { describe, expect, it } from "vitest";
import { buildAnalysisContext, loadInUnit, profileForReview, setDetail } from "./aiContext";
import { lbToKg } from "./fitnessEquipment";
import type { TrainingContextBundleInput } from "./trainingContextBundle";
import type { WeightDayLog } from "./trainingHistory";
import { emptyTrainingProfile } from "./trainingProfile";
import { buildTrainingSnapshot } from "./trainingSnapshot";
import type { WeightExercise } from "./weightTraining";

const bench: WeightExercise = {
  id: "erv-weight-exercise-bench-press",
  name: "Bench Press",
  muscleGroup: "chest",
  pushOrPull: "push",
  equipment: "barbell",
};

const logs: WeightDayLog[] = [
  {
    date: "2026-11-20",
    workouts: [
      {
        id: "s1",
        source: "LIVE",
        routineName: "Push Day",
        entries: [
          {
            exerciseId: bench.id,
            sets: [
              { reps: 8, weightKg: lbToKg(185) },
              { reps: 7, weightKg: lbToKg(185) },
            ],
          },
        ],
      },
    ],
  },
];

function input(): TrainingContextBundleInput {
  const profile = {
    ...emptyTrainingProfile(),
    primaryGoal: "hypertrophy" as const,
    stylePresetIds: ["hypertrophy_bodybuilding"],
  };
  return {
    profile,
    snapshot: buildTrainingSnapshot({
      weightLogs: logs,
      cardioLogs: [],
      exercises: [bench],
      computedAtMs: Date.parse("2026-11-24T12:00:00Z"),
    }),
    equipment: { gymMembership: true, equipment: [], enabledWeightExercisePackIds: [] },
    exercises: [bench],
    stretchCatalog: [],
    cardioCatalog: [],
    workouts: [],
    weightRoutines: [],
    cardioRoutines: [],
    stretchRoutines: [],
    weightLogs: logs,
    cardioLogs: [],
    equipmentUnit: "LB",
  };
}

describe("loadInUnit", () => {
  it("rounds stored kilograms back to whole pounds", () => {
    expect(loadInUnit(lbToKg(185), "LB")).toBe(185);
    expect(loadInUnit(lbToKg(102.5), "LB")).toBe(102.5);
    expect(loadInUnit(100, "KG")).toBe(100);
  });
});

describe("setDetail", () => {
  it("lists each set in pounds", () => {
    expect(
      setDetail(
        [
          { reps: 8, weightKg: lbToKg(185) },
          { reps: 6, weightKg: lbToKg(185) },
        ],
        "LB",
      ),
    ).toBe("185×8, 185×6 lb");
  });

  it("leaves bodyweight sets without a unit", () => {
    expect(setDetail([{ reps: 12 }, { reps: 10 }], "LB")).toBe("12 reps, 10 reps");
  });
});

describe("profileForReview", () => {
  it("sends labels and style hints instead of codes", () => {
    const profile = profileForReview(input().profile);
    expect(profile?.primaryGoal).not.toBe("hypertrophy_bodybuilding");
    const styles = profile?.trainingStyles as { name: string; coachingHints: string[] }[];
    expect(styles[0].coachingHints.length).toBeGreaterThan(0);
  });

  it("returns null for a blank profile", () => {
    expect(profileForReview(emptyTrainingProfile())).toBeNull();
  });
});

describe("buildAnalysisContext", () => {
  it("never sends kilogram fields when the athlete uses pounds", () => {
    const { context, json } = buildAnalysisContext(input(), {
      contextLevel: "FULL",
      periodWeeks: 4,
    });
    expect(json).not.toMatch(/Kg"/);
    expect(json).not.toMatch(/\bkg\b/);
    expect(context.units).toEqual({ weight: "lb", distance: "mi" });
    expect(context.today).toBe("2026-11-24");
    expect(context.periodStart).toBe("2026-10-28");
    expect(context.snapshot).not.toHaveProperty("workingWeights");
    const lifts = context.liftTrends as { name: string; recentSessions: { sets: string }[] }[];
    expect(lifts[0].name).toBe("Bench Press");
    expect(lifts[0].recentSessions[0].sets).toBe("185×8, 185×7 lb");
  });

  it("sends a short heart-rate note when there is no heart-rate data", () => {
    const { context } = buildAnalysisContext(input(), { contextLevel: "STANDARD", periodWeeks: 4 });
    expect(context.progressionGuardrails).toMatchObject({
      heartRate: "No heart-rate data in this period.",
    });
  });

  it("keeps liftGuardrails out of wire JSON while preserving metadata client-side", () => {
    const { context, json, liftGuardrails } = buildAnalysisContext(input(), {
      contextLevel: "STANDARD",
      periodWeeks: 4,
      newDataSince: "2026-11-22",
    });
    expect(context).not.toHaveProperty("liftGuardrails");
    expect(json).not.toMatch(/Kg"/);
    expect(json).not.toMatch(/\bkg\b/);
    expect(json).not.toMatch(/\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b/i);
    expect(json).not.toContain(bench.id);
    expect(liftGuardrails).toHaveLength(1);
    expect(liftGuardrails[0]).toMatchObject({
      exerciseId: bench.id,
      name: "Bench Press",
      hasNewData: false,
      lastLoggedWeight: 185,
    });
  });

  it("includes activeProgram using names only without UUIDs", () => {
    const workoutId = "11111111-2222-3333-4444-555555555555";
    const programId = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
    const { context, json } = buildAnalysisContext(
      {
        ...input(),
        workouts: [{ id: workoutId, name: "Upper A", segments: [] }],
        activeProgram: {
          id: programId,
          name: "Upper / Lower",
          createdAtEpochSeconds: 1,
          lastModifiedEpochSeconds: 1,
          weeklySchedule: [
            { dayOfWeek: 1, blocks: [{ id: "b1", kind: "workout", workoutId }] },
            { dayOfWeek: 2, blocks: [] },
            { dayOfWeek: 3, blocks: [] },
            { dayOfWeek: 4, blocks: [{ id: "b2", kind: "workout", title: "Lower A" }] },
            { dayOfWeek: 5, blocks: [] },
            { dayOfWeek: 6, blocks: [] },
            { dayOfWeek: 7, blocks: [] },
          ],
        },
      },
      { contextLevel: "STANDARD", periodWeeks: 4 },
    );
    expect(context.activeProgram).toMatchObject({
      name: "Upper / Lower",
      days: expect.arrayContaining([
        { day: "Monday", workouts: ["Upper A"] },
        { day: "Thursday", workouts: ["Lower A"] },
      ]),
    });
    expect(json).not.toContain(workoutId);
    expect(json).not.toContain(programId);
  });

  it("handles previousReview auto-discovery, recency bounds, explicit null, and unit conversion purity", () => {
    const makePayload = (periodEnd: string, weightUnit: "lb" | "kg" = "lb") => ({
      ervCoachReviewVersion: 1,
      generatedAtEpochSeconds: Math.floor(Date.parse(`${periodEnd}T12:00:00Z`) / 1000),
      periodLabel: "Last 4 weeks",
      periodStart: "2026-10-20",
      periodEnd,
      weightUnit,
      model: "maple",
      promptVersion: "5",
      kind: "review" as const,
      weekStart: null,
      liftTargets: [],
      review: {
        headline: weightUnit === "kg" ? "Bench moved to 85 kg." : "Bench stayed solid at 185 lb.",
        status: { consistency: "on_track" as const, progress: "improving" as const, recovery: "ok" as const },
        lifts: [
          {
            name: "Bench Press",
            trend: "up" as const,
            next: weightUnit === "kg" ? "85 kg × 3×8" : "185 lb × 3×8",
            why: "Hit reps.",
            target: {
              weight: weightUnit === "kg" ? 85 : 185,
              sets: 3,
              reps: 8,
              action: "progress" as const,
            },
          },
        ],
        nextWeek: [
          { action: weightUnit === "kg" ? "Push bench to 87.5 kg." : "Add 5 lb to bench.", why: "Ready." },
        ],
        wins: [],
        watchOuts: [],
        bodyWeight: null,
        confidence: "high" as const,
        missingData: null,
      },
    });

    const record = (payload: unknown) => [
      { event_id: "r1", ciphertext: "", d_tag: "erv/coach/review", plaintext: JSON.stringify(payload) },
    ];

    // Auto-discovered when periodEnd < today
    const auto = buildAnalysisContext(
      { ...input(), wellnessRecords: record(makePayload("2026-11-17")) },
      { contextLevel: "STANDARD", periodWeeks: 4 },
    );
    expect(auto.context.previousReview).toMatchObject({
      date: "2026-11-17",
      periodLabel: "Last 4 weeks",
      headline: "Bench stayed solid at 185 lb.",
    });

    // Excluded when periodEnd === today
    const sameDay = buildAnalysisContext(
      { ...input(), wellnessRecords: record(makePayload("2026-11-24")) },
      { contextLevel: "STANDARD", periodWeeks: 4 },
    );
    expect(sameDay.context).not.toHaveProperty("previousReview");

    // Excluded when > 60 days old
    const stale = buildAnalysisContext(
      { ...input(), wellnessRecords: record(makePayload("2026-09-01")) },
      { contextLevel: "STANDARD", periodWeeks: 4 },
    );
    expect(stale.context).not.toHaveProperty("previousReview");

    // Suppressed when explicit previousReview: null
    const suppressed = buildAnalysisContext(
      { ...input(), wellnessRecords: record(makePayload("2026-11-17")) },
      { contextLevel: "STANDARD", periodWeeks: 4, previousReview: null },
    );
    expect(suppressed.context).not.toHaveProperty("previousReview");

    // Converted unit purity: prior kg review inside LB analysis leaves zero \bkg\b tokens
    const converted = buildAnalysisContext(
      { ...input(), wellnessRecords: record(makePayload("2026-11-17", "kg")) },
      { contextLevel: "STANDARD", periodWeeks: 4 },
    );
    expect(converted.json).not.toMatch(/Kg"/);
    expect(converted.json).not.toMatch(/\bkg\b/i);
    const prev = converted.context.previousReview as { lifts: { next: string }[] };
    expect(prev.lifts[0]?.next).toBe("187.5 lb × 3×8");
  });
});

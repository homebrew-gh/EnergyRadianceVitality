import { describe, expect, it } from "vitest";
import {
  applyCoachTargetToPrescription,
  evaluateBuilderCoachChecks,
  parseCoachTargetPrescription,
  parseLatestCoachReview,
} from "./coachBuilderSignals";
import { COACH_REVIEW_D_TAG } from "./coachReviewSync";
import { lbToKg } from "./fitnessEquipment";
import { emptyTrainingProfile } from "./trainingProfile";
import type { Workout } from "./workoutTraining";

const exercises = [
  { id: "ex-bench", name: "Barbell Bench Press", muscleGroup: "Chest", pushOrPull: "push" as const, equipment: "barbell" },
  { id: "ex-ohp", name: "Barbell Overhead Press", muscleGroup: "Shoulders", pushOrPull: "push" as const, equipment: "barbell" },
  { id: "ex-db-row", name: "Dumbbell Row", muscleGroup: "Back", pushOrPull: "pull" as const, equipment: "dumbbell" },
];

describe("coachBuilderSignals", () => {
  it("parses latest coach review lift targets and marks stale reviews after 10 days", () => {
    const nowSec = 1_700_000_000;
    const records = [
      {
        event_id: "ev1",
        d_tag: COACH_REVIEW_D_TAG,
        created_at: nowSec - 2 * 86400,
        ciphertext: "",
        plaintext: JSON.stringify({
          generatedAtEpochSeconds: nowSec - 2 * 86400,
          periodLabel: "Last 4 Weeks",
          weightUnit: "lb",
          model: "agent-coach",
          review: {
            headline: "Bench moving up steadily.",
            status: { consistency: "on_track", progress: "improving", recovery: "ok" },
            lifts: [{ name: "Barbell Bench Press", trend: "up", next: "185 × 8, 8, 8", why: "Hit 180 for 3x8" }],
            nextWeek: [{ action: "Add 5 lb on bench", why: "Hit all reps" }],
            wins: [],
            watchOuts: [],
            bodyWeight: null,
            confidence: "high",
            missingData: null,
          },
          liftTargets: [
            { exerciseId: "ex-bench", name: "Barbell Bench Press", trend: "up", next: "185 × 8, 8, 8", why: "Hit 180 for 3x8" },
          ],
        }),
      },
    ];

    const fresh = parseLatestCoachReview(records, exercises, nowSec * 1000);
    expect(fresh).not.toBeNull();
    expect(fresh?.isStale).toBe(false);
    expect(fresh?.byExerciseId.get("ex-bench")?.next).toBe("185 × 8, 8, 8");

    const stale = parseLatestCoachReview(records, exercises, (nowSec + 12 * 86400) * 1000);
    expect(stale?.isStale).toBe(true);
  });

  it("parses common coach target prescription strings", () => {
    const comma = parseCoachTargetPrescription("185 × 8, 8, 8", "lb");
    expect(comma?.setCount).toBe(3);
    expect(comma?.targetReps).toBe(8);
    expect(comma?.weightKg).toBeCloseTo(lbToKg(185), 3);

    const setsReps = parseCoachTargetPrescription("80 kg x 4x5", "lb");
    expect(setsReps?.setCount).toBe(4);
    expect(setsReps?.targetReps).toBe(5);
    expect(setsReps?.weightKg).toBeCloseTo(80, 3);

    const range = parseCoachTargetPrescription("135 x 3x8-10", "lb");
    expect(range?.setCount).toBe(3);
    expect(range?.repRangeMin).toBe(8);
    expect(range?.repRangeMax).toBe(10);

    const bw = parseCoachTargetPrescription("Bodyweight × 12, 12, 12", "lb");
    expect(bw?.weightKg).toBeNull();
    expect(bw?.setCount).toBe(3);
    expect(bw?.targetReps).toBe(12);
  });

  it("applies coach target while preserving leading warm-up sets", () => {
    const updated = applyCoachTargetToPrescription(
      {
        mode: "straight",
        setCount: 4,
        targetReps: 5,
        targetWeightKg: lbToKg(180),
        sets: [
          { warmup: true, reps: 5, targetReps: 5, weightKg: lbToKg(95), targetWeightKg: lbToKg(95) },
          { reps: 5, targetReps: 5, weightKg: lbToKg(180), targetWeightKg: lbToKg(180) },
          { reps: 5, targetReps: 5, weightKg: lbToKg(180), targetWeightKg: lbToKg(180) },
          { reps: 5, targetReps: 5, weightKg: lbToKg(180), targetWeightKg: lbToKg(180) },
        ],
      },
      { weightKg: lbToKg(185), targetReps: 8, repRangeMin: null, repRangeMax: null, setCount: 3 },
      "LB",
    );

    expect(updated.setCount).toBe(4);
    expect(updated.sets?.[0]?.warmup).toBe(true);
    expect(updated.sets?.[0]?.weightKg).toBeCloseTo(lbToKg(95), 2);
    expect(updated.sets?.slice(1).every((s) => s.targetReps === 8 && !s.warmup)).toBe(true);
    expect(updated.targetWeightKg).toBeCloseTo(lbToKg(185), 2);
  });

  it("flags home equipment, avoided patterns, and long session duration", () => {
    const workout: Workout = {
      id: "w1",
      name: "Upper",
      segments: [
        {
          id: "s1",
          kind: "straight_sets",
          title: "Main",
          items: [
            {
              id: "i1",
              type: "weight",
              exerciseId: "ex-ohp",
              prescription: { mode: "straight", setCount: 10, targetReps: 5, restBetweenSetsSeconds: 180 },
            },
          ],
        },
      ],
    };

    const result = evaluateBuilderCoachChecks(workout, {
      exercises,
      stretchCatalog: [],
      cardioCatalog: [],
      equipment: [{ id: "eq1", name: "Adjustable Dumbbells", catalogKind: "DUMBBELLS", modalities: ["WEIGHT_TRAINING"] }],
      gymMembership: false,
      enabledWeightExercisePackIds: [],
      profile: {
        ...emptyTrainingProfile(),
        avoidMovementPatterns: ["heavy_overhead"],
        typicalSessionMinutes: 15,
      },
    });

    expect(result.errors).toEqual([]);
    const messages = result.warnings.map((w) => w.message).join(" | ");
    expect(messages).toContain("barbell equipment");
    expect(messages).toContain("heavy_overhead");
    expect(messages).toContain("typical 15 min session");
  });
});

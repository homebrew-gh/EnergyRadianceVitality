import { describe, expect, it } from "vitest";
import {
  applyCoachTargetToPrescription,
  evaluateBuilderCoachChecks,
  parseCoachTargetPrescription,
  parseLatestCoachReview,
  pickCoachTargetForWorkoutItem,
  resolveCoachTarget,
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

    const setsFirst = parseCoachTargetPrescription("3 × 8 @ 185 lb", "lb");
    expect(setsFirst).toMatchObject({ setCount: 3, targetReps: 8, repRangeMin: null, repRangeMax: null });
    expect(setsFirst?.weightKg).toBeCloseTo(lbToKg(185), 3);

    const setsFirstRange = parseCoachTargetPrescription("3 × 8–10 @ 185 lb", "lb");
    expect(setsFirstRange).toMatchObject({ setCount: 3, targetReps: 8, repRangeMin: 8, repRangeMax: 10 });
    expect(setsFirstRange?.weightKg).toBeCloseTo(lbToKg(185), 3);

    const holdPrefix = parseCoachTargetPrescription("Hold 185 lb × 8, 8, 8", "lb");
    expect(holdPrefix).toMatchObject({ setCount: 3, targetReps: 8, perSetReps: [8, 8, 8] });
    expect(holdPrefix?.weightKg).toBeCloseTo(lbToKg(185), 3);

    const dropPrefix = parseCoachTargetPrescription("Drop to about 165 lb × 8, 8, 8", "lb");
    expect(dropPrefix).toMatchObject({ setCount: 3, targetReps: 8, perSetReps: [8, 8, 8] });
    expect(dropPrefix?.weightKg).toBeCloseTo(lbToKg(165), 3);

    const trailingLb = parseCoachTargetPrescription("185 × 8, 8, 8 lb", "kg");
    expect(trailingLb).toMatchObject({ setCount: 3, targetReps: 8, perSetReps: [8, 8, 8] });
    expect(trailingLb?.weightKg).toBeCloseTo(lbToKg(185), 3);

    const trailingKg = parseCoachTargetPrescription("80 × 8, 8, 8 kg", "lb");
    expect(trailingKg).toMatchObject({ setCount: 3, targetReps: 8, perSetReps: [8, 8, 8] });
    expect(trailingKg?.weightKg).toBeCloseTo(80, 3);

    const varying = parseCoachTargetPrescription("185 × 9, 8, 8", "lb");
    expect(varying).toMatchObject({
      setCount: 3,
      targetReps: 9,
      repRangeMin: null,
      repRangeMax: null,
      perSetReps: [9, 8, 8],
    });

    const bwSetsFirst = parseCoachTargetPrescription("3 × 12 bodyweight", "lb");
    expect(bwSetsFirst).toMatchObject({ weightKg: null, setCount: 3, targetReps: 12 });

    const rpeStripped = parseCoachTargetPrescription("185 lb × 8, 8, 8 @ RPE 8 (clean reps)", "lb");
    expect(rpeStripped).toMatchObject({ setCount: 3, targetReps: 8, perSetReps: [8, 8, 8] });
    expect(rpeStripped?.weightKg).toBeCloseTo(lbToKg(185), 3);

    const explicitSets = parseCoachTargetPrescription("135 × 10 × 4 sets", "lb");
    expect(explicitSets).toMatchObject({ setCount: 4, targetReps: 10 });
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

  it("preserves matching rep ranges, clears out-of-range ones, and writes varying per-set reps", () => {
    const base = {
      mode: "straight" as const,
      setCount: 3,
      targetReps: 8,
      repRangeMin: 8,
      repRangeMax: 10,
      targetWeightKg: lbToKg(180),
    };

    const kept = applyCoachTargetToPrescription(
      base,
      parseCoachTargetPrescription("185 × 8, 8, 8", "lb")!,
      "LB",
    );
    expect(kept.repRangeMin).toBe(8);
    expect(kept.repRangeMax).toBe(10);
    expect(kept.targetWeightKg).toBeCloseTo(lbToKg(185), 2);

    const cleared = applyCoachTargetToPrescription(
      base,
      parseCoachTargetPrescription("205 × 5, 5, 5", "lb")!,
      "LB",
    );
    expect(cleared.repRangeMin).toBeUndefined();
    expect(cleared.repRangeMax).toBeUndefined();
    expect(cleared.targetReps).toBe(5);

    const varying = applyCoachTargetToPrescription(
      {
        ...base,
        sets: [
          { warmup: true, reps: 5, targetReps: 5, weightKg: lbToKg(95), targetWeightKg: lbToKg(95) },
          { reps: 8, targetReps: 8, weightKg: lbToKg(180), targetWeightKg: lbToKg(180) },
          { reps: 8, targetReps: 8, weightKg: lbToKg(180), targetWeightKg: lbToKg(180) },
          { reps: 8, targetReps: 8, weightKg: lbToKg(180), targetWeightKg: lbToKg(180) },
        ],
      },
      parseCoachTargetPrescription("185 × 9, 8, 8", "lb")!,
      "LB",
    );
    expect(varying.repRangeMin).toBe(8);
    expect(varying.repRangeMax).toBe(10);
    expect(varying.sets?.[0]?.warmup).toBe(true);
    expect(varying.sets?.slice(1).map((s) => s.targetReps)).toEqual([9, 8, 8]);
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

  it("prefers structured target metadata in resolveCoachTarget and writes RIR and duration", () => {
    const resolved = resolveCoachTarget(
      {
        exerciseId: "ex-bench",
        name: "Barbell Bench Press",
        trend: "up",
        next: "unparseable advisory note",
        why: "Hit all reps.",
        target: {
          weight: 190,
          sets: 3,
          reps: 8,
          repRangeMin: 8,
          repRangeMax: 10,
          perSetReps: [9, 8, 8],
          rir: 2,
          action: "progress",
        },
      },
      "lb",
    );
    expect(resolved).toMatchObject({
      setCount: 3,
      targetReps: 8,
      repRangeMin: 8,
      repRangeMax: 10,
      perSetReps: [9, 8, 8],
      targetRir: 2,
    });
    expect(resolved?.weightKg).toBeCloseTo(lbToKg(190), 3);

    const applied = applyCoachTargetToPrescription(
      { mode: "straight", setCount: 3, targetReps: 8, targetWeightKg: lbToKg(185) },
      resolved!,
      "LB",
    );
    expect(applied.targetRir).toBe(2);
    expect(applied.repRangeMin).toBe(8);
    expect(applied.repRangeMax).toBe(10);
    expect(applied.sets?.map((s) => s.targetReps)).toEqual([9, 8, 8]);
    expect(applied.sets?.every((s) => s.rir === 2)).toBe(true);

    const timed = resolveCoachTarget(
      {
        exerciseId: "ex-plank",
        name: "Plank",
        trend: "flat",
        next: "Bodyweight × 60s",
        why: "Build hold time.",
        target: { weight: null, sets: 3, durationSeconds: 60, action: "hold" },
      },
      "lb",
    );
    expect(timed).toMatchObject({ weightKg: null, setCount: 3, targetReps: null, durationSeconds: 60 });
    const timedApplied = applyCoachTargetToPrescription({ setCount: 3 }, timed!, "LB");
    expect(timedApplied.durationSeconds).toBe(60);
    expect(timedApplied.setCount).toBe(3);

    const fallback = resolveCoachTarget(
      {
        exerciseId: "ex-bench",
        name: "Barbell Bench Press",
        trend: "flat",
        next: "185 × 8, 8, 8",
        why: "Legacy review.",
      },
      "lb",
    );
    expect(fallback).toMatchObject({ setCount: 3, targetReps: 8, perSetReps: [8, 8, 8] });
    expect(fallback?.weightKg).toBeCloseTo(lbToKg(185), 3);
  });

  it("preserves multiple DUP targets in targetsByExerciseId and matches per workout", () => {
    const nowSec = 1_700_000_000;
    const records = [
      {
        event_id: "ev-dup",
        d_tag: COACH_REVIEW_D_TAG,
        created_at: nowSec,
        ciphertext: "",
        plaintext: JSON.stringify({
          generatedAtEpochSeconds: nowSec,
          periodLabel: "Last 4 Weeks",
          weightUnit: "lb",
          model: "maple",
          review: {
            headline: "DUP bench targets.",
            status: { consistency: "on_track", progress: "improving", recovery: "ok" },
            lifts: [
              {
                name: "Barbell Bench Press",
                trend: "up",
                next: "210 × 3×5",
                why: "Heavy day.",
                target: { weight: 210, sets: 3, reps: 5, action: "progress", workoutName: "Upper Heavy" },
              },
              {
                name: "Barbell Bench Press",
                trend: "up",
                next: "170 × 3×8–12",
                why: "Volume day.",
                target: { weight: 170, sets: 3, reps: 8, repRangeMin: 8, repRangeMax: 12, action: "progress", workoutName: "Upper Volume" },
              },
            ],
            nextWeek: [{ action: "Hit both days.", why: "Consistent." }],
            wins: [],
            watchOuts: [],
            bodyWeight: null,
            confidence: "high",
            missingData: null,
          },
        }),
      },
    ];
    const parsed = parseLatestCoachReview(records, exercises, nowSec * 1000);
    const dupTargets = parsed?.targetsByExerciseId.get("ex-bench") ?? [];
    expect(dupTargets).toHaveLength(2);

    const heavyMatch = pickCoachTargetForWorkoutItem({
      candidates: dupTargets,
      workoutName: "Upper Heavy",
      prescription: { setCount: 3, targetReps: 5, targetWeightKg: lbToKg(205) },
      supportsWeight: true,
      weightUnit: "lb",
    });
    expect(heavyMatch.kind).toBe("matched");
    if (heavyMatch.kind === "matched") {
      expect(heavyMatch.scopedByWorkoutName).toBe(true);
      expect(heavyMatch.target.next).toBe("210 × 3×5");
    }

    const excluded = pickCoachTargetForWorkoutItem({
      candidates: [dupTargets[0]!],
      workoutName: "Upper Volume",
      prescription: { setCount: 3, repRangeMin: 8, repRangeMax: 12, targetWeightKg: lbToKg(165) },
      supportsWeight: true,
      weightUnit: "lb",
    });
    expect(excluded.kind).toBe("excluded_other_workout");

    const implicitMismatch = pickCoachTargetForWorkoutItem({
      candidates: [
        {
          exerciseId: "ex-bench",
          name: "Barbell Bench Press",
          trend: "up",
          next: "210 × 3×5",
          why: "Unscoped heavy bump.",
          target: { weight: 210, sets: 3, reps: 5, action: "progress" },
        },
      ],
      workoutName: "Upper Volume",
      prescription: { setCount: 3, targetReps: 10, targetWeightKg: lbToKg(165) },
      supportsWeight: true,
      weightUnit: "lb",
    });
    expect(implicitMismatch.kind === "matched" && implicitMismatch.dupMismatch).toBe(true);

    const deloadOk = pickCoachTargetForWorkoutItem({
      candidates: [
        {
          exerciseId: "ex-bench",
          name: "Barbell Bench Press",
          trend: "down",
          next: "145 × 3×10",
          why: "Deload.",
          target: { weight: 145, sets: 3, reps: 10, action: "deload" },
        },
      ],
      workoutName: "Upper Volume",
      prescription: { setCount: 3, targetReps: 10, targetWeightKg: lbToKg(165) },
      supportsWeight: true,
      weightUnit: "lb",
    });
    expect(deloadOk.kind === "matched" && deloadOk.dupMismatch).toBe(false);
  });
});

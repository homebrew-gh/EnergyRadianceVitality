import { describe, expect, it } from "vitest";
import type { LiftGuardrailMeta } from "./coachFacts";
import type { CoachReviewJson } from "./coachReview";
import {
  applyCoachReviewGuardrails,
  buildCoachReviewSyncPayload,
  COACH_REVIEW_D_TAG,
} from "./coachReviewSync";
import type { WeightExercise } from "./weightTraining";

const exercises: WeightExercise[] = [
  { id: "erv-weight-exercise-bench-v1", name: "Bench Press", muscleGroup: "chest", pushOrPull: "push", equipment: "barbell" },
  { id: "custom-row", name: "Seal Row", muscleGroup: "back", pushOrPull: "pull", equipment: "barbell" },
];

const review: CoachReviewJson = {
  headline: "Hold bench, add rows.",
  status: { consistency: "on_track", progress: "flat", recovery: "ok" },
  lifts: [
    { name: "bench press", trend: "flat", next: "185 × 8, 8, 8", why: "Reps fell." },
    { name: "Seal Row", trend: "up", next: "135 × 10 × 4", why: "Pulling is low." },
    { name: "Made Up Lift", trend: "new", next: "95 × 10", why: "" },
  ],
  nextWeek: [{ action: "Add a row set.", why: "" }],
  wins: [],
  watchOuts: [],
  bodyWeight: null,
  confidence: "medium",
  missingData: null,
};

function makeMeta(overrides: Partial<LiftGuardrailMeta> = {}): LiftGuardrailMeta {
  return {
    exerciseId: "erv-weight-exercise-bench-v1",
    name: "Bench Press",
    unit: "lb",
    supportsWeight: true,
    loaded: true,
    lastSessionDate: "2026-11-20",
    daysSince: 4,
    hasNewData: true,
    lastLoggedWeight: 185,
    plannedWeight: 185,
    plannedSets: 3,
    plannedReps: 8,
    plannedRepRangeMin: 8,
    plannedRepRangeMax: 10,
    plannedTargetRir: 2,
    plannedAheadOfLogs: false,
    missedLatest: false,
    hitTop: false,
    defaultIncrement: 5,
    maxSingleJump: 18.5,
    ...overrides,
  };
}

describe("buildCoachReviewSyncPayload", () => {
  it("uses the shared d-tag", () => {
    expect(COACH_REVIEW_D_TAG).toBe("erv/coach/review");
  });

  it("maps review lifts to exercise ids and skips unknown names", () => {
    const payload = buildCoachReviewSyncPayload({
      review,
      exercises,
      generatedAt: new Date("2026-11-25T12:00:00Z"),
      periodLabel: "Last 4 weeks",
      periodStart: "2026-10-29",
      periodEnd: "2026-11-25",
      unit: "LB",
      model: "test-model",
      promptVersion: "5",
    });
    expect(payload.ervCoachReviewVersion).toBe(1);
    expect(payload.generatedAtEpochSeconds).toBe(1795608000);
    expect(payload.weightUnit).toBe("lb");
    expect(payload.liftTargets.map((target) => target.exerciseId)).toEqual([
      "erv-weight-exercise-bench-v1",
      "custom-row",
    ]);
  });

  it("matches normalized exercise names uniquely", () => {
    const payload = buildCoachReviewSyncPayload({
      review: {
        ...review,
        lifts: [{ name: "Bench Press (Barbell)", trend: "flat", next: "185 × 3×8", why: "Holding." }],
      },
      exercises,
      generatedAt: new Date("2026-11-25T12:00:00Z"),
      periodLabel: "Last 4 weeks",
      periodStart: "2026-10-29",
      periodEnd: "2026-11-25",
      unit: "LB",
      model: "test-model",
      promptVersion: "5",
    });
    expect(payload.liftTargets.map((t) => t.exerciseId)).toEqual(["erv-weight-exercise-bench-v1"]);
  });

  it("clamps progress and deload back to hold when hasNewData is false", () => {
    const meta = makeMeta({ hasNewData: false, plannedWeight: 185, lastLoggedWeight: 180 });
    const progressOut = applyCoachReviewGuardrails(
      {
        ...review,
        lifts: [
          {
            name: "Bench Press",
            trend: "up",
            next: "190 × 3×8",
            why: "Model tried bumping.",
            target: { weight: 190, sets: 3, reps: 8, action: "progress" },
          },
        ],
      },
      [meta],
      "LB",
    );
    expect(progressOut.lifts[0]?.target?.weight).toBe(185);
    expect(progressOut.lifts[0]?.target?.action).toBe("hold");
    expect(progressOut.lifts[0]?.target?.repRangeMin).toBe(8);
    expect(progressOut.lifts[0]?.target?.repRangeMax).toBe(10);
    expect(progressOut.lifts[0]?.target?.rir).toBe(2);
    expect(progressOut.lifts[0]?.guardrailNote).toBe("Held current target — no new session logged");

    const deloadOut = applyCoachReviewGuardrails(
      {
        ...review,
        lifts: [
          {
            name: "Bench Press",
            trend: "down",
            next: "165 × 3×8",
            why: "Model tried penalizing missed session.",
            target: { weight: 165, sets: 3, reps: 8, action: "deload" },
          },
        ],
      },
      [meta],
      "LB",
    );
    expect(deloadOut.lifts[0]?.target?.weight).toBe(185);
    expect(deloadOut.lifts[0]?.target?.action).toBe("hold");
    expect(deloadOut.lifts[0]?.guardrailNote).toBe("Held current target — no new session logged");
  });

  it("clamps upward loads when missedLatest is true while still allowing deloads", () => {
    const meta = makeMeta({ missedLatest: true, lastLoggedWeight: 185 });
    const upward = applyCoachReviewGuardrails(
      {
        ...review,
        lifts: [
          {
            name: "Bench Press",
            trend: "flat",
            next: "190 × 3×8",
            why: "Bump.",
            target: { weight: 190, sets: 3, reps: 8, action: "progress" },
          },
        ],
      },
      [meta],
      "LB",
    );
    expect(upward.lifts[0]?.target?.weight).toBe(185);
    expect(upward.lifts[0]?.target?.action).toBe("hold");
    expect(upward.lifts[0]?.guardrailNote).toBe("Held load — rep target missed last session");

    const deload = applyCoachReviewGuardrails(
      {
        ...review,
        lifts: [
          {
            name: "Bench Press",
            trend: "down",
            next: "165 × 3×8",
            why: "Reset after miss.",
            target: { weight: 165, sets: 3, reps: 8, action: "deload" },
          },
        ],
      },
      [meta],
      "LB",
    );
    expect(deload.lifts[0]?.target?.weight).toBe(165);
    expect(deload.lifts[0]?.target?.action).toBe("deload");
  });

  it("clamps above planned weight when plannedAheadOfLogs and caps single-session jumps", () => {
    const ahead = applyCoachReviewGuardrails(
      {
        ...review,
        lifts: [
          {
            name: "Bench Press",
            trend: "up",
            next: "195 × 3×8",
            why: "Ahead.",
            target: { weight: 195, sets: 3, reps: 8, action: "progress" },
          },
        ],
      },
      [makeMeta({ plannedAheadOfLogs: true, plannedWeight: 190, lastLoggedWeight: 185 })],
      "LB",
    );
    expect(ahead.lifts[0]?.target?.weight).toBe(190);
    expect(ahead.lifts[0]?.target?.action).toBe("hold");
    expect(ahead.lifts[0]?.guardrailNote).toBe("Held upcoming target (190 lb) until logged");

    const huge = applyCoachReviewGuardrails(
      {
        ...review,
        lifts: [
          {
            name: "Bench Press",
            trend: "up",
            next: "250 × 3×8",
            why: "Huge jump.",
            target: { weight: 250, sets: 3, reps: 8, action: "progress" },
          },
        ],
      },
      [makeMeta({ lastLoggedWeight: 185, maxSingleJump: 18.5 })],
      "LB",
    );
    expect(huge.lifts[0]?.target?.weight).toBe(203.5);
    expect(huge.lifts[0]?.guardrailNote).toBe("Capped load jump to +18.5 lb");
  });

  it("attaches hasNewData and basedOnSessionDate metadata on sync liftTargets", () => {
    const payload = buildCoachReviewSyncPayload({
      review: {
        ...review,
        lifts: [
          {
            name: "Bench Press",
            trend: "flat",
            next: "190 × 3×8",
            why: "Bump.",
            target: { weight: 190, sets: 3, reps: 8, action: "progress" },
          },
        ],
      },
      exercises,
      generatedAt: new Date("2026-11-25T12:00:00Z"),
      periodLabel: "Last 4 weeks",
      periodStart: "2026-10-29",
      periodEnd: "2026-11-25",
      unit: "LB",
      model: "test-model",
      promptVersion: "5",
      liftMeta: [makeMeta({ hasNewData: false, lastSessionDate: "2026-11-18" })],
    });
    expect(payload.liftTargets[0]).toMatchObject({
      exerciseId: "erv-weight-exercise-bench-v1",
      basedOnSessionDate: "2026-11-18",
      hasNewData: false,
      guardrailNote: "Held current target — no new session logged",
    });
    expect(payload.liftTargets[0]?.target?.weight).toBe(185);
    expect(payload.liftTargets[0]?.target?.action).toBe("hold");
  });

  it("scopes !hasNewData hold and rep range preservation to target.workoutName in DUP splits", () => {
    const dupMeta = makeMeta({
      hasNewData: false,
      plannedWeight: 205,
      plannedSets: 3,
      plannedReps: 5,
      plannedRepRangeMin: null,
      plannedRepRangeMax: null,
      plannedTargetRir: 1,
      plannedByWorkout: [
        {
          workoutId: "wa",
          workoutName: "Upper Heavy",
          plannedWeight: 205,
          plannedSets: 3,
          plannedReps: 5,
          plannedRepRangeMin: null,
          plannedRepRangeMax: null,
          plannedTargetRir: 1,
        },
        {
          workoutId: "wb",
          workoutName: "Upper Volume",
          plannedWeight: 165,
          plannedSets: 3,
          plannedReps: 8,
          plannedRepRangeMin: 8,
          plannedRepRangeMax: 12,
          plannedTargetRir: 2,
        },
      ],
    });
    const out = applyCoachReviewGuardrails(
      {
        ...review,
        lifts: [
          {
            name: "Bench Press",
            trend: "up",
            next: "170 × 3×10",
            why: "Model tried bumping Volume day without new data.",
            target: { weight: 170, sets: 3, reps: 10, action: "progress", workoutName: "Upper Volume" },
          },
        ],
      },
      [dupMeta],
      "LB",
    );
    expect(out.lifts[0]?.target).toMatchObject({
      weight: 165,
      sets: 3,
      reps: 8,
      repRangeMin: 8,
      repRangeMax: 12,
      rir: 2,
      action: "hold",
      workoutName: "Upper Volume",
    });
    expect(out.lifts[0]?.guardrailNote).toBe("Held current target — no new session logged");
  });
});

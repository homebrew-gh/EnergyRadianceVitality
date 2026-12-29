import { describe, expect, it } from "vitest";
import {
  buildProgramWeekDiff,
  normalizeProposedProgram,
  validateProgramProposal,
} from "./programProposalCheck";
import { emptyTrainingProfile } from "./trainingProfile";
import type { Workout } from "./workoutTraining";

const savedWorkouts: Workout[] = [
  { id: "w-upper", name: "Upper A", segments: [{ id: "s1", kind: "straight_sets", items: [] }] },
];

const pendingDrafts = [
  { draftId: "draft-1", workoutId: "week-lower-a", name: "Lower A", segmentCount: 2 },
];

describe("programProposalCheck", () => {
  it("resolves both saved workouts and pending workout drafts and flags consecutive repeats", () => {
    const entry = {
      name: "Upper / Lower",
      weekly_schedule: [
        { dayOfWeek: 1, blocks: [{ id: "b1", kind: "workout", workoutId: "w-upper" }] },
        { dayOfWeek: 2, blocks: [{ id: "b2", kind: "workout", workoutId: "w-upper" }] },
        { dayOfWeek: 3, blocks: [{ id: "b3", kind: "workout", workoutId: "week-lower-a" }] },
      ],
    };

    const check = validateProgramProposal(entry, {
      workouts: savedWorkouts,
      pendingWorkoutDrafts: pendingDrafts,
      profile: { ...emptyTrainingProfile(), typicalTrainingDaysPerWeek: 4 },
    });
    expect(check.errors).toEqual([]);
    expect(check.plannedDays).toBe(3);
    expect(check.restDays).toBe(4);
    expect(check.referencedPendingDraftIds).toEqual(["draft-1"]);
    expect(check.warnings.some((w) => w.message.includes("consecutive days"))).toBe(true);

    const normalized = normalizeProposedProgram(entry, "p-new");
    const diff = buildProgramWeekDiff(null, normalized, savedWorkouts, pendingDrafts);
    expect(diff).toHaveLength(7);
    expect(diff[2]!.incoming[0]?.isPendingDraft).toBe(true);
    expect(diff[2]!.incoming[0]?.title).toBe("Lower A");
  });

  it("errors on unknown workoutId and duplicate dayOfWeek", () => {
    const check = validateProgramProposal(
      {
        name: "Bad",
        weekly_schedule: [
          { dayOfWeek: 1, blocks: [{ id: "b1", kind: "workout", workoutId: "missing-id" }] },
          { dayOfWeek: 1, blocks: [] },
        ],
      },
      { workouts: savedWorkouts },
    );
    expect(check.errors.some((e) => e.message.includes("Unknown workoutId"))).toBe(true);
    expect(check.errors.some((e) => e.message.includes("Duplicate dayOfWeek"))).toBe(true);
  });
});

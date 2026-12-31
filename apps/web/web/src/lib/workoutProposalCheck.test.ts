import { describe, expect, it } from "vitest";
import type { CardioCatalogActivity, StretchCatalogEntry, WeightCatalogExercise } from "./catalog";
import type { OwnedEquipmentItem } from "./fitnessEquipment";
import type { DraftRow } from "./server/drafts";
import type { Row } from "./server/entries";
import { buildWorkoutProposalDiff, validateWorkoutProposal } from "./workoutProposalCheck";

const exercises: WeightCatalogExercise[] = [
  {
    id: "erv-weight-exercise-bench-v1",
    name: "Bench Press",
    muscleGroup: "chest",
    pushOrPull: "push",
    equipment: "barbell",
  },
  {
    id: "erv-weight-exercise-db-curl-v1",
    name: "Dumbbell Curl",
    muscleGroup: "biceps",
    pushOrPull: "pull",
    equipment: "dumbbell",
  },
  {
    id: "erv-weight-exercise-iron-neck-v1",
    name: "Iron Neck Rotation",
    muscleGroup: "neck",
    pushOrPull: "pull",
    equipment: "other",
    exercisePackId: "iron-neck",
  },
];

const stretchCatalog: StretchCatalogEntry[] = [
  { id: "builtin_neck_side", name: "Neck Side Stretch", category: "neck", requiresBothSides: true, targetBodyParts: ["neck"], procedure: "" },
];

const cardioCatalog: CardioCatalogActivity[] = [
  { id: "WALK", displayName: "Walking", section: "steady", offersHiitIntervalTemplate: false, supportsTreadmillModality: true },
];

const dumbbellsOnly: OwnedEquipmentItem[] = [
  { id: "eq-1", name: "Dumbbells", catalogKind: "DUMBBELLS", modalities: ["WEIGHT_TRAINING"] },
];

describe("validateWorkoutProposal", () => {
  it("reports missing name, empty segments, and unknown catalog IDs", () => {
    const res = validateWorkoutProposal(
      {
        name: " ",
        segments: [
          {
            kind: "straight_sets",
            items: [
              { type: "weight", exerciseId: "no-such-lift" },
              { type: "mobility", catalogId: "no-such-stretch" },
              { type: "cardio", cardio: { activity: "TELEPORT" } },
            ],
          },
        ],
      },
      { exercises, stretchCatalog, cardioCatalog, equipment: [], gymMembership: true, enabledWeightExercisePackIds: [] },
    );
    expect(res.errors.map((e) => e.path)).toEqual([
      "name",
      "segments[0].items[0].exerciseId",
      "segments[0].items[1].catalogId",
      "segments[0].items[2].cardio.activity",
    ]);
  });

  it("warns on phone compatibility, home equipment mismatch, and disabled packs without blocking valid workouts", () => {
    const res = validateWorkoutProposal(
      {
        name: "Test",
        segments: [
          {
            id: "s1",
            kind: "superset",
            rounds: 2,
            items: [
              {
                id: "i1",
                type: "weight",
                exerciseId: "erv-weight-exercise-bench-v1",
                prescription: { setCount: 3, restBetweenSetsSeconds: 60 },
              },
              { id: "i2", type: "weight", exerciseId: "erv-weight-exercise-iron-neck-v1" },
            ],
          },
        ],
      },
      {
        exercises,
        stretchCatalog,
        cardioCatalog,
        equipment: dumbbellsOnly,
        gymMembership: false,
        enabledWeightExercisePackIds: [],
      },
    );
    expect(res.errors).toEqual([]);
    expect(res.warnings.some((w) => w.message.includes("barbell"))).toBe(true);
    expect(res.warnings.some((w) => w.message.includes("iron-neck"))).toBe(true);
    expect(res.warnings.some((w) => w.message.includes("2 rounds"))).toBe(true);
    expect(res.warnings.some((w) => w.message.includes("own rest"))).toBe(true);
  });

  it("checks bodyweight-only home setups and distinguishes cable stations from commercial machines", () => {
    const machineExercises: WeightCatalogExercise[] = [
      ...exercises,
      { id: "erv-weight-exercise-m-lat-pulldown-v1", name: "Lat Pulldown", muscleGroup: "back", pushOrPull: "pull", equipment: "machine" },
      { id: "erv-weight-exercise-m-leg-press-v1", name: "Leg Press", muscleGroup: "legs", pushOrPull: "push", equipment: "machine" },
    ];
    const workout = {
      name: "Home Mix",
      segments: [
        {
          id: "s1",
          kind: "straight_sets",
          items: [
            { id: "i1", type: "weight", exerciseId: "erv-weight-exercise-bench-v1" },
            { id: "i2", type: "weight", exerciseId: "erv-weight-exercise-m-lat-pulldown-v1" },
            { id: "i3", type: "weight", exerciseId: "erv-weight-exercise-m-leg-press-v1" },
          ],
        },
      ],
    };

    const bwOnly = validateWorkoutProposal(workout, {
      exercises: machineExercises,
      stretchCatalog,
      cardioCatalog,
      equipment: [],
      gymMembership: false,
      enabledWeightExercisePackIds: [],
    });
    expect(bwOnly.warnings.some((w) => w.message.includes("Bench Press"))).toBe(true);
    expect(bwOnly.warnings.some((w) => w.message.includes("Lat Pulldown"))).toBe(true);
    expect(bwOnly.warnings.some((w) => w.message.includes("Leg Press"))).toBe(true);

    const cableOnly = validateWorkoutProposal(workout, {
      exercises: machineExercises,
      stretchCatalog,
      cardioCatalog,
      equipment: [{ id: "eq-cable", name: "Cable Tower", catalogKind: "CABLE_STATION", modalities: ["WEIGHT_TRAINING"] }],
      gymMembership: false,
      enabledWeightExercisePackIds: [],
    });
    expect(cableOnly.warnings.some((w) => w.message.includes("Bench Press"))).toBe(true);
    expect(cableOnly.warnings.some((w) => w.message.includes("Lat Pulldown"))).toBe(false);
    expect(cableOnly.warnings.some((w) => w.message.includes("Leg Press"))).toBe(true);
  });
});

describe("buildWorkoutProposalDiff", () => {
  it("computes side-by-side segment diffs for workout edits", () => {
    const existing: Row = {
      id: "srv-1",
      type: "workout",
      version: 2,
      owner_user_id: "u1",
      external_id: "client:w-1",
      updated_utc: "2026-12-01T00:00:00Z",
      extensions: {},
      name: "Upper",
      segments: [
        {
          id: "seg-1",
          kind: "straight_sets",
          title: "Main",
          items: [
            {
              id: "i-1",
              type: "weight",
              exerciseId: "erv-weight-exercise-bench-v1",
              prescription: { setCount: 3, targetReps: 5, targetWeightKg: 80 },
            },
          ],
        },
      ],
    };
    const draft: DraftRow = {
      id: "d-1",
      record_type: "workout",
      target_id: "srv-1",
      base_version: 2,
      content: {
        name: "Upper",
        segments: [
          {
            id: "seg-1",
            kind: "straight_sets",
            title: "Main",
            items: [
              {
                id: "i-1",
                type: "weight",
                exerciseId: "erv-weight-exercise-bench-v1",
                prescription: { setCount: 4, targetReps: 5, targetWeightKg: 85 },
              },
              {
                id: "i-2",
                type: "weight",
                exerciseId: "erv-weight-exercise-db-curl-v1",
                prescription: { setCount: 3, targetReps: 10 },
              },
            ],
          },
        ],
      },
      drafted_by: "agent:tok-1",
      note: "Add volume and curls",
      created_utc: "2026-12-02T00:00:00Z",
      updated_utc: "2026-12-02T00:00:00Z",
    };

    const diff = buildWorkoutProposalDiff(draft, existing, { exercises, stretchCatalog, cardioCatalog });
    expect(diff).not.toBeNull();
    expect(diff!.action).toBe("replace");
    expect(diff!.segments[0]!.change).toBe("changed");
    expect(diff!.segments[0]!.rows.map((r) => r.change)).toEqual(["changed", "added"]);
  });
});

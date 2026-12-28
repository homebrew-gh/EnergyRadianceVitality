/**
 * Row tools for the workout editor's lifting tables: duplicate, move, swap and copy down.
 * Each takes a segment and returns a new one, so the editor can treat it as one undo step.
 */
import type { WeightSetLoggingStyle } from "./exerciseLogging";
import {
  applyReps,
  applyRest,
  applyRir,
  applySets,
  repsField,
  restField,
  rirField,
  setsDiffer,
  setsField,
} from "./liftRowFields";
import { clearWarmupSets, workingSetCount } from "./warmupSets";
import {
  defaultRestPolicy,
  defaultSegmentTitle,
  segmentAllowsInlineNotes,
  segmentItems,
  segmentLibraryKinds,
  type WorkoutItem,
  type WorkoutSegment,
  type WorkoutSegmentKind,
} from "./workoutTraining";

export const ALL_SEGMENT_KINDS: WorkoutSegmentKind[] = [
  "straight_sets",
  "superset",
  "circuit",
  "composite",
  "cardio",
  "interval",
  "mobility",
];

type WeightItem = Extract<WorkoutItem, { type: "weight" }>;

/**
 * What makes two rows the same library pick: the exercise, activity or stretch. A segment holds
 * each at most once, as when picking from the library. Notes and rests have none.
 */
export function itemLibraryKey(item: WorkoutItem): string | null {
  switch (item.type) {
    case "weight":
      return `weight:${item.exerciseId}`;
    case "cardio":
      return `cardio:${item.cardio.activity}`;
    case "mobility":
      return `stretch:${item.mobility.catalogId}`;
    default:
      return null;
  }
}

/** Whether [segment] can hold [item]: the library kinds it takes, or notes and rests where allowed. */
export function segmentAcceptsItem(segment: WorkoutSegment, item: WorkoutItem): boolean {
  const kinds = segmentLibraryKinds(segment.kind);
  switch (item.type) {
    case "weight":
      return kinds.includes("weight");
    case "cardio":
      return kinds.includes("cardio");
    case "mobility":
      return kinds.includes("stretch");
    default:
      return segmentAllowsInlineNotes(segment.kind);
  }
}

/** A copy of the row at [index], placed right after it, with its own id. */
export function duplicateItemAt(segment: WorkoutSegment, index: number, newId: string): WorkoutSegment {
  const items = segmentItems(segment);
  const item = items[index];
  if (!item) return segment;
  const copy = { ...structuredClone(item), id: newId } as WorkoutItem;
  return { ...segment, items: [...items.slice(0, index + 1), copy, ...items.slice(index + 1)] };
}

/** Moves the row at [from] so it ends up at [to]. */
export function moveItem(segment: WorkoutSegment, from: number, to: number): WorkoutSegment {
  const items = [...segmentItems(segment)];
  if (from === to || from < 0 || to < 0 || from >= items.length || to >= items.length) return segment;
  const [moved] = items.splice(from, 1);
  items.splice(to, 0, moved!);
  return { ...segment, items };
}

/**
 * Takes the row at [from] in [source] and puts it in [target] at [to] (the end when [to] is
 * past it). Returns null when the target can't hold the row or already has that exercise,
 * activity or stretch.
 */
export function moveItemBetween(
  source: WorkoutSegment,
  from: number,
  target: WorkoutSegment,
  to: number,
): { source: WorkoutSegment; target: WorkoutSegment } | null {
  const sourceItems = [...segmentItems(source)];
  const [moved] = sourceItems.splice(from, 1);
  if (!moved) return null;
  const targetItems = [...segmentItems(target)];
  const key = itemLibraryKey(moved);
  if (!segmentAcceptsItem(target, moved) || (key && targetItems.some((item) => itemLibraryKey(item) === key))) {
    return null;
  }
  targetItems.splice(Math.min(Math.max(to, 0), targetItems.length), 0, moved);
  return { source: { ...source, items: sourceItems }, target: { ...target, items: targetItems } };
}

/**
 * The same row with a different exercise. Sets, reps, weight, rest and notes stay; the old
 * name goes (it belonged to the old exercise), and the new one is dropped from the alternatives.
 */
export function swapExercise(item: WeightItem, exerciseId: string, title: string | null): WeightItem {
  const alternatives = (item.alternativeExerciseIds ?? []).filter((id) => id !== exerciseId);
  return {
    ...item,
    exerciseId,
    title,
    alternativeExerciseIds: alternatives.length > 0 ? alternatives : undefined,
  };
}

/**
 * Copies sets, reps, RIR and rest from the lift at [index] to every lift below it in the
 * segment. Weight is left alone, since it belongs to each exercise. A value a row cannot take
 * (a rep range on a timed hold, say) is skipped for that row, as is any column that row sets per set.
 */
export function copyRowDown(
  segment: WorkoutSegment,
  index: number,
  styleFor: (exerciseId: string) => WeightSetLoggingStyle,
): WorkoutSegment {
  const items = segmentItems(segment);
  const source = items[index];
  if (!source || source.type !== "weight") return segment;
  const from = source.prescription ?? {};
  const sourceStyle = styleFor(source.exerciseId);
  const sets = setsField(from);
  const reps = repsField(from, sourceStyle);
  const rir = rirField(from);
  const rest = restField(from);
  let changed = false;
  const next = items.map((item, i) => {
    if (i <= index || item.type !== "weight") return item;
    const style = styleFor(item.exerciseId);
    let p = item.prescription ?? {};
    if (sets.editable && setsField(p).editable) p = applySets(p, sets.text);
    if (reps.editable && repsField(p, style).editable) p = applyReps(p, reps.text, style);
    if (rir.editable && rirField(p).editable) p = applyRir(p, rir.text);
    if (rest.editable) p = applyRest(p, rest.text);
    if (p === item.prescription) return item;
    changed = true;
    return { ...item, prescription: p };
  });
  return changed ? { ...segment, items: next } : segment;
}

/** Deep-clones a segment with a fresh segment id and fresh item ids. */
export function duplicateSegment(
  segment: WorkoutSegment,
  newSegmentId: string,
  makeItemId: () => string = () => crypto.randomUUID(),
): WorkoutSegment {
  const cloned = structuredClone(segment);
  const items = cloned.items?.map((item) => ({ ...item, id: makeItemId() }) as WorkoutItem);
  return {
    ...cloned,
    id: newSegmentId,
    ...(items ? { items } : {}),
  };
}

/** Segment kinds that can hold every item currently in [segment]. */
export function convertibleSegmentKinds(segment: WorkoutSegment): WorkoutSegmentKind[] {
  const items = segmentItems(segment);
  return ALL_SEGMENT_KINDS.filter((kind) =>
    items.every((item) => segmentAcceptsItem({ ...segment, kind }, item)),
  );
}

/**
 * Converts [segment] to [nextKind] while keeping the segment compatible with Android live runs:
 * Straight Sets -> Superset/Circuit infers rounds and normalizes working sets/warm-ups/per-lift rests;
 * Superset/Circuit -> Straight Sets/Flow expands single-set lifts to `rounds` sets and copies round rest.
 */
export function convertSegmentKind(
  segment: WorkoutSegment,
  nextKind: WorkoutSegmentKind,
): WorkoutSegment {
  if (segment.kind === nextKind || !convertibleSegmentKinds(segment).includes(nextKind)) {
    return segment;
  }
  const title =
    !segment.title?.trim() || segment.title.trim() === defaultSegmentTitle(segment.kind)
      ? defaultSegmentTitle(nextKind)
      : segment.title;
  const wasRound = segment.kind === "superset" || segment.kind === "circuit";
  const isRound = nextKind === "superset" || nextKind === "circuit";

  if (!wasRound && isRound) {
    const items = segmentItems(segment);
    const firstWeight = items.find((item): item is WeightItem => item.type === "weight");
    const inferredRaw = firstWeight ? workingSetCount(firstWeight.prescription ?? {}) : 0;
    const rounds = inferredRaw >= 1 ? Math.min(10, Math.max(1, inferredRaw)) : segment.rounds ?? 3;
    const normalizedItems = items.map((item) => {
      if (item.type !== "weight") return item;
      const withoutWarmups = clearWarmupSets(item.prescription ?? {});
      const clearedRest = {
        ...withoutWarmups,
        restBetweenSetsSeconds: null,
        restAfterExerciseSeconds: null,
      };
      if (!setsDiffer(clearedRest)) {
        const { sets: _sets, ...rest } = clearedRest;
        return { ...item, prescription: { ...rest, setCount: 1 } };
      }
      return { ...item, prescription: clearedRest };
    });
    return {
      ...segment,
      kind: nextKind,
      title,
      rounds,
      restPolicy: { ...defaultRestPolicy(), ...segment.restPolicy },
      items: normalizedItems,
    };
  }

  if (wasRound && !isRound) {
    const rounds = Math.max(1, segment.rounds ?? 3);
    const roundRest = segment.restPolicy?.restAfterRoundSeconds ?? null;
    const items = segmentItems(segment).map((item) => {
      if (item.type !== "weight") return item;
      let p = item.prescription ?? {};
      if (workingSetCount(p) <= 1) {
        p = applySets(p, String(rounds));
      }
      if (roundRest != null && roundRest > 0 && p.restBetweenSetsSeconds == null) {
        p = { ...p, restBetweenSetsSeconds: roundRest };
      }
      return { ...item, prescription: p };
    });
    const { rounds: _rounds, restPolicy: _restPolicy, ...rest } = segment;
    return {
      ...rest,
      kind: nextKind,
      title,
      items,
    };
  }

  if (isRound) {
    return {
      ...segment,
      kind: nextKind,
      title,
      rounds: segment.rounds ?? 3,
      restPolicy: { ...defaultRestPolicy(), ...segment.restPolicy },
    };
  }

  const { rounds: _rounds, restPolicy: _restPolicy, ...rest } = segment;
  return {
    ...rest,
    kind: nextKind,
    title,
  };
}

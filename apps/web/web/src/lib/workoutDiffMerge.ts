import { cardioActivityLabel, stretchLabel } from "./catalog";
import type { WorkoutImportCatalogs } from "./workoutImport";
import { exerciseLabel } from "./weightTraining";
import {
  cardioItemSummary,
  mobilityItemSummary,
  prescriptionSummary,
  segmentItems,
  segmentKindLabel,
  type Workout,
  type WorkoutItem,
  type WorkoutSegment,
} from "./workoutTraining";
import type { WorkoutImportChange } from "./workoutImport";

export type DiffRowModel = {
  id: string;
  change: WorkoutImportChange;
  currentItem: WorkoutItem | null;
  incomingItem: WorkoutItem | null;
  currentLabel: string | null;
  currentDetail: string | null;
  incomingLabel: string | null;
  incomingDetail: string | null;
};

export type DiffSegmentModel = {
  id: string;
  change: WorkoutImportChange;
  currentSegment: WorkoutSegment | null;
  incomingSegment: WorkoutSegment | null;
  heading: string;
  rows: DiffRowModel[];
};

export type WorkoutDiffModel = {
  workoutId: string;
  currentName: string;
  incomingName: string;
  nameChanged: boolean;
  currentWorkout: Workout;
  incomingWorkout: Workout;
  segments: DiffSegmentModel[];
};

/**
 * Selection state for interactive cherry-picking:
 * - `removed`: row ids from `current` that the user explicitly chose to drop (checked = remove).
 * - `added`: row ids from `incoming` that the user chose to add (checked = add).
 * - `changed`: row ids present in both sides where the user chose to accept incoming (checked = accept incoming).
 * - `acceptName`: whether to apply `incomingName` when `nameChanged` is true.
 */
export type WorkoutDiffSelection = {
  acceptName: boolean;
  removeRowIds: Set<string>;
  addRowIds: Set<string>;
  acceptChangeRowIds: Set<string>;
};

export type WorkoutDiffSelectionMode = "keep_current" | "accept_incoming";

function segmentHeading(title: string | null | undefined, kind: WorkoutSegment["kind"]): string {
  return title?.trim() || segmentKindLabel(kind);
}

function segmentMatchKey(segment: WorkoutSegment): string {
  return `${segment.kind}:${(segment.title ?? "").trim().toLowerCase()}`;
}

function itemMatchKey(item: WorkoutItem): string {
  switch (item.type) {
    case "weight":
      return `weight:${item.exerciseId}`;
    case "cardio":
      return `cardio:${item.cardio.activity}`;
    case "mobility":
      return `mobility:${item.mobility.catalogId}`;
    case "note":
      return `note:${item.text.trim().toLowerCase()}`;
    case "rest":
      return `rest:${item.durationSeconds}`;
  }
}

function itemFingerprint(item: WorkoutItem): string {
  return JSON.stringify({ ...item, id: undefined });
}

function segmentMetaFingerprint(segment: WorkoutSegment): string {
  return JSON.stringify({
    kind: segment.kind,
    title: segment.title ?? null,
    notes: segment.notes ?? null,
    rounds: segment.rounds ?? null,
    restPolicy: segment.restPolicy ?? null,
    restAfterSeconds: segment.restAfterSeconds ?? null,
  });
}

function detailAfterLabel(summary: string, label: string): string {
  const trimmed = summary.trim();
  if (trimmed.toLowerCase().startsWith(label.toLowerCase())) {
    return trimmed.slice(label.length).replace(/^[\s·:-]+/, "");
  }
  return trimmed;
}

function describeItem(
  item: WorkoutItem,
  catalogs: WorkoutImportCatalogs,
  formatWeight: (kg: number) => string,
): { label: string; detail: string } {
  switch (item.type) {
    case "weight": {
      const label = item.title?.trim() || exerciseLabel(item.exerciseId, catalogs.exercises);
      return { label, detail: prescriptionSummary(item.prescription, formatWeight) };
    }
    case "cardio": {
      const label = item.title?.trim() || cardioActivityLabel(item.cardio.activity, catalogs.cardioCatalog);
      return { label, detail: detailAfterLabel(cardioItemSummary(item, label), label) };
    }
    case "mobility": {
      const label = item.title?.trim() || stretchLabel(item.mobility.catalogId, catalogs.stretchCatalog);
      return { label, detail: detailAfterLabel(mobilityItemSummary(item, label), label) };
    }
    case "note":
      return { label: item.title?.trim() || "Note", detail: item.text };
    case "rest":
      return { label: item.title?.trim() || "Rest", detail: `${item.durationSeconds}s` };
  }
}

function matchIndex<T>(
  list: T[],
  used: Set<number>,
  ...predicates: Array<(candidate: T) => boolean>
): number {
  for (const predicate of predicates) {
    const idx = list.findIndex((candidate, i) => !used.has(i) && predicate(candidate));
    if (idx >= 0) return idx;
  }
  return -1;
}

export function buildWorkoutDiffModel(
  current: Workout,
  incoming: Workout,
  catalogs: WorkoutImportCatalogs,
  formatWeight: (kg: number) => string = (kg) => `${kg} kg`,
): WorkoutDiffModel {
  const usedSegments = new Set<number>();
  const segments: DiffSegmentModel[] = [];

  current.segments.forEach((curSeg, si) => {
    const match = matchIndex(
      incoming.segments,
      usedSegments,
      (c) => Boolean(curSeg.id && c.id && curSeg.id === c.id),
      (c) => segmentMatchKey(curSeg) === segmentMatchKey(c),
    );
    const segId = `seg-${si}-${curSeg.id ?? segmentMatchKey(curSeg)}`;
    if (match < 0) {
      const rows = segmentItems(curSeg).map((item, ii) => {
        const d = describeItem(item, catalogs, formatWeight);
        return {
          id: `${segId}:cur-${ii}-${item.id ?? itemMatchKey(item)}`,
          change: "removed" as const,
          currentItem: item,
          incomingItem: null,
          currentLabel: d.label,
          currentDetail: d.detail,
          incomingLabel: null,
          incomingDetail: null,
        };
      });
      segments.push({
        id: segId,
        change: "removed",
        currentSegment: curSeg,
        incomingSegment: null,
        heading: segmentHeading(curSeg.title, curSeg.kind),
        rows,
      });
      return;
    }

    usedSegments.add(match);
    const incSeg = incoming.segments[match]!;
    const curItems = segmentItems(curSeg);
    const incItems = segmentItems(incSeg);
    const usedItems = new Set<number>();
    const rows: DiffRowModel[] = [];

    curItems.forEach((item, ii) => {
      const itemMatch = matchIndex(
        incItems,
        usedItems,
        (c) => Boolean(item.id && c.id && item.id === c.id),
        (c) => itemFingerprint(item) === itemFingerprint(c),
        (c) => itemMatchKey(item) === itemMatchKey(c),
      );
      const rowId = `${segId}:row-${ii}-${item.id ?? itemMatchKey(item)}`;
      if (itemMatch < 0) {
        const left = describeItem(item, catalogs, formatWeight);
        rows.push({
          id: rowId,
          change: "removed",
          currentItem: item,
          incomingItem: null,
          currentLabel: left.label,
          currentDetail: left.detail,
          incomingLabel: null,
          incomingDetail: null,
        });
        return;
      }
      usedItems.add(itemMatch);
      const next = incItems[itemMatch]!;
      if (itemFingerprint(item) === itemFingerprint(next)) {
        const d = describeItem(item, catalogs, formatWeight);
        rows.push({
          id: rowId,
          change: "same",
          currentItem: item,
          incomingItem: next,
          currentLabel: d.label,
          currentDetail: d.detail,
          incomingLabel: d.label,
          incomingDetail: d.detail,
        });
      } else {
        const left = describeItem(item, catalogs, formatWeight);
        const right = describeItem(next, catalogs, formatWeight);
        rows.push({
          id: rowId,
          change: "changed",
          currentItem: item,
          incomingItem: next,
          currentLabel: left.label,
          currentDetail: left.detail,
          incomingLabel: right.label,
          incomingDetail: right.detail,
        });
      }
    });

    incItems.forEach((item, ii) => {
      if (usedItems.has(ii)) return;
      const right = describeItem(item, catalogs, formatWeight);
      rows.push({
        id: `${segId}:inc-${ii}-${item.id ?? itemMatchKey(item)}`,
        change: "added",
        currentItem: null,
        incomingItem: item,
        currentLabel: null,
        currentDetail: null,
        incomingLabel: right.label,
        incomingDetail: right.detail,
      });
    });

    const changed =
      segmentMetaFingerprint(curSeg) !== segmentMetaFingerprint(incSeg) ||
      rows.some((r) => r.change !== "same");
    segments.push({
      id: segId,
      change: changed ? "changed" : "same",
      currentSegment: curSeg,
      incomingSegment: incSeg,
      heading: segmentHeading(incSeg.title, incSeg.kind) || segmentHeading(curSeg.title, curSeg.kind),
      rows,
    });
  });

  incoming.segments.forEach((incSeg, si) => {
    if (usedSegments.has(si)) return;
    const segId = `inc-seg-${si}-${incSeg.id ?? segmentMatchKey(incSeg)}`;
    const rows = segmentItems(incSeg).map((item, ii) => {
      const right = describeItem(item, catalogs, formatWeight);
      return {
        id: `${segId}:inc-${ii}-${item.id ?? itemMatchKey(item)}`,
        change: "added" as const,
        currentItem: null,
        incomingItem: item,
        currentLabel: null,
        currentDetail: null,
        incomingLabel: right.label,
        incomingDetail: right.detail,
      };
    });
    segments.push({
      id: segId,
      change: "added",
      currentSegment: null,
      incomingSegment: incSeg,
      heading: segmentHeading(incSeg.title, incSeg.kind),
      rows,
    });
  });

  return {
    workoutId: current.id,
    currentName: current.name,
    incomingName: incoming.name,
    nameChanged: current.name.trim() !== incoming.name.trim(),
    currentWorkout: current,
    incomingWorkout: incoming,
    segments,
  };
}

export function initialWorkoutDiffSelection(
  model: WorkoutDiffModel,
  mode: WorkoutDiffSelectionMode,
): WorkoutDiffSelection {
  if (mode === "keep_current") {
    return {
      acceptName: false,
      removeRowIds: new Set(),
      addRowIds: new Set(),
      acceptChangeRowIds: new Set(),
    };
  }
  const removeRowIds = new Set<string>();
  const addRowIds = new Set<string>();
  const acceptChangeRowIds = new Set<string>();
  for (const seg of model.segments) {
    for (const row of seg.rows) {
      if (row.change === "removed") removeRowIds.add(row.id);
      else if (row.change === "added") addRowIds.add(row.id);
      else if (row.change === "changed") acceptChangeRowIds.add(row.id);
    }
  }
  return {
    acceptName: model.nameChanged,
    removeRowIds,
    addRowIds,
    acceptChangeRowIds,
  };
}

export function countDiffChanges(model: WorkoutDiffModel): number {
  let count = model.nameChanged ? 1 : 0;
  for (const seg of model.segments) {
    for (const row of seg.rows) {
      if (row.change !== "same") count += 1;
    }
  }
  return count;
}

export function countSelectedDiffChanges(
  model: WorkoutDiffModel,
  selection: WorkoutDiffSelection,
): number {
  let count = model.nameChanged && selection.acceptName ? 1 : 0;
  for (const seg of model.segments) {
    for (const row of seg.rows) {
      if (row.change === "removed" && selection.removeRowIds.has(row.id)) count += 1;
      else if (row.change === "added" && selection.addRowIds.has(row.id)) count += 1;
      else if (row.change === "changed" && selection.acceptChangeRowIds.has(row.id)) count += 1;
    }
  }
  return count;
}

export function isAllChangesSelected(
  model: WorkoutDiffModel,
  selection: WorkoutDiffSelection,
): boolean {
  if (model.nameChanged && !selection.acceptName) return false;
  for (const seg of model.segments) {
    for (const row of seg.rows) {
      if (row.change === "removed" && !selection.removeRowIds.has(row.id)) return false;
      if (row.change === "added" && !selection.addRowIds.has(row.id)) return false;
      if (row.change === "changed" && !selection.acceptChangeRowIds.has(row.id)) return false;
    }
  }
  return true;
}

/** Composes the final merged `Workout` from `current`, `incoming`, and the user's checkbox selections. */
export function composeSelectedWorkout(
  model: WorkoutDiffModel,
  selection: WorkoutDiffSelection,
): Workout {
  const segments: WorkoutSegment[] = [];

  for (const seg of model.segments) {
    const items: WorkoutItem[] = [];
    let acceptedIncomingInSeg = false;

    for (const row of seg.rows) {
      if (row.change === "same" && row.currentItem) {
        items.push(structuredClone(row.currentItem));
      } else if (row.change === "removed" && row.currentItem) {
        if (!selection.removeRowIds.has(row.id)) {
          items.push(structuredClone(row.currentItem));
        }
      } else if (row.change === "added" && row.incomingItem) {
        if (selection.addRowIds.has(row.id)) {
          items.push(structuredClone(row.incomingItem));
          acceptedIncomingInSeg = true;
        }
      } else if (row.change === "changed") {
        if (selection.acceptChangeRowIds.has(row.id) && row.incomingItem) {
          items.push(structuredClone(row.incomingItem));
          acceptedIncomingInSeg = true;
        } else if (row.currentItem) {
          items.push(structuredClone(row.currentItem));
        }
      }
    }

    if (items.length === 0) {
      // Omit segments whose items were all removed or never added.
      continue;
    }

    const base =
      seg.currentSegment && seg.incomingSegment
        ? acceptedIncomingInSeg
          ? { ...seg.incomingSegment, id: seg.currentSegment.id ?? seg.incomingSegment.id }
          : seg.currentSegment
        : (seg.currentSegment ?? seg.incomingSegment)!;

    segments.push({
      ...structuredClone(base),
      items,
    });
  }

  return {
    ...model.currentWorkout,
    id: model.workoutId,
    name: model.nameChanged && selection.acceptName ? model.incomingName : model.currentName,
    segments,
  };
}

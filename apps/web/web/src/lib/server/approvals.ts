/** What agents proposed, for a person to approve (SCHEMA §11.1). Nothing is written before that. */
import { theApp } from "./app";
import { appId, entryOf, same, type Entry, type Row } from "./entries";
import type { DraftRow } from "./drafts";
import { send as realSend } from "./http";
import type { Sender } from "./store";
import type { WorkoutSegment } from "../workoutTraining";

const path = (rest: string) => `/households/${encodeURIComponent(theApp().slug)}/drafts${rest}`;

export type PendingApprovals = {
  total: number;
  workouts: number;
  programs: number;
  workoutTargetAppIds: string[];
};
const NO_PENDING: PendingApprovals = { total: 0, workouts: 0, programs: 0, workoutTargetAppIds: [] };
let pendingState: PendingApprovals = NO_PENDING;
const pendingListeners = new Set<() => void>();

const samePending = (a: PendingApprovals, b: PendingApprovals) =>
  a.total === b.total &&
  a.workouts === b.workouts &&
  a.programs === b.programs &&
  a.workoutTargetAppIds.length === b.workoutTargetAppIds.length &&
  a.workoutTargetAppIds.every((id, i) => id === b.workoutTargetAppIds[i]);

const emitPending = (next: PendingApprovals) => {
  if (samePending(next, pendingState)) return;
  pendingState = next;
  pendingListeners.forEach((f) => f());
};

export const pendingApprovalsSnapshot = (): PendingApprovals => pendingState;
export const subscribePendingApprovals = (listener: () => void): (() => void) => {
  pendingListeners.add(listener);
  return () => void pendingListeners.delete(listener);
};

function targetWorkoutAppIdsFromDrafts(drafts: DraftRow[]): string[] {
  let findRow: ((id: string) => Row | undefined) | null = null;
  try {
    const store = theApp().store;
    findRow = (id: string) => store.all("workout").find((r) => r.id === id);
  } catch {
    findRow = null;
  }
  const ids = new Set<string>();
  for (const d of drafts) {
    if (d.record_type !== "workout" || !d.target_id) continue;
    const row = findRow?.(d.target_id);
    if (row) ids.add(appId(row));
  }
  return [...ids].sort();
}

export function setPendingApprovalsFromDrafts(drafts: DraftRow[]) {
  emitPending({
    total: drafts.length,
    workouts: drafts.filter((d) => d.record_type === "workout").length,
    programs: drafts.filter((d) => d.record_type === "program").length,
    workoutTargetAppIds: targetWorkoutAppIdsFromDrafts(drafts),
  });
}

export async function refreshPendingApprovals(send: Sender = realSend): Promise<void> {
  try {
    const { drafts } = await send<{ drafts: DraftRow[] }>(path("?drafted_by=agent"));
    setPendingApprovalsFromDrafts(drafts);
  } catch {
    // Keep the last known count when offline or unauthenticated.
  }
}

export const agentDrafts = async () => (await realSend<{ drafts: DraftRow[] }>(path("?drafted_by=agent"))).drafts;
/** What each agent's access is called, by the id its drafts carry. */
export const agentNames = async () => {
  const { tokens } = await realSend<{ tokens: { id: string; label: string }[] }>("/auth/tokens");
  return new Map(tokens.map((t) => [t.id, t.label]));
};
export const approve = async (id: string) => {
  const row = await realSend<Row>(path(`/${id}/done`), { method: "POST", json: {} });
  void refreshPendingApprovals();
  return row;
};
export const refuse = async (id: string) => {
  await realSend<void>(path(`/${id}`), { method: "DELETE" });
  void refreshPendingApprovals();
};

/**
 * Moves a workout (either the full proposal or a cherry-picked merge) into the user's own builder
 * drafts, flushes it to the server first, and only then removes the proposal from Approvals.
 */
export async function moveMergedWorkoutToBuilder(
  merged: { name: string; segments: WorkoutSegment[] },
  draft: DraftRow,
  find: (type: string, id: string) => Row | undefined,
): Promise<{ workoutId: string }> {
  if (draft.record_type !== "workout") {
    throw new Error("Only workout proposals can be opened in the builder.");
  }
  const target = draft.target_id ? find("workout", draft.target_id) : undefined;
  if (draft.target_id && !target) {
    throw new Error("The workout this proposal edits no longer exists.");
  }
  const extAppId =
    typeof draft.content.external_id === "string" && draft.content.external_id.startsWith("client:")
      ? draft.content.external_id.slice("client:".length).trim()
      : null;
  const workoutId = target ? appId(target) : extAppId || crypto.randomUUID();
  const baseVersion = target ? target.version : null;
  const app = theApp();
  app.drafts.update((prev) => ({
    ...prev,
    [workoutId]: {
      id: workoutId,
      name: merged.name,
      segments: merged.segments,
      savedAtMs: Date.now(),
      baseVersion,
    },
  }));
  await app.drafts.flush();
  if (app.drafts.unsent) {
    throw new Error("Could not save the builder draft right now. The proposal is still in Approvals.");
  }
  await refuse(draft.id);
  return { workoutId };
}

/**
 * Moves an agent's workout proposal into the user's own builder drafts, flushes it to the
 * server first, and only then removes the proposal from Approvals.
 */
export async function moveProposalToBuilder(
  draft: DraftRow,
  find: (type: string, id: string) => Row | undefined,
): Promise<{ workoutId: string }> {
  const proposed = proposedWorkout(draft, find);
  if (!proposed) {
    throw new Error("Could not read this workout proposal.");
  }
  return moveMergedWorkoutToBuilder(
    {
      name: typeof proposed.name === "string" ? proposed.name : "",
      segments: Array.isArray(proposed.segments) ? (proposed.segments as WorkoutSegment[]) : [],
    },
    draft,
    find,
  );
}

export type PendingWorkoutDraftInfo = {
  draftId: string;
  workoutId: string;
  name: string;
  segmentCount: number;
};

/** Lists pending agent workout drafts indexed with their resolved app_id / client id. */
export function pendingWorkoutDraftRefs(
  drafts: DraftRow[],
  find: (type: string, id: string) => Row | undefined,
): PendingWorkoutDraftInfo[] {
  const out: PendingWorkoutDraftInfo[] = [];
  for (const d of drafts) {
    if (d.record_type !== "workout") continue;
    const target = d.target_id ? find("workout", d.target_id) : undefined;
    const ext =
      typeof d.content.external_id === "string" && d.content.external_id.startsWith("client:")
        ? d.content.external_id.slice("client:".length).trim()
        : null;
    const contentId = typeof d.content.id === "string" && d.content.id.trim() ? d.content.id.trim() : null;
    const workoutId = ext || contentId || (target ? appId(target) : "");
    if (!workoutId) continue;
    const name =
      (typeof d.content.name === "string" && d.content.name.trim()) ||
      (target && typeof target.name === "string" ? target.name : "") ||
      workoutId;
    const segmentCount = Array.isArray(d.content.segments)
      ? d.content.segments.length
      : target && Array.isArray(target.segments)
        ? target.segments.length
        : 0;
    out.push({ draftId: d.id, workoutId, name, segmentCount });
  }
  return out;
}

/**
 * Approves referenced pending workout drafts first, then approves the program draft,
 * and optionally sets `active_program_id` in preferences.
 */
export async function approveProgramWithPendingWorkouts(
  programDraft: DraftRow,
  pendingDraftIdsToApprove: string[],
  find: (type: string, id: string) => Row | undefined,
  options: { makeActive?: boolean } = {},
): Promise<Row> {
  for (const draftId of pendingDraftIdsToApprove) {
    await approve(draftId);
  }
  const programRow = await approve(programDraft.id);
  if (options.makeActive) {
    const app = theApp();
    await app.store.refresh();
    const target = find("program", programRow.id) ?? programRow;
    const activeId = appId(target);
    await app.store.setPrefs({ active_program_id: activeId }, app.store.prefs);
  }
  void refreshPendingApprovals();
  return programRow;
}

export type Change = { field: string; was: unknown; now: unknown };
export type Proposal = {
  id: string;
  type: string;
  title: string;
  by: string;
  note: string | null;
  /** `link` joins or parts two records; `gone` is an edit of a record that isn't there any more. */
  kind: "new" | "edit" | "link" | "gone";
  /** The record was changed after the agent read it, so the server would refuse this. */
  outdated: boolean;
  changes: Change[];
};

const text = (v: unknown) => (typeof v === "string" && v.trim() ? v.trim() : null);

/** A draft in the person's words: which record, and each field it would change, before and after. */
export function proposal(d: DraftRow, find: (type: string, id: string) => Row | undefined, names: Map<string, string>): Proposal {
  const target = d.target_id ? find(d.record_type, d.target_id) : undefined;
  const changes = Object.entries(d.content)
    .filter(([field]) => field !== "external_id")
    .map(([field, now]) => ({ field, was: target ? (target[field] ?? target.extensions?.[field] ?? null) : null, now }))
    .filter((c) => !same(c.was, c.now));
  return {
    id: d.id,
    type: d.record_type,
    title: text(target?.name) ?? text(d.content.name) ?? text(target?.date) ?? text(d.content.date) ?? text(d.content.period_label) ?? "Untitled",
    by: names.get((d.drafted_by ?? "").replace(/^agent:/, "")) ?? "an agent",
    note: d.note,
    kind: d.record_type === "link" ? "link" : !d.target_id ? "new" : target ? "edit" : "gone",
    outdated: target !== undefined && target.version !== d.base_version,
    changes,
  };
}

/** The workout an agent's draft would leave, to show as the builder shows one. */
export function proposedWorkout(d: DraftRow, find: (type: string, id: string) => Row | undefined): Entry | null {
  if (d.record_type !== "workout") return null;
  const target = d.target_id ? find("workout", d.target_id) : undefined;
  return { ...(target ? entryOf(target) : {}), ...d.content };
}

/** The program an agent's draft would leave, combining target fields with proposed content. */
export function proposedProgram(d: DraftRow, find: (type: string, id: string) => Row | undefined): Entry | null {
  if (d.record_type !== "program") return null;
  const target = d.target_id ? find("program", d.target_id) : undefined;
  return { ...(target ?? {}), ...d.content };
}

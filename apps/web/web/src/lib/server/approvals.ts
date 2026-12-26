/** What agents proposed, for a person to approve (SCHEMA §11.1). Nothing is written before that. */
import { theApp } from "./app";
import { entryOf, same, type Entry, type Row } from "./entries";
import type { DraftRow } from "./drafts";
import { send } from "./http";

const path = (rest: string) => `/households/${encodeURIComponent(theApp().slug)}/drafts${rest}`;

export const agentDrafts = async () => (await send<{ drafts: DraftRow[] }>(path("?drafted_by=agent"))).drafts;
/** What each agent's access is called, by the id its drafts carry. */
export const agentNames = async () => {
  const { tokens } = await send<{ tokens: { id: string; label: string }[] }>("/auth/tokens");
  return new Map(tokens.map((t) => [t.id, t.label]));
};
export const approve = (id: string) => send<Row>(path(`/${id}/done`), { method: "POST", json: {} });
export const refuse = (id: string) => send<void>(path(`/${id}`), { method: "DELETE" });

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

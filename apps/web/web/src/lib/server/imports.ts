/** Bringing in the two exports (SCHEMA §8). The report is the server's; these are its words. */
import { send } from "./http";
import { householdPath } from "./session";

type Line = { source?: string; place?: string; why?: string };
type TypeLine = { in_export: number; outcomes: Record<string, number>; first_day?: string | null; last_day?: string | null };
type FileLine = { exported_at: string | null; complete: boolean; problems?: string[]; key_known: boolean };
export type ImportReport = {
  status: string;
  why?: string;
  dry_run: boolean;
  phone: FileLine;
  relay: FileLine | null;
  counts_off?: string[];
  types?: Record<string, TypeLine>;
  relay_types?: Record<string, TypeLine>;
  lists?: Record<string, Line[]>;
};

/** Send a file in parts, so a large one doesn't have to go again from the start. */
export async function upload(file: Blob, progress: (share: number) => void): Promise<string> {
  const { id, part_bytes } = await send<{ id: string; part_bytes: number }>(householdPath("/import/files"), { method: "POST", json: {} });
  for (let at = 0; at < file.size; at += part_bytes) {
    await send(householdPath(`/import/files/${id}?offset=${at}`), { method: "PUT", raw: file.slice(at, at + part_bytes, "application/octet-stream") });
    progress(Math.min(1, (at + part_bytes) / file.size));
  }
  return id;
}

export const runImport = (phone: string, relay: string | null, dry_run: boolean, accept_incomplete: string[]) =>
  send<ImportReport>(householdPath("/import/runs"), { json: { phone, ...(relay ? { relay } : {}), dry_run, accept_incomplete } });

export function headline(r: ImportReport): string {
  if (r.status === "ok") return r.dry_run ? "Everything adds up. This is what an import would do; nothing has changed yet." : "Imported. Everything adds up.";
  return r.why === "incomplete" ? "Nothing was imported: an export says it is incomplete." : "Nothing was imported: the counts don't match the export.";
}

/** The exports that say something is missing from them. */
export const incomplete = (r: ImportReport): string[] => (["phone", "relay"] as const).filter((k) => r[k] && !r[k]!.complete);

const LISTS: [string, string][] = [
  ["only_on_the_relays", "Only on the relays (imported; delete any you had removed)"],
  ["differences", "Different in the two exports (both copies are kept)"],
  ["changed_since_import", "Changed since an earlier import (not overwritten)"],
  ["deleted", "Deleted before (stay deleted)"],
  ["held_back", "Held back"],
  ["unreadable", "Unreadable (kept as they are)"],
  ["unknown_types", "Unknown types (kept as they are)"],
  ["in_progress", "Still in progress on the phone"],
];

export const looks = (r: ImportReport) =>
  LISTS.flatMap(([key, title]) => {
    const all = r.lists?.[key] ?? [];
    return all.length ? [{ key, title, lines: all.map((l) => [`${l.source ?? ""}, ${(l.place ?? "").replace(/_/g, " ")}`, l.why && l.why !== key ? l.why.replace(/_/g, " ") : ""].filter(Boolean).join(": ")) }] : [];
  });

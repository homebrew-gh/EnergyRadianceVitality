/** The open household's records for the pages. One at a time; another person or household starts anew. */
import { api } from "../api";
import { invalidateAppDataCache } from "../appDataCache";
import { ai } from "./ai";
import { Documents } from "./documents";
import { Drafts } from "./drafts";
import { appId, type Row } from "./entries";
import { send } from "./http";
import { Store } from "./store";

export type OpenApp = { slug: string; store: Store; documents: Documents; drafts: Drafts };
let open: OpenApp | null = null;

/** Read everything, and point the pages' reading and saving at this server. */
export async function openApp(slug: string, me: string): Promise<OpenApp> {
  closeApp();
  const store = new Store(slug, me);
  const documents = new Documents(store);
  Object.assign(api, ai, { listAppData: () => documents.list(), publishAppData: documents.save.bind(documents) });
  await store.refresh();
  const drafts = new Drafts(slug, me, store);
  await drafts.load();
  return (open = { slug, store, documents, drafts });
}

export function closeApp() {
  open?.drafts.stop();
  open = null;
  invalidateAppDataCache();
}

export function theApp(): OpenApp {
  if (!open) throw new Error("no household is open");
  return open;
}

export type Role = "gps" | "heart_rate";
export type Recording = { recordId: string; plural: string; role: Role; sessionId: string; date: string | null; count: number };

/** The routes and heart rate recordings the server holds, newest first. Body photos are not among them (H7). */
export function recordings(store: Store): Recording[] {
  const TYPES = { cardio_session: "cardio-sessions", weight_workout: "weight-workouts", workout_run: "workout-runs", unified_session: "unified-sessions" };
  const out: (Recording & { at: string })[] = [];
  for (const [type, plural] of Object.entries(TYPES)) {
    for (const row of store.all(type)) {
      for (const f of (row.files ?? []) as { role: string; status: string; item_count: number }[]) {
        if ((f.role !== "gps" && f.role !== "heart_rate") || f.status !== "stored") continue;
        out.push({ recordId: row.id, plural, role: f.role, sessionId: appId(row), date: dayOf(row), count: f.item_count, at: `${dayOf(row) ?? ""} ${row.id}` });
      }
    }
  }
  return out.sort((a, b) => (a.at < b.at ? 1 : a.at > b.at ? -1 : a.role < b.role ? -1 : 1)).map(({ at: _, ...r }) => r);
}

const dayOf = (row: Row) => (typeof row.date === "string" ? row.date : typeof row.started_utc === "string" ? row.started_utc.slice(0, 10) : null);

export type GpsPoint = { lat: number; lon: number; epochSeconds: number };
export type HeartSample = { bpm: number; epochSeconds: number };
export type Series<T> = { item_count: number; items: T[] };

/** The recording itself, with as many of its points as the server gives at once. */
export const series = <T>(r: Recording) =>
  send<Series<T>>(`/households/${encodeURIComponent(theApp().slug)}/${r.plural}/${r.recordId}/series?role=${r.role}&points=5000`);

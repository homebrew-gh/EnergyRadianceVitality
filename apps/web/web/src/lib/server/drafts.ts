/**
 * Unfinished workouts, kept on the server as this person's drafts so they follow them to any
 * browser (SCHEMA §11.1). This browser holds a copy only until the server has it.
 */
import { ApiError } from "../apiError";
import type { SavedWorkoutDraft, WorkoutDrafts } from "../workoutDraftStorage";
import type { WorkoutSegment } from "../workoutTraining";
import { appId, epochOf, same, type Entry } from "./entries";
import { send as realSend } from "./http";
import type { Sender, Store } from "./store";

export type DraftRow = {
  id: string;
  record_type: string;
  target_id: string | null;
  base_version: number | null;
  content: Entry;
  drafted_by: string | null;
  note: string | null;
  created_utc: string;
  updated_utc: string;
};

type Storage = Pick<globalThis.Storage, "getItem" | "setItem" | "removeItem">;
/**
 * A draft's note says which version of which workout it was started from: the server's own number may
 * be a later one, and the workout may be deleted by the time the draft is read.
 */
const noteOf = (id: string, version: number) => `Started from version ${version} of ${id}`;
const started = (d: DraftRow) => /^Started from version (\d+) of (.+)$/.exec(d.note ?? "");
const baseOf = (d: DraftRow) => Number(started(d)?.[1] ?? d.base_version) || null;
const PAUSE = 800;
const RETRY = 5000;

export class Drafts {
  /** What the pages show. Replaced, never changed, so React sees a change. */
  current: WorkoutDrafts = {};
  /** True while the server hasn't got the latest. */
  unsent = false;
  /** Goes up each time the server's list was read, so an open page knows to look again. */
  loads = 0;
  private rows = new Map<string, DraftRow>();
  private dirty = new Set<string>();
  private timer: ReturnType<typeof setTimeout> | null = null;
  private busy: Promise<void> | null = null;
  private listeners = new Set<() => void>();
  private readonly key: string;

  constructor(
    private readonly slug: string,
    me: string,
    private readonly store: Store,
    private readonly send: Sender = realSend,
    private readonly storage: Storage = localStorage,
  ) {
    this.key = `erv-unsent-drafts:${me}:${slug}`;
  }

  subscribe = (f: () => void) => {
    this.listeners.add(f);
    return () => void this.listeners.delete(f);
  };
  private changed() {
    this.listeners.forEach((f) => f());
  }

  private path = (rest: string) => `/households/${encodeURIComponent(this.slug)}/drafts${rest}`;

  /** The drafts as the server has them, with what this browser couldn't send yet on top. */
  async load() {
    await this.busy;
    await this.readRows();
    const next: WorkoutDrafts = {};
    for (const [id, row] of this.rows) {
      const { name, segments } = row.content;
      next[id] = {
        id,
        name: typeof name === "string" ? name : "",
        segments: Array.isArray(segments) ? (segments as WorkoutSegment[]) : [],
        savedAtMs: epochOf(row.updated_utc) * 1000,
        baseVersion: baseOf(row),
      };
    }
    for (const [id, draft] of Object.entries(this.unsentCopy())) {
      this.dirty.add(id);
      if (draft) next[id] = draft;
      else delete next[id];
    }
    // What was typed while the list was on its way stays.
    for (const id of this.dirty) if (this.current[id]) next[id] = this.current[id]!;
    this.current = next;
    this.loads++;
    this.changed();
    if (this.dirty.size) await this.flush();
  }

  private async readRows() {
    const { drafts } = await this.send<{ drafts: DraftRow[] }>(this.path(""));
    const byRecord = new Map(this.store.all("workout").map((r) => [r.id, appId(r)]));
    this.rows.clear();
    // Newest first, so a person's latest wins if there are two for one workout.
    for (const d of drafts) {
      // An agent's draft waits in the approval list.
      if (d.record_type !== "workout" || d.drafted_by?.startsWith("agent:")) continue;
      const own = typeof d.content.external_id === "string" ? d.content.external_id.replace(/^client:/, "") : null;
      const id = (d.target_id && byRecord.get(d.target_id)) || own || started(d)?.[2] || d.id;
      if (!this.rows.has(id)) this.rows.set(id, d);
    }
  }

  update = (change: (prev: WorkoutDrafts) => WorkoutDrafts) => {
    const prev = this.current;
    const next = { ...change(prev) };
    let differs = false;
    for (const id of new Set([...Object.keys(prev), ...Object.keys(next)])) {
      const [was, now] = [prev[id], next[id]];
      if (was && now) {
        if (was === now || saysTheSame(was, now)) {
          next[id] = was;
          continue;
        }
        next[id] = { ...now, baseVersion: was.baseVersion ?? now.baseVersion };
      }
      differs = true;
      this.dirty.add(id);
    }
    if (!differs) return;
    this.current = next;
    this.keepCopy();
    this.changed();
    this.later(PAUSE);
  };

  private later(ms: number) {
    if (this.timer) clearTimeout(this.timer);
    this.timer = setTimeout(() => void this.flush(), ms);
  }

  /** Send what the server doesn't have. Keeps trying while it can't be reached. */
  flush(): Promise<void> {
    if (this.timer) clearTimeout(this.timer);
    this.timer = null;
    this.busy = (this.busy ?? Promise.resolve()).then(() => this.sendAll()).finally(() => (this.busy = null));
    return this.busy;
  }

  private async sendAll() {
    for (const id of [...this.dirty]) {
      const draft = this.current[id];
      try {
        await this.sendOne(id, draft);
        if (this.current[id] === draft) this.dirty.delete(id);
        else this.later(PAUSE);
      } catch (e) {
        this.unsent = true;
        this.keepCopy();
        this.changed();
        // Signed out, or no connection: this browser keeps the copy until it works.
        if (!(e instanceof ApiError) || e.status !== 401) this.later(RETRY);
        return;
      }
    }
    if (this.unsent) {
      this.unsent = false;
      this.changed();
    }
    this.keepCopy();
  }

  private async sendOne(id: string, draft: SavedWorkoutDraft | undefined) {
    const known = this.rows.get(id);
    await this.readRows();
    let row = this.rows.get(id);
    // Another browser wrote this draft since this one read it: keep that text as a draft of its own.
    if (row && row.updated_utc !== known?.updated_utc) await this.keepOther(row, known, draft);
    if (!draft) {
      if (row) await this.send(this.path(`/${row.id}`), { method: "DELETE" }).catch(gone);
      this.rows.delete(id);
      return;
    }
    const content: Entry = { name: draft.name, segments: draft.segments };
    const asNew = { ...content, external_id: `client:${id}` };
    const note = draft.baseVersion ? noteOf(id, draft.baseVersion) : undefined;
    if (row) {
      const put = await this.send<DraftRow>(this.path(`/${row.id}`), { method: "PUT", json: { content: row.target_id ? content : asNew, note } }).catch(gone);
      if (put) return void this.rows.set(id, put);
      // Its workout was deleted meanwhile, so it goes on as a new one.
      await this.send(this.path(`/${row.id}`), { method: "DELETE" }).catch(gone);
      await this.store.refresh();
      row = undefined;
    }
    const target = this.store.find("workout", id)?.id ?? null;
    const json = { record_type: "workout", target_id: target, content: target ? content : asNew, note };
    this.rows.set(id, await this.send<DraftRow>(this.path(""), { json }));
  }

  private async keepOther(row: DraftRow, known: DraftRow | undefined, mine: SavedWorkoutDraft | undefined) {
    const { name, segments } = row.content;
    const says = (c: Entry | undefined) => c && same([c.name, c.segments], [name, segments]);
    if (says(known?.content) || (mine && says(mine as unknown as Entry))) return;
    const id = crypto.randomUUID();
    const content = { name: `${typeof name === "string" && name ? name : "Untitled workout"} (from another browser)`, segments, external_id: `client:${id}` };
    const kept = await this.send<DraftRow>(this.path(""), { json: { record_type: "workout", content } });
    this.rows.set(id, kept);
    this.current = { ...this.current, [id]: { id, name: content.name, segments: segments as WorkoutSegment[], savedAtMs: Date.now(), baseVersion: null } };
    this.changed();
  }

  private unsentCopy(): Record<string, SavedWorkoutDraft | null> {
    try {
      return JSON.parse(this.storage.getItem(this.key) ?? "{}") as Record<string, SavedWorkoutDraft | null>;
    } catch {
      return {};
    }
  }

  private keepCopy() {
    try {
      if (!this.dirty.size) this.storage.removeItem(this.key);
      else this.storage.setItem(this.key, JSON.stringify(Object.fromEntries([...this.dirty].map((id) => [id, this.current[id] ?? null]))));
    } catch {
      // Storage full or blocked: the page still has it, and the leave warning stands.
    }
  }

  stop() {
    if (this.timer) clearTimeout(this.timer);
  }
}

const saysTheSame = (a: SavedWorkoutDraft, b: SavedWorkoutDraft) => a.name === b.name && same(a.segments, b.segments);

function gone(e: unknown): null {
  if (e instanceof ApiError && e.status === 404) return null;
  throw e;
}

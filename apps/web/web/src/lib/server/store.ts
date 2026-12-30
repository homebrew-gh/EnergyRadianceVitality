/**
 * This person's records, kept up to date with the server's change feed, and the one place that
 * writes them. An edit sends only what changed and the version it was made from (SCHEMA §11.1).
 */
import { ApiError } from "../apiError";
import { appId, bodyOf, entryOf, isObject, same, withChange, type Entry, type Row } from "./entries";
import { send as realSend, type Send } from "./http";

export const PLURAL: Record<string, string> = {
  exercise: "exercises", stretch: "stretches", cardio_activity: "cardio-activities", workout: "workouts", program: "programs",
  program_mark: "program-marks", weight_routine: "weight-routines", cardio_routine: "cardio-routines", cardio_quick_launch: "cardio-quick-launches",
  stretch_routine: "stretch-routines", workout_run: "workout-runs", weight_workout: "weight-workouts", cardio_session: "cardio-sessions",
  stretch_session: "stretch-sessions", unified_session: "unified-sessions", unified_routine: "unified-routines", heat_cold_session: "heat-cold-sessions",
  light_device: "light-devices", light_routine: "light-routines", light_session: "light-sessions", supplement: "supplements",
  supplement_routine: "supplement-routines", supplement_log: "supplement-logs", fast: "fasts", body_day: "body-days", reminder: "reminders", goal: "goals",
  equipment: "equipment", training_profile: "training-profiles", standard: "standards", standard_result: "standard-results", coach_review: "coach-reviews",
};

export type Sender = <T>(path: string, opts?: Send) => Promise<T>;
export type Prefs = { values: Entry; version: number };

/** Someone changed the record after this page read it. `theirs` is null when they deleted it. */
export class ClashError extends ApiError {
  constructor(
    readonly type: string,
    readonly id: string,
    readonly theirs: Entry | null,
  ) {
    super(409, `${theirs ? "This was changed" : "This was deleted"} somewhere else since you opened it. Reload the page to see it, then make your change again.`);
    this.name = "ClashError";
  }
}

/** What a field is when it has nothing in it, for the ones that can't be `null`. */
const EMPTY: Record<string, unknown> = {
  category: "other", rep_per_set_capable: true, hold_seconds_per_stretch: 30, cardio_filter: "any", selected: true,
  target_days: 0, target_hours: 0, fasting_hours: 0, eating_hours: 0, hold_seconds_by_stretch: {}, measurements_cm: {}, dosage_plan: {}, details: {},
};
const cleared = (field: string, was: unknown) => (field in EMPTY ? EMPTY[field] : Array.isArray(was) ? [] : typeof was === "boolean" ? false : null);

type Page = { changed: (Row & { deleted: boolean; ref: string })[]; removed: { id: string }[]; next_cursor: string; more: boolean };

export class Store {
  private rows = new Map<string, Row>();
  private cursor: string | null = null;
  private queue: Promise<unknown> = Promise.resolve();
  prefs: Prefs = { values: {}, version: 0 };
  /** Goes up whenever anything here changes. */
  revision = 0;

  constructor(
    private readonly slug: string,
    private readonly me: string,
    private readonly send: Sender = realSend,
  ) {}

  /** One at a time, so a refresh never lands in the middle of a save. */
  private turn<T>(work: () => Promise<T>): Promise<T> {
    const next = this.queue.then(work, work);
    this.queue = next.catch(() => undefined);
    return next;
  }

  private path = (rest: string) => `/households/${encodeURIComponent(this.slug)}${rest}`;

  /** Everything the first time, and what changed since after that. */
  refresh(): Promise<void> {
    return this.turn(async () => {
      try {
        await this.read();
      } catch (e) {
        // The server was restored or the feed was cut short: start over.
        if (!(e instanceof ApiError) || e.status !== 410) throw e;
        this.cursor = null;
        await this.read();
      }
    });
  }

  private async read() {
    const fresh = this.cursor === null;
    const rows = fresh ? new Map<string, Row>() : this.rows;
    let cursor = this.cursor;
    let changed = fresh;
    for (let more = true; more; ) {
      const page: Page = await this.send(this.path(`/changes?limit=500${cursor ? `&cursor=${encodeURIComponent(cursor)}` : ""}`));
      for (const row of page.changed) {
        if (row.deleted) changed = rows.delete(row.id) || changed;
        else if (row.owner_user_id === this.me) {
          changed ||= rows.get(row.id)?.version !== row.version;
          rows.set(row.id, row);
        }
      }
      for (const { id } of page.removed) changed = rows.delete(id) || changed;
      ({ next_cursor: cursor, more } = page);
    }
    const prefs = await this.readPrefs();
    if (prefs.version !== this.prefs.version) changed = true;
    [this.rows, this.cursor, this.prefs] = [rows, cursor, prefs];
    if (changed) this.revision++;
  }

  private async readPrefs(): Promise<Prefs> {
    const p = await this.send<{ preferences: Entry; version: number }>(this.path("/preferences"));
    return { values: p.preferences, version: p.version };
  }

  /** True when the server holds at least one record for this person (built-in catalogs are excluded). */
  hasAnyRecords(): boolean {
    return this.rows.size > 0;
  }

  /** This person's records of a type, oldest first. */
  all(type: string): Row[] {
    return [...this.rows.values()].filter((r) => r.type === type).sort((a, b) => (a.id < b.id ? -1 : 1));
  }

  find(type: string, id: string): Row | undefined {
    return [...this.rows.values()].find((r) => r.type === type && appId(r) === id);
  }

  private put(row: Row) {
    this.rows.set(row.id, row);
    this.revision++;
    return row;
  }

  private async now(row: Row): Promise<Row | null> {
    try {
      return this.put(await this.send<Row>(this.path(`/${PLURAL[row.type]}/${row.id}`)));
    } catch (e) {
      if (!(e instanceof ApiError) || e.status !== 404) throw e;
      this.rows.delete(row.id);
      this.revision++;
      return null;
    }
  }

  /** A new record. Sending the same one twice makes one. */
  create(type: string, id: string, entry: Entry, more: Entry = {}): Promise<Row> {
    return this.turn(async () => {
      const body = { ...bodyOf(type, entry), ...more };
      const external_id = `client:${id}`;
      const make = () => this.send<Row>(this.path(`/${PLURAL[type]}`), { json: { ...body, external_id, visibility: "private" } });
      const row = this.put(await make());
      // The server answers with the record that has this id already, if there is one.
      const text = (v: unknown) => (typeof v === "string" ? v.trim() : v);
      const different = Object.entries(body).some(([k, v]) => !same(text(row[k] ?? row.extensions?.[k]), text(v)));
      if (!different) return row;
      // A random id is this page's own, from a try whose answer was lost.
      if (/^(custom-)?[0-9a-f]{8}-/.test(id)) return this.patch(row, entry);
      throw new ClashError(type, id, entryOf(row));
    });
  }

  /** Change `row`, as it was read, to say what `entry` says. */
  edit(row: Row, entry: Entry): Promise<Row> {
    return this.turn(() => this.patch(row, entry));
  }

  private async patch(row: Row, entry: Entry): Promise<Row> {
    const [was, now] = [bodyOf(row.type, entryOf(row)), bodyOf(row.type, entry)];
    const json: Entry = {};
    for (const k of new Set([...Object.keys(was), ...Object.keys(now)])) {
      if (!same(was[k], now[k])) json[k] = now[k] ?? cleared(k, was[k]);
    }
    if (!Object.keys(json).length) return row;
    try {
      return this.put(await this.send<Row>(this.path(`/${PLURAL[row.type]}/${row.id}`), { method: "PATCH", json: { ...json, expected_version: row.version } }));
    } catch (e) {
      if (!(e instanceof ApiError) || (e.status !== 409 && e.status !== 404)) throw e;
      const theirs = await this.now(row);
      throw new ClashError(row.type, appId(row), theirs && entryOf(theirs));
    }
  }

  /** Delete `row`, unless it was changed since it was read. */
  remove(row: Row): Promise<void> {
    return this.turn(async () => {
      const theirs = await this.now(row);
      if (!theirs) return;
      if (theirs.version !== row.version) throw new ClashError(row.type, appId(row), entryOf(theirs));
      await this.send(this.path(`/${PLURAL[row.type]}/${row.id}`), { method: "DELETE" });
      this.rows.delete(row.id);
      this.revision++;
    });
  }

  /** Change some preferences, leaving the rest as they are now. `seen` is what the page had. */
  setPrefs(changes: Entry, seen: Prefs): Promise<Prefs> {
    return this.turn(async () => {
      let base = this.prefs;
      for (let tries = 0; ; tries++) {
        const other = Object.keys(changes).find((k) => !same(base.values[k], seen.values[k]) && !same(base.values[k], changes[k]));
        if (other) {
          this.prefs = base;
          this.revision++;
          throw new ApiError(409, "This setting was changed somewhere else since you opened it. Reload the page, then make your change again.");
        }
        const values = { ...base.values, ...changes };
        if (same(values, base.values)) return (this.prefs = base);
        try {
          const { version } = await this.send<{ version: number }>(this.path("/preferences"), { method: "PUT", json: { preferences: values, expected_version: base.version } });
          this.revision++;
          return (this.prefs = { values, version });
        } catch (e) {
          if (!(e instanceof ApiError) || e.status !== 409 || tries > 2) throw e;
          base = await this.readPrefs();
        }
      }
    });
  }
}

/** The entry to save: `row`'s own, with what the person changed between `was` and `now`. */
export function merged(row: Row, was: Entry, now: Entry): Entry {
  const out = withChange(entryOf(row), was, now);
  return isObject(out) ? out : now;
}

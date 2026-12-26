/**
 * The pages' documents, made from the server's records, and a changed document as the records to
 * save. The pages came from the relays, where everything was a document (`erv/...`). Keeping that
 * shape at this one seam lets every page work from the server without being written again.
 */
import cardioCatalog from "../../../../../../server/catalogs/cardio_activities.json";
import exerciseCatalog from "../../../../../../server/catalogs/exercises.json";
import stretchCatalog from "../../../../../../server/catalogs/stretches.json";
import { ApiError } from "../apiError";
import type { AppDataListResponse, AppDataRecord } from "../api";
import { CARDIO_ROUTINES_D_TAG, cardioMasterPayload, parseCardioMasterPayload } from "../cardioTraining";
import { CARDIO_CATALOG_D_TAG, STRETCH_CATALOG_D_TAG, WEIGHT_CATALOG_D_TAG } from "../catalog";
import { COACH_REVIEW_D_TAG } from "../coachReviewSync";
import { COACH_WEEKLY_D_TAG_PREFIX, coachWeeklyDTag } from "../coachWeekly";
import { CUSTOM_STANDARDS_D_TAG, parseCustomStandards, serializeCustomStandards } from "../customStandards";
import { FITNESS_EQUIPMENT_D_TAG, fitnessEquipmentPayload, parseFitnessEquipmentPayload } from "../fitnessEquipment";
import { parseProgramMasterPayload, PROGRAMS_MASTER_D_TAG, programMasterPayload } from "../programTraining";
import { parseStandardResults, serializeStandardResults, STANDARD_RESULTS_D_TAG } from "../standardResults";
import { STRETCHING_ROUTINES_D_TAG } from "../stretchTraining";
import { parseTrainingProfilePayload, TRAINING_PROFILE_D_TAG, trainingProfilePayload } from "../trainingProfile";
import { WEIGHT_EXERCISES_D_TAG, WEIGHT_ROUTINES_D_TAG } from "../weightTraining";
import { WORKOUTS_LIBRARY_D_TAG } from "../workoutTraining";
import { appId, entryOf, epochOf, isObject, same, type Entry, type Row } from "./entries";
import { merged, type Prefs, type Store } from "./store";
import { zoneInputs, zoneSeconds } from "./zones";

const BUILT_IN: Record<string, Entry[]> = {
  exercise: exerciseCatalog.entries,
  stretch: stretchCatalog.entries,
  cardio_activity: cardioCatalog.entries,
};
export const isBuiltIn = (type: string, id: string) => BUILT_IN[type]!.some((e) => e.id === id);

/** One of the lists in a document: where it is, and what its entries are. */
type List = { key: string; type: string; /** The type's records that belong in this list. */ has?: (row: Row) => boolean };
type Spec = {
  lists: List[];
  /** Keys of the document that are the person's preferences. */
  prefs?: Record<string, { name: string; read?: (v: unknown) => unknown; write?: (v: unknown, was: unknown) => unknown }>;
  /** The document as the page writes it back when nothing was changed. */
  asWritten?: (text: string) => string;
  extra?: Entry;
};

const packs = {
  name: "enabled_weight_exercise_pack_ids_v1",
  // The phone keeps this list as text with commas, and nothing at all when it is empty.
  read: (v: unknown) => String(v).split(",").map((id) => id.trim()).filter(Boolean),
  write: (v: unknown) => [...((v as string[] | undefined) ?? [])].sort().join(",") || null,
};
const custom = (row: Row) => !isBuiltIn(row.type, appId(row));

const SPECS: Record<string, Spec> = {
  [WEIGHT_EXERCISES_D_TAG]: { lists: [{ key: "exercises", type: "exercise", has: custom }] },
  [WEIGHT_ROUTINES_D_TAG]: { lists: [{ key: "routines", type: "weight_routine" }] },
  [STRETCHING_ROUTINES_D_TAG]: { lists: [{ key: "routines", type: "stretch_routine" }] },
  [CARDIO_ROUTINES_D_TAG]: {
    lists: [
      { key: "routines", type: "cardio_routine" },
      { key: "customActivityTypes", type: "cardio_activity", has: custom },
      { key: "quickLaunches", type: "cardio_quick_launch" },
    ],
    asWritten: (t) => cardioMasterPayload(parseCardioMasterPayload(t)),
  },
  [WORKOUTS_LIBRARY_D_TAG]: { lists: [{ key: "workouts", type: "workout" }] },
  [PROGRAMS_MASTER_D_TAG]: {
    lists: [{ key: "programs", type: "program" }],
    prefs: { activeProgramId: { name: "active_program_id" }, strategy: { name: "program_strategy" } },
    asWritten: (t) => programMasterPayload(parseProgramMasterPayload(t)),
  },
  [FITNESS_EQUIPMENT_D_TAG]: {
    lists: [{ key: "equipment", type: "equipment" }],
    prefs: { gymMembership: { name: "gym_membership" }, enabledWeightExercisePackIds: packs },
    asWritten: (t) => fitnessEquipmentPayload(parseFitnessEquipmentPayload(t)),
  },
  [STANDARD_RESULTS_D_TAG]: {
    lists: [{ key: "results", type: "standard_result" }],
    asWritten: (t) => serializeStandardResults(parseStandardResults(t), 0),
  },
  [CUSTOM_STANDARDS_D_TAG]: {
    lists: [{ key: "standards", type: "standard" }],
    asWritten: (t) => serializeCustomStandards(parseCustomStandards(t), 0),
  },
};
const CATALOGS: Record<string, List> = {
  [WEIGHT_CATALOG_D_TAG]: { key: "exercises", type: "exercise" },
  [STRETCH_CATALOG_D_TAG]: { key: "stretches", type: "stretch" },
  [CARDIO_CATALOG_D_TAG]: { key: "activities", type: "cardio_activity" },
};

/** What a page was given: the records behind its document, by app id. A save starts from here. */
type Given = { rows: Map<string, Row>; doc: Entry; prefs: Prefs };

const rowsOf = (store: Store, list: List) => store.all(list.type).filter(list.has ?? (() => true));
const catalogEntry = (row: Row): Entry => {
  const e = entryOf(row);
  return row.type === "cardio_activity" ? { ...e, displayName: e.name, section: e.section ?? "steady" } : e;
};

function listDoc(store: Store, spec: Spec, changedAt: number): Given {
  const rows = new Map<string, Row>();
  const doc: Entry = { ...spec.extra, lastModifiedEpochSeconds: changedAt, libraryUpdatedAtEpochSeconds: changedAt, masterUpdatedAtEpochSeconds: changedAt };
  for (const list of spec.lists) {
    doc[list.key] = rowsOf(store, list).map((r) => {
      rows.set(`${list.key}/${appId(r)}`, r);
      return entryOf(r);
    });
  }
  for (const [key, p] of Object.entries(spec.prefs ?? {})) {
    const v = store.prefs.values[p.name];
    if (v !== undefined && v !== null) doc[key] = p.read ? p.read(v) : v;
  }
  if (spec.lists[0]!.type === "workout") {
    // The builder tells a clash by these, and shows when each was last saved.
    doc.versions = Object.fromEntries([...rows.values()].map((r) => [appId(r), r.version]));
    doc.workouts = (doc.workouts as Entry[]).map((e, i) => ({ ...e, lastModifiedEpochSeconds: epochOf([...rows.values()][i]!.updated_utc) }));
  }
  return { rows, doc, prefs: store.prefs };
}

/** The built-in list with this person's changes to it, and their own entries. */
function catalogDoc(store: Store, list: List): Given {
  const own = new Map(store.all(list.type).map((r) => [appId(r), r]));
  const builtIn = BUILT_IN[list.type]!;
  const entries = builtIn.map((e) => (own.has(e.id as string) ? { ...e, ...catalogEntry(own.get(e.id as string)!) } : e));
  for (const [id, r] of own) if (!isBuiltIn(list.type, id)) entries.push(catalogEntry(r));
  return {
    rows: new Map([...own].map(([id, r]) => [`${list.key}/${id}`, r])),
    doc: { catalogVersion: 1, publishedAtEpochSeconds: 0, [list.key]: entries },
    prefs: store.prefs,
  };
}

/** Everything the server holds about heart rate that the pages read, with the time in zones. */
function withHeart(row: Row, zones: ReturnType<typeof zoneInputs>): Entry {
  const entry = entryOf(row);
  const file = (row.files as { role: string; item_count: number | null; preview?: [number, number][] | null }[] | undefined)?.find((f) => f.role === "heart_rate");
  const hr = isObject(entry.heartRate) ? entry.heartRate : {};
  if (hr.load || !file?.preview || file.preview.length < 2) return entry;
  const seconds = zoneSeconds(file.preview, zones);
  const load = {
    sampleCount: file.item_count ?? file.preview.length,
    durationSeconds: seconds.reduce((a, b) => a + b, 0),
    zoneSeconds: seconds,
    zoneMethod: zones.method,
    maxBpm: zones.max,
    restingBpm: zones.resting,
  };
  return { ...entry, heartRate: { ...hr, load } };
}

type Day = { [key: string]: Entry[] };

/** The logs, one document for each day. */
function dayDocs(store: Store): [tag: string, doc: Entry][] {
  const profile = store.all("training_profile")[0]?.profile;
  const zones = zoneInputs(store.prefs.values, isObject(profile) ? profile : {});
  const days = new Map<string, Day>();
  const add = (silo: string, date: unknown, key: string, entry: Entry) => {
    const tag = `erv/${silo}/${date}`;
    const day = days.get(tag) ?? days.set(tag, {}).get(tag)!;
    (day[key] ??= []).push(entry);
  };
  const runs = new Map(store.all("workout_run").map((r) => [appId(r), withHeart(r, zones)]));
  /** Which run of a library workout a session was part of, as the phone writes it beside the session. */
  const session = (row: Row) => {
    const entry = withHeart(row, zones);
    if (!row.run_id) return entry;
    const run = runs.get(String(row.run_id));
    const link = { sessionId: row.run_id, workoutId: run?.workoutId ?? "", segmentId: row.run_segment_id ?? "", itemId: row.run_item_id ?? "" };
    return { ...entry, workoutLink: { ...link, displayRef: run?.displayRef ?? "", sessionHeartRate: run?.heartRate ?? null } };
  };
  for (const r of store.all("weight_workout")) add("weight", r.date, "workouts", session(r));
  for (const r of store.all("cardio_session")) add("cardio", r.date, "sessions", session(r));
  for (const r of store.all("heat_cold_session")) add(r.mode === "SAUNA" ? "sauna" : "cold", r.date, "sessions", entryOf(r));
  for (const r of store.all("light_session")) add("light", r.date, "sessions", entryOf(r));
  for (const r of store.all("supplement_log")) {
    if (r.kind === "routine") add("supplements", r.date, "routineRuns", entryOf(r));
    else for (const intake of (r.intakes as Entry[] | null) ?? []) add("supplements", r.date, "adHocIntakes", intake);
  }
  for (const r of store.all("fast")) {
    const at = new Date(String(r.started_utc));
    const two = (n: number) => String(n).padStart(2, "0");
    add("fasting", `${at.getFullYear()}-${two(at.getMonth() + 1)}-${two(at.getDate())}`, "sessions", entryOf(r));
  }
  return [
    ...[...days].map(([tag, day]): [string, Entry] => [tag, { date: tag.slice(-10), ...day }]),
    ...store.all("body_day").map((r): [string, Entry] => [`erv/body_tracker/${r.date}`, entryOf(r)]),
  ];
}

const latest = (rows: Row[]) => [...rows].sort((a, b) => epochOf(b.generated_utc) - epochOf(a.generated_utc))[0];

export class Documents {
  private given = new Map<string, Given>();
  private last: AppDataListResponse | null = null;
  private at = -1;

  constructor(private readonly store: Store) {}

  /** Every document as the server has it now. Each one's `event_id` says which reading it is from. */
  async list(): Promise<AppDataListResponse> {
    await this.store.refresh();
    const { store } = this;
    if (this.last && this.at === store.revision) return this.last;
    this.at = store.revision;
    const now = Math.floor(Date.now() / 1000);
    const records: AppDataRecord[] = [];
    const add = (tag: string, doc: Entry, given?: Given) => {
      const event_id = `${tag}@${store.revision}`;
      if (given) this.given.set(event_id, given);
      records.push({ event_id, d_tag: tag, created_at: now, ciphertext: "", plaintext: JSON.stringify(doc) });
    };
    for (const [tag, spec] of Object.entries(SPECS)) {
      const g = listDoc(store, spec, now);
      add(tag, g.doc, g);
    }
    for (const [tag, list] of Object.entries(CATALOGS)) {
      const g = catalogDoc(store, list);
      add(tag, g.doc, g);
    }
    const profile = store.all("training_profile")[0];
    const profileDoc = isObject(profile?.profile) ? profile.profile : {};
    const profileGiven = { rows: new Map(profile ? [["me", profile]] : []), doc: profileDoc, prefs: store.prefs };
    // Also when there is none yet, so that saving one never writes over one made elsewhere meanwhile.
    add(TRAINING_PROFILE_D_TAG, profileDoc, profileGiven);
    const reviews = store.all("coach_review");
    if (reviews.length) add(COACH_REVIEW_D_TAG, entryOf(latest(reviews)!));
    for (const r of reviews) if (r.week_start) add(coachWeeklyDTag(String(r.week_start)), entryOf(r));
    const lengthUnit = store.prefs.values.body_length_unit;
    if (lengthUnit) add("erv/body_tracker/settings", { lengthUnit, updatedAtEpochSeconds: now });
    for (const [tag, doc] of dayDocs(store)) add(tag, doc);
    const count = (silo: string) => records.filter((r) => new RegExp(`^erv/${silo}/\\d`).test(r.d_tag!)).length;
    this.last = {
      records,
      meta: {
        relay_events_fetched: records.length, relay_fetch_limit: 0, relay_fetch_possibly_truncated: false, relay_urls_queried: [],
        training_weight_day_logs_on_relay: count("weight"), training_cardio_day_logs_on_relay: count("cardio"), workout_library_complete: true,
      },
    };
    return this.last;
  }

  /**
   * Save a page's document. `seen` is the `event_id` of the one the page started from, so only what
   * the person changed since is sent, and a change made elsewhere meanwhile is never undone.
   */
  async save({ d_tag, plaintext, seen }: { d_tag: string; plaintext: string; seen?: string | null }): Promise<{ event_id: string }> {
    if (d_tag === COACH_REVIEW_D_TAG || d_tag.startsWith(COACH_WEEKLY_D_TAG_PREFIX)) {
      await this.saveReview(JSON.parse(plaintext) as Entry);
      return { event_id: d_tag };
    }
    const given = this.given.get(seen ?? "");
    if (!seen || !given) throw new ApiError(0, "This page is out of date. Reload it, then make your change again.");
    const now = JSON.parse(plaintext) as Entry;
    if (d_tag === TRAINING_PROFILE_D_TAG) await this.saveProfile(given, now);
    else if (CATALOGS[d_tag]) await this.saveList(CATALOGS[d_tag]!, given, given.doc, now);
    else {
      const spec = SPECS[d_tag];
      if (!spec) throw new Error(`${d_tag} can't be saved from here`);
      const was = JSON.parse((spec.asWritten ?? String)(JSON.stringify(given.doc))) as Entry;
      for (const list of spec.lists) await this.saveList(list, given, was, now);
      const changes: Entry = {};
      for (const [key, p] of Object.entries(spec.prefs ?? {})) {
        if (!same(was[key], now[key])) changes[p.name] = p.write ? p.write(now[key], was[key]) : (now[key] ?? null);
      }
      if (Object.keys(changes).length) given.prefs = await this.store.setPrefs(changes, given.prefs);
      for (const key of Object.keys(spec.prefs ?? {})) given.doc[key] = now[key];
    }
    return { event_id: seen };
  }

  /** What was just saved is what the page has now, so trying again doesn't send it twice. */
  private keep(given: Given, list: List, id: string, row: Row | null, entry: Entry | null) {
    const key = `${list.key}/${id}`;
    if (row) given.rows.set(key, row);
    else given.rows.delete(key);
    const entries = given.doc[list.key] as Entry[];
    given.doc[list.key] = entry ? (entries.some((e) => e.id === id) ? entries.map((e) => (e.id === id ? entry : e)) : [...entries, entry]) : entries.filter((e) => e.id !== id);
  }

  private async saveList(list: List, given: Given, was: Entry, now: Entry) {
    const inCatalog = given.doc.catalogVersion !== undefined;
    const old = new Map(((was[list.key] as Entry[] | undefined) ?? []).map((e) => [String(e.id), e]));
    const next = new Map(((now[list.key] as Entry[] | undefined) ?? []).map((e) => [String(e.id), e]));
    const show = (row: Row) => (inCatalog ? catalogEntry(row) : entryOf(row));
    for (const [id, entry] of next) {
      const before = old.get(id);
      // Times the page fills in by itself are no change.
      const stamp = (e: Entry | undefined) => ({ ...e, lastModifiedEpochSeconds: null, createdAtEpochSeconds: null });
      if (before && same(stamp(before), stamp(entry))) continue;
      const row = given.rows.get(`${list.key}/${id}`);
      let saved: Row;
      if (row) saved = await this.store.edit(row, renamed(list.type, merged(row, before ?? {}, entry)));
      else {
        const more = inCatalog && isBuiltIn(list.type, id) ? { overrides_catalog: true } : {};
        saved = await this.store.create(list.type, id, renamed(list.type, entry), more);
      }
      this.keep(given, list, id, saved, show(saved));
    }
    for (const id of old.keys()) {
      if (next.has(id)) continue;
      const row = given.rows.get(`${list.key}/${id}`);
      if (row) await this.store.remove(row);
      // A built-in entry without its changes is the built-in one again.
      const original = inCatalog ? (BUILT_IN[list.type]!.find((e) => e.id === id) ?? null) : null;
      this.keep(given, list, id, null, original);
    }
  }

  private async saveProfile(given: Given, now: Entry) {
    const row = given.rows.get("me");
    const was = JSON.parse(trainingProfilePayload(parseTrainingProfilePayload(JSON.stringify(given.doc)))) as Entry;
    const saved = row ? await this.store.edit(row, merged(row, was, now)) : await this.store.create("training_profile", "me", now);
    given.rows.set("me", saved);
    given.doc = saved.profile as Entry;
  }

  private async saveReview(entry: Entry) {
    const id = entry.weekStart ? `week-${entry.weekStart}` : `review-${entry.generatedAtEpochSeconds}`;
    const row = this.store.find("coach_review", id);
    if (row) await this.store.edit(row, { ...entry, id });
    else await this.store.create("coach_review", id, entry);
  }
}

/** A cardio activity's name goes by `displayName` in the catalog, and `name` in the record. */
const renamed = (type: string, entry: Entry): Entry => {
  if (type !== "cardio_activity" || entry.displayName === undefined) return entry;
  const { displayName, ...rest } = entry;
  return { ...rest, name: displayName };
};

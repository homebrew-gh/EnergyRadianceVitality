/** The pages' documents, read from and saved to a real server. */
import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import { gzipSync } from "node:zlib";
import { afterAll, beforeAll, beforeEach, describe, expect, it } from "vitest";
import type { Entry, Row } from "../src/lib/server/entries";
import { Documents } from "../src/lib/server/documents";
import { ClashError, PLURAL, Store } from "../src/lib/server/store";
import { parseWorkoutLibraryFromAppDataRecords } from "../src/lib/workoutTraining";
import { parseLogsFromAppData } from "../src/lib/trainingHistory";
import { parseProgramMasterPayload, programMasterPayload } from "../src/lib/programTraining";
import { catalogsFromAppData } from "../src/lib/catalog";
import { buildWellnessSummary } from "../src/lib/wellness";
import { startServer, type Sender, type TestServer } from "./server";

const { cases } = JSON.parse(readFileSync(new URL("../../../../shared/test-cases/entries.json", import.meta.url), "utf8")) as {
  cases: { type: string; entry: Entry; body: Entry; sample?: boolean }[];
};
const example = (type: string) => cases.find((c) => c.type === type)!;

let server: TestServer;
let send: Sender;
let me: string;
let slug: string;
let n = 0;
beforeAll(async () => {
  server = await startServer();
  send = await server.signIn();
  me = (await send<{ id: string }>("/me/profile")).id;
});
afterAll(() => server.stop());
beforeEach(async () => {
  slug = `h${++n}`;
  await send("/households", { json: { slug, title: slug } });
});

/** The phone, or another browser. */
const make = (type: string, id: string, more: Entry = {}) =>
  send<Row>(`/households/${slug}/${PLURAL[type]}`, { json: { ...example(type).body, external_id: `client:${id}`, visibility: "private", ...more } });
const patch = (row: Row, json: Entry) => send<Row>(`/households/${slug}/${PLURAL[row.type]}/${row.id}`, { method: "PATCH", json: { ...json, expected_version: row.version } });
const read = (row: Row) => send<Row>(`/households/${slug}/${PLURAL[row.type]}/${row.id}`);
const all = async (type: string) => (await send<{ [k: string]: Row[] }>(`/households/${slug}/${PLURAL[type]}`)) as unknown;
const count = async (type: string) => (Object.values((await all(type)) as object).find(Array.isArray) as Row[]).length;

/** A page: what it was given, and how it saves. */
async function page() {
  const store = new Store(slug, me, send);
  const docs = new Documents(store);
  const open = async (tag: string) => {
    const { records } = await docs.list();
    const r = records.find((x) => x.d_tag === tag);
    // eslint-disable-next-line @typescript-eslint/no-explicit-any
    return { doc: r ? (JSON.parse(r.plaintext!) as any) : null, save: (doc: unknown) => docs.save({ d_tag: tag, plaintext: JSON.stringify(doc), seen: r!.event_id }), seen: r?.event_id ?? null };
  };
  return { store, docs, open };
}

describe("reading", () => {
  it("shows every list and every log", async () => {
    const run = await make("workout_run", "run-1");
    for (const t of Object.keys(PLURAL)) {
      if (["workout_run", "unified_session", "unified_routine"].includes(t)) continue;
      const id = { body_day: "day-2024-05-01", training_profile: "me", coach_review: "week-2024-04-29" }[t] ?? `${t}-1`;
      const part = ["weight_workout", "cardio_session"].includes(t) ? { run_id: "run-1", run_segment_id: "s", run_item_id: "i" } : {};
      await make(t, id, part);
    }
    const { docs, open } = await page();
    const { records } = await docs.list();
    const { workouts } = parseWorkoutLibraryFromAppDataRecords(records);
    expect(workouts).toMatchObject([{ ...example("workout").entry, id: "workout-1" }]);
    const logs = parseLogsFromAppData(records);
    expect(logs.weightLogs).toHaveLength(1);
    const link = { sessionId: "run-1", workoutId: "w", segmentId: "s", itemId: "i", displayRef: "W-1" };
    expect(logs.weightLogs[0]!.workouts[0]!.workoutLink).toMatchObject(link);
    expect(logs.cardioLogs[0]!.sessions[0]!.workoutLink).toMatchObject({ ...link, sessionHeartRate: { avgBpm: 120 } });
    expect((await open("erv/cardio/routines")).doc).toMatchObject({ routines: [{ id: "cardio_routine-1" }], customActivityTypes: [{ id: "cardio_activity-1", name: "Dune Hopping" }], quickLaunches: [{ id: "cardio_quick_launch-1" }] });
    expect((await open("erv/training-profile")).doc.primaryGoal).toBe("strength");
    expect((await open("erv/coach/review/week/2024-04-29")).doc.review.headline).toBe("h");
    expect((await open("erv/coach/review")).doc.kind).toBe("weekly");
    const wellness = buildWellnessSummary(records, { today: "2024-05-02", periodStart: null, weightUnit: "LB" });
    expect(wellness).toMatchObject({ sauna: { sessions: 1 }, light: { sessions: 1 }, supplements: { intakes: 1 }, fasting: { completed: 1 }, waist: { latest: 32 } });
    expect(run.id).toBeTruthy();
  });

  it("puts a person's changes and own exercises in the built-in lists", async () => {
    await make("exercise", "erv-weight-exercise-bench-v1", { name: "My Bench", overrides_catalog: true });
    await make("exercise", "own-1", { name: "Moon Press" });
    const { docs } = await page();
    const { weight, stretch, cardio } = catalogsFromAppData((await docs.list()).records);
    expect(weight.find((e) => e.id === "erv-weight-exercise-bench-v1")!.name).toBe("My Bench");
    expect(weight.find((e) => e.id === "own-1")!.name).toBe("Moon Press");
    expect(weight.length).toBeGreaterThan(100);
    expect(stretch.length).toBeGreaterThan(20);
    expect(cardio.find((a) => a.id === "RUN")!.displayName).toBe("Running");
  });

  it("works out the time in zones from the recording", async () => {
    const samples = Array.from({ length: 601 }, (_, i) => ({ bpm: i < 300 ? 100 : 160, epochSeconds: 1714564800 + i }));
    const text = JSON.stringify({ samples });
    const gz = gzipSync(text);
    const { sha256 } = await send<{ sha256: string }>(`/households/${slug}/files`, { raw: new Blob([gz]) });
    await make("cardio_session", "c-1", { files: [{ role: "heart_rate", sha256, content_sha256: createHash("sha256").update(text).digest("hex") }] });
    const { docs } = await page();
    const [day] = parseLogsFromAppData((await docs.list()).records).cardioLogs;
    expect(day!.sessions[0]!.heartRate!.load).toMatchObject({ sampleCount: 601 });
    // From the 200 points the list carries, so within a few seconds.
    const [low, , , , high] = day!.sessions[0]!.heartRate!.load!.zoneSeconds;
    expect(Math.abs(low! - 300) + Math.abs(high! - 301)).toBeLessThan(6);
  });

  it("sees what changed elsewhere, and what was deleted", async () => {
    const [a, b] = [await make("workout", "w-1"), await make("workout", "w-2")];
    const { open } = await page();
    expect((await open("erv/workouts/library")).doc.workouts).toHaveLength(2);
    await patch(a, { name: "Renamed" });
    await send(`/households/${slug}/workouts/${b.id}`, { method: "DELETE" });
    expect((await open("erv/workouts/library")).doc.workouts.map((w: Entry) => w.name)).toEqual(["Renamed"]);
  });
});

describe("saving", () => {
  it("adds, changes and deletes only what the person did", async () => {
    const [a, b, c] = [await make("weight_routine", "r-1"), await make("weight_routine", "r-2"), await make("weight_routine", "r-3", { futureKey: { kept: 1 } })];
    const { open } = await page();
    const { doc, save } = await open("erv/weight/routines");
    const [one, , three] = doc.routines;
    await save({ routines: [one, { ...three, name: "Pull", notes: null, lastModifiedEpochSeconds: 9 }, { id: "6f1c2c1e-0000-4000-8000-000000000001", name: "New", exerciseIds: ["x"] }] });
    expect((await read(a)).version).toBe(a.version);
    await expect(read(b)).rejects.toMatchObject({ status: 404 });
    expect(await read(c)).toMatchObject({ name: "Pull", notes: null, futureKey: { kept: 1 } });
    expect(await count("weight_routine")).toBe(3);
  });

  it("never undoes a change made elsewhere, or deletes what the page hasn't seen", async () => {
    const a = await make("workout", "w-1");
    const { open, docs } = await page();
    const { doc, save } = await open("erv/workouts/library");
    await patch(a, { name: "From the phone" });
    await make("workout", "w-2", { name: "Made on the phone" });
    // Another part of the app reads again, this page doesn't.
    await docs.list();
    await save({ workouts: [...doc.workouts, { ...doc.workouts[0], id: "6f1c2c1e-0000-4000-8000-000000000002", name: "Mine" }] });
    expect(((await open("erv/workouts/library")).doc.workouts as Entry[]).map((w) => w.name).sort()).toEqual(["From the phone", "Made on the phone", "Mine"]);
  });

  it("says so on a clash, with the other version, and can then save over it", async () => {
    const a = await make("workout", "w-1");
    const { open } = await page();
    const { doc, save } = await open("erv/workouts/library");
    await patch(a, { name: "Theirs" });
    const mine = { workouts: [{ ...doc.workouts[0], description: "mine" }] };
    const clash = await save(mine).catch((e) => e);
    expect(clash).toBeInstanceOf(ClashError);
    expect(clash).toMatchObject({ status: 409, id: "w-1", theirs: { name: "Theirs" } });
    expect((await read(a)).description).toBe("d");
    const now = await open("erv/workouts/library");
    expect(now.doc.versions).toEqual({ "w-1": 2 });
    await now.save(mine);
    expect(await read(a)).toMatchObject({ name: "Orbit", description: "mine" });
  });

  it("can make a workout again after it was deleted elsewhere", async () => {
    const a = await make("workout", "w-1");
    const { open } = await page();
    const { doc, save } = await open("erv/workouts/library");
    await send(`/households/${slug}/workouts/${a.id}`, { method: "DELETE" });
    const mine = { workouts: [{ ...doc.workouts[0], description: "mine" }] };
    expect(await save(mine).catch((e) => e)).toMatchObject({ theirs: null });
    await (await open("erv/workouts/library")).save(mine);
    expect((await open("erv/workouts/library")).doc.workouts).toMatchObject([{ id: "w-1", description: "mine" }]);
  });

  it("doesn't delete a record that was changed elsewhere", async () => {
    const a = await make("stretch_routine", "r-1");
    const { open } = await page();
    const { save } = await open("erv/stretching/routines");
    await patch(a, { name: "Theirs" });
    await expect(save({ routines: [] })).rejects.toBeInstanceOf(ClashError);
    expect((await read(a)).name).toBe("Theirs");
  });

  it("can be tried again when only part of it was saved, and makes nothing twice", async () => {
    const { store, docs } = await page();
    const { records } = await docs.list();
    const seen = records.find((r) => r.d_tag === "erv/weight/routines")!.event_id;
    const id = (i: number) => `6f1c2c1e-0000-4000-8000-00000000001${i}`;
    const routine = (i: number, name: string) => ({ id: id(i), name, exerciseIds: ["x"] });
    // The answer to the first try is lost after the server has saved it.
    await make("weight_routine", id(1), { name: "One", exercise_ids: ["x"], notes: null });
    await docs.save({ d_tag: "erv/weight/routines", seen, plaintext: JSON.stringify({ routines: [routine(1, "One, edited"), routine(2, "Two")] }) });
    await docs.save({ d_tag: "erv/weight/routines", seen, plaintext: JSON.stringify({ routines: [routine(1, "One, edited"), routine(2, "Two")] }) });
    await store.refresh();
    expect(store.all("weight_routine").map((r) => [r.name, r.version])).toEqual([["One, edited", 2], ["Two", 1]]);
  });

  it("keeps what the planner doesn't show, and the active week with the person", async () => {
    const day = { dayOfWeek: 3, blocks: [{ id: "b", kind: "weight", weightExerciseIds: ["x"], futureKey: 1 }] };
    const p = await make("program", "p-1", { weekly_schedule: [day] });
    await send(`/households/${slug}/preferences`, { method: "PUT", json: { preferences: { other: "kept" }, expected_version: 0 } });
    const { open } = await page();
    const { doc, save } = await open("erv/programs/master");
    const master = parseProgramMasterPayload(JSON.stringify(doc));
    master.programs[0]!.weeklySchedule[0]!.blocks.push({ id: "n", kind: "rest" });
    await save(JSON.parse(programMasterPayload({ ...master, activeProgramId: "p-1" })));
    const week = (await read(p)).weekly_schedule as { dayOfWeek: number; blocks: Entry[] }[];
    expect(week.find((d) => d.dayOfWeek === 3)).toEqual(day);
    expect(week.find((d) => d.dayOfWeek === 1)!.blocks).toMatchObject([{ kind: "rest" }]);
    expect((await send<Entry>(`/households/${slug}/preferences`)).preferences).toEqual({ other: "kept", active_program_id: "p-1" });
  });

  it("saves equipment with the gym and packs beside it", async () => {
    const e = await make("equipment", "e-1", { details: { barbell: { barType: "X" }, futureKey: 1 } });
    const { open } = await page();
    const { doc, save } = await open("erv/equipment");
    await save({ gymMembership: true, equipment: [{ ...doc.equipment[0], name: "Long Bar" }], enabledWeightExercisePackIds: ["cable"] });
    expect(await read(e)).toMatchObject({ name: "Long Bar", details: { barbell: { barType: "X" }, futureKey: 1 } });
    const { preferences } = await send<{ preferences: Entry }>(`/households/${slug}/preferences`);
    expect(preferences.gym_membership).toBe(true);
    // As the phone keeps it (`encodeDelimitedIdSet`).
    expect(preferences.enabled_weight_exercise_pack_ids_v1).toBe("cable");
  });

  it("opens with the exercise packs the phone wrote, and turns them off", async () => {
    // Text with commas, as `encodeDelimitedIdSet` makes it. An import brings it in unchanged.
    await send(`/households/${slug}/preferences`, { method: "PUT", json: { preferences: { enabled_weight_exercise_pack_ids_v1: "cable,kettlebell" }, expected_version: 0 } });
    const { open } = await page();
    const { doc, save } = await open("erv/equipment");
    expect(doc.enabledWeightExercisePackIds).toEqual(["cable", "kettlebell"]);
    await save({ ...doc, gymMembership: false, enabledWeightExercisePackIds: [] });
    expect((await (await page()).open("erv/equipment")).doc.enabledWeightExercisePackIds ?? []).toEqual([]);
  });

  it("changes a built-in exercise, and can put it back", async () => {
    const { open } = await page();
    const first = await open("erv/catalog/weight");
    const id = "erv-weight-exercise-bench-v1";
    const change = (name: string) => ({ ...first.doc, exercises: first.doc.exercises.map((e: Entry) => (e.id === id ? { ...e, name } : e)) });
    await first.save(change("My Bench"));
    const { store } = await page();
    await store.refresh();
    expect(store.all("exercise").map((r) => [r.external_id, r.name, r.overrides_catalog])).toEqual([[`client:${id}`, "My Bench", true]]);
    const again = await open("erv/catalog/weight");
    await again.save({ ...again.doc, exercises: again.doc.exercises.filter((e: Entry) => e.id !== id) });
    expect((await open("erv/catalog/weight")).doc.exercises.find((e: Entry) => e.id === id).name).toBe("Bench Press");
    expect(await count("exercise")).toBe(0);
  });

  it("changes a cardio activity's name", async () => {
    const { open } = await page();
    const { doc, save } = await open("erv/catalog/cardio");
    await save({ ...doc, activities: doc.activities.map((a: Entry) => (a.id === "RUN" ? { ...a, displayName: "Jogging" } : a)) });
    expect((await open("erv/catalog/cardio")).doc.activities.find((a: Entry) => a.id === "RUN").displayName).toBe("Jogging");
  });

  it("keeps one training profile, and a review for each time and week", async () => {
    const { open, docs, store } = await page();
    const { save } = await open("erv/training-profile");
    await save({ profileVersion: 2, primaryGoal: "strength" });
    await save({ profileVersion: 2, primaryGoal: "endurance" });
    const review = { ...example("coach_review").entry, id: undefined };
    for (const headline of ["first", "second"]) await docs.save({ d_tag: "erv/coach/review/week/2024-04-29", plaintext: JSON.stringify({ ...review, review: { headline } }) });
    await docs.save({ d_tag: "erv/coach/review", plaintext: JSON.stringify({ ...review, kind: "review", weekStart: null, generatedAtEpochSeconds: 1800000000 }) });
    expect((await open("erv/training-profile")).doc.primaryGoal).toBe("endurance");
    expect(store.all("coach_review").map((r) => [r.external_id, (r.review as Entry).headline])).toEqual([["client:week-2024-04-29", "second"], ["client:review-1800000000", "h"]]);
    expect((await open("erv/coach/review")).doc.kind).toBe("review");
  });

  it("doesn't write over a profile made elsewhere meanwhile", async () => {
    const { open } = await page();
    const { save } = await open("erv/training-profile");
    await make("training_profile", "me", { profile: { ageYears: 40 } });
    await expect(save({ profileVersion: 2, primaryGoal: "strength" })).rejects.toBeInstanceOf(ClashError);
  });
});

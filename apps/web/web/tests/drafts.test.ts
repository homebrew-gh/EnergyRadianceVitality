/** Unfinished workouts, on a real server and in two browsers. */
import { afterAll, beforeAll, beforeEach, describe, expect, it } from "vitest";
import { ApiError } from "../src/lib/apiError";
import { Drafts, type DraftRow } from "../src/lib/server/drafts";
import type { Entry, Row } from "../src/lib/server/entries";
import { Store, type Sender } from "../src/lib/server/store";
import type { WorkoutSegment } from "../src/lib/workoutTraining";
import { startServer, type TestServer } from "./server";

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
  slug = `d${++n}`;
  await send("/households", { json: { slug, title: slug } });
});

const storage = () => {
  const m = new Map<string, string>();
  return { getItem: (k: string) => m.get(k) ?? null, setItem: (k: string, v: string) => void m.set(k, v), removeItem: (k: string) => void m.delete(k), size: () => m.size };
};
const segments = [{ id: "s", kind: "straight_sets", items: [] }] as unknown as WorkoutSegment[];
const NEW = "6f1c2c1e-0000-4000-8000-000000000001";
const draft = (id: string, name: string) => ({ id, name, segments, savedAtMs: 1 });
const listed = async () => (await send<{ drafts: DraftRow[] }>(`/households/${slug}/drafts`)).drafts;
const workout = (id: string) => send<Row>(`/households/${slug}/workouts`, { json: { name: "Orbit", segments, external_id: `client:${id}`, visibility: "private" } });

async function browser(kept = storage(), via: Sender = send) {
  const store = new Store(slug, me, send);
  await store.refresh();
  const drafts = new Drafts(slug, me, store, via, kept);
  await drafts.load().catch(() => undefined);
  return { store, drafts, kept };
}

describe("drafts", () => {
  it("follow a person to another browser, and nothing stays behind in this one", async () => {
    const a = await browser();
    a.drafts.update((d) => ({ ...d, [NEW]: draft(NEW, "Half done") }));
    await a.drafts.flush();
    expect(a.kept.size()).toBe(0);
    const b = await browser();
    expect(b.drafts.current[NEW]).toMatchObject({ id: NEW, name: "Half done", segments });
    b.drafts.update((d) => ({ ...d, [NEW]: draft(NEW, "More done") }));
    await b.drafts.flush();
    expect(await listed()).toHaveLength(1);
    b.drafts.update(() => ({}));
    await b.drafts.flush();
    expect(await listed()).toHaveLength(0);
  });

  it("of a saved workout say which version they started from", async () => {
    await workout("w-1");
    const a = await browser();
    a.drafts.update((d) => ({ ...d, "w-1": draft("w-1", "Changed") }));
    await a.drafts.flush();
    expect((await browser()).drafts.current["w-1"]).toMatchObject({ name: "Changed", baseVersion: 1 });
  });

  it("are one for each workout, also when two browsers begin at once", async () => {
    await workout("w-1");
    const [a, b] = [await browser(), await browser()];
    for (const [who, name] of [[a, "First"], [b, "Second"]] as const) {
      who.drafts.update((d) => ({ ...d, "w-1": draft("w-1", name) }));
      await who.drafts.flush();
    }
    // Neither text is lost: the first goes on as a draft of its own.
    expect((await listed()).map((d) => d.content.name).sort()).toEqual(["First (from another browser)", "Second"]);
    expect(Object.values(b.drafts.current).map((d) => d.name).sort()).toEqual(["First (from another browser)", "Second"]);
  });

  it("remember the version the page had, when the workout has moved on", async () => {
    const w = await workout("w-1");
    const a = await browser();
    await send(`/households/${slug}/workouts/${w.id}`, { method: "PATCH", json: { name: "Theirs", expected_version: 1 } });
    a.drafts.update((d) => ({ ...d, "w-1": { ...draft("w-1", "Mine"), baseVersion: 1 } }));
    await a.drafts.flush();
    expect((await browser()).drafts.current["w-1"]).toMatchObject({ name: "Mine", baseVersion: 1 });
  });

  it("go on when their workout was deleted elsewhere", async () => {
    const w = await workout("w-1");
    const a = await browser();
    a.drafts.update((d) => ({ ...d, "w-1": { ...draft("w-1", "Mine"), baseVersion: 1 } }));
    await a.drafts.flush();
    await send(`/households/${slug}/workouts/${w.id}`, { method: "DELETE" });
    // Another browser finds it where the workout was, before anyone types on.
    expect((await browser()).drafts.current).toMatchObject({ "w-1": { name: "Mine", baseVersion: 1 } });
    a.drafts.update((d) => ({ ...d, "w-1": draft("w-1", "Mine again") }));
    await a.drafts.flush();
    expect(Object.values((await browser()).drafts.current).map((d) => [d.id, d.name])).toEqual([["w-1", "Mine again"]]);
  });

  it("stay in this browser while the server can't be reached, and go when it can", async () => {
    let up = true;
    const via: Sender = (path, opts) => (up ? send(path, opts) : Promise.reject(new ApiError(0, "offline")));
    const a = await browser(storage(), via);
    up = false;
    a.drafts.update((d) => ({ ...d, [NEW]: draft(NEW, "Typed offline") }));
    await a.drafts.flush();
    expect(a.drafts.unsent).toBe(true);
    expect(a.kept.size()).toBe(1);
    a.drafts.stop();
    // The page was closed and opened again.
    up = true;
    const again = await browser(a.kept, via);
    expect(again.drafts.current[NEW]!.name).toBe("Typed offline");
    expect((await listed()).map((d) => d.content.name)).toEqual(["Typed offline"]);
    expect(a.kept.size()).toBe(0);
  });

  it("from the import are there, and an agent's are not", async () => {
    const { token } = await send<{ token: string }>("/auth/tokens", { json: { kind: "mcp", label: "a", scopes: ["read", "draft"], allowed_visibilities: ["private"] } });
    await send(`/households/${slug}/drafts`, { json: { record_type: "workout", content: { name: "Imported", segments } } });
    const json: Entry = { record_type: "workout", content: { name: "Agent's", segments } };
    const r = await fetch(`${server.url}/api/v1/households/${slug}/drafts`, { method: "POST", headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" }, body: JSON.stringify(json) });
    expect(r.status).toBe(201);
    expect((await listed()).map((d) => d.drafted_by)).toContainEqual(expect.stringMatching(/^agent:/));
    expect(Object.values((await browser()).drafts.current).map((d) => d.name)).toEqual(["Imported"]);
  });
});

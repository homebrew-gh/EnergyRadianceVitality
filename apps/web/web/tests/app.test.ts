/** The recordings and the approval list, as the open app reads them from a real server. */
import { createHash } from "node:crypto";
import { gzipSync } from "node:zlib";
import { afterAll, beforeAll, expect, it, vi } from "vitest";
import { closeApp, openApp, recordings, series, theApp, type GpsPoint } from "../src/lib/server/app";
import { agentDrafts, agentNames, approve, proposal, proposedWorkout, refuse } from "../src/lib/server/approvals";
import type { Row } from "../src/lib/server/entries";
import { startServer, type Sender, type TestServer } from "./server";

let server: TestServer;
let send: Sender;
const home = "/households/home";
const PASSWORD = "a made-up test password";
beforeAll(async () => {
  server = await startServer();
  send = await server.signIn();
  // The app's own requests, as a signed-in browser makes them.
  const kept = new Map<string, string>();
  vi.stubGlobal("localStorage", { getItem: (k: string) => kept.get(k) ?? null, setItem: (k: string, v: string) => void kept.set(k, v), removeItem: (k: string) => void kept.delete(k) });
  vi.stubGlobal("fetch", server.browser());
  const r = await fetch("/api/v1/auth/login", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ username: "owner", password: PASSWORD, remember_device: false }) });
  expect(r.status).toBe(200);
});
afterAll(() => {
  closeApp();
  vi.unstubAllGlobals();
  server.stop();
});
const open = async () => openApp("home", (await send<{ id: string }>("/me/profile")).id);
const find = (type: string, id: string) => theApp().store.all(type).find((r) => r.id === id);

const upload = async (role: string, content: unknown) => {
  const text = JSON.stringify(content);
  const { sha256 } = await send<{ sha256: string }>(`${home}/files`, { raw: new Blob([gzipSync(text)]) });
  return { role, sha256, content_sha256: createHash("sha256").update(text).digest("hex") };
};

it("lists the routes and heart rates the server holds, whole, and never a body photo", async () => {
  const points = Array.from({ length: 300 }, (_, i) => ({ lat: -40 + i / 1e5, lon: -120, epochSeconds: 1714564800 + i }));
  const samples = points.map((p) => ({ bpm: 120, epochSeconds: p.epochSeconds }));
  const c = await send<Row>(`${home}/cardio-sessions`, {
    json: { date: "2024-05-01", activity: { displayLabel: "Run" }, modality: "OUTDOOR", source: "IMPORTED", duration_minutes: 5, logged_utc: "2024-05-01T13:00:00Z", external_id: "client:c-1", visibility: "private", files: [await upload("gps", { points }), await upload("heart_rate", { samples })] },
  });
  await open();
  const found = recordings(theApp().store);
  expect(found.map((r) => [r.recordId, r.role, r.sessionId, r.date, r.count])).toEqual([
    [c.id, "gps", "c-1", "2024-05-01", 300],
    [c.id, "heart_rate", "c-1", "2024-05-01", 300],
  ]);
  const got = await series<GpsPoint>(found[0]!);
  expect(got.item_count).toBe(300);
  expect(got.items[299]).toMatchObject(points[299]!);
});

it("shows what an agent proposed by the agent's name, and writes it only once approved", async () => {
  const w = await send<Row>(`${home}/workouts`, { json: { name: "Orbit", segments: [{ id: "s" }], external_id: "client:w-1", visibility: "private" } });
  const { token } = await send<{ token: string }>("/auth/tokens", { json: { kind: "mcp", label: "Coach Bot", scopes: ["read", "draft"], allowed_visibilities: ["private"] } });
  const agent = async (json: unknown) => {
    const r = await fetch(`/api/v1${home}/drafts`, { method: "POST", headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" }, body: JSON.stringify(json) });
    expect(r.status, await r.clone().text()).toBe(201);
  };
  await agent({ record_type: "workout", target_id: w.id, content: { name: "Orbit Plus" }, note: "Harder" });
  await agent({ record_type: "workout", content: { name: "Idea", segments: [] } });
  await agent({ record_type: "workout", content: { name: "Bad Idea", segments: [] } });
  await open();
  const drafts = await agentDrafts();
  const names = await agentNames();
  const of = (title: string) => {
    const d = drafts.find((x) => proposal(x, find, names).title === title)!;
    return { d, p: proposal(d, find, names) };
  };
  const edit = of("Orbit");
  expect(edit.p).toMatchObject({ kind: "edit", by: "Coach Bot", note: "Harder", outdated: false, changes: [{ field: "name", was: "Orbit", now: "Orbit Plus" }] });
  expect(proposedWorkout(edit.d, find)).toMatchObject({ name: "Orbit Plus", segments: [{ id: "s" }] });
  expect(of("Idea").p.kind).toBe("new");

  expect(await count()).toBe(1);
  await approve(edit.d.id);
  await approve(of("Idea").d.id);
  await refuse(of("Bad Idea").d.id);
  expect(await agentDrafts()).toEqual([]);
  expect(await count()).toBe(2);
  expect(await send<Row>(`${home}/workouts/${w.id}`)).toMatchObject({ name: "Orbit Plus" });

  // Changed since the agent read it: said so, and the server refuses it too.
  const now = await send<Row>(`${home}/workouts/${w.id}`);
  await agent({ record_type: "workout", target_id: w.id, content: { name: "Late" } });
  await send(`${home}/workouts/${w.id}`, { method: "PATCH", json: { name: "Mine", expected_version: now.version } });
  await theApp().store.refresh();
  const [late] = await agentDrafts();
  expect(proposal(late!, find, names).outdated).toBe(true);
  await expect(approve(late!.id)).rejects.toMatchObject({ status: 409 });
  expect(await send<Row>(`${home}/workouts/${w.id}`)).toMatchObject({ name: "Mine" });
});

const count = async () => (await send<{ workouts?: Row[]; items?: Row[]; records?: Row[] }>(`${home}/workouts`).then((r) => Object.values(r).find(Array.isArray) as Row[])).length;

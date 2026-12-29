/** The recordings and the approval list, as the open app reads them from a real server. */
import { createHash } from "node:crypto";
import { gzipSync } from "node:zlib";
import { afterAll, beforeAll, expect, it, vi } from "vitest";
import { closeApp, openApp, recordings, series, theApp, type GpsPoint } from "../src/lib/server/app";
import {
  agentDrafts,
  agentNames,
  approve,
  approveProgramWithPendingWorkouts,
  moveProposalToBuilder,
  pendingApprovalsSnapshot,
  pendingWorkoutDraftRefs,
  proposal,
  proposedProgram,
  proposedWorkout,
  refuse,
  refreshPendingApprovals,
} from "../src/lib/server/approvals";
import {
  createCoachRequest,
  listCoachRequests,
  updateCoachRequestStatus,
} from "../src/lib/server/coachRequests";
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
  await refuse(late!.id);
});

it("moves agent workout proposals into builder drafts and supports MCP authoring tools", async () => {
  const { token } = await send<{ token: string }>("/auth/tokens", {
    json: { kind: "mcp", label: "Builder Agent", scopes: ["read", "draft"], allowed_visibilities: ["private", "household"] },
  });
  const callTool = async (name: string, args: object) => {
    const r = await fetch("/mcp", {
      method: "POST",
      headers: { "content-type": "application/json", authorization: `Bearer ${token}` },
      body: JSON.stringify({ jsonrpc: "2.0", id: 1, method: "tools/call", params: { name, arguments: args } }),
    });
    expect(r.status).toBe(200);
    const { result } = (await r.json()) as { result: { isError: boolean; content: { text: string }[] } };
    return { error: result.isError, data: JSON.parse(result.content[0]!.text.split("\n").slice(1).join("\n")) as Record<string, unknown> };
  };

  const ctx = await callTool("training_context", { household: "home" });
  expect(ctx.error).toBe(false);
  expect(ctx.data.private_records_visible).toBe(true);

  const cat = await callTool("list_catalog", { household: "home", type: "exercise", q: "bench" });
  expect(cat.error).toBe(false);
  expect((cat.data.entries as { id: string }[]).some((e) => e.id === "erv-weight-exercise-bench-v1")).toBe(true);

  const proposedNew = {
    name: "Agent Upper",
    segments: [
      {
        id: "seg-1",
        kind: "straight_sets",
        items: [{ id: "item-1", type: "weight", exerciseId: "erv-weight-exercise-bench-v1", prescription: { setCount: 3, targetReps: 8 } }],
      },
    ],
  };
  const checked = await callTool("check_workout", { household: "home", workout: proposedNew });
  expect(checked.error).toBe(false);
  expect(checked.data.valid).toBe(true);

  // Create and revise draft via MCP.
  const created = await callTool("create_draft", { household: "home", record_type: "workout", content: proposedNew, note: "Initial" });
  const draftId = String(created.data.id);
  const revised = await callTool("revise_draft", {
    household: "home",
    draft_id: draftId,
    content: { ...proposedNew, name: "Agent Upper Revised" },
    note: "Renamed",
  });
  expect(revised.error).toBe(false);

  await open();
  await refreshPendingApprovals();
  expect(pendingApprovalsSnapshot().workouts).toBeGreaterThanOrEqual(1);

  const beforeLiveCount = await count();
  const waiting = await agentDrafts();
  const newDraft = waiting.find((d) => d.id === draftId)!;
  const movedNew = await moveProposalToBuilder(newDraft, find);
  expect(theApp().drafts.current[movedNew.workoutId]?.name).toBe("Agent Upper Revised");
  expect((await agentDrafts()).some((d) => d.id === draftId)).toBe(false);
  expect(await count()).toBe(beforeLiveCount);

  // Move an edit proposal onto an existing workout and verify baseVersion is preserved.
  const existing = await send<Row>(`${home}/workouts`, {
    json: { name: "Existing", segments: [{ id: "s1", kind: "straight_sets", items: [] }], external_id: "client:w-edit-me", visibility: "private" },
  });
  const editRes = await callTool("create_draft", {
    household: "home",
    record_type: "workout",
    target_id: existing.id,
    content: { name: "Existing Tweaked" },
  });
  const editDraftId = String(editRes.data.id);
  await open();
  const editDraft = (await agentDrafts()).find((d) => d.id === editDraftId)!;
  const movedEdit = await moveProposalToBuilder(editDraft, find);
  expect(movedEdit.workoutId).toBe("w-edit-me");
  expect(theApp().drafts.current["w-edit-me"]).toMatchObject({ name: "Existing Tweaked", baseVersion: existing.version });
  expect((await agentDrafts()).some((d) => d.id === editDraftId)).toBe(false);
});

it("queues coach requests, validates weekly program drafts with pending workouts, and approves together", async () => {
  const { token } = await send<{ token: string }>("/auth/tokens", {
    json: { kind: "mcp", label: "Weekly Agent", scopes: ["read", "draft"], allowed_visibilities: ["private", "household"] },
  });
  const callTool = async (name: string, args: object) => {
    const r = await fetch("/mcp", {
      method: "POST",
      headers: { "content-type": "application/json", authorization: `Bearer ${token}` },
      body: JSON.stringify({ jsonrpc: "2.0", id: 1, method: "tools/call", params: { name, arguments: args } }),
    });
    expect(r.status).toBe(200);
    const { result } = (await r.json()) as { result: { isError: boolean; content: { text: string }[] } };
    return { error: result.isError, data: JSON.parse(result.content[0]!.text.split("\n").slice(1).join("\n")) as Record<string, unknown> };
  };

  await open();
  const req = await createCoachRequest({
    kind: "plan_suggest",
    prompt: "Build me a weekly split with a new upper workout.",
    chips: ["Build new workouts too"],
  });
  expect((await listCoachRequests("open")).some((r) => r.id === req.id)).toBe(true);

  const guide = await callTool("program_guide", {});
  expect(guide.error).toBe(false);

  const reqList = await callTool("list_requests", { household: "home" });
  expect(reqList.error).toBe(false);
  expect((reqList.data.requests as { id: string }[]).some((r) => r.id === req.id)).toBe(true);

  const wDraft = await callTool("create_draft", {
    household: "home",
    record_type: "workout",
    content: {
      external_id: "client:weekly-upper-a",
      name: "Weekly Upper A",
      segments: [
        {
          id: "seg-1",
          kind: "straight_sets",
          items: [{ id: "item-1", type: "weight", exerciseId: "erv-weight-exercise-bench-v1", prescription: { setCount: 3, targetReps: 8 } }],
        },
      ],
    },
  });
  expect(wDraft.error).toBe(false);
  const wDraftId = String(wDraft.data.id);

  const program = {
    name: "Agent Weekly Plan",
    weekly_schedule: [
      { dayOfWeek: 1, blocks: [{ id: "b1", kind: "workout", workoutId: "weekly-upper-a", title: "Weekly Upper A" }] },
      { dayOfWeek: 2, blocks: [] },
      { dayOfWeek: 3, blocks: [{ id: "b2", kind: "workout", workoutId: "weekly-upper-a", title: "Weekly Upper A" }] },
      { dayOfWeek: 4, blocks: [] },
      { dayOfWeek: 5, blocks: [] },
      { dayOfWeek: 6, blocks: [] },
      { dayOfWeek: 7, blocks: [] },
    ],
  };

  const checked = await callTool("check_program", { household: "home", program });
  expect(checked.error).toBe(false);
  expect(checked.data.valid).toBe(true);
  expect((checked.data.referenced_pending_drafts as { draft_id: string }[])[0]?.draft_id).toBe(wDraftId);

  const pDraft = await callTool("create_draft", {
    household: "home",
    record_type: "program",
    content: program,
  });
  expect(pDraft.error).toBe(false);
  const pDraftId = String(pDraft.data.id);

  const done = await callTool("complete_request", {
    household: "home",
    request_id: req.id,
    fulfilled_draft_id: pDraftId,
  });
  expect(done.error).toBe(false);
  expect(done.data.status).toBe("fulfilled");

  const waiting = await agentDrafts();
  const refs = pendingWorkoutDraftRefs(waiting, find);
  expect(refs.some((r) => r.draftId === wDraftId && r.workoutId === "weekly-upper-a")).toBe(true);

  const pRow = waiting.find((d) => d.id === pDraftId)!;
  expect(proposedProgram(pRow, find)?.name).toBe("Agent Weekly Plan");

  await approveProgramWithPendingWorkouts(pRow, [wDraftId], find, { makeActive: true });
  await theApp().store.refresh();
  expect(theApp().store.all("program").some((p) => p.name === "Agent Weekly Plan")).toBe(true);
  expect(theApp().store.all("workout").some((w) => w.external_id === "client:weekly-upper-a")).toBe(true);

  const dismissed = await createCoachRequest({ kind: "workout_create", prompt: "Test dismiss" });
  expect((await updateCoachRequestStatus(dismissed.id, "dismissed")).status).toBe("dismissed");
});

const count = async () => (await send<{ workouts?: Row[]; items?: Row[]; records?: Row[] }>(`${home}/workouts`).then((r) => Object.values(r).find(Array.isArray) as Row[])).length;

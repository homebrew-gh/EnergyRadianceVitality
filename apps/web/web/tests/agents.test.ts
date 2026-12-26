/** Who coaches a person, and their agents' keys, on a real server. */
import { afterAll, beforeAll, expect, it } from "vitest";
import { agents, chooseCoach, makeAgent, pastReviews, removeAgent, reviewOf, setHeartRate } from "../src/lib/server/agents";
import { proposal } from "../src/lib/server/approvals";
import type { DraftRow } from "../src/lib/server/drafts";
import { Store } from "../src/lib/server/store";
import { startServer, type Sender, type TestServer } from "./server";

let server: TestServer;
let send: Sender;
beforeAll(async () => {
  server = await startServer();
  send = await server.signIn();
});
afterAll(() => server.stop());

const review = { headline: "A made-up steady week", nextWeek: [{ action: "Rest a day", why: "" }] };
const body = (more = {}) => ({ kind: "review", period_label: "Last 4 weeks", generated_utc: "2024-05-13T12:00:00Z", model: "Moon Agent", review, ...more });
const tool = async (key: string, name: string, args: object) => {
  const r = await fetch(`${server.url}/mcp`, {
    method: "POST",
    headers: { "content-type": "application/json", authorization: `Bearer ${key}` },
    body: JSON.stringify({ jsonrpc: "2.0", id: 1, method: "tools/call", params: { name, arguments: args } }),
  });
  if (!r.ok) return { status: r.status, error: true, text: "" };
  const { result } = (await r.json()) as { result: { isError: boolean; content: { text: string }[] } };
  return { status: r.status, error: result.isError, text: result.content[0].text };
};

it("makes a key that gives only what was ticked, and takes it back", async () => {
  await send("/households/home/weight-workouts", { json: { date: "2024-05-07", source: "MANUAL", entries: [], heart_rate: { avgBpm: 7654321 }, external_id: "client:w", visibility: "private" } });
  const plain = await makeAgent("home", { name: " Shared only ", privateRecords: false, heartRate: false }, send);
  const coach = await makeAgent("home", { name: "Coach", privateRecords: true, heartRate: true }, send);
  const list = await agents(send);
  expect(list.map((a) => [a.label, a.private_records, a.heart_rate]).sort()).toEqual([["Coach", true, true], ["Shared only", false, false]]);
  const read = { household: "home", type: "weight_workout" };
  expect((await tool(plain, "list_records", read)).text).not.toContain("2024-05-07");
  expect((await tool(coach, "list_records", read)).text).toContain("7654321");
  const id = list.find((a) => a.label === "Coach")!.id;
  await setHeartRate(id, false, send);
  const off = await tool(coach, "list_records", read);
  expect(off.text).toContain("2024-05-07");
  expect(off.text).not.toContain("7654321");
  await removeAgent(id, send);
  expect((await tool(coach, "list_records", read)).status).toBe(401);
  expect((await agents(send)).map((a) => a.label)).toEqual(["Shared only"]);
});

it("leaves no key behind when heart rate can't be set", async () => {
  const before = (await agents(send)).length;
  const failing: Sender = (path, opts) => (opts?.method === "PATCH" ? Promise.reject(new Error("no answer")) : send(path, opts));
  await expect(makeAgent("home", { name: "Half made", privateRecords: true, heartRate: true }, failing)).rejects.toThrow("no answer");
  expect(await agents(send)).toHaveLength(before);
});

it("keeps the choice of coach on the server", async () => {
  const coach = async () => (await send<{ coach: string }>("/ai/settings")).coach;
  expect(await coach()).toBe("MAPLE");
  for (const c of ["AGENT", "OFF", "MAPLE"] as const) {
    await chooseCoach(c, send);
    expect(await coach()).toBe(c);
  }
});

it("lists an agent's approved review with who wrote it", async () => {
  const me = (await send<{ id: string }>("/me/profile")).id;
  const store = new Store("home", me, send);
  const key = await makeAgent("home", { name: "Reviewer", privateRecords: true, heartRate: false }, send);
  for (const content of [body(), body({ generated_utc: "2024-06-13T12:00:00Z", period_label: "Later" }), body({ period_label: "Not a review", review: { words: 1 } }), body({ kind: "weekly", week_start: "2024-05-06", external_id: "client:week-2024-05-06" })]) {
    expect((await tool(key, "create_draft", { household: "home", record_type: "coach_review", content })).error).toBe(false);
  }
  await store.refresh();
  expect(pastReviews(store)).toEqual([]);
  const { drafts } = await send<{ drafts: DraftRow[] }>("/households/home/drafts?drafted_by=agent");
  expect(drafts.map((d) => proposal(d, () => undefined, new Map()).title)).toContain("Later");
  expect(drafts.filter((d) => reviewOf(d.content) === null)).toHaveLength(1);
  for (const d of drafts) await send(`/households/home/drafts/${d.id}/done`, { method: "POST", json: {} });
  await store.refresh();
  expect(pastReviews(store).map((r) => [r.label, r.model, r.review.headline])).toEqual([["Later", "Moon Agent", review.headline], ["Last 4 weeks", "Moon Agent", review.headline]]);
});

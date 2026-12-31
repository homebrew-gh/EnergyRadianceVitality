/** Who coaches this person, and the keys their own agents use (SCHEMA §5, §11.2). */
import type { CoachChoice } from "../api";
import { parseCoachReviewJson, type CoachReviewJson } from "../coachReview";
import type { CoachLiftTarget } from "../coachReviewSync";
import { send as realSend } from "./http";
import type { Entry, Row } from "./entries";
import type { Sender, Store } from "./store";

export type Agent = { id: string; label: string; created_utc: string; last_used_utc: string | null; heart_rate: boolean; private_records: boolean };
export type NewAgent = { name: string; privateRecords: boolean; heartRate: boolean };

export const agents = async (send: Sender = realSend) => (await send<{ agents: Agent[] }>("/agents")).agents;
export const setHeartRate = (id: string, heart_rate: boolean, send: Sender = realSend) => send<unknown>(`/agents/${id}`, { method: "PATCH", json: { heart_rate } });
export const removeAgent = (id: string, send: Sender = realSend) => send<void>(`/auth/tokens/${id}`, { method: "DELETE" });

/** Make a key. It is in this answer and nowhere else after it. */
export async function makeAgent(slug: string, { name, privateRecords, heartRate }: NewAgent, send: Sender = realSend): Promise<string> {
  const { id, token } = await send<{ id: string; token: string }>("/auth/tokens", {
    json: { kind: "mcp", label: name.trim(), scopes: ["read", "draft"], households: [slug], allowed_visibilities: privateRecords ? ["private", "household"] : ["household"] },
  });
  if (heartRate) {
    try {
      await setHeartRate(id, true, send);
    } catch (e) {
      // Without this the person would have a key they were never shown.
      await removeAgent(id, send).catch(() => undefined);
      throw e;
    }
  }
  return token;
}

const CHANGED = "erv-coach-chosen";
export async function chooseCoach(coach: CoachChoice, send: Sender = realSend) {
  await send<unknown>("/coach", { method: "PUT", json: { coach } });
  globalThis.dispatchEvent?.(new Event(CHANGED));
}
/** Calls `then` whenever another coach is chosen on this page. */
export function onCoachChosen(then: () => void): () => void {
  window.addEventListener(CHANGED, then);
  return () => window.removeEventListener(CHANGED, then);
}

export type PastReview = {
  id: string;
  label: string;
  model: string;
  at: string;
  review: CoachReviewJson;
  weightUnit?: "lb" | "kg";
  liftTargets?: CoachLiftTarget[];
};

/** What a saved or proposed review says, or `null` when it isn't in the shape the pages show. */
export function reviewOf(row: Entry): CoachReviewJson | null {
  const parsed = parseCoachReviewJson(JSON.stringify(row.review ?? null));
  return parsed.ok ? parsed.review : null;
}

/** Saved reviews other than the weekly ones, which have their own list, newest first. */
export function pastReviews(store: Store): PastReview[] {
  const text = (v: unknown) => (typeof v === "string" ? v : "");
  return store
    .all("coach_review")
    .filter((r: Row) => r.kind === "review")
    .flatMap((r: Row) => {
      const review = reviewOf(r as unknown as Entry);
      if (!review) return [];
      const weightUnit: "lb" | "kg" = r.weight_unit === "kg" ? "kg" : "lb";
      const liftTargets = Array.isArray(r.lift_targets) ? (r.lift_targets as CoachLiftTarget[]) : undefined;
      return [
        {
          id: r.id,
          label: text(r.period_label) || "Review",
          model: text(r.model),
          at: text(r.generated_utc),
          review,
          weightUnit,
          ...(liftTargets ? { liftTargets } : {}),
        },
      ];
    })
    .sort((a, b) => b.at.localeCompare(a.at));
}

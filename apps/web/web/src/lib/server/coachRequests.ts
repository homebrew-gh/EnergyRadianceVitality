import { theApp } from "./app";
import { send as realSend } from "./http";
import type { Sender } from "./store";

export type CoachRequestKind = "workout_edit" | "workout_create" | "plan_suggest" | "draft_feedback";
export type CoachRequestStatus = "open" | "fulfilled" | "dismissed";

export type CoachRequestRow = {
  id: string;
  kind: CoachRequestKind;
  status: CoachRequestStatus;
  target_workout_id: string | null;
  target_program_id: string | null;
  target_draft_id: string | null;
  prompt: string;
  chips: string[];
  fulfilled_draft_id: string | null;
  fulfilled_by: string | null;
  created_utc: string;
  updated_utc: string;
};

const base = () => `/households/${encodeURIComponent(theApp().slug)}/coach-requests`;

export async function listCoachRequests(
  status: CoachRequestStatus | "all" = "open",
  send: Sender = realSend,
): Promise<CoachRequestRow[]> {
  const { requests } = await send<{ requests: CoachRequestRow[] }>(`${base()}?status=${encodeURIComponent(status)}`);
  return requests;
}

export async function createCoachRequest(
  input: {
    kind: CoachRequestKind;
    prompt: string;
    chips?: string[];
    target_workout_id?: string | null;
    target_program_id?: string | null;
    target_draft_id?: string | null;
  },
  send: Sender = realSend,
): Promise<CoachRequestRow> {
  return send<CoachRequestRow>(base(), {
    method: "POST",
    json: input,
  });
}

export async function updateCoachRequestStatus(
  id: string,
  status: CoachRequestStatus,
  fulfilled_draft_id?: string | null,
  send: Sender = realSend,
): Promise<CoachRequestRow> {
  return send<CoachRequestRow>(`${base()}/${encodeURIComponent(id)}`, {
    method: "PATCH",
    json: { status, ...(fulfilled_draft_id !== undefined ? { fulfilled_draft_id } : {}) },
  });
}

export async function deleteCoachRequest(id: string, send: Sender = realSend): Promise<void> {
  await send<void>(`${base()}/${encodeURIComponent(id)}`, { method: "DELETE" });
}

/** Builds a copyable prompt for pasting straight into an external agent chat with ERV MCP connected. */
export function buildAgentHandoffPrompt(options: {
  kind: CoachRequestKind;
  prompt: string;
  chips?: string[];
  targetWorkoutName?: string | null;
  targetWorkoutId?: string | null;
  targetProgramName?: string | null;
  targetDraftId?: string | null;
  household?: string;
}): string {
  const slug = options.household ?? "home";
  const chipLine = options.chips?.length ? `Preferences: ${options.chips.join(", ")}.` : "";
  const reqLine = options.prompt.trim();
  const detail = [chipLine, reqLine].filter(Boolean).join(" ");

  if (options.kind === "workout_edit") {
    return [
      `Using my ERV MCP server (household "${slug}"), read workout_guide and training_context.`,
      `Propose an edit draft for workout "${options.targetWorkoutName ?? "current workout"}"${options.targetWorkoutId ? ` (app_id: ${options.targetWorkoutId})` : ""}.`,
      detail,
      "Validate with check_workout, submit with create_draft (preserving segment and item ids for clean diffing), and call complete_request if this matches an open request.",
    ]
      .filter(Boolean)
      .join(" ");
  }
  if (options.kind === "workout_create") {
    return [
      `Using my ERV MCP server (household "${slug}"), read workout_guide and training_context.`,
      "Create a new workout draft respecting my goals, equipment, and movement limits.",
      detail,
      "Use list_catalog for valid IDs, validate with check_workout, submit with create_draft, and call complete_request if this matches an open request.",
    ]
      .filter(Boolean)
      .join(" ");
  }
  if (options.kind === "plan_suggest") {
    return [
      `Using my ERV MCP server (household "${slug}"), read program_guide and training_context.`,
      `Build or update my weekly program${options.targetProgramName ? ` ("${options.targetProgramName}")` : ""}.`,
      detail,
      "If adding new workouts, set external_id: \"client:<id>\" on each workout draft and reference <id> in weekly_schedule. Validate with check_program, submit with create_draft, and call complete_request if this matches an open request.",
    ]
      .filter(Boolean)
      .join(" ");
  }
  return [
    `Using my ERV MCP server (household "${slug}"), read list_drafts and list_requests.`,
    options.targetDraftId ? `Revise draft ${options.targetDraftId} with revise_draft:` : "Revise the pending draft:",
    detail,
    "Re-check with check_workout or check_program before saving, and call complete_request after revising.",
  ]
    .filter(Boolean)
    .join(" ");
}

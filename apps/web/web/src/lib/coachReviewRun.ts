/**
 * One coach review request: stream the reply, retry once if the JSON is unusable, and explain
 * why in plain words when it still fails. Shared by the Progress coach card and the weekly run.
 */

import { streamAi } from "./aiClient";
import { parseCoachReviewJson, type CoachReviewJson } from "./coachReview";

export type StreamedReply = {
  text: string;
  model: string;
  promptVersion: string;
  finishReason: string | null;
  reasoningChars: number;
};

export type CoachReviewRunResult = {
  /** The raw reply text, kept so the card can cache it. */
  text: string;
  review: CoachReviewJson;
  model: string;
  promptVersion: string;
  generatedAt: string;
};

/** Collect one streamed reply. Throws on a stream error event. */
export async function streamText(
  request: Parameters<typeof streamAi>[0],
  onProgress: (characters: number) => void,
): Promise<StreamedReply> {
  let text = "";
  let model = request.model_id ?? "";
  let promptVersion = "";
  let finishReason: string | null = null;
  let reasoningChars = 0;
  await streamAi(request, (event) => {
    if (event.event === "delta") {
      text += event.data;
      onProgress(text.length);
    } else if (event.event === "done") {
      try {
        const meta = JSON.parse(event.data) as {
          model?: string;
          promptVersion?: string;
          finishReason?: string | null;
          reasoningChars?: number;
        };
        if (meta.model) model = meta.model;
        if (meta.promptVersion) promptVersion = meta.promptVersion;
        finishReason = meta.finishReason ?? null;
        reasoningChars = meta.reasoningChars ?? 0;
      } catch {
        promptVersion = "";
      }
    } else if (event.event === "error") {
      throw new Error(event.data);
    }
  });
  return { text, model, promptVersion, finishReason, reasoningChars };
}

/** Why a reply had no usable JSON, in words the athlete can act on. */
export function replyProblem(reply: StreamedReply, errors: string[]): string {
  if (reply.finishReason === "length") {
    return reply.reasoningChars > 0
      ? `The model used its whole reply budget thinking (${reply.reasoningChars.toLocaleString()} characters) and never wrote the review.`
      : "The model ran out of room before it finished the review.";
  }
  if (reply.text.trim() === "" && reply.reasoningChars > 0) {
    return "The model only sent its thinking, with no review after it.";
  }
  return errors.join(" ");
}

export async function runCoachReview(options: {
  context: Record<string, unknown>;
  userPrompt: string;
  modelId?: string;
  onStatus?: (status: string) => void;
}): Promise<CoachReviewRunResult> {
  const onStatus = options.onStatus ?? (() => undefined);
  const request = {
    task: "analysis" as const,
    model_id: options.modelId || undefined,
    context: options.context,
    user_prompt: options.userPrompt,
    response_format: "json" as const,
  };
  const onProgress = (characters: number) => onStatus(`Writing the review… ${characters} characters`);
  let reply = await streamText(request, onProgress);
  let parsed = parseCoachReviewJson(reply.text);
  if (!parsed.ok) {
    onStatus("Fixing the review format…");
    reply = await streamText(
      {
        ...request,
        user_prompt: `${request.user_prompt}\n\nYour previous reply could not be used: ${parsed.errors.join(" ")} Reply again with the JSON object only.`,
      },
      onProgress,
    );
    parsed = parseCoachReviewJson(reply.text);
  }
  if (!parsed.ok) {
    console.warn("Coach review reply could not be used", {
      finishReason: reply.finishReason,
      reasoningChars: reply.reasoningChars,
      start: reply.text.slice(0, 500),
    });
    throw new Error(
      `The model did not return a usable review (${replyProblem(reply, parsed.errors)}). Try again or pick another model.`,
    );
  }
  return {
    text: reply.text,
    review: parsed.review,
    model: reply.model || options.modelId || "",
    promptVersion: reply.promptVersion,
    generatedAt: new Date().toISOString(),
  };
}

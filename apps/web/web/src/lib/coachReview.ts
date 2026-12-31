export const COACH_REVIEW_SECTIONS = [
  "Summary",
  "What went well",
  "Watch-outs",
  "Suggested focus next week",
  "Data gaps",
] as const;

export type CoachReviewSection = {
  title: string;
  body: string;
};

const KNOWN = new Map(COACH_REVIEW_SECTIONS.map((title) => [normalizeHeading(title), title]));

export function parseCoachReview(markdown: string): {
  sections: CoachReviewSection[];
  droppedAfterUnknownHeading: boolean;
} {
  const lines = markdown.replace(/\r\n/g, "\n").split("\n");
  const sections: CoachReviewSection[] = [];
  let current: CoachReviewSection | null = null;
  let dropped = false;
  const preamble: string[] = [];

  for (const line of lines) {
    const heading = headingText(line);
    if (heading) {
      const known = KNOWN.get(normalizeHeading(heading));
      if (!known) {
        dropped = true;
        break;
      }
      if (current) sections.push(current);
      current = { title: known, body: "" };
      continue;
    }
    if (current) current.body += `${line}\n`;
    else preamble.push(line);
  }
  if (current) sections.push(current);

  const intro = preamble.join("\n").trim();
  if (sections.length === 0 && intro) {
    return {
      sections: [{ title: "Review", body: stripOpaqueIds(intro) }],
      droppedAfterUnknownHeading: dropped,
    };
  }
  return {
    sections: sections.map((section) => ({
      ...section,
      body: stripOpaqueIds(section.body.trim()),
    })),
    droppedAfterUnknownHeading: dropped,
  };
}

const OPAQUE_ID =
  /\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b/gi;

/** Workout and custom-exercise ids are for later edits, not for the review text. */
export function stripOpaqueIds(text: string): string {
  return text
    .replace(OPAQUE_ID, "")
    .replace(/[ \t]{2,}/g, " ")
    .replace(/^[ \t]+/gm, "")
    .replace(/[ \t]+([,.;:])/g, "$1");
}

function headingText(line: string): string | null {
  const match = /^(#{1,3})\s+(.+?)\s*$/.exec(line.trim());
  return match?.[2]?.replace(/[#*_]+$/g, "").trim() || null;
}

function normalizeHeading(title: string): string {
  return title.trim().toLowerCase();
}

/* ---------- Review v3: structured JSON ---------- */

export type CoachConsistency = "on_track" | "behind" | "ahead" | "unknown";
export type CoachProgress = "improving" | "flat" | "slipping" | "unknown";
export type CoachRecovery = "ok" | "watch" | "unknown";
export type CoachConfidence = "high" | "medium" | "low";
export type CoachLiftTrend = "up" | "flat" | "down" | "new";

export type CoachTargetAction = "progress" | "add_reps" | "hold" | "deload";

export type CoachStructuredTarget = {
  /** Target working load in the review's weightUnit ("lb" or "kg"), or null for bodyweight/timed lifts. */
  weight?: number | null;
  /** Working sets count (excluding warm-ups). */
  sets?: number | null;
  /** Target reps per set (or starting target inside a rep range). */
  reps?: number | null;
  /** Optional double-progression rep range bounds. */
  repRangeMin?: number | null;
  repRangeMax?: number | null;
  /** Optional per-set rep targets when sets differ, e.g. [9, 8, 8]. */
  perSetReps?: number[] | null;
  /** Optional target RIR (0..5). */
  rir?: number | null;
  /** Optional hold/work duration in seconds for timed lifts. */
  durationSeconds?: number | null;
  /** Coaching intent behind this target. */
  action?: CoachTargetAction | null;
  /** Optional workout name when the lift has distinct prescriptions across workouts. */
  workoutName?: string | null;
};

export type CoachReviewLift = {
  name: string;
  trend: CoachLiftTrend;
  next: string;
  why: string;
  target?: CoachStructuredTarget;
  guardrailNote?: string;
};

export type CoachReviewJson = {
  headline: string;
  status: { consistency: CoachConsistency; progress: CoachProgress; recovery: CoachRecovery };
  lifts: CoachReviewLift[];
  nextWeek: { action: string; why: string }[];
  wins: string[];
  watchOuts: { text: string; evidence: string }[];
  bodyWeight: string | null;
  confidence: CoachConfidence;
  missingData: string | null;
};

export type CoachReviewParse =
  | { ok: true; review: CoachReviewJson }
  | { ok: false; errors: string[] };

const MAX_LIFTS = 10;
const MAX_ACTIONS = 3;

function parsePositiveInt(value: unknown): number | undefined {
  if (typeof value !== "number" || !Number.isFinite(value)) return undefined;
  const rounded = Math.round(value);
  return rounded > 0 && Math.abs(value - rounded) < 1e-6 ? rounded : undefined;
}

function parseStructuredTarget(raw: unknown): CoachStructuredTarget | undefined {
  if (!isRecord(raw)) return undefined;
  const out: CoachStructuredTarget = {};

  if (raw.weight === null) {
    out.weight = null;
  } else if (typeof raw.weight === "number" && Number.isFinite(raw.weight) && raw.weight > 0) {
    out.weight = Math.round(raw.weight * 2) / 2;
  }

  const sets = parsePositiveInt(raw.sets);
  if (sets !== undefined) out.sets = sets;

  const reps = parsePositiveInt(raw.reps);
  if (reps !== undefined) out.reps = reps;

  const minReps = parsePositiveInt(raw.repRangeMin);
  const maxReps = parsePositiveInt(raw.repRangeMax);
  if (minReps !== undefined && maxReps !== undefined && minReps <= maxReps) {
    out.repRangeMin = minReps;
    out.repRangeMax = maxReps;
  }

  if (Array.isArray(raw.perSetReps)) {
    const list = raw.perSetReps
      .map(parsePositiveInt)
      .filter((n): n is number => n !== undefined);
    if (list.length > 0) out.perSetReps = list;
  }

  if (typeof raw.rir === "number" && Number.isFinite(raw.rir) && raw.rir >= 0 && raw.rir <= 5) {
    out.rir = Math.round(raw.rir * 10) / 10;
  }

  const durationSeconds = parsePositiveInt(raw.durationSeconds);
  if (durationSeconds !== undefined) out.durationSeconds = durationSeconds;

  const actionRaw =
    typeof raw.action === "string"
      ? raw.action.trim().toLowerCase().replace(/[\s-]+/g, "_")
      : "";
  if (
    actionRaw === "progress" ||
    actionRaw === "add_reps" ||
    actionRaw === "hold" ||
    actionRaw === "deload"
  ) {
    out.action = actionRaw;
  }

  const workoutName = cleanText(raw.workoutName);
  if (workoutName) out.workoutName = workoutName;

  return Object.keys(out).length > 0 ? out : undefined;
}

/**
 * Parse and validate the model's JSON review. Tolerates Markdown fences and text around the
 * object, fills safe defaults for optional parts, and reports what is missing so one retry
 * can ask the model to fix it.
 */
export function parseCoachReviewJson(text: string): CoachReviewParse {
  if (stripThinking(text).trim() === "") return { ok: false, errors: ["The reply was empty."] };
  const raw = extractJsonObject(text);
  if (raw == null) return { ok: false, errors: ["The reply did not contain a JSON object."] };
  let data: unknown;
  try {
    data = JSON.parse(raw);
  } catch (err) {
    return {
      ok: false,
      errors: [`The JSON did not parse: ${err instanceof Error ? err.message : "syntax error"}.`],
    };
  }
  if (!data || typeof data !== "object" || Array.isArray(data)) {
    return { ok: false, errors: ["The reply must be one JSON object."] };
  }
  const source = data as Record<string, unknown>;
  const errors: string[] = [];

  const headline = cleanText(source.headline);
  if (!headline) errors.push("headline must be a non-empty string.");

  const statusSource = isRecord(source.status) ? source.status : {};
  const status = {
    consistency: oneOf(statusSource.consistency, ["on_track", "behind", "ahead", "unknown"], "unknown"),
    progress: oneOf(statusSource.progress, ["improving", "flat", "slipping", "unknown"], "unknown"),
    recovery: oneOf(statusSource.recovery, ["ok", "watch", "unknown"], "unknown"),
  } as CoachReviewJson["status"];

  const lifts = arrayOf(source.lifts)
    .map((row): CoachReviewLift | null => {
      if (!isRecord(row)) return null;
      const name = cleanText(row.name);
      const next = cleanText(row.next);
      if (!name || !next) return null;
      const target = parseStructuredTarget(row.target);
      const guardrailNote = cleanText(row.guardrailNote);
      return {
        name,
        trend: oneOf(row.trend, ["up", "flat", "down", "new"], "flat") as CoachLiftTrend,
        next,
        why: cleanText(row.why),
        ...(target ? { target } : {}),
        ...(guardrailNote ? { guardrailNote } : {}),
      };
    })
    .filter((row): row is CoachReviewLift => row != null)
    .slice(0, MAX_LIFTS);

  const nextWeek = arrayOf(source.nextWeek)
    .map((row) => {
      if (typeof row === "string") return cleanText(row) ? { action: cleanText(row), why: "" } : null;
      if (!isRecord(row)) return null;
      const action = cleanText(row.action);
      return action ? { action, why: cleanText(row.why) } : null;
    })
    .filter((row): row is CoachReviewJson["nextWeek"][number] => row != null)
    .slice(0, MAX_ACTIONS);
  if (nextWeek.length === 0) errors.push("nextWeek must list at least one action.");

  const wins = arrayOf(source.wins).map(cleanText).filter(Boolean).slice(0, 3);
  const watchOuts = arrayOf(source.watchOuts)
    .map((row) => {
      if (typeof row === "string") return cleanText(row) ? { text: cleanText(row), evidence: "" } : null;
      if (!isRecord(row)) return null;
      const text = cleanText(row.text);
      return text ? { text, evidence: cleanText(row.evidence) } : null;
    })
    .filter((row): row is CoachReviewJson["watchOuts"][number] => row != null)
    .slice(0, 3);

  if (errors.length > 0) return { ok: false, errors };
  return {
    ok: true,
    review: {
      headline,
      status,
      lifts,
      nextWeek,
      wins,
      watchOuts,
      bodyWeight: cleanText(source.bodyWeight) || null,
      confidence: oneOf(source.confidence, ["high", "medium", "low"], "medium") as CoachConfidence,
      missingData: cleanText(source.missingData) || null,
    },
  };
}

/** Plain Markdown copy of a v3 review, for the Copy button. */
export function coachReviewToMarkdown(review: CoachReviewJson): string {
  const lines = [`**${review.headline}**`, ""];
  lines.push(
    `Consistency: ${statusLabel(review.status.consistency)} · Progress: ${statusLabel(review.status.progress)} · Recovery: ${statusLabel(review.status.recovery)} · Confidence: ${review.confidence}`,
    "",
  );
  if (review.lifts.length > 0) {
    lines.push("## Next Session", "");
    for (const lift of review.lifts) {
      const note = lift.guardrailNote ? ` (${lift.guardrailNote})` : "";
      lines.push(`- **${lift.name}** (${liftTrendLabel(lift.trend)}): ${lift.next}${lift.why ? `. ${lift.why}` : ""}${note}`);
    }
    lines.push("");
  }
  lines.push("## Next Week", "");
  review.nextWeek.forEach((item, index) => {
    lines.push(`${index + 1}. ${item.action}${item.why ? ` ${item.why}` : ""}`);
  });
  if (review.wins.length > 0) {
    lines.push("", "## What Went Well", "", ...review.wins.map((win) => `- ${win}`));
  }
  if (review.watchOuts.length > 0) {
    lines.push(
      "",
      "## Watch-Outs",
      "",
      ...review.watchOuts.map((item) => `- ${item.text}${item.evidence ? ` (${item.evidence})` : ""}`),
    );
  }
  if (review.bodyWeight) lines.push("", `Body weight: ${review.bodyWeight}`);
  if (review.missingData) lines.push("", `Missing data: ${review.missingData}`);
  return lines.join("\n");
}

export function statusLabel(value: string): string {
  switch (value) {
    case "on_track":
      return "on track";
    case "ok":
      return "OK";
    default:
      return value;
  }
}

export function liftTrendLabel(trend: CoachLiftTrend): string {
  switch (trend) {
    case "up":
      return "Up";
    case "down":
      return "Down";
    case "new":
      return "New";
    default:
      return "Flat";
  }
}

/** Some models put their reasoning in the reply as <think>…</think>; an unclosed block runs to the end. */
export function stripThinking(text: string): string {
  return text.replace(/<think>[\s\S]*?(<\/think>|$)/gi, "");
}

function extractJsonObject(text: string): string | null {
  const unfenced = stripThinking(text).replace(/```(?:json)?/gi, "").trim();
  const start = unfenced.indexOf("{");
  const end = unfenced.lastIndexOf("}");
  if (start < 0 || end <= start) return null;
  return unfenced.slice(start, end + 1);
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return Boolean(value) && typeof value === "object" && !Array.isArray(value);
}

function arrayOf(value: unknown): unknown[] {
  return Array.isArray(value) ? value : [];
}

function cleanText(value: unknown): string {
  return typeof value === "string" ? stripOpaqueIds(value).trim() : "";
}

function oneOf(value: unknown, allowed: string[], fallback: string): string {
  const text = typeof value === "string" ? value.trim().toLowerCase().replace(/[\s-]+/g, "_") : "";
  return allowed.includes(text) ? text : fallback;
}

import {
  ISO_WEEK_DAYS,
  type FitnessProgram,
  type ProgramBlockKind,
  type ProgramDayBlock,
  type ProgramWeekDay,
} from "./programTraining";
import type { TrainingProfilePayload } from "./trainingProfile";
import type { Workout } from "./workoutTraining";

export type ProgramProposalIssue = {
  severity: "error" | "warning";
  path: string;
  message: string;
};

export type PendingWorkoutDraftRef = {
  draftId: string;
  workoutId: string;
  name: string;
  segmentCount: number;
};

export type ProgramProposalCheckResult = {
  errors: ProgramProposalIssue[];
  warnings: ProgramProposalIssue[];
  plannedDays: number;
  restDays: number;
  referencedPendingDraftIds: string[];
};

export type ProgramDayDiffStatus = "same" | "changed" | "added" | "removed";

export type ProgramDayDiffEntry = {
  workoutId: string | null;
  title: string;
  notes: string | null;
  isPendingDraft: boolean;
  isMissing: boolean;
};

export type ProgramDayDiffRow = {
  dayOfWeek: number;
  label: string;
  shortLabel: string;
  status: ProgramDayDiffStatus;
  current: ProgramDayDiffEntry[];
  incoming: ProgramDayDiffEntry[];
};

const VALID_KINDS = new Set<string>([
  "workout",
  "rest",
  "custom",
  "weight",
  "cardio",
  "unified_routine",
  "flex_training",
  "stretch_routine",
  "stretch_catalog",
  "heat_cold",
  "other",
]);

function normalizeBlocks(raw: unknown): ProgramDayBlock[] {
  if (!Array.isArray(raw)) return [];
  const out: ProgramDayBlock[] = [];
  for (const b of raw) {
    if (!b || typeof b !== "object") continue;
    const obj = b as Record<string, unknown>;
    const kind = typeof obj.kind === "string" ? obj.kind : "";
    if (!kind) continue;
    out.push({
      id: typeof obj.id === "string" && obj.id.trim() ? obj.id.trim() : `blk-${out.length + 1}`,
      kind: kind as ProgramBlockKind,
      title: typeof obj.title === "string" && obj.title.trim() ? obj.title.trim() : null,
      notes: typeof obj.notes === "string" && obj.notes.trim() ? obj.notes.trim() : null,
      workoutId: typeof obj.workoutId === "string" && obj.workoutId.trim() ? obj.workoutId.trim() : null,
    });
  }
  return out;
}

/** Converts snake_case `weekly_schedule` or camelCase `weeklySchedule` into a normalized 7-day `FitnessProgram`. */
export function normalizeProposedProgram(entry: Record<string, unknown>, fallbackId = "proposed-program"): FitnessProgram {
  const now = Math.floor(Date.now() / 1000);
  const rawSchedule = Array.isArray(entry.weekly_schedule)
    ? entry.weekly_schedule
    : Array.isArray(entry.weeklySchedule)
      ? entry.weeklySchedule
      : [];
  const byDay = new Map<number, ProgramDayBlock[]>();
  for (const item of rawSchedule) {
    if (!item || typeof item !== "object") continue;
    const obj = item as Record<string, unknown>;
    const dow = typeof obj.dayOfWeek === "number" ? Math.round(obj.dayOfWeek) : 0;
    if (dow < 1 || dow > 7) continue;
    byDay.set(dow, [...(byDay.get(dow) ?? []), ...normalizeBlocks(obj.blocks)]);
  }
  const weeklySchedule: ProgramWeekDay[] = ISO_WEEK_DAYS.map((day) => ({
    dayOfWeek: day.value,
    blocks: byDay.get(day.value) ?? [],
  }));
  return {
    id: typeof entry.id === "string" && entry.id.trim() ? entry.id.trim() : fallbackId,
    name: typeof entry.name === "string" ? entry.name.trim() : "",
    description: typeof entry.description === "string" && entry.description.trim() ? entry.description.trim() : null,
    sourceLabel:
      typeof entry.source_label === "string" && entry.source_label.trim()
        ? entry.source_label.trim()
        : typeof entry.sourceLabel === "string" && entry.sourceLabel.trim()
          ? entry.sourceLabel.trim()
          : null,
    weeklySchedule,
    createdAtEpochSeconds: now,
    lastModifiedEpochSeconds: now,
  };
}

export function validateProgramProposal(
  entry: Record<string, unknown>,
  ctx: {
    workouts: Workout[];
    pendingWorkoutDrafts?: PendingWorkoutDraftRef[];
    profile?: TrainingProfilePayload | null;
  },
): ProgramProposalCheckResult {
  const errors: ProgramProposalIssue[] = [];
  const warnings: ProgramProposalIssue[] = [];

  const name = typeof entry.name === "string" ? entry.name.trim() : "";
  if (!name) {
    errors.push({ severity: "error", path: "name", message: "Program name is required." });
  } else if (name.length > 200) {
    errors.push({ severity: "error", path: "name", message: "Program name must be at most 200 characters." });
  }

  const rawSchedule = entry.weekly_schedule ?? entry.weeklySchedule;
  if (!Array.isArray(rawSchedule)) {
    errors.push({ severity: "error", path: "weekly_schedule", message: "weekly_schedule must be an array of day objects." });
    return { errors, warnings, plannedDays: 0, restDays: 7, referencedPendingDraftIds: [] };
  }

  const savedById = new Map(ctx.workouts.map((w) => [w.id, w]));
  const pendingByWorkoutId = new Map((ctx.pendingWorkoutDrafts ?? []).map((d) => [d.workoutId, d]));
  const pendingDraftIds = new Set<string>();
  const seenDays = new Set<number>();
  const dayWorkoutIds = new Map<number, string[]>();
  let totalBlocks = 0;

  rawSchedule.forEach((rawDay, di) => {
    const dp = `weekly_schedule[${di}]`;
    if (!rawDay || typeof rawDay !== "object") {
      errors.push({ severity: "error", path: dp, message: "Day entry must be an object." });
      return;
    }
    const day = rawDay as Record<string, unknown>;
    const dow = typeof day.dayOfWeek === "number" && Number.isInteger(day.dayOfWeek) ? day.dayOfWeek : 0;
    if (dow < 1 || dow > 7) {
      errors.push({ severity: "error", path: `${dp}.dayOfWeek`, message: "dayOfWeek must be 1 (Monday) through 7 (Sunday)." });
      return;
    }
    if (seenDays.has(dow)) {
      errors.push({ severity: "error", path: `${dp}.dayOfWeek`, message: `Duplicate dayOfWeek ${dow}.` });
      return;
    }
    seenDays.add(dow);

    if (!Array.isArray(day.blocks)) {
      errors.push({ severity: "error", path: `${dp}.blocks`, message: "blocks must be an array." });
      return;
    }

    const seenOnDay = new Set<string>();
    day.blocks.forEach((rawBlock, bi) => {
      const bp = `${dp}.blocks[${bi}]`;
      if (!rawBlock || typeof rawBlock !== "object") {
        errors.push({ severity: "error", path: bp, message: "Block must be an object." });
        return;
      }
      const block = rawBlock as Record<string, unknown>;
      const kind = typeof block.kind === "string" ? block.kind : "";
      if (!VALID_KINDS.has(kind)) {
        errors.push({ severity: "error", path: `${bp}.kind`, message: `Unknown block kind "${kind}".` });
        return;
      }
      if (kind !== "workout" && kind !== "rest") {
        warnings.push({
          severity: "warning",
          path: `${bp}.kind`,
          message: `The web Planner displays workout blocks; "${kind}" stays stored in the schedule.`,
        });
      }
      if (kind !== "workout") return;
      totalBlocks += 1;
      const wid = typeof block.workoutId === "string" ? block.workoutId.trim() : "";
      if (!wid) {
        errors.push({ severity: "error", path: `${bp}.workoutId`, message: "workoutId is required for workout blocks." });
        return;
      }
      const saved = savedById.get(wid);
      const pending = pendingByWorkoutId.get(wid);
      if (saved) {
        if (saved.segments.length === 0) {
          warnings.push({
            severity: "warning",
            path: `${bp}.workoutId`,
            message: `Saved workout "${saved.name}" has no segments yet.`,
          });
        }
      } else if (pending) {
        pendingDraftIds.add(pending.draftId);
        if (pending.segmentCount === 0) {
          warnings.push({
            severity: "warning",
            path: `${bp}.workoutId`,
            message: `Pending workout draft "${pending.name}" has no segments yet.`,
          });
        }
      } else {
        errors.push({
          severity: "error",
          path: `${bp}.workoutId`,
          message: `Unknown workoutId "${wid}".`,
        });
        return;
      }

      if (seenOnDay.has(wid)) {
        warnings.push({
          severity: "warning",
          path: `${bp}.workoutId`,
          message: `Workout "${saved?.name ?? pending?.name ?? wid}" appears more than once on day ${dow}.`,
        });
      }
      seenOnDay.add(wid);
      const list = dayWorkoutIds.get(dow) ?? [];
      list.push(wid);
      dayWorkoutIds.set(dow, list);
    });
  });

  const plannedDays = [...dayWorkoutIds.values()].filter((list) => list.length > 0).length;
  const restDays = Math.max(0, 7 - plannedDays);

  if (totalBlocks === 0 && errors.length === 0) {
    warnings.push({
      severity: "warning",
      path: "weekly_schedule",
      message: "This weekly plan has no workouts scheduled.",
    });
  }

  for (const [d1, d2] of [
    [1, 2],
    [2, 3],
    [3, 4],
    [4, 5],
    [5, 6],
    [6, 7],
    [7, 1],
  ] as const) {
    const s1 = new Set(dayWorkoutIds.get(d1) ?? []);
    const s2 = new Set(dayWorkoutIds.get(d2) ?? []);
    for (const wid of s1) {
      if (s2.has(wid)) {
        const label = savedById.get(wid)?.name ?? pendingByWorkoutId.get(wid)?.name ?? wid;
        warnings.push({
          severity: "warning",
          path: "weekly_schedule",
          message: `"${label}" is scheduled on consecutive days (${d1} and ${d2}).`,
        });
      }
    }
  }

  const targetDays = ctx.profile?.typicalTrainingDaysPerWeek;
  if (targetDays && targetDays > 0) {
    if (plannedDays > targetDays + 1) {
      warnings.push({
        severity: "warning",
        path: "weekly_schedule",
        message: `Planned training days (${plannedDays}) exceed your target ${targetDays} days/week by more than 1 day.`,
      });
    } else if (targetDays >= 2 && plannedDays < targetDays - 1) {
      warnings.push({
        severity: "warning",
        path: "weekly_schedule",
        message: `Planned training days (${plannedDays}) are fewer than your target ${targetDays} days/week by more than 1 day.`,
      });
    }
  }

  return {
    errors,
    warnings,
    plannedDays,
    restDays,
    referencedPendingDraftIds: [...pendingDraftIds],
  };
}

function dayEntries(
  program: FitnessProgram | null,
  dayOfWeek: number,
  savedById: Map<string, Workout>,
  pendingByWorkoutId: Map<string, PendingWorkoutDraftRef>,
): ProgramDayDiffEntry[] {
  const blocks = (program?.weeklySchedule.find((d) => d.dayOfWeek === dayOfWeek)?.blocks ?? []).filter(
    (b) => b.kind === "workout",
  );
  return blocks.map((b) => {
    const wid = b.workoutId ?? null;
    const saved = wid ? savedById.get(wid) : undefined;
    const pending = wid ? pendingByWorkoutId.get(wid) : undefined;
    return {
      workoutId: wid,
      title: saved?.name ?? pending?.name ?? b.title ?? wid ?? "Missing workout",
      notes: b.notes ?? null,
      isPendingDraft: !saved && Boolean(pending),
      isMissing: !saved && !pending,
    };
  });
}

function daySignature(entries: ProgramDayDiffEntry[]): string {
  return JSON.stringify(entries.map((e) => e.workoutId ?? e.title));
}

export function buildProgramWeekDiff(
  current: FitnessProgram | null,
  incoming: FitnessProgram,
  workouts: Workout[],
  pendingWorkoutDrafts: PendingWorkoutDraftRef[] = [],
): ProgramDayDiffRow[] {
  const savedById = new Map(workouts.map((w) => [w.id, w]));
  const pendingByWorkoutId = new Map(pendingWorkoutDrafts.map((d) => [d.workoutId, d]));

  return ISO_WEEK_DAYS.map((day) => {
    const cur = dayEntries(current, day.value, savedById, pendingByWorkoutId);
    const inc = dayEntries(incoming, day.value, savedById, pendingByWorkoutId);
    let status: ProgramDayDiffStatus;
    if (!current) {
      status = inc.length > 0 ? "added" : "same";
    } else if (daySignature(cur) === daySignature(inc)) {
      status = "same";
    } else if (cur.length === 0 && inc.length > 0) {
      status = "added";
    } else if (cur.length > 0 && inc.length === 0) {
      status = "removed";
    } else {
      status = "changed";
    }
    return {
      dayOfWeek: day.value,
      label: day.label,
      shortLabel: day.shortLabel,
      status,
      current: cur,
      incoming: inc,
    };
  });
}

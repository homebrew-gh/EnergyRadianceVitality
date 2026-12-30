/**
 * Weekly coach update: one review per finished Monday to Sunday week, written the first time the
 * web app is opened after that week ends. Each week is published under its own d-tag so past
 * updates stay on the relay for the phone and the web to list.
 */

import type { AppDataRecord } from "./api";
import type { CoachReviewSyncPayload } from "./coachReviewSync";
import { addDays, formatIsoDate, weekStartMonday } from "./trainingHistory";
import { buildTrainingSnapshot } from "./trainingSnapshot";
import type { TrainingContextBundleInput } from "./trainingContextBundle";

export const COACH_WEEKLY_D_TAG_PREFIX = "erv/coach/review/week/";

/** The reviewed week plus three before it, so trends have something to compare against. */
export const COACH_WEEKLY_CONTEXT_WEEKS = 4;

const AUTO_RUN_KEY = "erv-coach-weekly-auto-run";
const ATTEMPT_PREFIX = "erv-coach-weekly-attempt:";
/** After a failed automatic run, wait this long before trying the same week again. */
export const COACH_WEEKLY_RETRY_MS = 6 * 60 * 60 * 1000;

export type CoachWeek = { weekStart: string; weekEnd: string };

export function coachWeeklyDTag(weekStart: string): string {
  return `${COACH_WEEKLY_D_TAG_PREFIX}${weekStart}`;
}

/** The last Monday to Sunday week that has fully ended before [todayIso]. */
export function lastCompletedWeek(todayIso: string): CoachWeek {
  const weekEnd = addDays(weekStartMonday(todayIso), -1);
  return { weekStart: addDays(weekEnd, -6), weekEnd };
}

const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];

function shortDate(iso: string): string {
  const [, month, day] = iso.split("-").map(Number);
  return `${MONTHS[month - 1]} ${day}`;
}

/** "Nov 16 to Nov 22" */
export function coachWeekLabel(week: CoachWeek): string {
  return `${shortDate(week.weekStart)} to ${shortDate(week.weekEnd)}`;
}

export function coachWeeklyPrompt(week: CoachWeek): string {
  return [
    `This is the weekly update for the week of ${coachWeekLabel(week)} (${week.weekStart} to ${week.weekEnd}).`,
    "The first entry in weeklyTraining is that week; the later entries are the weeks before it, for comparison.",
    "Say how that week went against the weeks before and against the saved workouts,",
    "then say what to do next week for the lifts that matter most.",
  ].join(" ");
}

/**
 * The coach input as it stood at the end of [week]: logs after Sunday are dropped so a run on
 * Wednesday does not mix in this week's sessions.
 */
export function weeklyBundleInput(
  input: TrainingContextBundleInput,
  week: CoachWeek,
): TrainingContextBundleInput {
  const end = week.weekEnd;
  const start = addDays(end, -(COACH_WEEKLY_CONTEXT_WEEKS * 7) + 1);
  const inWindow = (date: string) => date >= start && date <= end;
  const weightLogs = (input.weightLogs ?? []).filter((log) => inWindow(log.date));
  const cardioLogs = (input.cardioLogs ?? []).filter((log) => inWindow(log.date));
  return {
    ...input,
    weightLogs,
    cardioLogs,
    bodyWeights: (input.bodyWeights ?? []).filter((entry) => inWindow(entry.date)),
    snapshot: buildTrainingSnapshot({
      weightLogs,
      cardioLogs,
      exercises: input.exercises,
      windowDays: COACH_WEEKLY_CONTEXT_WEEKS * 7,
      computedAtMs: endOfDayMs(end),
    }),
  };
}

/** True when there is anything to review in the reviewed week or the three before it. */
export function hasRecentTraining(input: TrainingContextBundleInput, week: CoachWeek): boolean {
  const start = addDays(week.weekEnd, -(COACH_WEEKLY_CONTEXT_WEEKS * 7) + 1);
  const inRange = (date: string) => date >= start && date <= week.weekEnd;
  return (
    (input.weightLogs ?? []).some((log) => inRange(log.date) && log.workouts.length > 0) ||
    (input.cardioLogs ?? []).some((log) => inRange(log.date) && log.sessions.length > 0)
  );
}

export type StoredWeeklyUpdate = {
  dTag: string;
  weekStart: string;
  payload: CoachReviewSyncPayload;
};

/** Weekly updates found on the relay, newest week first. Unreadable records are skipped. */
export function weeklyUpdatesFromRecords(records: AppDataRecord[]): StoredWeeklyUpdate[] {
  const out: StoredWeeklyUpdate[] = [];
  for (const record of records) {
    const dTag = record.d_tag ?? "";
    if (!dTag.startsWith(COACH_WEEKLY_D_TAG_PREFIX) || !record.plaintext) continue;
    const weekStart = dTag.slice(COACH_WEEKLY_D_TAG_PREFIX.length);
    if (!/^\d{4}-\d{2}-\d{2}$/.test(weekStart)) continue;
    try {
      const payload = JSON.parse(record.plaintext) as CoachReviewSyncPayload;
      if (!payload?.review?.headline) continue;
      out.push({ dTag, weekStart, payload });
    } catch {
      // A record we cannot read is left alone; the next run for that week replaces it.
    }
  }
  return out.sort((a, b) => b.weekStart.localeCompare(a.weekStart));
}

export function hasWeeklyUpdate(records: AppDataRecord[], weekStart: string): boolean {
  const dTag = coachWeeklyDTag(weekStart);
  return records.some((record) => record.d_tag === dTag);
}

export function todayIso(now: Date = new Date()): string {
  return formatIsoDate(now);
}

function endOfDayMs(iso: string): number {
  const [year, month, day] = iso.split("-").map(Number);
  return new Date(year, month - 1, day, 23, 59, 59).getTime();
}

/** `unset` is the answer while the person hasn't chosen in this browser. */
export function readWeeklyAutoRun(unset = true): boolean {
  try {
    const kept = window.localStorage.getItem(AUTO_RUN_KEY);
    return kept === null ? unset : kept !== "0";
  } catch {
    return unset;
  }
}

export function writeWeeklyAutoRun(value: boolean): void {
  try {
    window.localStorage.setItem(AUTO_RUN_KEY, value ? "1" : "0");
  } catch {
    // The toggle resets to on next visit; nothing else depends on it.
  }
}

/** When this browser last tried an automatic run for [weekStart], in ms, or null. */
export function readWeeklyAttempt(weekStart: string): number | null {
  try {
    const raw = window.localStorage.getItem(`${ATTEMPT_PREFIX}${weekStart}`);
    const value = raw ? Number(raw) : NaN;
    return Number.isFinite(value) ? value : null;
  } catch {
    return null;
  }
}

export function writeWeeklyAttempt(weekStart: string, atMs: number): void {
  try {
    for (let index = window.localStorage.length - 1; index >= 0; index -= 1) {
      const key = window.localStorage.key(index);
      if (key?.startsWith(ATTEMPT_PREFIX)) window.localStorage.removeItem(key);
    }
    window.localStorage.setItem(`${ATTEMPT_PREFIX}${weekStart}`, String(atMs));
  } catch {
    // Without storage a failed run may retry on the next page load; that is acceptable.
  }
}

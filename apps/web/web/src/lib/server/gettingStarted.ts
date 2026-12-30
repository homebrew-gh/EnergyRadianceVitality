/** Pure state logic for the web Getting Started card stored in `/households/{slug}/preferences`. */
import type { Prefs } from "./store";

export const GETTING_STARTED_PREF_KEY = "getting_started";

export type GettingStartedState = {
  started: boolean;
  dismissed: boolean;
  connectedPhone: boolean;
  madeBackup: boolean;
  reopened?: boolean;
};

export const PHONE_STEPS_COPY =
  "1. Install the ERV app. 2. In StartOS, open ERV and choose Interfaces. 3. Find the https:// address marked Private under your StartTunnel gateway. If you don’t use StartTunnel, find the .local one. 4. Click QR next to it and scan the code in the app.";

export const BACKUP_STEPS_COPY = "In StartOS, open System, then Backups, and choose Create.";

export const PHONE_GUIDE_URL = "https://scrappletown.com/start9/";

export function parseGettingStarted(raw: unknown): GettingStartedState | null {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return null;
  const o = raw as Record<string, unknown>;
  if (typeof o.started !== "boolean") return null;
  return {
    started: o.started,
    dismissed: o.dismissed === true,
    connectedPhone: o.connectedPhone === true,
    madeBackup: o.madeBackup === true,
    reopened: o.reopened === true,
  };
}

/**
 * Determine the initial state the very first time a person loads the app.
 * If they already have any record (workouts, logs, equipment, etc.), suppress the card immediately.
 * Otherwise mark `started: true` and show it so adding their first workout ticks item 1 instead of
 * making the card vanish.
 */
export function resolveInitialGettingStarted(prefs: Prefs, hasAnyRecords: boolean): {
  state: GettingStartedState;
  needsSave: boolean;
} {
  const existing = parseGettingStarted(prefs.values[GETTING_STARTED_PREF_KEY]);
  if (existing) return { state: existing, needsSave: false };
  return {
    state: {
      started: true,
      dismissed: hasAnyRecords,
      connectedPhone: false,
      madeBackup: false,
      reopened: false,
    },
    needsSave: true,
  };
}

export function isGettingStartedComplete(state: GettingStartedState, hasWorkout: boolean): boolean {
  return hasWorkout && state.connectedPhone && state.madeBackup;
}

export function shouldShowGettingStarted(state: GettingStartedState, hasWorkout: boolean): boolean {
  return state.started && !state.dismissed && (state.reopened === true || !isGettingStartedComplete(state, hasWorkout));
}

export function withGettingStartedUpdate(
  state: GettingStartedState,
  patch: Partial<Pick<GettingStartedState, "dismissed" | "connectedPhone" | "madeBackup">>,
  hasWorkout: boolean,
): GettingStartedState {
  const next: GettingStartedState = {
    started: true,
    dismissed: patch.dismissed ?? state.dismissed,
    connectedPhone: patch.connectedPhone ?? state.connectedPhone,
    madeBackup: patch.madeBackup ?? state.madeBackup,
    reopened:
      patch.dismissed === true
        ? false
        : patch.connectedPhone !== undefined || patch.madeBackup !== undefined
          ? false
          : state.reopened === true,
  };
  if (patch.dismissed !== false && !next.reopened && isGettingStartedComplete(next, hasWorkout)) {
    next.dismissed = true;
  }
  return next;
}

export async function saveGettingStarted(
  store: { prefs: Prefs; setPrefs: (changes: Record<string, unknown>, seen: Prefs) => Promise<Prefs> },
  next: GettingStartedState,
): Promise<Prefs> {
  return store.setPrefs({ [GETTING_STARTED_PREF_KEY]: next }, store.prefs);
}

export async function reopenGettingStarted(store: {
  prefs: Prefs;
  setPrefs: (changes: Record<string, unknown>, seen: Prefs) => Promise<Prefs>;
}): Promise<Prefs> {
  const current = parseGettingStarted(store.prefs.values[GETTING_STARTED_PREF_KEY]);
  const next: GettingStartedState = {
    started: true,
    dismissed: false,
    connectedPhone: current?.connectedPhone ?? false,
    madeBackup: current?.madeBackup ?? false,
    reopened: true,
  };
  return saveGettingStarted(store, next);
}

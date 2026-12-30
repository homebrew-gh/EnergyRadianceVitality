import { describe, expect, it } from "vitest";
import {
  GETTING_STARTED_PREF_KEY,
  reopenGettingStarted,
  resolveInitialGettingStarted,
  saveGettingStarted,
  shouldShowGettingStarted,
  withGettingStartedUpdate,
} from "./gettingStarted";
import { Store } from "./store";

describe("gettingStarted", () => {
  it("starts visible on a brand-new empty household", () => {
    const res = resolveInitialGettingStarted({ values: {}, version: 0 }, false);
    expect(res.needsSave).toBe(true);
    expect(res.state).toEqual({
      started: true,
      dismissed: false,
      connectedPhone: false,
      madeBackup: false,
      reopened: false,
    });
    expect(shouldShowGettingStarted(res.state, false)).toBe(true);
  });

  it("suppresses the card when any record already exists", () => {
    const res = resolveInitialGettingStarted({ values: {}, version: 0 }, true);
    expect(res.needsSave).toBe(true);
    expect(res.state.dismissed).toBe(true);
    expect(shouldShowGettingStarted(res.state, false)).toBe(false);
  });

  it("stays visible when the first workout is added after starting", () => {
    const started = { started: true, dismissed: false, connectedPhone: false, madeBackup: false };
    const existing = resolveInitialGettingStarted({ values: { [GETTING_STARTED_PREF_KEY]: started }, version: 1 }, true);
    expect(existing.needsSave).toBe(false);
    expect(shouldShowGettingStarted(existing.state, true)).toBe(true);
  });

  it("hides automatically once all three items are complete", () => {
    const s0 = { started: true, dismissed: false, connectedPhone: false, madeBackup: false };
    const s1 = withGettingStartedUpdate(s0, { connectedPhone: true }, true);
    expect(s1.dismissed).toBe(false);
    expect(shouldShowGettingStarted(s1, true)).toBe(true);

    const s2 = withGettingStartedUpdate(s1, { madeBackup: true }, true);
    expect(s2.dismissed).toBe(true);
    expect(shouldShowGettingStarted(s2, true)).toBe(false);
  });

  it("preserves unrelated preference keys when saving and reopening", async () => {
    let savedBody: Record<string, unknown> | null = null;
    const store = new Store("home", "u1", async (path, opts) => {
      if (path.endsWith("/preferences") && opts?.method === "PUT") {
        savedBody = opts.json as Record<string, unknown>;
        return { version: 2 } as never;
      }
      throw new Error(`unexpected ${path}`);
    });
    store.prefs = { values: { gym_membership: true, other_key: "keep" }, version: 1 };

    await saveGettingStarted(store, {
      started: true,
      dismissed: true,
      connectedPhone: true,
      madeBackup: false,
    });
    expect(savedBody).toEqual({
      expected_version: 1,
      preferences: {
        gym_membership: true,
        other_key: "keep",
        getting_started: {
          started: true,
          dismissed: true,
          connectedPhone: true,
          madeBackup: false,
        },
      },
    });

    await reopenGettingStarted(store);
    expect(savedBody).toEqual({
      expected_version: 2,
      preferences: {
        gym_membership: true,
        other_key: "keep",
        getting_started: {
          started: true,
          dismissed: false,
          connectedPhone: true,
          madeBackup: false,
          reopened: true,
        },
      },
    });
  });

  it("stays visible when reopened after completion until closed", async () => {
    const store = new Store("home", "u1", async (path, opts) => {
      if (path.endsWith("/preferences") && opts?.method === "PUT") {
        return { version: 2 } as never;
      }
      throw new Error(`unexpected ${path}`);
    });
    store.prefs = {
      values: {
        [GETTING_STARTED_PREF_KEY]: {
          started: true,
          dismissed: true,
          connectedPhone: true,
          madeBackup: true,
        },
      },
      version: 1,
    };

    const nextPrefs = await reopenGettingStarted(store);
    const reopened = resolveInitialGettingStarted(nextPrefs, true).state;
    expect(reopened).toEqual({
      started: true,
      dismissed: false,
      connectedPhone: true,
      madeBackup: true,
      reopened: true,
    });
    expect(shouldShowGettingStarted(reopened, true)).toBe(true);

    const closed = withGettingStartedUpdate(reopened, { dismissed: true }, true);
    expect(closed.dismissed).toBe(true);
    expect(closed.reopened).toBe(false);
    expect(shouldShowGettingStarted(closed, true)).toBe(false);
  });
});

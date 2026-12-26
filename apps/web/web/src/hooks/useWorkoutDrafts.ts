import { useCallback, useEffect, useState, useSyncExternalStore } from "react";
import { useAuth } from "../lib/auth";
import { SERVER } from "../lib/backend";
import { theApp } from "../lib/server/app";
import { loadWorkoutDrafts, writeWorkoutDrafts, type WorkoutDrafts } from "../lib/workoutDraftStorage";

const NO_DRAFTS: WorkoutDrafts = {};

/**
 * Unpublished workouts kept in this browser, per account. Each page that uses this reads them
 * when it opens and writes back on every change, so the Workouts list and the editor agree.
 */
function useBrowserDrafts() {
  const { status } = useAuth();
  const accountKey = status?.npub ?? "default";
  const [store, setStore] = useState<{ account: string; drafts: WorkoutDrafts }>(() => ({
    account: accountKey,
    drafts: loadWorkoutDrafts(accountKey),
  }));

  useEffect(() => {
    setStore((prev) => (prev.account === accountKey ? prev : { account: accountKey, drafts: loadWorkoutDrafts(accountKey) }));
  }, [accountKey]);

  useEffect(() => {
    writeWorkoutDrafts(store.account, store.drafts);
  }, [store]);

  const updateDrafts = useCallback(
    (change: (prev: WorkoutDrafts) => WorkoutDrafts) =>
      setStore((prev) => {
        const drafts = change(prev.drafts);
        if (drafts === prev.drafts) return prev;
        // Written now as well as after render, so a change made just before leaving the page sticks.
        writeWorkoutDrafts(prev.account, drafts);
        return { ...prev, drafts };
      }),
    [],
  );

  const removeDraft = useCallback(
    (id: string) =>
      updateDrafts((prev) => {
        if (!(id in prev)) return prev;
        const next = { ...prev };
        delete next[id];
        return next;
      }),
    [updateDrafts],
  );

  return {
    drafts: store.account === accountKey ? store.drafts : NO_DRAFTS,
    updateDrafts,
    removeDraft,
    loads: 0,
    unsent: false,
  };
}

/** On ERV's own server they are the person's drafts there, so they follow them to any browser. */
function useServerDrafts(): ReturnType<typeof useBrowserDrafts> {
  const { drafts } = theApp();
  const current = useSyncExternalStore(drafts.subscribe, () => drafts.current);
  const unsent = useSyncExternalStore(drafts.subscribe, () => drafts.unsent);
  const loads = useSyncExternalStore(drafts.subscribe, () => drafts.loads);
  const removeDraft = useCallback(
    (id: string) =>
      drafts.update((prev) => {
        const { [id]: _, ...rest } = prev;
        return rest;
      }),
    [drafts],
  );
  return { drafts: current, updateDrafts: drafts.update, removeDraft, loads, unsent };
}

export const useWorkoutDrafts = SERVER ? useServerDrafts : useBrowserDrafts;

/** On the workout pages: look for what changed in another browser or on the phone when this tab is opened again. */
export function useFreshWorkouts(reload: (force?: boolean) => Promise<void>) {
  useEffect(() => {
    if (!SERVER) return;
    const look = () => {
      if (document.visibilityState !== "visible") return;
      // Not reached just now: what is here stays, and the next look tries again.
      void reload(true).then(() => theApp().drafts.load()).catch(() => undefined);
    };
    document.addEventListener("visibilitychange", look);
    return () => document.removeEventListener("visibilitychange", look);
  }, [reload]);
}

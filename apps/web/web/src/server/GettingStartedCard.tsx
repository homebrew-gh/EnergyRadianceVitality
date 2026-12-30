import { useEffect, useState } from "react";
import { Link } from "react-router-dom";
import { SectionHeader } from "../components/FieldLabel";
import { theApp } from "../lib/server/app";
import {
  BACKUP_STEPS_COPY,
  PHONE_GUIDE_URL,
  PHONE_STEPS_COPY,
  isGettingStartedComplete,
  resolveInitialGettingStarted,
  saveGettingStarted,
  shouldShowGettingStarted,
  withGettingStartedUpdate,
  type GettingStartedState,
} from "../lib/server/gettingStarted";
import { useHousehold } from "./SessionContext";

/** First-time setup checklist shown on the Workouts landing page for brand-new accounts. */
export function GettingStartedCard({ hasWorkout }: { hasWorkout: boolean }) {
  const { household } = useHousehold();
  const [state, setState] = useState<GettingStartedState | null>(null);
  const [openInfo, setOpenInfo] = useState<"phone" | "backup" | null>(null);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let active = true;
    const { store } = theApp();
    const initial = resolveInitialGettingStarted(store.prefs, store.hasAnyRecords());
    setState(initial.state);
    if (initial.needsSave) {
      saveGettingStarted(store, initial.state).catch((e: unknown) => {
        if (active) setError(e instanceof Error ? e.message : String(e));
      });
    }
    return () => {
      active = false;
    };
  }, []);

  useEffect(() => {
    if (!state || state.dismissed || state.reopened || !isGettingStartedComplete(state, hasWorkout)) return;
    const next = { ...state, dismissed: true, reopened: false };
    setState(next);
    saveGettingStarted(theApp().store, next).catch((e: unknown) => {
      setError(e instanceof Error ? e.message : String(e));
    });
  }, [hasWorkout, state]);

  if (!state || !shouldShowGettingStarted(state, hasWorkout)) return null;

  const update = async (patch: Partial<Pick<GettingStartedState, "dismissed" | "connectedPhone" | "madeBackup">>) => {
    const next = withGettingStartedUpdate(state, patch, hasWorkout);
    setSaving(true);
    setError(null);
    setState(next);
    try {
      await saveGettingStarted(theApp().store, next);
    } catch (e) {
      setState(state);
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setSaving(false);
    }
  };

  return (
    <section className="card space-y-4 border-l-4 border-[var(--erv-primary)] p-5" aria-label="Getting started">
      <div className="flex items-start justify-between gap-3">
        <div>
          <SectionHeader>Getting started</SectionHeader>
          <p className="mt-1 text-sm text-muted">Finish these three steps to get ERV ready across your devices.</p>
        </div>
        <button
          type="button"
          className="btn-ghost shrink-0 px-3 py-1 text-xs"
          disabled={saving}
          onClick={() => void update({ dismissed: true })}
          aria-label="Close getting started card"
        >
          Close
        </button>
      </div>

      <ul className="divide-y divide-[var(--erv-outline-variant)] rounded-card border border-[var(--erv-outline-variant)] text-sm">
        <li className="flex flex-wrap items-center justify-between gap-3 px-4 py-3">
          <label className="flex items-center gap-3">
            <input type="checkbox" className="h-4 w-4" checked={hasWorkout} readOnly disabled />
            <span className={hasWorkout ? "text-muted line-through" : "font-medium text-heading"}>
              Add your first workout
            </span>
          </label>
          <Link to="/app/workouts/new" className="btn-primary px-3 py-1.5 text-xs">
            Add a workout
          </Link>
        </li>

        <li className="space-y-2 px-4 py-3">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <label className="flex cursor-pointer items-center gap-3">
              <input
                type="checkbox"
                className="h-4 w-4"
                checked={state.connectedPhone}
                disabled={saving}
                onChange={(e) => void update({ connectedPhone: e.target.checked })}
              />
              <span className={state.connectedPhone ? "text-muted line-through" : "font-medium text-heading"}>
                Connect your phone
              </span>
            </label>
            <button
              type="button"
              className="btn-ghost px-3 py-1.5 text-xs"
              onClick={() => setOpenInfo((v) => (v === "phone" ? null : "phone"))}
            >
              {openInfo === "phone" ? "Hide steps" : "Show steps"}
            </button>
          </div>
          {openInfo === "phone" ? (
            <div className="space-y-2 pl-7 text-xs text-muted">
              <p>{PHONE_STEPS_COPY}</p>
              <a
                href={PHONE_GUIDE_URL}
                target="_blank"
                rel="noreferrer"
                className="inline-block text-primary underline"
              >
                Phone and certificate guide
              </a>
            </div>
          ) : null}
        </li>

        <li className="space-y-2 px-4 py-3">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <label className="flex cursor-pointer items-center gap-3">
              <input
                type="checkbox"
                className="h-4 w-4"
                checked={state.madeBackup}
                disabled={saving}
                onChange={(e) => void update({ madeBackup: e.target.checked })}
              />
              <span className={state.madeBackup ? "text-muted line-through" : "font-medium text-heading"}>
                Make a backup
              </span>
            </label>
            <button
              type="button"
              className="btn-ghost px-3 py-1.5 text-xs"
              onClick={() => setOpenInfo((v) => (v === "backup" ? null : "backup"))}
            >
              {openInfo === "backup" ? "Hide steps" : "Show steps"}
            </button>
          </div>
          {openInfo === "backup" ? (
            <p className="pl-7 text-xs text-muted">{BACKUP_STEPS_COPY}</p>
          ) : null}
        </li>
      </ul>

      {error ? (
        <p className="text-sm text-error" role="alert">
          {error}
        </p>
      ) : null}

      {household.role === "owner" ? (
        <p className="text-xs text-muted">
          You can also invite someone in{" "}
          <Link to="/app/settings" className="text-primary underline">
            Settings
          </Link>
          .
        </p>
      ) : null}
    </section>
  );
}

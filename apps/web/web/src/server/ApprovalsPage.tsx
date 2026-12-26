/** /app/approvals: what agents drafted. A person approves each one, or it never becomes a record. */
import { useCallback, useEffect, useState } from "react";
import { ReviewBody } from "../components/CoachReviewCard";
import { PageHeader } from "../components/PageHeader";
import { WorkoutPreviewCard } from "../components/WorkoutPreviewCard";
import { reviewOf } from "../lib/server/agents";
import { theApp } from "../lib/server/app";
import { agentDrafts, agentNames, approve, proposal, proposedWorkout, refuse } from "../lib/server/approvals";
import type { DraftRow } from "../lib/server/drafts";
import { useTraining } from "../lib/trainingData";
import { useTrainingHistory } from "../lib/trainingHistoryData";
import { useWeightLoadUnit } from "../lib/weightLoadUnit";
import type { WorkoutSegment } from "../lib/workoutTraining";

const said = (e: unknown) => (e instanceof Error ? e.message : String(e));
const plain = (name: string) => name.replace(/_/g, " ");
const shown = (v: unknown) => (v === null || v === undefined || v === "" ? "nothing" : typeof v === "string" ? v : JSON.stringify(v, null, 1));

export function ApprovalsPage() {
  const { reload } = useTraining();
  const { reload: reloadHistory } = useTrainingHistory();
  const [drafts, setDrafts] = useState<DraftRow[] | null>(null);
  const [names, setNames] = useState(new Map<string, string>());
  const [error, setError] = useState<string | null>(null);
  const load = useCallback(async () => {
    setError(null);
    try {
      await theApp().store.refresh();
      const [waiting, known] = await Promise.all([agentDrafts(), agentNames()]);
      setNames(known);
      setDrafts(waiting);
    } catch (e) {
      setError(said(e));
    }
  }, []);
  useEffect(() => {
    void load();
  }, [load]);

  return (
    <div className="space-y-6">
      <PageHeader
        title="Approvals"
        description="What your AI agents proposed. Nothing here is part of your records until you approve it."
        actions={
          <button type="button" className="btn-ghost text-sm" onClick={() => void load()}>
            Refresh
          </button>
        }
      />
      {error ? (
        <p className="text-sm text-error" role="alert">
          {error}
        </p>
      ) : null}
      {drafts === null ? (
        error ? null : <p className="text-sm text-muted">Loading…</p>
      ) : drafts.length === 0 ? (
        <section className="card p-5 text-sm text-muted">Nothing is waiting for you.</section>
      ) : (
        <ul className="space-y-4">
          {drafts.map((d) => (
            <Waiting
              key={d.id}
              draft={d}
              names={names}
              settled={async (changed) => {
                if (changed) {
                  await reload(true);
                  await reloadHistory();
                }
                await load();
              }}
            />
          ))}
        </ul>
      )}
    </div>
  );
}

function Waiting({ draft, names, settled }: { draft: DraftRow; names: Map<string, string>; settled: (changed: boolean) => Promise<void> }) {
  const { exercises, catalogs, cardioRoutines } = useTraining();
  const [weightLoadUnit] = useWeightLoadUnit();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const find = (type: string, id: string) => theApp().store.all(type).find((r) => r.id === id);
  const p = proposal(draft, find, names);
  const workout = proposedWorkout(draft, find);
  const review = draft.record_type === "coach_review" && draft.content.review !== undefined ? reviewOf(draft.content) : undefined;
  const act = async (work: () => Promise<unknown>, changed: boolean) => {
    setBusy(true);
    setError(null);
    try {
      await work();
      await settled(changed);
    } catch (e) {
      setError(said(e));
    } finally {
      setBusy(false);
    }
  };
  const what = { new: `A new ${plain(p.type)}`, edit: `Changes to a ${plain(p.type)}`, link: "A link between two records", gone: `Changes to a ${plain(p.type)} that isn't here any more` }[p.kind];
  return (
    <li className="card space-y-3 p-5">
      <div>
        <h2 className="break-words font-semibold text-heading">{p.kind === "link" ? "Link" : p.title}</h2>
        <p className="text-sm text-muted">
          {what}, proposed by {p.by} on {new Date(draft.updated_utc).toLocaleString(undefined, { dateStyle: "medium", timeStyle: "short" })}
        </p>
        {p.note ? <p className="mt-2 break-words text-sm">“{p.note}”</p> : null}
      </div>
      {p.outdated ? (
        <p className="text-sm text-error">This record was changed after the agent read it, so approving is off. Refuse it, and ask the agent again.</p>
      ) : null}
      {workout ? (
        <WorkoutPreviewCard
          name={String(workout.name ?? "")}
          segments={(Array.isArray(workout.segments) ? workout.segments : []) as WorkoutSegment[]}
          exercises={exercises}
          stretchCatalog={catalogs.stretch}
          cardioCatalog={catalogs.cardio}
          cardioRoutines={cardioRoutines}
          weightLoadUnit={weightLoadUnit}
        />
      ) : null}
      {review ? <ReviewBody review={review} /> : null}
      {review === null ? <p className="text-sm text-error">ERV can&apos;t show this review, because it isn&apos;t in the shape it knows. Refuse it, and ask the agent to read coach_guide and write it again.</p> : null}
      <details open={!workout && !review}>
        <summary className="cursor-pointer text-sm text-muted">{p.changes.length === 1 ? "1 field" : `${p.changes.length} fields`}</summary>
        <dl className="mt-2 space-y-2 text-sm">
          {p.changes.map((c) => (
            <div key={c.field}>
              <dt className="font-medium text-heading">{plain(c.field)}</dt>
              {p.kind === "edit" ? <dd className="max-h-40 overflow-auto whitespace-pre-wrap break-words text-muted line-through">{shown(c.was)}</dd> : null}
              <dd className="max-h-40 overflow-auto whitespace-pre-wrap break-words">{shown(c.now)}</dd>
            </div>
          ))}
        </dl>
      </details>
      {error ? (
        <p className="text-sm text-error" role="alert">
          {error}
        </p>
      ) : null}
      <div className="flex flex-wrap gap-2">
        <button type="button" className="btn-primary text-sm" disabled={busy || p.outdated || p.kind === "gone"} onClick={() => void act(() => approve(draft.id), true)}>
          {busy ? "Working…" : "Approve"}
        </button>
        <button type="button" className="btn-ghost text-sm" disabled={busy} onClick={() => void act(() => refuse(draft.id), false)}>
          Refuse
        </button>
      </div>
    </li>
  );
}

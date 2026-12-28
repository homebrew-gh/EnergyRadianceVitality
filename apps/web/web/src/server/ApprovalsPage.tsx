/** /app/approvals: what agents drafted. A person approves each one, or it never becomes a record. */
import { useCallback, useEffect, useState } from "react";
import { useNavigate } from "react-router-dom";
import { ReviewBody } from "../components/CoachReviewCard";
import { SectionHeader } from "../components/FieldLabel";
import { PageHeader } from "../components/PageHeader";
import { WorkoutDiffView } from "../components/WorkoutDiffView";
import { WorkoutPreviewCard } from "../components/WorkoutPreviewCard";
import { useEquipment } from "../lib/equipmentData";
import { reviewOf } from "../lib/server/agents";
import { theApp } from "../lib/server/app";
import {
  agentDrafts,
  agentNames,
  approve,
  moveProposalToBuilder,
  proposal,
  proposedWorkout,
  refuse,
  setPendingApprovalsFromDrafts,
} from "../lib/server/approvals";
import type { DraftRow } from "../lib/server/drafts";
import { useTraining } from "../lib/trainingData";
import { useTrainingHistory } from "../lib/trainingHistoryData";
import { formatWeightLoadNumber, useWeightLoadUnit, weightLoadUnitSuffix } from "../lib/weightLoadUnit";
import { buildWorkoutProposalDiff, validateWorkoutProposal } from "../lib/workoutProposalCheck";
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
      setPendingApprovalsFromDrafts(waiting);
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
  const navigate = useNavigate();
  const { exercises, catalogs, cardioRoutines } = useTraining();
  const { equipment, gymMembership, enabledWeightExercisePackIds } = useEquipment();
  const [weightLoadUnit] = useWeightLoadUnit();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const find = (type: string, id: string) => theApp().store.all(type).find((r) => r.id === id);
  const p = proposal(draft, find, names);
  const targetRow = draft.target_id ? find(draft.record_type, draft.target_id) : undefined;
  const workout = proposedWorkout(draft, find);
  const validation = workout
    ? validateWorkoutProposal(workout, {
        exercises,
        stretchCatalog: catalogs.stretch,
        cardioCatalog: catalogs.cardio,
        equipment,
        gymMembership,
        enabledWeightExercisePackIds,
      })
    : null;
  const formatWeight = (kg: number) => `${formatWeightLoadNumber(kg, weightLoadUnit)} ${weightLoadUnitSuffix(weightLoadUnit)}`;
  const workoutDiff =
    workout && p.kind === "edit" && targetRow
      ? buildWorkoutProposalDiff(
          draft,
          targetRow,
          { exercises, stretchCatalog: catalogs.stretch, cardioCatalog: catalogs.cardio },
          formatWeight,
        )
      : null;
  const hasValidationErrors = (validation?.errors.length ?? 0) > 0;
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
  const editInBuilder = async () => {
    setBusy(true);
    setError(null);
    try {
      const { workoutId } = await moveProposalToBuilder(draft, find);
      navigate(`/app/workouts/${workoutId}/edit`);
    } catch (e) {
      setError(said(e));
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
      {validation && validation.errors.length > 0 ? (
        <div className="space-y-1 rounded-card border border-[var(--erv-error)] p-3 text-sm text-error" role="alert">
          <SectionHeader className="text-xs font-semibold text-error">Validation issues</SectionHeader>
          <p className="text-xs">Approving is turned off until these are fixed. Open it in the builder to fix them, or refuse it.</p>
          <ul className="list-disc pl-5 text-xs">
            {validation.errors.map((issue, i) => (
              <li key={`${issue.path}-${i}`}>
                {issue.path ? <span className="font-mono">{issue.path}: </span> : null}
                {issue.message}
              </li>
            ))}
          </ul>
        </div>
      ) : null}
      {validation && validation.warnings.length > 0 ? (
        <div className="space-y-1 rounded-card border border-amber-500/60 bg-amber-500/10 p-3 text-xs text-heading">
          <SectionHeader className="text-xs font-semibold text-heading">Compatibility checks</SectionHeader>
          <ul className="list-disc pl-5 space-y-0.5 text-muted">
            {validation.warnings.map((issue, i) => (
              <li key={`${issue.path}-${i}`}>
                {issue.path ? <span className="font-mono">{issue.path}: </span> : null}
                {issue.message}
              </li>
            ))}
          </ul>
        </div>
      ) : null}
      {workout && workoutDiff ? (
        <>
          <WorkoutDiffView
            preview={workoutDiff}
            currentLabel="Current workout"
            incomingLabel="Proposed workout"
            subtitle={`Updates "${workoutDiff.existingName ?? workoutDiff.name}" when you approve.`}
          />
          <details>
            <summary className="cursor-pointer text-sm text-muted">Full workout preview</summary>
            <div className="mt-2">
              <WorkoutPreviewCard
                name={String(workout.name ?? "")}
                segments={(Array.isArray(workout.segments) ? workout.segments : []) as WorkoutSegment[]}
                exercises={exercises}
                stretchCatalog={catalogs.stretch}
                cardioCatalog={catalogs.cardio}
                cardioRoutines={cardioRoutines}
                weightLoadUnit={weightLoadUnit}
              />
            </div>
          </details>
        </>
      ) : workout ? (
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
        <button
          type="button"
          className="btn-primary text-sm"
          disabled={busy || p.outdated || p.kind === "gone" || hasValidationErrors}
          onClick={() => void act(() => approve(draft.id), true)}
        >
          {busy ? "Working…" : "Approve"}
        </button>
        {workout ? (
          <button
            type="button"
            className="btn-ghost text-sm"
            disabled={busy || p.outdated || p.kind === "gone"}
            onClick={() => void editInBuilder()}
          >
            Edit in Builder
          </button>
        ) : null}
        <button type="button" className="btn-ghost text-sm" disabled={busy} onClick={() => void act(() => refuse(draft.id), false)}>
          Refuse
        </button>
      </div>
    </li>
  );
}

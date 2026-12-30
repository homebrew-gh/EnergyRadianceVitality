/** /app/approvals: what agents drafted. A person approves each one, or it never becomes a record. */
import { useCallback, useEffect, useMemo, useState } from "react";
import { useNavigate } from "react-router-dom";
import { ReviewBody } from "../components/CoachReviewCard";
import { FieldLabel, SectionHeader } from "../components/FieldLabel";
import { PageHeader } from "../components/PageHeader";
import { ProgramWeekDiffView } from "../components/ProgramWeekDiffView";
import { WorkoutChangePicker } from "../components/WorkoutDiffView";
import { WorkoutPreviewCard } from "../components/WorkoutPreviewCard";
import { useEquipment } from "../lib/equipmentData";
import {
  buildProgramWeekDiff,
  normalizeProposedProgram,
  validateProgramProposal,
} from "../lib/programProposalCheck";
import {
  emptyProgramMaster,
  parseProgramMasterPayload,
  type FitnessProgram,
} from "../lib/programTraining";
import { reviewOf } from "../lib/server/agents";
import { theApp } from "../lib/server/app";
import {
  agentDrafts,
  agentNames,
  approve,
  approveProgramWithPendingWorkouts,
  moveMergedWorkoutToBuilder,
  pendingWorkoutDraftRefs,
  proposal,
  proposedProgram,
  proposedWorkout,
  refuse,
  setPendingApprovalsFromDrafts,
  type PendingWorkoutDraftInfo,
} from "../lib/server/approvals";
import {
  createCoachRequest,
  listCoachRequests,
  updateCoachRequestStatus,
  type CoachRequestRow,
} from "../lib/server/coachRequests";
import type { DraftRow } from "../lib/server/drafts";
import { appId } from "../lib/server/entries";
import { useTraining } from "../lib/trainingData";
import { useTrainingHistory } from "../lib/trainingHistoryData";
import { useTrainingProfile } from "../lib/trainingProfileData";
import { formatWeightLoadNumber, useWeightLoadUnit, weightLoadUnitSuffix } from "../lib/weightLoadUnit";
import {
  buildWorkoutDiffModel,
  composeSelectedWorkout,
  initialWorkoutDiffSelection,
  isAllChangesSelected,
  type WorkoutDiffSelection,
} from "../lib/workoutDiffMerge";
import { validateWorkoutProposal } from "../lib/workoutProposalCheck";
import { upsertWorkout, type Workout, type WorkoutSegment } from "../lib/workoutTraining";

const said = (e: unknown) => (e instanceof Error ? e.message : String(e));
const plain = (name: string) => name.replace(/_/g, " ");
const shown = (v: unknown) => (v === null || v === undefined || v === "" ? "nothing" : typeof v === "string" ? v : JSON.stringify(v, null, 1));

export function ApprovalsPage() {
  const { reload, programMaster, workouts } = useTraining();
  const { reload: reloadHistory } = useTrainingHistory();
  const [drafts, setDrafts] = useState<DraftRow[] | null>(null);
  const [names, setNames] = useState(new Map<string, string>());
  const [requests, setRequests] = useState<CoachRequestRow[]>([]);
  const [error, setError] = useState<string | null>(null);
  const load = useCallback(async () => {
    setError(null);
    try {
      await theApp().store.refresh();
      const [waiting, known, openReqs] = await Promise.all([
        agentDrafts(),
        agentNames(),
        listCoachRequests("open").catch(() => [] as CoachRequestRow[]),
      ]);
      setNames(known);
      setDrafts(waiting);
      setRequests(openReqs);
      setPendingApprovalsFromDrafts(waiting);
    } catch (e) {
      setError(said(e));
    }
  }, []);
  useEffect(() => {
    void load();
  }, [load]);

  const pendingWorkoutRefs = useMemo(() => {
    if (!drafts) return [];
    const find = (type: string, id: string) => theApp().store.all(type).find((r) => r.id === id);
    return pendingWorkoutDraftRefs(drafts, find);
  }, [drafts]);

  const dismissRequest = async (id: string) => {
    try {
      await updateCoachRequestStatus(id, "dismissed");
      await load();
    } catch (e) {
      setError(said(e));
    }
  };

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

      {requests.length > 0 ? (
        <details className="card p-4">
          <summary className="cursor-pointer text-sm font-semibold text-heading">
            Open Requests For Your Agent ({requests.length})
          </summary>
          <ul className="mt-3 space-y-2">
            {requests.map((req) => (
              <li
                key={req.id}
                className="flex flex-wrap items-start justify-between gap-2 rounded-card border border-[var(--erv-outline-variant)] p-3 text-xs"
              >
                <div className="min-w-0">
                  <span className="font-medium text-heading">{plain(req.kind)}</span>
                  <p className="mt-0.5 text-sm text-heading">{req.prompt}</p>
                  {req.chips.length > 0 ? (
                    <p className="mt-0.5 text-muted">{req.chips.join(" · ")}</p>
                  ) : null}
                </div>
                <button
                  type="button"
                  className="btn-ghost px-2 py-1 text-xs"
                  onClick={() => void dismissRequest(req.id)}
                >
                  Dismiss
                </button>
              </li>
            ))}
          </ul>
        </details>
      ) : null}

      {drafts === null ? (
        error ? null : <p className="text-sm text-muted">Loading…</p>
      ) : drafts.length === 0 ? (
        <section className="card p-5 text-sm text-muted">
          Nothing waiting for approval. Proposals from your AI coach or agent appear here before changing your library.
        </section>
      ) : (
        <ul className="space-y-4">
          {drafts.map((d) => (
            <Waiting
              key={d.id}
              draft={d}
              names={names}
              savedWorkouts={workouts}
              programMasterPrograms={programMaster.programs}
              pendingWorkoutRefs={pendingWorkoutRefs}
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

function Waiting({
  draft,
  names,
  savedWorkouts,
  programMasterPrograms,
  pendingWorkoutRefs,
  settled,
}: {
  draft: DraftRow;
  names: Map<string, string>;
  savedWorkouts: Workout[];
  programMasterPrograms: FitnessProgram[];
  pendingWorkoutRefs: PendingWorkoutDraftInfo[];
  settled: (changed: boolean) => Promise<void>;
}) {
  const navigate = useNavigate();
  const { exercises, catalogs, cardioRoutines, saveWorkouts } = useTraining();
  const { equipment, gymMembership, enabledWeightExercisePackIds } = useEquipment();
  const { profile } = useTrainingProfile();
  const [weightLoadUnit] = useWeightLoadUnit();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [feedbackOpen, setFeedbackOpen] = useState(false);
  const [feedbackText, setFeedbackText] = useState("");
  const [feedbackSent, setFeedbackSent] = useState(false);
  const [makeActivePlan, setMakeActivePlan] = useState(!draft.target_id);

  const find = useCallback((type: string, id: string) => theApp().store.all(type).find((r) => r.id === id), []);
  const p = proposal(draft, find, names);
  const targetRow = draft.target_id ? find(draft.record_type, draft.target_id) : undefined;
  const workout = proposedWorkout(draft, find);
  const programEntry = proposedProgram(draft, find);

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

  const formatWeight = useCallback(
    (kg: number) => `${formatWeightLoadNumber(kg, weightLoadUnit)} ${weightLoadUnitSuffix(weightLoadUnit)}`,
    [weightLoadUnit],
  );

  // Interactive diff model for workout edits
  const diffModel = useMemo(() => {
    if (!workout || p.kind !== "edit" || !targetRow) return null;
    const targetAppId = appId(targetRow);
    const currentWorkout: Workout = {
      id: targetAppId,
      name: typeof targetRow.name === "string" ? targetRow.name : "",
      segments: Array.isArray(targetRow.segments) ? (targetRow.segments as WorkoutSegment[]) : [],
    };
    const incomingWorkout: Workout = {
      id: targetAppId,
      name: typeof workout.name === "string" ? workout.name : currentWorkout.name,
      segments: Array.isArray(workout.segments) ? (workout.segments as WorkoutSegment[]) : [],
    };
    return buildWorkoutDiffModel(
      currentWorkout,
      incomingWorkout,
      { exercises, stretchCatalog: catalogs.stretch, cardioCatalog: catalogs.cardio },
      formatWeight,
    );
  }, [workout, p.kind, targetRow, exercises, catalogs.stretch, catalogs.cardio, formatWeight]);

  const [selection, setSelection] = useState<WorkoutDiffSelection | null>(() =>
    diffModel ? initialWorkoutDiffSelection(diffModel, "accept_incoming") : null,
  );
  useEffect(() => {
    if (diffModel) {
      setSelection(initialWorkoutDiffSelection(diffModel, "accept_incoming"));
    } else {
      setSelection(null);
    }
  }, [diffModel]);

  const allSelected = diffModel && selection ? isAllChangesSelected(diffModel, selection) : true;

  // Program proposal validation & week diff
  const programCheck = useMemo(() => {
    if (!programEntry) return null;
    return validateProgramProposal(programEntry, {
      workouts: savedWorkouts,
      pendingWorkoutDrafts: pendingWorkoutRefs,
      profile,
    });
  }, [programEntry, savedWorkouts, pendingWorkoutRefs, profile]);

  const programDiffRows = useMemo(() => {
    if (!programEntry) return null;
    const incoming = normalizeProposedProgram(
      programEntry,
      targetRow ? appId(targetRow) : draft.id,
    );
    const current = targetRow
      ? programMasterPrograms.find((prog) => prog.id === appId(targetRow)) ??
        parseProgramMasterPayload(
          JSON.stringify({
            ...emptyProgramMaster(),
            programs: [{ ...targetRow, id: appId(targetRow), weeklySchedule: targetRow.weekly_schedule ?? [] }],
          }),
        ).programs[0] ??
        null
      : null;
    return buildProgramWeekDiff(current, incoming, savedWorkouts, pendingWorkoutRefs);
  }, [programEntry, targetRow, draft.id, programMasterPrograms, savedWorkouts, pendingWorkoutRefs]);

  const hasValidationErrors =
    (validation?.errors.length ?? 0) > 0 || (programCheck?.errors.length ?? 0) > 0;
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

  const onApprove = async () => {
    if (draft.record_type === "workout" && diffModel && selection && !allSelected) {
      await act(async () => {
        const merged = composeSelectedWorkout(diffModel, selection);
        const nowSec = Math.floor(Date.now() / 1000);
        const updated: Workout = { ...merged, lastModifiedEpochSeconds: nowSec };
        await saveWorkouts(upsertWorkout(savedWorkouts, updated));
        await refuse(draft.id);
      }, true);
      return;
    }
    if (draft.record_type === "program" && programCheck) {
      await act(async () => {
        await approveProgramWithPendingWorkouts(
          draft,
          programCheck.referencedPendingDraftIds,
          find,
          { makeActive: !draft.target_id && makeActivePlan },
        );
      }, true);
      return;
    }
    await act(() => approve(draft.id), true);
  };

  const editInBuilder = async () => {
    setBusy(true);
    setError(null);
    try {
      if (diffModel && selection && !allSelected) {
        const merged = composeSelectedWorkout(diffModel, selection);
        const { workoutId } = await moveMergedWorkoutToBuilder(
          { name: merged.name, segments: merged.segments },
          draft,
          find,
        );
        navigate(`/app/workouts/${workoutId}/edit`);
        return;
      }
      const proposed = proposedWorkout(draft, find);
      if (!proposed) throw new Error("Could not read this workout proposal.");
      const { workoutId } = await moveMergedWorkoutToBuilder(
        {
          name: typeof proposed.name === "string" ? proposed.name : "",
          segments: Array.isArray(proposed.segments) ? (proposed.segments as WorkoutSegment[]) : [],
        },
        draft,
        find,
      );
      navigate(`/app/workouts/${workoutId}/edit`);
    } catch (e) {
      setError(said(e));
      setBusy(false);
    }
  };

  const sendFeedback = async () => {
    if (!feedbackText.trim()) return;
    setBusy(true);
    setError(null);
    try {
      await createCoachRequest({
        kind: "draft_feedback",
        prompt: feedbackText.trim(),
        target_draft_id: draft.id,
        target_workout_id: draft.record_type === "workout" && targetRow ? appId(targetRow) : null,
        target_program_id: draft.record_type === "program" && targetRow ? appId(targetRow) : null,
      });
      setFeedbackText("");
      setFeedbackOpen(false);
      setFeedbackSent(true);
      await settled(false);
    } catch (e) {
      setError(said(e));
    } finally {
      setBusy(false);
    }
  };

  const referencedPendingCount = programCheck?.referencedPendingDraftIds.length ?? 0;
  const approveLabel = busy
    ? "Working…"
    : draft.record_type === "workout" && diffModel && !allSelected
      ? "Approve Selected"
      : draft.record_type === "program" && referencedPendingCount > 0
        ? `Approve Plan + ${referencedPendingCount} ${referencedPendingCount === 1 ? "Workout" : "Workouts"}`
        : "Approve";

  const what = {
    new: `A new ${plain(p.type)}`,
    edit: `Changes to a ${plain(p.type)}`,
    link: "A link between two records",
    gone: `Changes to a ${plain(p.type)} that isn't here any more`,
  }[p.kind];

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
          <ul className="list-disc space-y-0.5 pl-5 text-muted">
            {validation.warnings.map((issue, i) => (
              <li key={`${issue.path}-${i}`}>
                {issue.path ? <span className="font-mono">{issue.path}: </span> : null}
                {issue.message}
              </li>
            ))}
          </ul>
        </div>
      ) : null}
      {programCheck && programCheck.errors.length > 0 ? (
        <div className="space-y-1 rounded-card border border-[var(--erv-error)] p-3 text-sm text-error" role="alert">
          <SectionHeader className="text-xs font-semibold text-error">Program validation issues</SectionHeader>
          <ul className="list-disc pl-5 text-xs">
            {programCheck.errors.map((issue, i) => (
              <li key={`${issue.path}-${i}`}>
                {issue.path ? <span className="font-mono">{issue.path}: </span> : null}
                {issue.message}
              </li>
            ))}
          </ul>
        </div>
      ) : null}
      {programCheck && programCheck.warnings.length > 0 ? (
        <div className="space-y-1 rounded-card border border-amber-500/60 bg-amber-500/10 p-3 text-xs text-heading">
          <SectionHeader className="text-xs font-semibold text-heading">Schedule checks</SectionHeader>
          <ul className="list-disc space-y-0.5 pl-5 text-muted">
            {programCheck.warnings.map((issue, i) => (
              <li key={`${issue.path}-${i}`}>
                {issue.path ? <span className="font-mono">{issue.path}: </span> : null}
                {issue.message}
              </li>
            ))}
          </ul>
        </div>
      ) : null}

      {workout && diffModel && selection ? (
        <>
          <WorkoutChangePicker
            model={diffModel}
            selection={selection}
            onChange={setSelection}
            currentLabel="Current workout"
            incomingLabel="Proposed workout"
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

      {programEntry && programDiffRows ? (
        <div className="space-y-3">
          <ProgramWeekDiffView
            rows={programDiffRows}
            comparing={p.kind === "edit"}
            title={String(programEntry.name ?? "Weekly Plan")}
            subtitle={
              referencedPendingCount > 0
                ? `References ${referencedPendingCount} pending workout ${referencedPendingCount === 1 ? "draft" : "drafts"} waiting in Approvals.`
                : `${programCheck?.plannedDays ?? 0} training days · ${programCheck?.restDays ?? 7} rest days.`
            }
          />
          {!draft.target_id ? (
            <label className="inline-flex items-center gap-2 text-xs text-heading">
              <input
                type="checkbox"
                checked={makeActivePlan}
                onChange={(e) => setMakeActivePlan(e.target.checked)}
              />
              <FieldLabel>Set as active weekly plan</FieldLabel>
            </label>
          ) : null}
        </div>
      ) : null}

      {review ? <ReviewBody review={review} /> : null}
      {review === null ? <p className="text-sm text-error">ERV can&apos;t show this review, because it isn&apos;t in the shape it knows. Refuse it, and ask the agent to read coach_guide and write it again.</p> : null}
      <details open={!workout && !review && !programEntry}>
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

      {feedbackSent ? (
        <p className="text-xs text-success" role="status">
          Feedback queued for your agent. The draft stays open until your agent revises it.
        </p>
      ) : null}
      {feedbackOpen ? (
        <div className="space-y-2 rounded-card border border-[var(--erv-outline-variant)] p-3">
          <label className="block space-y-1 text-xs">
            <FieldLabel>Feedback for agent</FieldLabel>
            <textarea
              className="input min-h-[72px] w-full text-sm"
              value={feedbackText}
              placeholder="Explain what to change before approving…"
              onChange={(e) => setFeedbackText(e.target.value)}
            />
          </label>
          <div className="flex gap-2">
            <button
              type="button"
              className="btn-primary px-3 py-1 text-xs"
              disabled={busy || !feedbackText.trim()}
              onClick={() => void sendFeedback()}
            >
              Send Feedback
            </button>
            <button
              type="button"
              className="btn-ghost px-3 py-1 text-xs"
              disabled={busy}
              onClick={() => setFeedbackOpen(false)}
            >
              Cancel
            </button>
          </div>
        </div>
      ) : null}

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
          onClick={() => void onApprove()}
        >
          {approveLabel}
        </button>
        {workout ? (
          <button
            type="button"
            className="btn-ghost text-sm"
            disabled={busy || p.outdated || p.kind === "gone"}
            onClick={() => void editInBuilder()}
          >
            {diffModel && !allSelected ? "Edit Selected in Builder" : "Edit in Builder"}
          </button>
        ) : null}
        <button
          type="button"
          className="btn-ghost text-sm"
          disabled={busy}
          onClick={() => {
            setFeedbackSent(false);
            setFeedbackOpen((v) => !v);
          }}
        >
          Request Changes
        </button>
        <button type="button" className="btn-ghost text-sm" disabled={busy} onClick={() => void act(() => refuse(draft.id), false)}>
          Refuse
        </button>
      </div>
    </li>
  );
}

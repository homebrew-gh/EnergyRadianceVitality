import { useCallback, useEffect, useId, useMemo, useState } from "react";
import { Link } from "react-router-dom";
import clsx from "clsx";
import {
  buildPlanAuthoringContext,
  buildWorkoutAuthoringContext,
  runMaplePlanSuggestion,
  runMapleWorkoutSuggestion,
  type AiDraftMeta,
  type MaplePlanResult,
  type MapleWorkoutResult,
} from "../lib/aiAuthoring";
import { cancelAi } from "../lib/aiClient";
import type { AiSettings, CoachChoice } from "../lib/api";
import { SERVER } from "../lib/backend";
import { parseLatestCoachReview, type LatestCoachReview } from "../lib/coachBuilderSignals";
import type { BodyWeightUnit } from "../lib/fitnessEquipment";
import { buildProgramWeekDiff } from "../lib/programProposalCheck";
import type { FitnessProgram } from "../lib/programTraining";
import {
  buildAgentHandoffPrompt,
  createCoachRequest,
  listCoachRequests,
  updateCoachRequestStatus,
  type CoachRequestKind,
  type CoachRequestRow,
} from "../lib/server/coachRequests";
import { useHousehold } from "../server/SessionContext";
import type { TrainingContextBundleInput } from "../lib/trainingContextBundle";
import { formatWeightLoadNumber, weightLoadUnitSuffix } from "../lib/weightLoadUnit";
import {
  buildWorkoutDiffModel,
  composeSelectedWorkout,
  initialWorkoutDiffSelection,
  type WorkoutDiffSelection,
} from "../lib/workoutDiffMerge";
import type { Workout } from "../lib/workoutTraining";
import { ContextPreviewModal } from "./ContextPreviewModal";
import { FieldLabel, SectionHeader } from "./FieldLabel";
import { ProgramWeekDiffView } from "./ProgramWeekDiffView";
import { WorkoutChangePicker } from "./WorkoutDiffView";
import { WorkoutPreviewCard } from "./WorkoutPreviewCard";

export type AskCoachMode = "workout_edit" | "workout_create" | "plan_suggest";

const QUICK_CHIPS: Record<AskCoachMode, string[]> = {
  workout_edit: [
    "Make it shorter",
    "Deload week",
    "Swap to home gear",
    "Add warm-up sets",
    "Progress loads",
    "More cardio",
  ],
  workout_create: [
    "45-min upper strength",
    "45-min lower strength",
    "Full body dumbbells",
    "Zone 2 + mobility",
    "Conditioning circuit",
  ],
  plan_suggest: [
    "3-day full body",
    "4-day upper/lower",
    "Add more recovery days",
    "Balance cardio + strength",
    "Build new workouts too",
  ],
};

type AskCoachModalProps = {
  mode: AskCoachMode;
  coach: CoachChoice;
  mapleEnabled: boolean;
  settings: AiSettings | null;
  models: string[];
  bundleInput: TrainingContextBundleInput;
  weightLoadUnit: BodyWeightUnit;
  subjectWorkout?: Workout | null;
  activeProgram?: FitnessProgram | null;
  latestCoachReview?: LatestCoachReview | null;
  onClose: () => void;
  onApplyWorkout?: (workout: Workout, meta: AiDraftMeta) => void;
  onApplyProgram?: (program: FitnessProgram, meta: { model: string; rationale: string[] }) => void;
};

function providerLabel(provider?: string): string {
  if (provider === "MAPLE") return "Maple TEE (off-box, metered)";
  if (provider === "OPENAI_COMPAT") return "LAN / self-hosted";
  return "AI coach";
}

function useSafeHouseholdSlug(): string {
  try {
    return useHousehold().household.slug;
  } catch {
    return "home";
  }
}

export function AskCoachModal({
  mode,
  coach,
  mapleEnabled,
  settings,
  models,
  bundleInput,
  weightLoadUnit,
  subjectWorkout = null,
  activeProgram = null,
  latestCoachReview,
  onClose,
  onApplyWorkout,
  onApplyProgram,
}: AskCoachModalProps) {
  const titleId = useId();
  const promptId = useId();
  const householdSlug = useSafeHouseholdSlug();
  const [selectedChips, setSelectedChips] = useState<string[]>([]);
  const [promptText, setPromptText] = useState("");
  const [chosenModel, setChosenModel] = useState("");
  const [busy, setBusy] = useState(false);
  const [statusMessage, setStatusMessage] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [contextPreviewOpen, setContextPreviewOpen] = useState(false);
  const [copied, setCopied] = useState(false);

  // Maple result state
  const [workoutResult, setWorkoutResult] = useState<MapleWorkoutResult | null>(null);
  const [diffSelection, setDiffSelection] = useState<WorkoutDiffSelection | null>(null);
  const [planResult, setPlanResult] = useState<MaplePlanResult | null>(null);

  // Agent request queue state
  const [openRequests, setOpenRequests] = useState<CoachRequestRow[]>([]);
  const [loadingRequests, setLoadingRequests] = useState(false);

  const requestKind: CoachRequestKind = mode;
  const isMaple = mapleEnabled && coach === "MAPLE";
  const isAgent = SERVER && coach === "AGENT";

  const settingsModelId = settings?.generation_model_id || settings?.analysis_model_id || "";
  const effectiveModelId = chosenModel || settingsModelId;
  const modelOptions =
    settingsModelId && !models.includes(settingsModelId) ? [settingsModelId, ...models] : models;

  const title =
    mode === "workout_edit"
      ? isAgent
        ? "Ask Agent About This Workout"
        : "Suggest Workout Changes"
      : mode === "workout_create"
        ? isAgent
          ? "Ask Agent To Build A Workout"
          : "Create Workout With AI"
        : isAgent
          ? "Ask Agent To Plan Your Week"
          : "Suggest Weekly Plan";

  const combinedPrompt = useMemo(() => {
    const parts: string[] = [];
    if (selectedChips.length > 0) parts.push(selectedChips.join(". ") + ".");
    if (promptText.trim()) parts.push(promptText.trim());
    return parts.join(" ");
  }, [selectedChips, promptText]);

  const effectiveCoachReview = useMemo(
    () =>
      latestCoachReview !== undefined
        ? latestCoachReview
        : parseLatestCoachReview(bundleInput.wellnessRecords ?? [], bundleInput.exercises),
    [latestCoachReview, bundleInput.wellnessRecords, bundleInput.exercises],
  );

  const contextBundle = useMemo(() => {
    if (!isMaple) return null;
    if (mode === "plan_suggest") {
      return buildPlanAuthoringContext(bundleInput, activeProgram, {
        latestCoachReview: effectiveCoachReview,
      });
    }
    return buildWorkoutAuthoringContext(bundleInput, {
      subjectWorkout,
      latestCoachReview: effectiveCoachReview,
    });
  }, [isMaple, mode, bundleInput, activeProgram, subjectWorkout, effectiveCoachReview]);

  const catalogs = useMemo(
    () => ({
      exercises: bundleInput.exercises,
      stretchCatalog: bundleInput.stretchCatalog,
      cardioCatalog: bundleInput.cardioCatalog,
    }),
    [bundleInput.exercises, bundleInput.stretchCatalog, bundleInput.cardioCatalog],
  );

  const formatWeight = useCallback(
    (kg: number) => `${formatWeightLoadNumber(kg, weightLoadUnit)} ${weightLoadUnitSuffix(weightLoadUnit)}`,
    [weightLoadUnit],
  );

  const diffModel = useMemo(() => {
    if (mode !== "workout_edit" || !subjectWorkout || !workoutResult) return null;
    return buildWorkoutDiffModel(subjectWorkout, workoutResult.workout, catalogs, formatWeight);
  }, [mode, subjectWorkout, workoutResult, catalogs, formatWeight]);

  useEffect(() => {
    if (diffModel) {
      // M4 spec §7.3: current items start kept, suggested changes start off for Maple.
      setDiffSelection(initialWorkoutDiffSelection(diffModel, "keep_current"));
    } else {
      setDiffSelection(null);
    }
  }, [diffModel]);

  const planDiffRows = useMemo(() => {
    if (mode !== "plan_suggest" || !planResult) return null;
    return buildProgramWeekDiff(activeProgram, planResult.program, bundleInput.workouts);
  }, [mode, planResult, activeProgram, bundleInput.workouts]);

  const refreshRequests = useCallback(async () => {
    if (!isAgent) return;
    setLoadingRequests(true);
    try {
      const all = await listCoachRequests("open");
      const filtered = all.filter((r) => {
        if (mode === "workout_edit") return r.kind === "workout_edit" && (!subjectWorkout || r.target_workout_id === subjectWorkout.id);
        if (mode === "workout_create") return r.kind === "workout_create";
        return r.kind === "plan_suggest";
      });
      setOpenRequests(filtered);
    } catch {
      // Quietly ignore transient errors in modal.
    } finally {
      setLoadingRequests(false);
    }
  }, [isAgent, mode, subjectWorkout]);

  useEffect(() => {
    void refreshRequests();
  }, [refreshRequests]);

  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape" && !busy) onClose();
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [busy, onClose]);

  const toggleChip = (chip: string) => {
    setSelectedChips((prev) => (prev.includes(chip) ? prev.filter((c) => c !== chip) : [...prev, chip]));
  };

  const runMaple = async () => {
    if (!contextBundle || !combinedPrompt) return;
    setBusy(true);
    setError(null);
    setStatusMessage("Contacting Maple…");
    setWorkoutResult(null);
    setPlanResult(null);
    try {
      if (mode === "plan_suggest") {
        const res = await runMaplePlanSuggestion({
          context: contextBundle.context,
          activeProgram,
          savedWorkouts: bundleInput.workouts,
          userPrompt: combinedPrompt,
          modelId: effectiveModelId,
          onStatus: setStatusMessage,
        });
        setPlanResult(res);
      } else {
        const res = await runMapleWorkoutSuggestion({
          task: mode === "workout_edit" ? "workout_suggest_changes" : "workout_generate",
          context: contextBundle.context,
          subjectWorkout: mode === "workout_edit" ? subjectWorkout : null,
          userPrompt: combinedPrompt,
          modelId: effectiveModelId,
          catalogs,
          equipment: bundleInput.equipment,
          profile: bundleInput.profile,
          weightLoadUnit,
          onStatus: setStatusMessage,
        });
        setWorkoutResult(res);
      }
      setStatusMessage(null);
    } catch (e) {
      setError(e instanceof Error ? e.message : "Could not reach Maple.");
      setStatusMessage(null);
    } finally {
      setBusy(false);
    }
  };

  const onSubmitMaple = () => {
    if (!combinedPrompt) {
      setError("Pick a quick chip or describe what you want first.");
      return;
    }
    if (settings?.always_show_context_preview !== false) {
      setContextPreviewOpen(true);
    } else {
      void runMaple();
    }
  };

  const onCancelMaple = () => {
    void cancelAi().catch(() => undefined);
    setStatusMessage("Cancelling…");
  };

  const onQueueForAgent = async () => {
    if (!combinedPrompt) {
      setError("Pick a quick chip or write a request for your agent.");
      return;
    }
    setBusy(true);
    setError(null);
    try {
      await createCoachRequest({
        kind: requestKind,
        prompt: promptText.trim() || selectedChips.join(". "),
        chips: selectedChips,
        target_workout_id: mode === "workout_edit" ? subjectWorkout?.id ?? null : null,
        target_program_id: mode === "plan_suggest" ? activeProgram?.id ?? null : null,
      });
      setPromptText("");
      setSelectedChips([]);
      setStatusMessage("Queued for your agent. Next time it checks ERV, it will see this in list_requests.");
      await refreshRequests();
    } catch (e) {
      setError(e instanceof Error ? e.message : "Could not queue request.");
    } finally {
      setBusy(false);
    }
  };

  const onCopyPrompt = async () => {
    const text = buildAgentHandoffPrompt({
      kind: requestKind,
      prompt: promptText.trim() || "Suggest improvements aligned with my goals and equipment.",
      chips: selectedChips,
      targetWorkoutName: subjectWorkout?.name,
      targetWorkoutId: subjectWorkout?.id,
      targetProgramName: activeProgram?.name,
      household: householdSlug,
    });
    try {
      await navigator.clipboard.writeText(text);
      setCopied(true);
      window.setTimeout(() => setCopied(false), 2000);
    } catch {
      setError("Could not copy prompt to clipboard.");
    }
  };

  const onDismissRequest = async (id: string) => {
    try {
      await updateCoachRequestStatus(id, "dismissed");
      await refreshRequests();
    } catch (e) {
      setError(e instanceof Error ? e.message : "Could not dismiss request.");
    }
  };

  const onSaveMapleWorkout = () => {
    if (!workoutResult || !onApplyWorkout) return;
    const finalWorkout =
      diffModel && diffSelection
        ? composeSelectedWorkout(diffModel, diffSelection)
        : workoutResult.workout;
    onApplyWorkout(finalWorkout, {
      modelId: workoutResult.model,
      promptVersion: workoutResult.promptVersion,
      generatedAtIso: workoutResult.generatedAtIso,
      sourceLabel: workoutResult.workout.sourceLabel ?? "AI · Maple",
      rationale: workoutResult.rationale,
      changes: workoutResult.changes,
    });
    onClose();
  };

  const onSaveMapleProgram = () => {
    if (!planResult || !onApplyProgram) return;
    onApplyProgram(planResult.program, {
      model: planResult.model,
      rationale: planResult.rationale,
    });
    onClose();
  };

  return (
    <div
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/40 p-4"
      role="dialog"
      aria-modal="true"
      aria-labelledby={titleId}
      onMouseDown={(e) => {
        if (e.target === e.currentTarget && !busy) onClose();
      }}
    >
      <div className="card max-h-[92vh] w-full max-w-4xl space-y-4 overflow-y-auto p-5">
        <div className="flex items-start justify-between gap-3">
          <div>
            <h3 id={titleId} className="text-lg font-semibold text-heading">
              {title}
            </h3>
            <p className="mt-1 text-sm text-muted">
              {isAgent
                ? "Queue a request for your external MCP agent or copy a ready-to-paste prompt. Nothing changes until you approve it."
                : isMaple
                  ? "Generates a draft using Maple. Nothing is saved or published until you apply it."
                  : "Turn on Maple or choose your own agent in Settings to get workout and plan suggestions."}
            </p>
          </div>
          <button type="button" className="btn-ghost px-2 py-1 text-sm" onClick={onClose} disabled={busy}>
            Close
          </button>
        </div>

        {!isMaple && !isAgent ? (
          <div className="rounded-card border border-[var(--erv-outline-variant)] p-4 text-sm text-muted">
            Coach suggestions are currently off. Open{" "}
            <Link to="/app/settings" className="font-semibold text-heading underline" onClick={onClose}>
              Settings
            </Link>{" "}
            to enable Maple or connect your own agent.
          </div>
        ) : null}

        {isMaple || isAgent ? (
          <>
            <div className="space-y-2">
              <SectionHeader>Quick Options</SectionHeader>
              <div className="flex flex-wrap gap-2">
                {QUICK_CHIPS[mode]
                  .filter((chip) => !(mode === "plan_suggest" && isMaple && chip === "Build new workouts too"))
                  .map((chip) => {
                  const active = selectedChips.includes(chip);
                  return (
                    <button
                      key={chip}
                      type="button"
                      className={clsx(
                        "rounded-pill border px-3 py-1 text-xs font-medium transition",
                        active
                          ? "border-[var(--erv-primary)] bg-[var(--erv-primary-container)] text-heading"
                          : "border-[var(--erv-outline-variant)] text-muted hover:text-heading",
                      )}
                      disabled={busy}
                      onClick={() => toggleChip(chip)}
                    >
                      {chip}
                    </button>
                  );
                })}
              </div>
            </div>

            <label className="block space-y-1" htmlFor={promptId}>
              <span className="label">
                <FieldLabel>Request details</FieldLabel>
              </span>
              <textarea
                id={promptId}
                className="input min-h-[88px] w-full text-sm"
                value={promptText}
                disabled={busy}
                maxLength={2000}
                placeholder={
                  mode === "workout_edit"
                    ? "Example: Shorten to 40 min and swap barbell bench to dumbbells."
                    : mode === "workout_create"
                      ? "Example: 45-min upper push/pull session using dumbbells and rings."
                      : "Example: Build a 4-day upper/lower week with Wed and weekends off."
                }
                onChange={(e) => setPromptText(e.target.value)}
              />
            </label>

            {isMaple && effectiveCoachReview && !effectiveCoachReview.isStale ? (
              <p className="text-xs text-muted">
                Using context from your latest coach review ({effectiveCoachReview.periodLabel}).
              </p>
            ) : null}

            {isMaple ? (
              <div className="flex flex-wrap items-end justify-between gap-3">
                <label className="flex flex-col gap-1">
                  <span className="label">
                    <FieldLabel>Model</FieldLabel>
                  </span>
                  <select
                    className="input max-w-[16rem] py-1 text-sm"
                    value={chosenModel}
                    disabled={busy}
                    onChange={(e) => setChosenModel(e.target.value)}
                  >
                    <option value="">
                      {settingsModelId ? `${settingsModelId} (Settings)` : "Settings default"}
                    </option>
                    {modelOptions
                      .filter((m) => m !== settingsModelId)
                      .map((m) => (
                        <option key={m} value={m}>
                          {m}
                        </option>
                      ))}
                  </select>
                </label>
                <div className="flex flex-wrap gap-2">
                  {busy ? (
                    <button type="button" className="btn-ghost text-sm" onClick={onCancelMaple}>
                      Cancel
                    </button>
                  ) : null}
                  <button
                    type="button"
                    className="btn-primary text-sm"
                    disabled={busy || !combinedPrompt}
                    onClick={onSubmitMaple}
                  >
                    {busy ? "Working…" : workoutResult || planResult ? "Regenerate" : "Generate Draft"}
                  </button>
                </div>
              </div>
            ) : (
              <div className="flex flex-wrap gap-2">
                <button
                  type="button"
                  className="btn-primary text-sm"
                  disabled={busy || !combinedPrompt}
                  onClick={() => void onQueueForAgent()}
                >
                  {busy ? "Queueing…" : "Queue For Agent"}
                </button>
                <button
                  type="button"
                  className="btn-ghost text-sm"
                  disabled={busy}
                  onClick={() => void onCopyPrompt()}
                >
                  {copied ? "Copied Prompt" : "Copy Prompt"}
                </button>
              </div>
            )}
          </>
        ) : null}

        {statusMessage ? (
          <p className="text-sm text-muted" role="status">
            {statusMessage}
          </p>
        ) : null}
        {error ? (
          <p className="text-sm text-error" role="alert">
            {error}
          </p>
        ) : null}

        {/* Maple workout result */}
        {workoutResult ? (
          <div className="space-y-3 border-t border-[var(--erv-outline-variant)] pt-4">
            {workoutResult.rationale.length > 0 ? (
              <div className="space-y-1">
                <SectionHeader>Rationale</SectionHeader>
                <ul className="list-disc space-y-0.5 pl-5 text-sm text-heading">
                  {workoutResult.rationale.map((line, i) => (
                    <li key={i}>{line}</li>
                  ))}
                </ul>
              </div>
            ) : null}
            {workoutResult.changes.length > 0 ? (
              <div className="space-y-1">
                <SectionHeader>Summary Of Changes</SectionHeader>
                <ul className="list-disc space-y-0.5 pl-5 text-xs text-muted">
                  {workoutResult.changes.map((line, i) => (
                    <li key={i}>{line}</li>
                  ))}
                </ul>
              </div>
            ) : null}
            {workoutResult.warnings.length > 0 ? (
              <div className="rounded-card border border-amber-500/60 bg-amber-500/10 p-3 text-xs text-heading">
                <SectionHeader className="mb-1 text-xs font-semibold text-heading">Checks</SectionHeader>
                <ul className="list-disc space-y-0.5 pl-5 text-muted">
                  {workoutResult.warnings.map((w, i) => (
                    <li key={i}>{w}</li>
                  ))}
                </ul>
              </div>
            ) : null}
            {diffModel && diffSelection ? (
              <WorkoutChangePicker
                model={diffModel}
                selection={diffSelection}
                onChange={setDiffSelection}
                currentLabel="Current workout"
                incomingLabel="Suggested workout"
              />
            ) : (
              <WorkoutPreviewCard
                name={workoutResult.workout.name}
                segments={workoutResult.workout.segments}
                exercises={bundleInput.exercises}
                stretchCatalog={bundleInput.stretchCatalog}
                cardioCatalog={bundleInput.cardioCatalog}
                cardioRoutines={bundleInput.cardioRoutines}
                weightLoadUnit={weightLoadUnit}
              />
            )}
            <div className="flex flex-wrap items-center justify-between gap-2">
              <span className="text-xs text-muted">
                {workoutResult.model} · Prompt {workoutResult.promptVersion}
              </span>
              <div className="flex gap-2">
                <button
                  type="button"
                  className="btn-ghost text-sm"
                  onClick={() => {
                    setWorkoutResult(null);
                    setDiffSelection(null);
                  }}
                >
                  Discard
                </button>
                <button type="button" className="btn-primary text-sm" onClick={onSaveMapleWorkout}>
                  Save Draft
                </button>
              </div>
            </div>
          </div>
        ) : null}

        {/* Maple plan result */}
        {planResult && planDiffRows ? (
          <div className="space-y-3 border-t border-[var(--erv-outline-variant)] pt-4">
            {planResult.rationale.length > 0 ? (
              <div className="space-y-1">
                <SectionHeader>Rationale</SectionHeader>
                <ul className="list-disc space-y-0.5 pl-5 text-sm text-heading">
                  {planResult.rationale.map((line, i) => (
                    <li key={i}>{line}</li>
                  ))}
                </ul>
              </div>
            ) : null}
            {planResult.warnings.length > 0 ? (
              <div className="rounded-card border border-amber-500/60 bg-amber-500/10 p-3 text-xs text-heading">
                <ul className="list-disc space-y-0.5 pl-5 text-muted">
                  {planResult.warnings.map((w, i) => (
                    <li key={i}>{w}</li>
                  ))}
                </ul>
              </div>
            ) : null}
            <ProgramWeekDiffView
              rows={planDiffRows}
              comparing={Boolean(activeProgram)}
              title={planResult.program.name}
              subtitle="Review the proposed week before applying it to your planner draft."
            />
            <div className="flex flex-wrap items-center justify-between gap-2">
              <span className="text-xs text-muted">
                {planResult.model} · Prompt {planResult.promptVersion}
              </span>
              <div className="flex gap-2">
                <button type="button" className="btn-ghost text-sm" onClick={() => setPlanResult(null)}>
                  Discard
                </button>
                <button type="button" className="btn-primary text-sm" onClick={onSaveMapleProgram}>
                  Apply To Draft
                </button>
              </div>
            </div>
          </div>
        ) : null}

        {/* Open agent requests for this target */}
        {isAgent ? (
          <div className="space-y-2 border-t border-[var(--erv-outline-variant)] pt-3">
            <SectionHeader>Open Requests For Your Agent</SectionHeader>
            {loadingRequests ? (
              <p className="text-xs text-muted">Loading…</p>
            ) : openRequests.length === 0 ? (
              <p className="text-xs text-muted">No open requests queued for this item yet.</p>
            ) : (
              <ul className="space-y-2">
                {openRequests.map((req) => (
                  <li
                    key={req.id}
                    className="flex flex-wrap items-start justify-between gap-2 rounded-card border border-[var(--erv-outline-variant)] p-2.5 text-xs"
                  >
                    <div className="min-w-0">
                      <p className="text-heading">{req.prompt}</p>
                      {req.chips.length > 0 ? (
                        <p className="mt-0.5 text-muted">{req.chips.join(" · ")}</p>
                      ) : null}
                    </div>
                    <button
                      type="button"
                      className="btn-ghost px-2 py-0.5 text-xs"
                      onClick={() => void onDismissRequest(req.id)}
                    >
                      Dismiss
                    </button>
                  </li>
                ))}
              </ul>
            )}
          </div>
        ) : null}
      </div>

      {contextPreviewOpen && contextBundle ? (
        <ContextPreviewModal
          json={contextBundle.json}
          byteLength={contextBundle.byteLength}
          modelId={effectiveModelId}
          providerLabel={providerLabel(settings?.provider)}
          onClose={() => setContextPreviewOpen(false)}
          onConfirm={() => {
            setContextPreviewOpen(false);
            void runMaple();
          }}
        />
      ) : null}
    </div>
  );
}

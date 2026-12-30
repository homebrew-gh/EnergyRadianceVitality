import { SERVER, words } from "../lib/backend";
import { useEffect, useMemo, useState } from "react";
import { Link } from "react-router-dom";
import { buildAnalysisContext } from "../lib/aiContext";
import { api, type AiContextLevel, type AiProvider, type CoachChoice } from "../lib/api";
import type { LiftGuardrailMeta } from "../lib/coachFacts";
import { useWorkoutDrafts } from "../hooks/useWorkoutDrafts";
import { pastReviews, type PastReview } from "../lib/server/agents";
import { theApp } from "../lib/server/app";
import { runCoachReview } from "../lib/coachReviewRun";
import {
  coachReviewToMarkdown,
  liftTrendLabel,
  parseCoachReview,
  parseCoachReviewJson,
  statusLabel,
  type CoachReviewJson,
  type CoachTargetAction,
} from "../lib/coachReview";
import {
  applyCoachReviewGuardrails,
  buildCoachReviewSyncPayload,
  COACH_REVIEW_D_TAG,
  readSendToPhone,
  type CoachLiftTarget,
  writeSendToPhone,
} from "../lib/coachReviewSync";
import { applyCoachTargetPlan, buildCoachTargetApplyPlan } from "../lib/coachTargetApply";
import type { BodyWeightUnit } from "../lib/fitnessEquipment";
import { useTraining } from "../lib/trainingData";
import type { TrainingContextBundleInput } from "../lib/trainingContextBundle";
import { addDays, formatIsoDate } from "../lib/trainingHistory";
import { coachWeekLabel, type StoredWeeklyUpdate } from "../lib/coachWeekly";
import { useWeeklyCoach } from "../lib/coachWeeklyData";
import { useWeightLoadUnit } from "../lib/weightLoadUnit";
import type { WorkoutDrafts } from "../lib/workoutDraftStorage";
import type { Workout } from "../lib/workoutTraining";
import { ApplyCoachTargetsModal } from "./ApplyCoachTargetsModal";
import { FieldLabel, SectionHeader } from "./FieldLabel";
import { ContextPreviewModal } from "./ContextPreviewModal";

const HINT_KEY = "erv-coach-review-hint-dismissed";
const CACHE_PREFIX = "erv-coach-review";

type CachedReview = {
  contextHash: string;
  content: string;
  /** "json" for prompt v3 reviews; older cached reviews are Markdown. */
  format?: "json" | "markdown";
  model: string;
  promptVersion: string;
  generatedAt: string;
};

const REVIEW_PROMPT = (periodLabel: string, checkInNote?: string) => {
  const base = `Review this athlete for ${periodLabel}. Compare what is planned in saved workouts with liftTrends and weeklyTraining, and say what to do next session for the lifts that matter most.`;
  const note = checkInNote?.trim();
  return note ? `${base}\n\nAthlete check-in note for this review: ${note}` : base;
};

function trendClass(trend: string): string {
  if (trend === "up" || trend === "improving" || trend === "on_track" || trend === "ok") {
    return "text-success";
  }
  if (trend === "down" || trend === "slipping" || trend === "behind") return "text-error";
  if (trend === "flat" || trend === "watch") return "text-amber-600";
  return "text-heading";
}

type CoachReviewCardProps = {
  bundleInput: TrainingContextBundleInput;
  periodWeeks: number | null;
  periodLabel: string;
};

function providerLabel(provider: AiProvider | string): string {
  if (provider === "MAPLE") return "Maple TEE (off-box, metered)";
  if (provider === "OPENAI_COMPAT") return "LAN / self-hosted";
  return "AI coach off";
}

function periodKey(periodWeeks: number | null): string {
  return periodWeeks == null ? "all" : String(periodWeeks);
}

function readCache(period: string, hash: string): CachedReview | null {
  try {
    const raw = window.localStorage.getItem(`${CACHE_PREFIX}:${period}:${hash}`);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as CachedReview;
    return parsed.contextHash === hash ? parsed : null;
  } catch {
    return null;
  }
}

function writeCache(period: string, review: CachedReview) {
  try {
    const prefix = `${CACHE_PREFIX}:${period}:`;
    for (let index = window.localStorage.length - 1; index >= 0; index -= 1) {
      const key = window.localStorage.key(index);
      if (key?.startsWith(prefix)) window.localStorage.removeItem(key);
    }
    window.localStorage.setItem(`${prefix}${review.contextHash}`, JSON.stringify(review));
  } catch {
    // Storage full or blocked: the review still shows, it just is not cached.
  }
}

type ApplyRequest = {
  review: CoachReviewJson;
  label: string;
  reviewUnit: "lb" | "kg";
  liftTargets?: CoachLiftTarget[];
  liftMeta?: LiftGuardrailMeta[];
};

type UndoState =
  | { kind: "published"; previousWorkouts: Workout[]; modifiedIds: Set<string> }
  | { kind: "drafts"; previousDrafts: WorkoutDrafts };

type ApplyFeedback = {
  tone: "ok" | "error";
  message: string;
  showWorkoutsLink?: boolean;
  undo?: UndoState;
};

function useCoachTargetApplyController(preferredUnit?: BodyWeightUnit) {
  const { workouts, programMaster, exercises, workoutVersions, saveWorkouts } = useTraining();
  const { drafts, updateDrafts } = useWorkoutDrafts();
  const [storedUnit] = useWeightLoadUnit();
  const displayUnit = preferredUnit ?? storedUnit;

  const [applyRequest, setApplyRequest] = useState<ApplyRequest | null>(null);
  const [applying, setApplying] = useState(false);
  const [applyError, setApplyError] = useState<string | null>(null);
  const [applyFeedback, setApplyFeedback] = useState<ApplyFeedback | null>(null);

  const applyPlan = useMemo(
    () =>
      applyRequest
        ? buildCoachTargetApplyPlan({
            review: applyRequest.review,
            liftTargets: applyRequest.liftTargets,
            liftMeta: applyRequest.liftMeta,
            reviewUnit: applyRequest.reviewUnit,
            displayUnit,
            workouts,
            exercises,
            programMaster,
            drafts,
          })
        : null,
    [applyRequest, displayUnit, workouts, exercises, programMaster, drafts],
  );

  const openApply = (request: ApplyRequest) => {
    setApplyError(null);
    setApplyRequest(request);
  };

  const closeApply = () => {
    if (applying) return;
    setApplyError(null);
    setApplyRequest(null);
  };

  const handlePublish = async (selectedKeys: Set<string>) => {
    if (!applyPlan) return;
    setApplying(true);
    setApplyError(null);
    try {
      const result = applyCoachTargetPlan({ workouts, plan: applyPlan, selectedKeys });
      if (result.modifiedWorkouts.length === 0) {
        setApplyRequest(null);
        return;
      }
      const previousWorkouts = workouts;
      const modifiedIds = new Set(result.modifiedWorkouts.map((w) => w.id));
      await saveWorkouts(result.updatedWorkouts);
      updateDrafts((prev) => {
        let changed = false;
        const next = { ...prev };
        for (const id of modifiedIds) {
          if (id in next) {
            delete next[id];
            changed = true;
          }
        }
        return changed ? next : prev;
      });
      setApplyRequest(null);
      setApplyFeedback({
        tone: "ok",
        message: `${words("Published", "Saved")} ${result.appliedChangeCount} ${result.appliedChangeCount === 1 ? "target change" : "target changes"} across ${result.modifiedWorkouts.length} ${result.modifiedWorkouts.length === 1 ? "workout" : "workouts"}.`,
        undo: { kind: "published", previousWorkouts, modifiedIds },
      });
    } catch (err) {
      setApplyError(
        err instanceof Error ? err.message : words("Could not publish workouts.", "Could not save workouts."),
      );
    } finally {
      setApplying(false);
    }
  };

  const handleSaveDrafts = (selectedKeys: Set<string>) => {
    if (!applyPlan) return;
    const result = applyCoachTargetPlan({ workouts, plan: applyPlan, selectedKeys });
    if (result.modifiedWorkouts.length === 0) {
      setApplyRequest(null);
      return;
    }
    const previousDrafts = drafts;
    const nowMs = Date.now();
    updateDrafts((prev) => {
      const next = { ...prev };
      for (const w of result.modifiedWorkouts) {
        next[w.id] = {
          id: w.id,
          name: w.name,
          segments: w.segments,
          savedAtMs: nowMs,
          ...(SERVER ? { baseVersion: workoutVersions[w.id] ?? null } : {}),
        };
      }
      return next;
    });
    setApplyRequest(null);
    setApplyFeedback({
      tone: "ok",
      message: `Saved ${result.appliedChangeCount} ${result.appliedChangeCount === 1 ? "target change" : "target changes"} as drafts across ${result.modifiedWorkouts.length} ${result.modifiedWorkouts.length === 1 ? "workout" : "workouts"}.`,
      showWorkoutsLink: true,
      undo: { kind: "drafts", previousDrafts },
    });
  };

  const handleUndo = async () => {
    const undo = applyFeedback?.undo;
    if (!undo || applying) return;
    setApplying(true);
    try {
      if (undo.kind === "published") {
        const now = Math.floor(Date.now() / 1000);
        const reverted = undo.previousWorkouts.map((w) =>
          undo.modifiedIds.has(w.id) ? { ...w, lastModifiedEpochSeconds: now } : w,
        );
        await saveWorkouts(reverted);
      } else {
        updateDrafts(() => undo.previousDrafts);
      }
      setApplyFeedback({
        tone: "ok",
        message: "Reverted workout target changes.",
      });
    } catch (err) {
      setApplyFeedback({
        tone: "error",
        message: err instanceof Error ? err.message : "Could not revert workout target changes.",
      });
    } finally {
      setApplying(false);
    }
  };

  return {
    workoutCount: workouts.length,
    applyPlan,
    applyRequest,
    applying,
    applyError,
    applyFeedback,
    openApply,
    closeApply,
    handlePublish,
    handleSaveDrafts,
    handleUndo,
  };
}

export function CoachReviewCard({ bundleInput, periodWeeks, periodLabel }: CoachReviewCardProps) {
  const [enabled, setEnabled] = useState(false);
  const [coach, setCoach] = useState<CoachChoice>("MAPLE");
  const [contextLevel, setContextLevel] = useState<AiContextLevel>("STANDARD");
  const [settingsModelId, setSettingsModelId] = useState("");
  const [models, setModels] = useState<string[]>([]);
  const [chosenModel, setChosenModel] = useState("");
  const [provider, setProvider] = useState<string>("OFF");
  const [alwaysPreview, setAlwaysPreview] = useState(true);
  const [settingsReady, setSettingsReady] = useState(false);
  const [hintDismissed, setHintDismissed] = useState(() => {
    try {
      return window.localStorage.getItem(HINT_KEY) === "1";
    } catch {
      return false;
    }
  });
  const [previewOpen, setPreviewOpen] = useState(false);
  const [streaming, setStreaming] = useState(false);
  const [progress, setProgress] = useState("");
  const [content, setContent] = useState("");
  const [format, setFormat] = useState<"json" | "markdown">("json");
  const [model, setModel] = useState("");
  const [promptVersion, setPromptVersion] = useState("");
  const [generatedAt, setGeneratedAt] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [sendToPhone, setSendToPhone] = useState(() => readSendToPhone());
  const [syncing, setSyncing] = useState(false);
  const [syncStatus, setSyncStatus] = useState<string | null>(null);
  const [checkInNote, setCheckInNote] = useState("");
  const applyCtrl = useCoachTargetApplyController(bundleInput.equipmentUnit);

  const modelId = chosenModel || settingsModelId;

  const previousReviewCutoff = useMemo<string | null>(() => {
    const rec = (bundleInput.wellnessRecords ?? []).find((r) => r.d_tag === COACH_REVIEW_D_TAG);
    if (!rec?.plaintext) return null;
    try {
      const raw = JSON.parse(rec.plaintext) as { periodEnd?: unknown };
      if (typeof raw.periodEnd !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(raw.periodEnd)) {
        return null;
      }
      const today = formatIsoDate(
        new Date(
          bundleInput.snapshot.computedAtEpochSeconds > 0
            ? bundleInput.snapshot.computedAtEpochSeconds * 1000
            : Date.now(),
        ),
      );
      return raw.periodEnd < today ? addDays(raw.periodEnd, 1) : null;
    } catch {
      return null;
    }
  }, [bundleInput.wellnessRecords, bundleInput.snapshot.computedAtEpochSeconds]);

  const analysis = useMemo(
    () =>
      buildAnalysisContext(bundleInput, {
        contextLevel,
        periodWeeks,
        newDataSince: previousReviewCutoff,
      }),
    [bundleInput, contextLevel, periodWeeks, previousReviewCutoff],
  );

  useEffect(() => {
    let cancelled = false;
    void api
      .getAiSettings()
      .then((settings) => {
        if (cancelled) return;
        const chosen = settings.coach ?? "MAPLE";
        setCoach(chosen);
        setEnabled(settings.enabled && chosen === "MAPLE");
        setContextLevel(settings.context_level);
        setSettingsModelId(settings.analysis_model_id);
        setProvider(settings.provider);
        setAlwaysPreview(settings.always_show_context_preview);
        if (settings.enabled && chosen === "MAPLE") {
          void api
            .aiModels()
            .then((result) => {
              if (!cancelled) setModels(result.models);
            })
            .catch(() => undefined);
        }
      })
      .catch(() => {
        if (!cancelled) setEnabled(false);
      })
      .finally(() => {
        if (!cancelled) setSettingsReady(true);
      });
    return () => {
      cancelled = true;
    };
  }, []);

  useEffect(() => {
    const cached = readCache(periodKey(periodWeeks), analysis.hash);
    setContent(cached?.content ?? "");
    setFormat(cached?.format ?? "markdown");
    setModel(cached?.model ?? "");
    setPromptVersion(cached?.promptVersion ?? "");
    setGeneratedAt(cached?.generatedAt ?? "");
    setError(null);
    setSyncStatus(null);
  }, [analysis.hash, periodWeeks]);

  const review = useMemo<CoachReviewJson | null>(() => {
    if (format !== "json" || !content) return null;
    const parsed = parseCoachReviewJson(content);
    return parsed.ok ? parsed.review : null;
  }, [content, format]);
  const legacy = useMemo(
    () => (format === "markdown" && content ? parseCoachReview(content) : null),
    [content, format],
  );

  const publishToPhone = async (
    reviewJson: CoachReviewJson,
    meta: { generatedAt: string; model: string; promptVersion: string },
    liftMeta = analysis.liftGuardrails,
  ) => {
    setSyncing(true);
    setSyncStatus(null);
    try {
      const payload = buildCoachReviewSyncPayload({
        review: reviewJson,
        exercises: bundleInput.exercises,
        generatedAt: new Date(meta.generatedAt || Date.now()),
        periodLabel,
        periodStart: (analysis.context.periodStart as string | null) ?? null,
        periodEnd: String(analysis.context.today ?? ""),
        unit: bundleInput.equipmentUnit ?? "LB",
        model: meta.model,
        promptVersion: meta.promptVersion,
        liftMeta,
      });
      await api.publishAppData({ d_tag: COACH_REVIEW_D_TAG, plaintext: JSON.stringify(payload) });
      setSyncStatus(words("Sent to your phone.", "Saved."));
    } catch (err) {
      setSyncStatus(
        `${words("The review is saved here, but sending it to your phone failed", "The review is only in this browser, because saving it failed")}: ${
          err instanceof Error ? err.message : words("relay error", "no answer")
        }`,
      );
    } finally {
      setSyncing(false);
    }
  };

  const runReview = async () => {
    setStreaming(true);
    setError(null);
    setProgress("Reviewing your training…");
    try {
      const result = await runCoachReview({
        context: analysis.context,
        userPrompt: REVIEW_PROMPT(periodLabel, checkInNote),
        modelId,
        onStatus: setProgress,
      });
      const safeguarded = applyCoachReviewGuardrails(
        result.review,
        analysis.liftGuardrails,
        bundleInput.equipmentUnit ?? "LB",
      );
      const savedContent = JSON.stringify(safeguarded);
      setContent(savedContent);
      setFormat("json");
      setModel(result.model);
      setPromptVersion(result.promptVersion);
      setGeneratedAt(result.generatedAt);
      writeCache(periodKey(periodWeeks), {
        contextHash: analysis.hash,
        content: savedContent,
        format: "json",
        model: result.model,
        promptVersion: result.promptVersion,
        generatedAt: result.generatedAt,
      });
      if (SERVER || sendToPhone) {
        await publishToPhone(
          safeguarded,
          {
            generatedAt: result.generatedAt,
            model: result.model,
            promptVersion: result.promptVersion,
          },
          analysis.liftGuardrails,
        );
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not review training.");
    } finally {
      setStreaming(false);
      setProgress("");
    }
  };

  const onReview = () => {
    if (alwaysPreview) setPreviewOpen(true);
    else void runReview();
  };

  const onCopy = async () => {
    const markdown = review
      ? coachReviewToMarkdown(review)
      : legacy?.sections.map((section) => `## ${section.title}\n\n${section.body}`).join("\n\n");
    try {
      await navigator.clipboard.writeText(markdown || content);
    } catch {
      setError("Could not copy the review.");
    }
  };

  if (!settingsReady) return null;

  if (SERVER && coach !== "MAPLE") return <OthersReviews coach={coach} />;

  if (!enabled) {
    if (hintDismissed) return null;
    return (
      <section className="card p-4">
        <p className="text-sm text-muted">
          Enable AI coach in Settings to review this period.
          <button
            type="button"
            className="btn-ghost ml-2 px-2 py-1 text-xs"
            onClick={() => {
              try {
                window.localStorage.setItem(HINT_KEY, "1");
              } catch {
                // Hint comes back next visit; nothing else depends on it.
              }
              setHintDismissed(true);
            }}
          >
            Dismiss
          </button>
        </p>
      </section>
    );
  }

  const modelOptions =
    settingsModelId && !models.includes(settingsModelId) ? [settingsModelId, ...models] : models;

  return (
    <section className="card space-y-4 p-5">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <h3 className="font-semibold text-heading">Coach review</h3>
          <p className="mt-1 text-sm text-muted">
            A read-only review of {periodLabel.toLowerCase()} using your profile, lift trends,
            equipment, and recent sessions. Review changes nothing until you choose to apply
            targets to your workouts.
          </p>
        </div>
        <div className="flex flex-wrap items-end gap-2">
          <div className="flex flex-col gap-1">
            <label className="label" htmlFor="coach-review-model">
              <FieldLabel>Model</FieldLabel>
            </label>
            <select
              id="coach-review-model"
              className="input max-w-[14rem] py-1 text-sm"
              value={chosenModel}
              disabled={streaming}
              onChange={(event) => setChosenModel(event.target.value)}
            >
              <option value="">
                {settingsModelId ? `${settingsModelId} (Settings)` : "Settings default"}
              </option>
              {modelOptions
                .filter((option) => option !== settingsModelId)
                .map((option) => (
                  <option key={option} value={option}>
                    {option}
                  </option>
                ))}
            </select>
          </div>
          <button type="button" className="btn-primary" disabled={streaming} onClick={onReview}>
            {streaming ? "Reviewing…" : content ? "Regenerate" : "Review my training"}
          </button>
        </div>
      </div>

      <div className="space-y-1">
        <label className="label" htmlFor="coach-review-checkin">
          <FieldLabel>Check-in note (optional)</FieldLabel>
        </label>
        <div className="flex items-center gap-2">
          <input
            id="coach-review-checkin"
            type="text"
            maxLength={500}
            className="input flex-1 text-sm"
            value={checkInNote}
            disabled={streaming}
            placeholder="e.g. Missed Wednesday due to travel, left shoulder felt tight on incline, slept 5h"
            onChange={(event) => setCheckInNote(event.target.value)}
          />
          {checkInNote ? (
            <button
              type="button"
              className="btn-ghost px-2 py-1 text-xs"
              disabled={streaming}
              onClick={() => setCheckInNote("")}
            >
              Clear
            </button>
          ) : null}
        </div>
      </div>

      <WeeklyUpdateRow
        onApply={
          applyCtrl.workoutCount > 0
            ? (update, parsedReview) =>
                applyCtrl.openApply({
                  review: parsedReview,
                  label: coachWeekLabel({
                    weekStart: update.weekStart,
                    weekEnd: update.payload.periodEnd || update.weekStart,
                  }),
                  reviewUnit: update.payload.weightUnit === "kg" ? "kg" : "lb",
                  liftTargets: update.payload.liftTargets,
                })
            : undefined
        }
      />

      {applyCtrl.applyFeedback ? (
        <ApplyFeedbackBanner
          feedback={applyCtrl.applyFeedback}
          busy={applyCtrl.applying}
          onUndo={() => void applyCtrl.handleUndo()}
        />
      ) : null}

      {error ? (
        <p className="text-sm text-error" role="alert">
          {error}
        </p>
      ) : null}

      {streaming ? <p className="text-sm text-muted">{progress}</p> : null}

      {!streaming && review ? <ReviewBody review={review} /> : null}

      {!streaming && legacy && legacy.sections.length > 0 ? (
        <div className="space-y-4">
          <p className="text-xs text-muted">
            This review was made by an older coach prompt. Regenerate for the new layout.
          </p>
          {legacy.sections.map((section) => (
            <div key={section.title} className="space-y-1">
              <SectionHeader>{section.title}</SectionHeader>
              <p className="whitespace-pre-wrap text-sm text-heading">{section.body}</p>
            </div>
          ))}
        </div>
      ) : null}

      {content && !streaming ? (
        <div className="flex flex-wrap items-center gap-2 text-xs text-muted">
          <span>{model || modelId}</span>
          {generatedAt ? <span>{new Date(generatedAt).toLocaleString()}</span> : null}
          {promptVersion ? <span>Prompt {promptVersion}</span> : null}
          <button type="button" className="btn-ghost px-2 py-1 text-xs" onClick={() => void onCopy()}>
            Copy
          </button>
          {review ? (
            <button
              type="button"
              className="btn-ghost px-2 py-1 text-xs"
              disabled={syncing}
              onClick={() => void publishToPhone(review, { generatedAt, model, promptVersion })}
            >
              {syncing ? words("Sending…", "Saving…") : words("Send to phone", "Save again")}
            </button>
          ) : null}
          {review && review.lifts.length > 0 && applyCtrl.workoutCount > 0 ? (
            <button
              type="button"
              className="btn-ghost border border-outline px-2 py-1 text-xs font-medium text-heading"
              onClick={() =>
                applyCtrl.openApply({
                  review,
                  label: periodLabel,
                  reviewUnit: (bundleInput.equipmentUnit ?? "LB") === "KG" ? "kg" : "lb",
                  liftMeta: analysis.liftGuardrails,
                })
              }
            >
              Apply to Workouts…
            </button>
          ) : null}
        </div>
      ) : null}

      {SERVER ? (
        <PastReviews
          onApply={
            applyCtrl.workoutCount > 0
              ? (r) =>
                  applyCtrl.openApply({
                    review: r.review,
                    label: r.label,
                    reviewUnit: r.weightUnit ?? "lb",
                    liftTargets: r.liftTargets,
                  })
              : undefined
          }
        />
      ) : null}

      <div className="flex flex-wrap items-center gap-3 text-xs text-muted">
        {SERVER ? null : <label className="flex items-center gap-2" htmlFor="coach-review-send-to-phone">
          <input
            id="coach-review-send-to-phone"
            type="checkbox"
            checked={sendToPhone}
            onChange={(event) => {
              setSendToPhone(event.target.checked);
              writeSendToPhone(event.target.checked);
            }}
          />
          <FieldLabel>Send new reviews to my phone</FieldLabel>
        </label>}
        {syncStatus ? (
          <span className={(syncStatus.startsWith("Sent") || syncStatus === "Saved.") ? "text-success" : "text-error"} role="status">
            {syncStatus}
          </span>
        ) : null}
      </div>

      {previewOpen ? (
        <ContextPreviewModal
          json={analysis.json}
          byteLength={analysis.byteLength}
          modelId={modelId}
          providerLabel={providerLabel(provider)}
          checkInNote={checkInNote.trim() || undefined}
          onClose={() => setPreviewOpen(false)}
          onConfirm={() => {
            setPreviewOpen(false);
            void runReview();
          }}
        />
      ) : null}

      {applyCtrl.applyPlan && applyCtrl.applyRequest ? (
        <ApplyCoachTargetsModal
          plan={applyCtrl.applyPlan}
          reviewLabel={applyCtrl.applyRequest.label}
          busy={applyCtrl.applying}
          error={applyCtrl.applyError}
          onPublish={(keys) => void applyCtrl.handlePublish(keys)}
          onSaveDrafts={applyCtrl.handleSaveDrafts}
          onClose={applyCtrl.closeApply}
        />
      ) : null}
    </section>
  );
}

function ApplyFeedbackBanner({
  feedback,
  busy,
  onUndo,
}: {
  feedback: ApplyFeedback;
  busy: boolean;
  onUndo: () => void;
}) {
  return (
    <div
      className={`flex flex-wrap items-center gap-2 rounded-card border border-outline px-3 py-2 text-xs ${
        feedback.tone === "error" ? "text-error" : "text-success"
      }`}
      role="status"
    >
      <span>{feedback.message}</span>
      {feedback.showWorkoutsLink ? (
        <Link to="/app/workouts" className="font-semibold text-primary hover:underline">
          Open Workouts
        </Link>
      ) : null}
      {feedback.undo ? (
        <button
          type="button"
          className="btn-ghost px-2 py-0.5 text-xs font-medium text-heading"
          disabled={busy}
          onClick={onUndo}
        >
          Undo
        </button>
      ) : null}
    </div>
  );
}

function WeeklyUpdateRow({
  onApply,
}: {
  onApply?: (update: StoredWeeklyUpdate, review: CoachReviewJson) => void;
}) {
  const { week, status, updates, autoRun, setAutoRun, runNow } = useWeeklyCoach();
  const label = coachWeekLabel(week);
  const running = status.phase === "running";
  const hasThisWeek = updates.some((update) => update.weekStart === week.weekStart);
  const tone =
    status.phase === "error" ? "text-error" : status.phase === "done" ? "text-success" : "text-muted";
  return (
    <div className="space-y-2 rounded-card border border-outline p-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="min-w-0">
          <SectionHeader>Weekly update</SectionHeader>
          <p className="text-sm text-muted">
            {hasThisWeek
              ? `The update for ${label} is done.`
              : `Reviews last week (${label}) against the three weeks before it.`}
          </p>
        </div>
        <button type="button" className="btn-ghost border border-outline" disabled={running} onClick={runNow}>
          {running ? "Writing…" : hasThisWeek ? "Write it again" : "Write it now"}
        </button>
      </div>
      {status.phase !== "idle" ? (
        <p className={`text-sm ${tone}`} role="status">
          {status.message}
        </p>
      ) : null}
      <label className="flex items-center gap-2 text-xs text-muted" htmlFor="coach-weekly-auto-run">
        <input
          id="coach-weekly-auto-run"
          type="checkbox"
          checked={autoRun}
          onChange={(event) => setAutoRun(event.target.checked)}
        />
        <FieldLabel>Write weekly update automatically</FieldLabel>
      </label>
      <PastWeeklyUpdates updates={updates} onApply={onApply} />
    </div>
  );
}

const PAST_UPDATES_SHOWN = 6;

/** Saved weekly updates from the relay, newest first; each opens to the full review. */
function PastWeeklyUpdates({
  updates,
  onApply,
}: {
  updates: StoredWeeklyUpdate[];
  onApply?: (update: StoredWeeklyUpdate, review: CoachReviewJson) => void;
}) {
  const [showAll, setShowAll] = useState(false);
  const readable = useMemo(
    () =>
      updates.flatMap((update) => {
        const parsed = parseCoachReviewJson(JSON.stringify(update.payload.review));
        if (!parsed.ok) return [];
        const weekEnd = update.payload.periodEnd || update.weekStart;
        return [{ update, review: parsed.review, label: coachWeekLabel({ weekStart: update.weekStart, weekEnd }) }];
      }),
    [updates],
  );
  if (readable.length === 0) return null;
  const shown = showAll ? readable : readable.slice(0, PAST_UPDATES_SHOWN);
  return (
    <div className="space-y-2 border-t border-outline pt-3">
      <SectionHeader>Past updates</SectionHeader>
      <ul className="space-y-2">
        {shown.map(({ update, review, label }) => (
          <li key={update.dTag}>
            <details className="rounded-card border border-outline p-3">
              <summary className="cursor-pointer text-sm">
                <span className="font-semibold text-heading">{label}</span>
                <span className="text-muted"> · {review.headline}</span>
              </summary>
              <div className="mt-3 space-y-3">
                <ReviewBody review={review} />
                <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-muted">
                  <p>
                    {update.payload.model}
                    {update.payload.generatedAtEpochSeconds
                      ? ` · ${new Date(update.payload.generatedAtEpochSeconds * 1000).toLocaleString()}`
                      : ""}
                  </p>
                  {onApply && review.lifts.length > 0 ? (
                    <button
                      type="button"
                      className="btn-ghost border border-outline px-2 py-1 text-xs font-medium text-heading"
                      onClick={() => onApply(update, review)}
                    >
                      Apply to Workouts…
                    </button>
                  ) : null}
                </div>
              </div>
            </details>
          </li>
        ))}
      </ul>
      {readable.length > PAST_UPDATES_SHOWN ? (
        <button type="button" className="btn-ghost px-2 py-1 text-xs" onClick={() => setShowAll((was) => !was)}>
          {showAll ? "Show fewer" : `Show all ${readable.length}`}
        </button>
      ) : null}
    </div>
  );
}

/** The saved reviews when Maple isn't the coach. */
function OthersReviews({ coach }: { coach: CoachChoice }) {
  const { updates } = useWeeklyCoach();
  const applyCtrl = useCoachTargetApplyController();
  const none = updates.length === 0 && pastReviews(theApp().store).length === 0;
  if (coach === "OFF" && none) return null;
  return (
    <section className="card space-y-4 p-5">
      <div>
        <h3 className="font-semibold text-heading">Coach review</h3>
        <p className="mt-1 text-sm text-muted">
          {coach === "AGENT" ? (
            <>
              Your own agent writes these. What it proposes waits for you in{" "}
              <Link to="/app/approvals" className="font-semibold text-primary">
                Approvals
              </Link>
              .
            </>
          ) : (
            "The coach is off. These are the reviews you already have."
          )}
        </p>
      </div>
      {applyCtrl.applyFeedback ? (
        <ApplyFeedbackBanner
          feedback={applyCtrl.applyFeedback}
          busy={applyCtrl.applying}
          onUndo={() => void applyCtrl.handleUndo()}
        />
      ) : null}
      {none ? <p className="text-sm text-muted">No reviews yet.</p> : null}
      <PastWeeklyUpdates
        updates={updates}
        onApply={
          applyCtrl.workoutCount > 0
            ? (update, parsedReview) =>
                applyCtrl.openApply({
                  review: parsedReview,
                  label: coachWeekLabel({
                    weekStart: update.weekStart,
                    weekEnd: update.payload.periodEnd || update.weekStart,
                  }),
                  reviewUnit: update.payload.weightUnit === "kg" ? "kg" : "lb",
                  liftTargets: update.payload.liftTargets,
                })
            : undefined
        }
      />
      <PastReviews
        onApply={
          applyCtrl.workoutCount > 0
            ? (r) =>
                applyCtrl.openApply({
                  review: r.review,
                  label: r.label,
                  reviewUnit: r.weightUnit ?? "lb",
                  liftTargets: r.liftTargets,
                })
            : undefined
        }
      />
      {applyCtrl.applyPlan && applyCtrl.applyRequest ? (
        <ApplyCoachTargetsModal
          plan={applyCtrl.applyPlan}
          reviewLabel={applyCtrl.applyRequest.label}
          busy={applyCtrl.applying}
          error={applyCtrl.applyError}
          onPublish={(keys) => void applyCtrl.handlePublish(keys)}
          onSaveDrafts={applyCtrl.handleSaveDrafts}
          onClose={applyCtrl.closeApply}
        />
      ) : null}
    </section>
  );
}

/** Reviews saved on this server other than the weekly ones, whoever wrote them. */
function PastReviews({ onApply }: { onApply?: (review: PastReview) => void }) {
  const [showAll, setShowAll] = useState(false);
  const all = pastReviews(theApp().store);
  if (all.length === 0) return null;
  return (
    <div className="space-y-2 border-t border-outline pt-3">
      <SectionHeader>Past reviews</SectionHeader>
      <ul className="space-y-2">
        {(showAll ? all : all.slice(0, PAST_UPDATES_SHOWN)).map((r) => (
          <li key={r.id}>
            <details className="rounded-card border border-outline p-3">
              <summary className="cursor-pointer text-sm">
                <span className="font-semibold text-heading">{r.label}</span>
                <span className="text-muted"> · {r.review.headline}</span>
              </summary>
              <div className="mt-3 space-y-3">
                <ReviewBody review={r.review} />
                <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-muted">
                  <p>{[r.model, r.at && new Date(r.at).toLocaleString()].filter(Boolean).join(" · ")}</p>
                  {onApply && r.review.lifts.length > 0 ? (
                    <button
                      type="button"
                      className="btn-ghost border border-outline px-2 py-1 text-xs font-medium text-heading"
                      onClick={() => onApply(r)}
                    >
                      Apply to Workouts…
                    </button>
                  ) : null}
                </div>
              </div>
            </details>
          </li>
        ))}
      </ul>
      {all.length > PAST_UPDATES_SHOWN ? (
        <button type="button" className="btn-ghost px-2 py-1 text-xs" onClick={() => setShowAll((was) => !was)}>
          {showAll ? "Show fewer" : `Show all ${all.length}`}
        </button>
      ) : null}
    </div>
  );
}

function actionLabel(action: CoachTargetAction): string {
  switch (action) {
    case "progress":
      return "Progress";
    case "add_reps":
      return "Add Reps";
    case "deload":
      return "Deload";
    default:
      return "Hold";
  }
}

function actionClass(action: CoachTargetAction): string {
  switch (action) {
    case "progress":
      return "text-success border-outline";
    case "add_reps":
      return "text-primary border-outline";
    case "deload":
      return "text-amber-600 border-outline";
    default:
      return "text-muted border-outline";
  }
}

export function ReviewBody({ review }: { review: CoachReviewJson }) {
  const chips: { label: string; value: string; tone: string }[] = [
    { label: "Consistency", value: statusLabel(review.status.consistency), tone: review.status.consistency },
    { label: "Progress", value: statusLabel(review.status.progress), tone: review.status.progress },
    { label: "Recovery", value: statusLabel(review.status.recovery), tone: review.status.recovery },
    { label: "Confidence", value: review.confidence, tone: "neutral" },
  ];
  return (
    <div className="space-y-4">
      <p className="text-base font-semibold text-heading">{review.headline}</p>

      <div className="flex flex-wrap gap-2">
        {chips.map((chip) => (
          <span
            key={chip.label}
            className="rounded-pill border border-outline px-3 py-1 text-xs text-heading"
          >
            {chip.label} <span className={`font-semibold ${trendClass(chip.tone)}`}>{chip.value}</span>
          </span>
        ))}
      </div>

      {review.lifts.length > 0 ? (
        <div className="space-y-2">
          <SectionHeader>Next session</SectionHeader>
          <div className="overflow-x-auto">
            <table className="w-full text-left text-sm">
              <thead className="text-xs text-muted">
                <tr className="border-b border-outline">
                  <th className="py-1 pr-3 font-semibold">Lift</th>
                  <th className="py-1 pr-3 font-semibold">Trend</th>
                  <th className="py-1 pr-3 font-semibold">Next</th>
                  <th className="py-1 font-semibold">Why</th>
                </tr>
              </thead>
              <tbody>
                {review.lifts.map((lift, index) => (
                  <tr
                    key={`${lift.name}:${lift.target?.workoutName ?? index}`}
                    className="border-b border-outline align-top last:border-0"
                  >
                    <td className="py-2 pr-3 font-medium text-heading">
                      <span>{lift.name}</span>
                      {lift.target?.workoutName ? (
                        <span className="block text-xs font-normal text-muted">
                          {lift.target.workoutName}
                        </span>
                      ) : null}
                    </td>
                    <td className={`py-2 pr-3 ${trendClass(lift.trend)}`}>{liftTrendLabel(lift.trend)}</td>
                    <td className="whitespace-nowrap py-2 pr-3 tabular-nums text-heading">
                      <span className="inline-flex items-center gap-1.5">
                        <span>{lift.next}</span>
                        {lift.target?.action ? (
                          <span
                            className={`rounded-pill border px-1.5 py-0.5 text-[11px] font-medium leading-none ${actionClass(lift.target.action)}`}
                          >
                            {actionLabel(lift.target.action)}
                          </span>
                        ) : null}
                      </span>
                    </td>
                    <td className="py-2 text-muted">
                      <span>{lift.why}</span>
                      {lift.guardrailNote ? (
                        <span className="mt-0.5 block text-xs italic text-muted">
                          {lift.guardrailNote}
                        </span>
                      ) : null}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      ) : null}

      <div className="space-y-2">
        <SectionHeader>Next week</SectionHeader>
        <ol className="space-y-2">
          {review.nextWeek.map((item, index) => (
            <li key={item.action} className="flex gap-3 text-sm">
              <span className="font-semibold text-primary">{index + 1}</span>
              <div className="min-w-0">
                <p className="text-heading">{item.action}</p>
                {item.why ? <p className="text-muted">{item.why}</p> : null}
              </div>
            </li>
          ))}
        </ol>
      </div>

      {review.bodyWeight ? (
        <p className="text-sm text-heading">
          <span className="font-semibold">Body weight: </span>
          {review.bodyWeight}
        </p>
      ) : null}

      {review.wins.length > 0 || review.watchOuts.length > 0 ? (
        <details className="rounded-card border border-outline p-3">
          <summary className="cursor-pointer text-sm font-semibold text-heading">
            What went well and watch-outs
          </summary>
          <div className="mt-3 grid gap-4 sm:grid-cols-2">
            {review.wins.length > 0 ? (
              <div className="space-y-1">
                <SectionHeader>What went well</SectionHeader>
                <ul className="list-disc space-y-1 pl-5 text-sm text-heading">
                  {review.wins.map((win) => (
                    <li key={win}>{win}</li>
                  ))}
                </ul>
              </div>
            ) : null}
            {review.watchOuts.length > 0 ? (
              <div className="space-y-1">
                <SectionHeader>Watch-outs</SectionHeader>
                <ul className="list-disc space-y-1 pl-5 text-sm text-heading">
                  {review.watchOuts.map((item) => (
                    <li key={item.text}>
                      {item.text}
                      {item.evidence ? <span className="text-muted"> ({item.evidence})</span> : null}
                    </li>
                  ))}
                </ul>
              </div>
            ) : null}
          </div>
        </details>
      ) : null}

      {review.missingData ? <p className="text-xs text-muted">Missing data: {review.missingData}</p> : null}
    </div>
  );
}

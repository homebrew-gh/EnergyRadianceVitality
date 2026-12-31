import { SERVER } from "./backend";
import { onCoachChosen } from "./server/agents";
import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { api, type AiContextLevel } from "./api";
import { buildAnalysisContext } from "./aiContext";
import { invalidateAppDataCache } from "./appDataCache";
import { parseBodyWeightLogs } from "./bodyWeight";
import { runCoachReview } from "./coachReviewRun";
import { buildCoachReviewSyncPayload, COACH_REVIEW_D_TAG, readSendToPhone } from "./coachReviewSync";
import {
  COACH_WEEKLY_CONTEXT_WEEKS,
  COACH_WEEKLY_RETRY_MS,
  coachWeekLabel,
  coachWeeklyDTag,
  coachWeeklyPrompt,
  hasRecentTraining,
  hasWeeklyUpdate,
  lastCompletedWeek,
  readWeeklyAttempt,
  readWeeklyAutoRun,
  todayIso,
  weeklyBundleInput,
  weeklyUpdatesFromRecords,
  writeWeeklyAttempt,
  writeWeeklyAutoRun,
  type CoachWeek,
  type StoredWeeklyUpdate,
} from "./coachWeekly";
import { useEquipment } from "./equipmentData";
import type { TrainingContextBundleInput } from "./trainingContextBundle";
import { useTraining } from "./trainingData";
import { useTrainingHistory } from "./trainingHistoryData";
import { useTrainingProfile } from "./trainingProfileData";
import { buildTrainingSnapshot } from "./trainingSnapshot";
import { useWeightLoadUnit } from "./weightLoadUnit";

export type WeeklyCoachStatus =
  | { phase: "idle" }
  | { phase: "running"; week: CoachWeek; message: string; automatic: boolean }
  | { phase: "done"; week: CoachWeek; message: string; automatic: boolean }
  | { phase: "error"; week: CoachWeek; message: string; automatic: boolean };

type WeeklyCoachContextValue = {
  /** The week a run now would review. */
  week: CoachWeek;
  status: WeeklyCoachStatus;
  updates: StoredWeeklyUpdate[];
  autoRun: boolean;
  setAutoRun: (value: boolean) => void;
  runNow: () => void;
  dismissStatus: () => void;
};

const WeeklyCoachContext = createContext<WeeklyCoachContextValue | null>(null);

/**
 * Writes the weekly coach update the first time the app is open after a week ends, and lets the
 * Progress card run it again. Lives in the app shell so it runs whichever page is open.
 */
export function WeeklyCoachProvider({ children }: { children: ReactNode }) {
  const training = useTraining();
  const { profile, loading: profileLoading } = useTrainingProfile();
  const { gymMembership, equipment, enabledWeightExercisePackIds, loading: equipmentLoading } = useEquipment();
  const history = useTrainingHistory();
  const [weightLoadUnit] = useWeightLoadUnit();
  const [status, setStatus] = useState<WeeklyCoachStatus>({ phase: "idle" });
  const [autoRun, setAutoRunState] = useState(() => readWeeklyAutoRun());
  const [aiEnabled, setAiEnabled] = useState<boolean | null>(null);
  const [modelId, setModelId] = useState("");
  const [contextLevel, setContextLevel] = useState<AiContextLevel>("STANDARD");
  const running = useRef(false);

  const today = todayIso();
  const week = useMemo(() => lastCompletedWeek(today), [today]);

  useEffect(() => {
    let cancelled = false;
    const read = () =>
      void api
        .getAiSettings()
        .then((settings) => {
          if (cancelled) return;
          // Someone else turned the coach on, so nothing of this person's goes until they say so.
          if (settings.can_edit === false) setAutoRunState(readWeeklyAutoRun(false));
          setAiEnabled(settings.enabled && (settings.coach ?? "MAPLE") === "MAPLE");
          setModelId(settings.analysis_model_id);
          setContextLevel(settings.context_level);
        })
        .catch(() => {
          if (!cancelled) setAiEnabled(false);
        });
    read();
    const stop = SERVER ? onCoachChosen(read) : () => undefined;
    return () => {
      cancelled = true;
      stop();
    };
  }, []);

  const { weightLogs, cardioLogs, relayRecords, lastLoadedAt, reload } = history;
  const bodyWeights = useMemo(() => parseBodyWeightLogs(relayRecords), [relayRecords]);

  const activeProgram = useMemo(
    () =>
      training.programMaster.activeProgramId
        ? training.programMaster.programs.find((p) => p.id === training.programMaster.activeProgramId) ?? null
        : null,
    [training.programMaster],
  );

  const bundleInput = useMemo<TrainingContextBundleInput>(
    () => ({
      profile,
      snapshot: buildTrainingSnapshot({
        weightLogs,
        cardioLogs,
        exercises: training.exercises,
        computedAtMs: lastLoadedAt ?? 0,
      }),
      equipment: { gymMembership, equipment, enabledWeightExercisePackIds },
      exercises: training.exercises,
      stretchCatalog: training.stretchCatalog,
      cardioCatalog: training.cardioCatalog,
      workouts: training.workouts,
      weightRoutines: training.routines,
      cardioRoutines: training.cardioRoutines,
      stretchRoutines: training.stretchRoutines,
      weightLogs,
      cardioLogs,
      equipmentUnit: weightLoadUnit,
      bodyWeights,
      wellnessRecords: relayRecords,
      activeProgram,
    }),
    [
      profile,
      weightLogs,
      cardioLogs,
      training.exercises,
      training.stretchCatalog,
      training.cardioCatalog,
      training.workouts,
      training.routines,
      training.cardioRoutines,
      training.stretchRoutines,
      lastLoadedAt,
      gymMembership,
      equipment,
      enabledWeightExercisePackIds,
      weightLoadUnit,
      bodyWeights,
      relayRecords,
      activeProgram,
    ],
  );

  const updates = useMemo(() => weeklyUpdatesFromRecords(relayRecords), [relayRecords]);

  const run = useCallback(
    async (automatic: boolean) => {
      if (running.current) return;
      running.current = true;
      const label = coachWeekLabel(week);
      const set = (phase: "running" | "done" | "error", message: string) =>
        setStatus({ phase, week, message, automatic });
      if (automatic) writeWeeklyAttempt(week.weekStart, Date.now());
      set("running", `Writing your coach update for ${label}…`);
      try {
        const input = weeklyBundleInput(bundleInput, week);
        const priorWeeklyPayload =
          updates.find((u) => u.weekStart < week.weekStart)?.payload ?? null;
        const analysis = buildAnalysisContext(input, {
          contextLevel,
          periodWeeks: COACH_WEEKLY_CONTEXT_WEEKS,
          todayIso: week.weekEnd,
          newDataSince: week.weekStart,
          previousReview: priorWeeklyPayload,
        });
        const result = await runCoachReview({
          context: analysis.context,
          userPrompt: coachWeeklyPrompt(week),
          modelId,
          onStatus: (message) => set("running", `Coach update for ${label}: ${message}`),
        });
        const payload = buildCoachReviewSyncPayload({
          review: result.review,
          exercises: input.exercises,
          generatedAt: new Date(result.generatedAt),
          periodLabel: `Week of ${label}`,
          periodStart: week.weekStart,
          periodEnd: week.weekEnd,
          unit: weightLoadUnit,
          model: result.model,
          promptVersion: result.promptVersion,
          kind: "weekly",
          weekStart: week.weekStart,
          liftMeta: analysis.liftGuardrails,
        });
        const plaintext = JSON.stringify(payload);
        await api.publishAppData({ d_tag: coachWeeklyDTag(week.weekStart), plaintext });
        if (!SERVER && readSendToPhone()) {
          await api.publishAppData({ d_tag: COACH_REVIEW_D_TAG, plaintext });
        }
        invalidateAppDataCache();
        await reload(true);
        set("done", `Your coach update for ${label} is ready${!SERVER && readSendToPhone() ? " and sent to your phone" : ""}.`);
      } catch (err) {
        set(
          "error",
          `The coach update for ${label} failed: ${err instanceof Error ? err.message : "unknown error"}`,
        );
      } finally {
        running.current = false;
      }
    },
    [bundleInput, contextLevel, modelId, reload, week, weightLoadUnit],
  );

  const ready =
    aiEnabled === true &&
    !training.loading &&
    !profileLoading &&
    !equipmentLoading &&
    !history.loading &&
    history.error == null &&
    lastLoadedAt != null;

  useEffect(() => {
    if (!ready || !autoRun || running.current) return;
    if (hasWeeklyUpdate(relayRecords, week.weekStart)) return;
    if (!hasRecentTraining(bundleInput, week)) return;
    const attempted = readWeeklyAttempt(week.weekStart);
    if (attempted != null && Date.now() - attempted < COACH_WEEKLY_RETRY_MS) return;
    void run(true);
  }, [ready, autoRun, relayRecords, week, bundleInput, run]);

  const setAutoRun = useCallback((value: boolean) => {
    writeWeeklyAutoRun(value);
    setAutoRunState(value);
  }, []);

  const value = useMemo<WeeklyCoachContextValue>(
    () => ({
      week,
      status,
      updates,
      autoRun,
      setAutoRun,
      runNow: () => void run(false),
      dismissStatus: () => setStatus({ phase: "idle" }),
    }),
    [week, status, updates, autoRun, setAutoRun, run],
  );

  return <WeeklyCoachContext.Provider value={value}>{children}</WeeklyCoachContext.Provider>;
}

export function useWeeklyCoach(): WeeklyCoachContextValue {
  const value = useContext(WeeklyCoachContext);
  if (!value) throw new Error("useWeeklyCoach must be used inside WeeklyCoachProvider");
  return value;
}

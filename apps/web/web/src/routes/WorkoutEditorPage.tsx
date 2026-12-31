import { useCallback, useEffect, useMemo, useReducer, useRef, useState } from "react";
import { Link, Navigate, useNavigate, useParams } from "react-router-dom";
import clsx from "clsx";
import {
  closestCenter,
  DndContext,
  DragOverlay,
  KeyboardSensor,
  PointerSensor,
  pointerWithin,
  useSensor,
  useSensors,
  type CollisionDetection,
  type DragEndEvent,
  type DragStartEvent,
} from "@dnd-kit/core";
import { SortableContext, sortableKeyboardCoordinates, useSortable, verticalListSortingStrategy } from "@dnd-kit/sortable";
import { CSS } from "@dnd-kit/utilities";
import type { LibraryItemKind } from "../components/LibrarySidebar";
import { WorkoutPreviewCard } from "../components/WorkoutPreviewCard";
import { LibraryPanel } from "../components/workoutEditor/LibraryPanel";
import { SegmentCard, type RowDragData, type SegmentEndDropData } from "../components/workoutEditor/SegmentCard";
import { lastLiftByExercise } from "../lib/lastLift";
import { applyWeight } from "../lib/liftRowFields";
import {
  convertSegmentKind,
  itemLibraryKey,
  moveItem,
  moveItemBetween,
  segmentAcceptsItem,
  swapExercise,
} from "../lib/segmentRows";
import { WorkoutClash } from "../components/workoutEditor/WorkoutClash";
import { SERVER, words } from "../lib/backend";
import { ClashError } from "../lib/server/store";
import { useFreshWorkouts, useWorkoutDrafts } from "../hooks/useWorkoutDrafts";
import { useEquipment } from "../lib/equipmentData";
import { phoneCompatibilityWarnings } from "../lib/phoneCompatibility";
import { emptySegmentForKind, instantiateSegmentTemplate, WORKOUT_SEGMENT_TEMPLATES } from "../lib/segmentTemplates";
import { useTraining } from "../lib/trainingData";
import { useTrainingHistory } from "../lib/trainingHistoryData";
import { buildTrainingSnapshot, snapshotHasData } from "../lib/trainingSnapshot";
import { useTrainingProfile } from "../lib/trainingProfileData";
import { AskCoachModal } from "../components/AskCoachModal";
import { RowMenu } from "../components/workoutEditor/RowMenu";
import { useCoachMode } from "../hooks/useCoachMode";
import { usePendingApprovals } from "../hooks/usePendingApprovals";
import {
  clearAiDraftMeta,
  readAiDraftMeta,
  writeAiDraftMeta,
  type AiDraftMeta,
} from "../lib/aiAuthoring";
import {
  applyCoachTargetToPrescription,
  evaluateBuilderCoachChecks,
  parseLatestCoachReview,
  pickCoachTargetForWorkoutItem,
  resolveCoachTarget,
} from "../lib/coachBuilderSignals";
import type { CoachLiftTarget } from "../lib/coachReviewSync";
import type { TrainingContextBundleInput } from "../lib/trainingContextBundle";
import type { WeightExercisePickerFilter } from "../lib/weightExerciseAvailability";
import { exerciseLabel } from "../lib/weightTraining";
import { useWeightLoadUnit } from "../lib/weightLoadUnit";
import {
  workoutDraftFingerprint,
  workoutPublishStateLabel,
  type WorkoutPublishState,
} from "../lib/workoutDraftStorage";
import {
  canRedo,
  canUndo,
  draftPublishProblem,
  initialWorkoutEditorState,
  withStableIds,
  workoutEditorReducer,
  workoutToPublish,
} from "../lib/workoutEditor";
import {
  applyBaselineLoadsToWorkout,
  applyTargetWeightToPrescription,
  progressionIncrementKg,
  suggestedTargetWeightKg,
} from "../lib/workoutPrescriptionHints";
import { formatWeightLoadNumber, weightLoadUnitSuffix } from "../lib/weightLoadUnit";
import { buildWorkoutPreview, formatDuration, workoutOverviewStats } from "../lib/workoutPreview";
import {
  defaultCardioModeForSegment,
  exerciseSupportsTargetWeight,
  newCardioItem,
  newMobilityItem,
  newWeightItem,
  segmentItems,
  segmentKindLabel,
  segmentLibraryKinds,
  upsertWorkout,
  type WorkoutItem,
  type WorkoutSegment,
  type WorkoutSegmentKind,
} from "../lib/workoutTraining";
import { cardioActivityLabel, stretchLabel } from "../lib/catalog";

const EMPTY_FINGERPRINT = workoutDraftFingerprint("", []);
const UNPUBLISHED_MESSAGE = words(
  "This workout has changes that are not published yet. They stay in this browser, but your phone won't see them until you publish.",
  "This workout has changes that are not saved yet. They are kept as a draft, but your phone won't see them until you save.",
);

/** Segment kinds offered in the outline, lifting first. */
const ADD_SEGMENT_CHOICES: { kind: WorkoutSegmentKind; label: string }[] = [
  { kind: "straight_sets", label: "Straight Sets" },
  { kind: "superset", label: "Superset" },
  { kind: "circuit", label: "Circuit" },
  { kind: "composite", label: "Flow Block" },
  { kind: "cardio", label: "Cardio" },
  { kind: "interval", label: "Intervals" },
  { kind: "mobility", label: "Mobility" },
];

/** A picked item with no segment to go in starts one of the kind it belongs to. */
const SEGMENT_FOR_PICK: Record<LibraryItemKind, WorkoutSegmentKind> = {
  weight: "straight_sets",
  stretch: "mobility",
  cardio: "cardio",
};

const WEIGHT_FILTER_KEY = "erv.builderWeightFilter";

function readWeightFilter(): WeightExercisePickerFilter {
  try {
    return window.localStorage.getItem(WEIGHT_FILTER_KEY) === "HOME_READY" ? "HOME_READY" : "ALL";
  } catch {
    return "ALL";
  }
}

function writeWeightFilter(filter: WeightExercisePickerFilter) {
  try {
    window.localStorage.setItem(WEIGHT_FILTER_KEY, filter);
  } catch {
    // Private windows can refuse storage.
  }
}

const STARTER_SEGMENT_CHOICES: { kind: WorkoutSegmentKind; label: string }[] = [
  { kind: "straight_sets", label: "Straight Sets" },
  { kind: "superset", label: "Superset" },
  { kind: "cardio", label: "Cardio" },
  { kind: "mobility", label: "Mobility" },
];

function formatPublishedAt(epochSeconds: number | undefined): string {
  if (!epochSeconds) return "";
  return new Date(epochSeconds * 1000).toLocaleString(undefined, {
    month: "short",
    day: "numeric",
    hour: "numeric",
    minute: "2-digit",
  });
}

/** Drag data for a segment in the outline. Rows can be dropped on it too, to move them there. */
type OutlineDragData = { type: "segment"; segmentId: string };
type DragData = RowDragData | SegmentEndDropData | OutlineDragData;

function dragData(entry: { data: { current?: unknown } } | null | undefined): DragData | null {
  return (entry?.data.current as DragData | undefined) ?? null;
}

/**
 * Rows land on rows, segment ends or outline segments; segments land only on segments. The
 * pointer decides when it is over something, the nearest target otherwise (and for the keyboard).
 */
const editorCollisions: CollisionDetection = (args) => {
  const activeType = dragData(args.active)?.type;
  const droppableContainers = args.droppableContainers.filter((container) => {
    const type = dragData(container)?.type;
    return activeType === "segment" ? type === "segment" : type != null;
  });
  const narrowed = { ...args, droppableContainers };
  const within = pointerWithin(narrowed);
  if (within.length > 0) return within;
  return closestCenter({
    ...narrowed,
    droppableContainers: droppableContainers.filter((c) => (dragData(c)?.type === "segment") === (activeType === "segment")),
  });
};

function localIsoDate(date = new Date()): string {
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
}

/** One segment in the outline: click to go to it, drag the grip to reorder. */
function OutlineItem({
  segment,
  index,
  active,
  onSelect,
}: {
  segment: WorkoutSegment;
  index: number;
  active: boolean;
  onSelect: () => void;
}) {
  const id = `seg:${segment.id}`;
  const { setNodeRef, attributes, listeners, transform, transition, isDragging, isOver, active: dragging } = useSortable({
    id,
    data: { type: "segment", segmentId: segment.id! } satisfies OutlineDragData,
  });
  const rowOver = isOver && dragData(dragging)?.type === "row";
  return (
    <li
      ref={setNodeRef}
      style={{ transform: CSS.Translate.toString(transform), transition }}
      className={clsx("flex items-stretch gap-0.5 rounded-lg", isDragging ? "opacity-40" : "", rowOver ? "ring-2 ring-[var(--erv-primary)]" : "")}
    >
      <button
        type="button"
        {...attributes}
        {...listeners}
        className="cursor-grab touch-none rounded-lg px-1 text-xs text-muted hover:bg-[var(--erv-surface-variant)] hover:text-heading active:cursor-grabbing"
        aria-label={`Move segment ${index + 1}`}
        title="Drag to reorder, or focus and use Space and the arrow keys"
      >
        ⠿
      </button>
      <button
        type="button"
        className={clsx(
          "min-w-0 flex-1 rounded-lg px-2 py-1.5 text-left text-sm",
          active ? "bg-[var(--erv-primary-container)] font-semibold text-heading" : "text-muted hover:bg-[var(--erv-surface-variant)]",
        )}
        onClick={onSelect}
      >
        <span className="block truncate">
          {index + 1}. {segment.title?.trim() || segmentKindLabel(segment.kind)}
        </span>
        <span className="block text-xs font-normal text-muted">
          {segmentKindLabel(segment.kind)} · {segmentItems(segment).length}
        </span>
      </button>
    </li>
  );
}

function isTypingTarget(target: EventTarget | null): boolean {
  if (!(target instanceof HTMLElement)) return false;
  const tag = target.tagName;
  return tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT" || target.isContentEditable;
}

/** /app/workouts/new: a fresh id, so the new workout has its own address from the start. */
export function NewWorkoutRedirect() {
  const id = useMemo(() => crypto.randomUUID(), []);
  return <Navigate to={`/app/workouts/${id}/edit`} replace state={{ isNew: true }} />;
}

/**
 * The full-width workout editor: one workout at its own address, a fixed top bar with the
 * publish state, an outline of segments, lifting segments as tables, and the library as a
 * slide-over panel.
 */
export function WorkoutEditorPage() {
  const { workoutId = "" } = useParams();
  const {
    workouts,
    workoutVersions,
    exercises,
    catalogs,
    routines,
    stretchRoutines,
    cardioRoutines,
    programMaster,
    loading,
    saving,
    error,
    saveWorkouts,
    reload,
  } = useTraining();
  const activeProgram = useMemo(
    () =>
      programMaster.activeProgramId
        ? programMaster.programs.find((p) => p.id === programMaster.activeProgramId) ?? null
        : null,
    [programMaster],
  );
  const { equipment, gymMembership, enabledWeightExercisePackIds } = useEquipment();
  const { weightLogs, cardioLogs, relayRecords, lastLoadedAt } = useTrainingHistory();
  const [weightLoadUnit] = useWeightLoadUnit();
  const { drafts, updateDrafts, loads, unsent } = useWorkoutDrafts();
  const coachMode = useCoachMode();
  const pendingApprovals = usePendingApprovals();
  useFreshWorkouts(reload);
  const navigate = useNavigate();

  const snapshot = useMemo(
    () => buildTrainingSnapshot({ weightLogs, cardioLogs, exercises, computedAtMs: lastLoadedAt ?? Date.now() }),
    [weightLogs, cardioLogs, exercises, lastLoadedAt],
  );
  const latestCoachReview = useMemo(
    () => parseLatestCoachReview(relayRecords, exercises),
    [relayRecords, exercises],
  );
  const [coachOpen, setCoachOpen] = useState(false);
  const [coachChecksOpen, setCoachChecksOpen] = useState(false);
  const [aiMeta, setAiMeta] = useState<AiDraftMeta | null>(() => readAiDraftMeta(workoutId));
  useEffect(() => {
    setAiMeta(readAiDraftMeta(workoutId));
  }, [workoutId]);


  const published = workouts.find((w) => w.id === workoutId);
  const [editor, dispatch] = useReducer(workoutEditorReducer, undefined, () => initialWorkoutEditorState());
  const { name, segments } = editor.draft;
  const coachTargets = useMemo(() => {
    if (!latestCoachReview || latestCoachReview.isStale || latestCoachReview.targetsByExerciseId.size === 0) {
      return undefined;
    }
    const exerciseById = new Map(exercises.map((e) => [e.id, e]));
    const map = new Map<
      string,
      { target: CoachLiftTarget; weightUnit: "lb" | "kg"; dupMismatch?: boolean; mismatchReason?: string }
    >();
    for (const seg of segments) {
      for (const item of segmentItems(seg)) {
        if (item.type !== "weight") continue;
        const candidates = latestCoachReview.targetsByExerciseId.get(item.exerciseId) ?? [];
        if (candidates.length === 0) continue;
        const ex = exerciseById.get(item.exerciseId);
        const supportsWeight = ex ? exerciseSupportsTargetWeight(ex) : true;
        const match = pickCoachTargetForWorkoutItem({
          candidates,
          workoutName: name,
          prescription: item.prescription,
          supportsWeight,
          weightUnit: latestCoachReview.weightUnit,
        });
        if (match.kind !== "matched") continue;
        map.set(item.id ?? item.exerciseId, {
          target: match.target,
          weightUnit: latestCoachReview.weightUnit,
          ...(match.dupMismatch ? { dupMismatch: true } : {}),
          ...(match.mismatchReason ? { mismatchReason: match.mismatchReason } : {}),
        });
      }
    }
    return map.size > 0 ? map : undefined;
  }, [latestCoachReview, name, segments, exercises]);
  const [baseline, setBaseline] = useState(EMPTY_FINGERPRINT);
  const [loadedId, setLoadedId] = useState<string | null>(null);
  /** The version of the workout that `baseline` is, on ERV's own server. */
  const [baseVersion, setBaseVersion] = useState<number | null>(null);
  const [message, setMessage] = useState<{ tone: "ok" | "error"; text: string } | null>(null);
  const [libraryOpen, setLibraryOpen] = useState(false);
  /** A new workout opens the library beside the name, with the cursor left in the name. */
  const [librarySearchFocus, setLibrarySearchFocus] = useState(true);
  useEffect(() => {
    if (!libraryOpen) setLibrarySearchFocus(true);
  }, [libraryOpen]);
  /** The row whose exercise the library is choosing a replacement for. */
  const [swapTarget, setSwapTarget] = useState<{ segmentId: string; itemId: string } | null>(null);
  useEffect(() => {
    if (!libraryOpen) setSwapTarget(null);
  }, [libraryOpen]);
  const [dragLabel, setDragLabel] = useState<string | null>(null);
  const [previewOpen, setPreviewOpen] = useState(false);
  const [weightFilter, setWeightFilterState] = useState<WeightExercisePickerFilter>(readWeightFilter);
  const setWeightFilter = useCallback((next: WeightExercisePickerFilter) => {
    setWeightFilterState(next);
    writeWeightFilter(next);
  }, []);
  const [collapsedSegments, setCollapsedSegments] = useState<Set<string>>(() => new Set());
  const [publishRequested, setPublishRequested] = useState(false);
  const nameRef = useRef<HTMLInputElement>(null);

  // Open the workout: this browser's draft if there is one, else the published version.
  useEffect(() => {
    if (loadedId === workoutId) return;
    const draft = drafts[workoutId];
    if (!draft && loading) return;
    const source = draft ?? published;
    dispatch({
      type: "load",
      name: source?.name ?? "",
      segments: withStableIds(structuredClone(source?.segments ?? []), workoutId),
    });
    setBaseline(
      published
        ? workoutDraftFingerprint(published.name, withStableIds(structuredClone(published.segments), workoutId))
        : EMPTY_FINGERPRINT,
    );
    setBaseVersion((draft ? draft.baseVersion : workoutVersions[workoutId]) ?? null);
    setCollapsedSegments(new Set());
    setLoadedId(workoutId);
    setMessage(draft && published ? { tone: "ok", text: words("Opened your unpublished changes from this browser.", "Opened your draft of this workout.") } : null);
    if (!source) {
      // Most workouts start from scratch: keep the empty canvas roomy and focus the name first.
      setLibrarySearchFocus(false);
      window.setTimeout(() => nameRef.current?.focus(), 0);
    }
  }, [workoutId, loadedId, drafts, published, workoutVersions, loading]);

  const loaded = loadedId === workoutId;
  const dirty = loaded && workoutDraftFingerprint(name, segments) !== baseline;
  // Unpublished changes are kept in this browser, so moving around the app needs no warning.
  // Closing the tab gets one, as a reminder that the phone does not have them yet.
  useEffect(() => {
    if (!dirty) return;
    if (SERVER && !unsent) return; // The server has the draft.
    const onBeforeUnload = (event: BeforeUnloadEvent) => {
      event.preventDefault();
      event.returnValue = UNPUBLISHED_MESSAGE;
    };
    window.addEventListener("beforeunload", onBeforeUnload);
    return () => window.removeEventListener("beforeunload", onBeforeUnload);
  }, [dirty, unsent]);

  // Keep unpublished changes in this browser; drop the draft once it matches what is published.
  useEffect(() => {
    if (!loaded) return;
    updateDrafts((prev) => {
      if (!dirty) {
        if (!(workoutId in prev)) return prev;
        const next = { ...prev };
        delete next[workoutId];
        return next;
      }
      return { ...prev, [workoutId]: { id: workoutId, name, segments, savedAtMs: Date.now(), baseVersion } };
    });
  }, [loaded, dirty, workoutId, name, segments, baseVersion, updateDrafts]);

  /** Show `source`, as saved in `version`, with nothing changed yet. */
  const showSaved = useCallback(
    (source: { name: string; segments: WorkoutSegment[] } | undefined, version: number | null) => {
      const next = withStableIds(structuredClone(source?.segments ?? []), workoutId);
      dispatch({ type: "load", name: source?.name ?? "", segments: next });
      setBaseline(workoutDraftFingerprint(source?.name ?? "", next));
      setBaseVersion(version);
    },
    [workoutId],
  );

  const version = workoutVersions[workoutId] ?? null;
  // On ERV's own server: the workout was saved somewhere else. An untouched page follows it.
  useEffect(() => {
    if (!SERVER || !loaded || !published || version === baseVersion) return;
    const now = workoutDraftFingerprint(published.name, withStableIds(structuredClone(published.segments), workoutId));
    if (now === workoutDraftFingerprint(name, segments)) {
      setBaseline(now);
      setBaseVersion(version);
    } else if (!dirty) showSaved(published, version);
  }, [loaded, published, version, baseVersion, dirty, name, segments, workoutId, showSaved]);
  // And this draft was carried on in another browser.
  useEffect(() => {
    const draft = drafts[workoutId];
    if (!SERVER || !loaded || !draft) return;
    if (workoutDraftFingerprint(draft.name, draft.segments) === workoutDraftFingerprint(name, segments)) return;
    dispatch({ type: "load", name: draft.name, segments: withStableIds(structuredClone(draft.segments), workoutId) });
    setBaseVersion(draft.baseVersion ?? null);
    // Only when the server's list was read again; the page's own typing is newer than its draft.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [loads]);
  /** Both this draft and the saved workout changed, or the workout was deleted. */
  const clash = SERVER && loaded && !loading && !saving && dirty && version !== baseVersion;

  const publishState: WorkoutPublishState = !published ? "draft" : dirty ? "unpublished_changes" : "published";
  const preview = useMemo(
    () =>
      buildWorkoutPreview(segments, {
        exercises,
        stretchCatalog: catalogs.stretch,
        cardioCatalog: catalogs.cardio,
        cardioRoutines,
      }),
    [segments, exercises, catalogs.stretch, catalogs.cardio, cardioRoutines],
  );
  const overview = useMemo(
    () => workoutOverviewStats(segments, exercises),
    [segments, exercises],
  );
  const warnings = useMemo(
    () => phoneCompatibilityWarnings(segments, { exerciseName: (id) => exerciseLabel(id, exercises) }),
    [segments, exercises],
  );

  const lastLifts = useMemo(() => lastLiftByExercise(weightLogs), [weightLogs]);
  const todayIso = localIsoDate();

  const activeSegment = segments.find((s) => s.id === editor.activeSegmentId) ?? null;
  const swapSegment = swapTarget ? segments.find((s) => s.id === swapTarget.segmentId) ?? null : null;
  const swapItem = swapSegment ? segmentItems(swapSegment).find((item) => item.id === swapTarget?.itemId) ?? null : null;
  const swapping = swapItem && itemLibraryKey(swapItem) ? swapItem : null;
  const swapKind: LibraryItemKind | null =
    swapping?.type === "weight" ? "weight" : swapping?.type === "cardio" ? "cardio" : swapping?.type === "mobility" ? "stretch" : null;
  const libraryKinds: LibraryItemKind[] = swapKind
    ? [swapKind]
    : activeSegment
      ? segmentLibraryKinds(activeSegment.kind)
      : ["weight", "stretch", "cardio"];
  const alreadyInSegment = useMemo(() => {
    const ids = new Set<string>();
    for (const item of activeSegment ? segmentItems(activeSegment) : []) {
      if (item.type === "weight") ids.add(item.exerciseId);
      if (item.type === "mobility") ids.add(item.mobility.catalogId);
      if (item.type === "cardio") ids.add(item.cardio.activity);
    }
    return ids;
  }, [activeSegment]);

  const undo = useCallback(() => {
    // Apply whatever is half-typed in a cell first, so undo takes back that too.
    if (document.activeElement instanceof HTMLElement) document.activeElement.blur();
    dispatch({ type: "undo" });
  }, []);
  const redo = useCallback(() => {
    if (document.activeElement instanceof HTMLElement) document.activeElement.blur();
    dispatch({ type: "redo" });
  }, []);

  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      const mod = event.ctrlKey || event.metaKey;
      const key = event.key.toLowerCase();
      if (mod && !event.altKey && key === "s") {
        event.preventDefault();
        if (document.activeElement instanceof HTMLElement) document.activeElement.blur();
        setPublishRequested(true);
        return;
      }
      if (mod && !event.altKey && (key === "z" || key === "y")) {
        event.preventDefault();
        if (key === "z" && !event.shiftKey) undo();
        else redo();
        return;
      }
      if (!mod && event.key === "/" && !isTypingTarget(event.target)) {
        event.preventDefault();
        setLibraryOpen(true);
        return;
      }
      if (event.key === "Escape") {
        setPreviewOpen(false);
        if (!isTypingTarget(event.target)) setLibraryOpen(false);
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [undo, redo]);

  const updateSegment = (segmentId: string, segment: WorkoutSegment, separate = false) =>
    dispatch({ type: "updateSegment", segmentId, segment, atMs: Date.now(), separate });

  const addSegment = (segment: WorkoutSegment) => {
    dispatch({ type: "addSegment", segment });
    window.setTimeout(
      () => document.getElementById(`segment-${segment.id}`)?.scrollIntoView({ behavior: "smooth", block: "start" }),
      50,
    );
  };

  const toggleSegmentCollapsed = (segmentId: string) =>
    setCollapsedSegments((prev) => {
      const next = new Set(prev);
      if (next.has(segmentId)) next.delete(segmentId);
      else next.add(segmentId);
      return next;
    });

  const selectSegment = (segmentId: string | undefined, scroll = false) => {
    if (!segmentId) return;
    if (segmentId !== editor.activeSegmentId) dispatch({ type: "selectSegment", segmentId });
    if (scroll) {
      setCollapsedSegments((prev) => {
        if (!prev.has(segmentId)) return prev;
        const next = new Set(prev);
        next.delete(segmentId);
        return next;
      });
      window.setTimeout(
        () => document.getElementById(`segment-${segmentId}`)?.scrollIntoView({ behavior: "smooth", block: "start" }),
        0,
      );
    }
  };

  const pickIntoSegment = (
    targetSegment: WorkoutSegment | null,
    kind: LibraryItemKind,
    id: string,
  ): string | null => {
    const exercise = exercises.find((ex) => ex.id === id) ?? null;
    const target = targetSegment ?? emptySegmentForKind(SEGMENT_FOR_PICK[kind]);
    const items = segmentItems(target);
    if (kind === "weight") {
      if (items.some((item) => item.type === "weight" && item.exerciseId === id)) {
        return `${exercise?.name ?? "That exercise"} is already in this segment. Add sets to it there.`;
      }
    }
    if (kind === "stretch" && items.some((item) => item.type === "mobility" && item.mobility.catalogId === id)) {
      return "That stretch is already in this segment.";
    }
    if (kind === "cardio" && items.some((item) => item.type === "cardio" && item.cardio.activity === id)) {
      return "That activity is already in this segment.";
    }
    let item;
    if (kind === "weight") {
      item = newWeightItem(id, target.kind, exercise);
      const suggested = suggestedTargetWeightKg(id, snapshot, 0, weightLoadUnit);
      if (suggested != null) item.prescription = applyTargetWeightToPrescription(item.prescription, suggested);
    } else if (kind === "stretch") {
      item = newMobilityItem(id);
    } else {
      item = newCardioItem(id, defaultCardioModeForSegment(target.kind));
    }
    const next = { ...target, items: [...items, item] };
    if (targetSegment?.id) updateSegment(targetSegment.id, next, true);
    else addSegment(next);
    return null;
  };

  /** Add a library pick to the selected segment, or start a segment for it. Returns why not, if not. */
  const onPick = (kind: LibraryItemKind, id: string): string | null => {
    const exercise = exercises.find((ex) => ex.id === id) ?? null;
    if (swapping?.id && swapSegment?.id) {
      const pickKey = kind === "stretch" ? `stretch:${id}` : `${kind}:${id}`;
      if (pickKey === itemLibraryKey(swapping)) return "That is already in this row.";
      if (segmentItems(swapSegment).some((item) => itemLibraryKey(item) === pickKey)) {
        return "That is already in this segment.";
      }
      let replacement: WorkoutItem;
      if (swapping.type === "weight") {
        // Sets, reps and rest carry over; the weight is the new exercise's own, or blank.
        const suggested = suggestedTargetWeightKg(id, snapshot, 0, weightLoadUnit);
        const blank = applyWeight(swapping.prescription ?? {}, "", weightLoadUnit);
        const prescription = suggested != null ? applyTargetWeightToPrescription(blank, suggested) : blank;
        replacement = { ...swapExercise(swapping, id, exercise?.name?.trim() || null), prescription };
      } else if (swapping.type === "cardio") {
        // Same minutes, rounds and heart rate on a different activity.
        replacement = { ...swapping, title: null, cardio: { ...swapping.cardio, activity: id } };
      } else if (swapping.type === "mobility") {
        replacement = { ...swapping, title: null, mobility: { ...swapping.mobility, catalogId: id } };
      } else {
        return null;
      }
      const segmentId = swapSegment.id;
      const itemId = swapping.id;
      dispatch({
        type: "editSegments",
        edit: (list) =>
          list.map((s) =>
            s.id === segmentId ? { ...s, items: segmentItems(s).map((item) => (item.id === itemId ? replacement : item)) } : s,
          ),
      });
      setLibraryOpen(false);
      return null;
    }
    return pickIntoSegment(activeSegment, kind, id);
  };

  const sensors = useSensors(
    useSensor(PointerSensor, { activationConstraint: { distance: 4 } }),
    useSensor(KeyboardSensor, { coordinateGetter: sortableKeyboardCoordinates }),
  );

  const rowLabel = (segmentId: string, itemId: string): string => {
    const item = segmentItems(segments.find((s) => s.id === segmentId) ?? { kind: "straight_sets", items: [] }).find(
      (i) => i.id === itemId,
    );
    if (!item) return "Row";
    if (item.type === "weight") return item.title?.trim() || exerciseLabel(item.exerciseId, exercises);
    if (item.type === "cardio") return item.title?.trim() || cardioActivityLabel(item.cardio.activity, catalogs.cardio);
    if (item.type === "mobility") return item.title?.trim() || stretchLabel(item.mobility.catalogId, catalogs.stretch);
    return item.type === "rest" ? "Rest" : item.type === "note" ? "Note" : "Item";
  };

  const onDragStart = ({ active }: DragStartEvent) => {
    const data = dragData(active);
    if (data?.type === "row") setDragLabel(rowLabel(data.segmentId, data.itemId));
    else if (data?.type === "segment") {
      const segment = segments.find((s) => s.id === data.segmentId);
      setDragLabel(segment ? segment.title?.trim() || segmentKindLabel(segment.kind) : "Segment");
    }
  };

  const onDragEnd = ({ active, over }: DragEndEvent) => {
    setDragLabel(null);
    const from = dragData(active);
    const to = dragData(over);
    if (!from || !to) return;
    if (from.type === "segment") {
      if (to.type !== "segment") return;
      const a = segments.findIndex((s) => s.id === from.segmentId);
      const b = segments.findIndex((s) => s.id === to.segmentId);
      if (a >= 0 && b >= 0 && a !== b) dispatch({ type: "moveSegment", from: a, to: b });
      return;
    }
    if (from.type !== "row") return;
    const target = segments.find((s) => s.id === to.segmentId);
    if (!target?.id) return;
    const sameSegment = to.segmentId === from.segmentId;
    if (!sameSegment) {
      const moving = segmentItems(segments.find((s) => s.id === from.segmentId) ?? target).find((i) => i.id === from.itemId);
      if (!moving) return;
      if (!segmentAcceptsItem(target, moving)) {
        setMessage({
          tone: "error",
          text: `A ${segmentKindLabel(target.kind)} segment can't hold that row. Lifts go in lifting segments or a flow block, cardio in cardio or interval segments, stretches in mobility.`,
        });
        return;
      }
      const key = itemLibraryKey(moving);
      if (key && segmentItems(target).some((i) => itemLibraryKey(i) === key)) {
        setMessage({ tone: "error", text: `${rowLabel(from.segmentId, from.itemId)} is already in that segment.` });
        return;
      }
    }
    if (to.type === "row" && to.itemId === from.itemId) return;
    dispatch({
      type: "editSegments",
      edit: (list) => {
        const source = list.find((s) => s.id === from.segmentId);
        const dest = list.find((s) => s.id === to.segmentId);
        if (!source || !dest) return list;
        const fromIndex = segmentItems(source).findIndex((i) => i.id === from.itemId);
        if (fromIndex < 0) return list;
        const destItems = segmentItems(dest);
        const overIndex = to.type === "row" ? destItems.findIndex((i) => i.id === to.itemId) : destItems.length;
        if (source === dest) {
          const next = moveItem(source, fromIndex, Math.min(overIndex, destItems.length - 1));
          return next === source ? list : list.map((s) => (s === source ? next : s));
        }
        const moved = moveItemBetween(source, fromIndex, dest, overIndex);
        if (!moved) return list;
        return list.map((s) => (s === source ? moved.source : s === dest ? moved.target : s));
      },
    });
    if (!sameSegment) selectSegment(target.id);
  };

  const publish = async () => {
    setMessage(null);
    const problem = draftPublishProblem(editor.draft);
    if (problem) {
      setMessage({ tone: "error", text: problem });
      return;
    }
    const workout = workoutToPublish(editor.draft, workoutId, published, Math.floor(Date.now() / 1000));
    try {
      await saveWorkouts(upsertWorkout(workouts, workout));
      clearAiDraftMeta(workoutId);
      setAiMeta(null);
      // The saved version becomes known with the reload; until then nothing here clashes with it.
      setBaseVersion(null);
      dispatch({ type: "load", name: workout.name, segments: workout.segments });
      setBaseline(workoutDraftFingerprint(workout.name, workout.segments));
      setMessage({
        tone: "ok",
        text: published
          ? words("Published your changes. Your phone gets them on its next sync.", "Saved your changes.")
          : words("Published. Your phone gets this workout on its next sync.", "Saved."),
      });
    } catch (err) {
      if (err instanceof ClashError) {
        // Read both, and let the person choose below.
        await reload(true);
        return;
      }
      setMessage({ tone: "error", text: err instanceof Error ? err.message : words("Publishing failed.", "Saving failed.") });
    }
  };

  useEffect(() => {
    if (!publishRequested) return;
    setPublishRequested(false);
    if (loaded && !saving && !clash) {
      void publish();
    }
  });

  const useTheirs = () => {
    showSaved(published, version);
    clearAiDraftMeta(workoutId);
    setAiMeta(null);
    setMessage({ tone: "ok", text: "Showing the saved version. Your changes were dropped." });
    if (published) return;
    updateDrafts((prev) => {
      const { [workoutId]: _, ...rest } = prev;
      return rest;
    });
    navigate("/app/workouts");
  };
  /** Mine goes on as a draft of a new workout, and this one shows what was saved. */
  const keepBoth = () => {
    const id = crypto.randomUUID();
    const mine = { id, name: `${name.trim() || "Untitled workout"} (my version)`, segments, savedAtMs: Date.now() };
    updateDrafts(({ [workoutId]: _, ...rest }) => ({ ...rest, [id]: mine }));
    showSaved(published, version);
    navigate(`/app/workouts/${id}/edit`);
  };

  // Fill weights from training history, as one undo step.
  const { profile } = useTrainingProfile();
  const hasBaseline = snapshotHasData(snapshot);
  const progressIncrement = progressionIncrementKg(profile.progressionStyle, weightLoadUnit);
  const progressIncrementLabel = `+${formatWeightLoadNumber(progressIncrement, weightLoadUnit)} ${weightLoadUnitSuffix(weightLoadUnit)}`;
  const applyBaseline = (incrementKg: number) => {
    const updated = applyBaselineLoadsToWorkout({ id: workoutId, name, segments }, snapshot, incrementKg, weightLoadUnit);
    dispatch({ type: "replaceSegments", segments: updated.segments });
    setMessage({
      tone: "ok",
      text:
        incrementKg > 0
          ? `Filled weights from your training history, ${progressIncrementLabel}. Ctrl+Z undoes it.`
          : "Filled weights from your training history. Ctrl+Z undoes it.",
    });
  };

  const applyCoachTargets = () => {
    if (!coachTargets) return;
    let applied = 0;
    let skippedDup = 0;
    const nextSegments = segments.map((seg) => ({
      ...seg,
      items: segmentItems(seg).map((item) => {
        if (item.type !== "weight") return item;
        const entry =
          coachTargets.get(item.id ?? item.exerciseId) ?? coachTargets.get(item.exerciseId);
        if (!entry) return item;
        if (entry.dupMismatch) {
          skippedDup += 1;
          return item;
        }
        const raw = resolveCoachTarget(entry.target, entry.weightUnit);
        if (!raw) return item;
        const ex = exercises.find((e) => e.id === item.exerciseId);
        const supportsWeight = ex ? exerciseSupportsTargetWeight(ex) : true;
        const parsed = supportsWeight
          ? raw
          : raw.targetReps != null || raw.setCount != null || raw.durationSeconds != null
            ? { ...raw, weightKg: null }
            : null;
        if (!parsed) return item;
        applied += 1;
        return {
          ...item,
          prescription: applyCoachTargetToPrescription(item.prescription, parsed, weightLoadUnit),
        };
      }),
    }));
    if (applied > 0) {
      dispatch({ type: "replaceSegments", segments: nextSegments });
      const skipNote =
        skippedDup > 0
          ? ` Skipped ${skippedDup} ${skippedDup === 1 ? "lift" : "lifts"} whose target differs from this workout.`
          : "";
      setMessage({
        tone: "ok",
        text: `Applied coach targets to ${applied} ${applied === 1 ? "lift" : "lifts"}.${skipNote} Ctrl+Z undoes it.`,
      });
    } else if (skippedDup > 0) {
      setMessage({
        tone: "error",
        text: `Skipped ${skippedDup} ${skippedDup === 1 ? "lift" : "lifts"} because the target does not match this workout's rep/load scheme. Use inline Apply if you want to override.`,
      });
    }
  };

  const coachChecks = useMemo(
    () =>
      segments.length === 0
        ? { errors: [], warnings: [] }
        : evaluateBuilderCoachChecks(
            { id: workoutId, name: name.trim() || "Untitled", segments },
            {
              exercises,
              stretchCatalog: catalogs.stretch,
              cardioCatalog: catalogs.cardio,
              cardioRoutines,
              equipment,
              gymMembership,
              enabledWeightExercisePackIds,
              profile,
            },
          ),
    [
      workoutId,
      name,
      segments,
      exercises,
      catalogs.stretch,
      catalogs.cardio,
      cardioRoutines,
      equipment,
      gymMembership,
      enabledWeightExercisePackIds,
      profile,
    ],
  );
  const coachIssueCount = coachChecks.errors.length + coachChecks.warnings.length;
  const hasCoachLiftMatch = useMemo(
    () =>
      Boolean(
        coachTargets &&
          segments.some((seg) =>
            segmentItems(seg).some(
              (item) =>
                item.type === "weight" &&
                (coachTargets.has(item.id ?? item.exerciseId) || coachTargets.has(item.exerciseId)),
            ),
          ),
      ),
    [coachTargets, segments],
  );
  const bundleInput = useMemo<TrainingContextBundleInput>(
    () => ({
      profile,
      snapshot,
      equipment: { gymMembership, equipment, enabledWeightExercisePackIds },
      exercises,
      stretchCatalog: catalogs.stretch,
      cardioCatalog: catalogs.cardio,
      workouts,
      weightRoutines: routines,
      cardioRoutines,
      stretchRoutines,
      weightLogs,
      cardioLogs,
      equipmentUnit: weightLoadUnit,
      wellnessRecords: relayRecords,
      activeProgram,
    }),
    [
      profile,
      snapshot,
      gymMembership,
      equipment,
      enabledWeightExercisePackIds,
      exercises,
      catalogs.stretch,
      catalogs.cardio,
      workouts,
      routines,
      cardioRoutines,
      stretchRoutines,
      weightLogs,
      cardioLogs,
      weightLoadUnit,
      relayRecords,
      activeProgram,
    ],
  );
  const showCoachButton = coachMode.mapleEnabled || (SERVER && coachMode.coach === "AGENT");
  const coachButtonLabel = coachMode.coach === "AGENT" && SERVER ? "Ask Agent" : "Suggest Changes";
  const hasPendingAgentProposal = SERVER && pendingApprovals.workoutTargetAppIds.includes(workoutId);

  const discard = () => {
    const what = published ? words("Go back to the published version?", "Go back to the saved version?") : words("Delete this workout? It was never published.", "Delete this workout? It was never saved.");
    if (!window.confirm(`${what} Your ${words("unpublished", "unsaved")} changes are thrown away.`)) return;
    clearAiDraftMeta(workoutId);
    setAiMeta(null);
    dispatch({
      type: "load",
      name: published?.name ?? "",
      segments: withStableIds(structuredClone(published?.segments ?? []), workoutId),
    });
    if (!published) {
      // Nothing left of a workout that was never published: drop it and go back to the list.
      updateDrafts((prev) => {
        if (!(workoutId in prev)) return prev;
        const next = { ...prev };
        delete next[workoutId];
        return next;
      });
      navigate("/app/workouts");
      return;
    }
    setMessage({ tone: "ok", text: words("Back to the published version.", "Back to the saved version.") });
  };

  const stateChip =
    publishState === "published"
      ? "bg-[var(--erv-primary-container)] text-heading"
      : "border border-[var(--erv-error)] text-[var(--erv-error)]";
  const stateDetail =
    publishState === "published"
      ? `${words("Published", "Saved")} ${formatPublishedAt(published?.lastModifiedEpochSeconds)}`
      : publishState === "unpublished_changes"
        ? unsent
          ? "Kept in this browser until the server can be reached"
          : words("Your phone still has the older version", "Kept as a draft until you save")
        : unsent
          ? "Kept in this browser until the server can be reached"
          : words("Not on your phone yet", "Kept as a draft until you save");

  return (
    <div className={clsx("space-y-5", libraryOpen ? "xl:pr-[24rem]" : "")}>
      <div className="sticky top-0 z-20 -mx-4 -mt-5 border-b border-[var(--erv-outline-variant)] bg-[var(--erv-bg)]/95 px-4 py-3 backdrop-blur md:-mx-6 md:px-6">
        <div className="flex flex-wrap items-center gap-3">
          <Link to="/app/workouts" className="text-sm text-muted hover:text-heading">
            ← Workouts
          </Link>
          <input
            ref={nameRef}
            className="min-w-[12rem] flex-1 rounded-lg border border-transparent bg-transparent px-2 py-1 text-xl font-bold text-heading hover:border-[var(--erv-outline-variant)] focus:border-[var(--erv-primary)] focus:outline-none"
            value={name}
            placeholder="Name this workout"
            aria-label="Workout name"
            onChange={(e) => dispatch({ type: "rename", name: e.target.value, atMs: Date.now() })}
          />
          <button
            type="button"
            className="btn-primary text-sm"
            onClick={() => void publish()}
            disabled={saving || !loaded || clash}
            title={`${words("Publish", "Save")} (Ctrl+S)`}
          >
            {saving ? words("Publishing…", "Saving…") : published ? words("Publish Changes", "Save Changes") : words("Publish", "Save")}
          </button>
        </div>
        <div className="mt-2 flex flex-wrap items-center gap-2 text-xs">
          <span className={clsx("rounded-pill px-2 py-0.5 font-semibold", stateChip)}>{workoutPublishStateLabel(publishState)}</span>
          <span className={publishState === "published" ? "text-muted" : "text-[var(--erv-error)]"}>{stateDetail}</span>
          <span className="text-muted">·</span>
          <span className="text-muted">About {formatDuration(preview.estimatedSeconds)}</span>
          {overview.workingSets > 0 ? (
            <>
              <span className="text-muted">·</span>
              <span className="text-muted tabular-nums">
                {overview.workingSets} working {overview.workingSets === 1 ? "set" : "sets"}
                {overview.warmupSets > 0
                  ? ` · ${overview.warmupSets} warm-up${overview.warmupSets === 1 ? "" : "s"}`
                  : ""}
              </span>
            </>
          ) : null}
          {overview.muscleGroups.length > 0 ? (
            <span
              className="rounded-pill bg-[var(--erv-surface-variant)] px-2 py-0.5 text-muted"
              title={overview.muscleGroups.join(", ")}
            >
              {overview.muscleGroups.slice(0, 3).join(" · ")}
              {overview.muscleGroups.length > 3 ? ` +${overview.muscleGroups.length - 3}` : ""}
            </span>
          ) : null}
          {warnings.length > 0 ? (
            <button
              type="button"
              className="rounded-pill border border-[var(--erv-error)] px-2 py-0.5 font-semibold text-[var(--erv-error)]"
              onClick={() => {
                const first = warnings[0]!;
                selectSegment(segments[first.segmentIndex]?.id, true);
              }}
              title={warnings.map((w) => w.message).join("\n")}
            >
              Phone Check: {warnings.length}
            </button>
          ) : (
            <span className="rounded-pill bg-[var(--erv-surface-variant)] px-2 py-0.5 text-muted">Phone Check OK</span>
          )}
          {coachIssueCount > 0 ? (
            <button
              type="button"
              className="rounded-pill border border-amber-500/70 bg-amber-500/10 px-2 py-0.5 font-semibold text-heading"
              onClick={() => setCoachChecksOpen((v) => !v)}
              title="Toggle live equipment, movement, and duration checks"
            >
              Coach Check: {coachIssueCount}
            </button>
          ) : null}
          <div className="ml-auto flex flex-wrap items-center gap-2">
            <button type="button" className="btn-ghost px-3 py-1 text-xs" onClick={undo} disabled={!canUndo(editor)} title="Undo (Ctrl+Z)">
              Undo
            </button>
            <button type="button" className="btn-ghost px-3 py-1 text-xs" onClick={redo} disabled={!canRedo(editor)} title="Redo (Ctrl+Shift+Z)">
              Redo
            </button>
            {(hasBaseline || hasCoachLiftMatch) && segments.some((segment) => segmentItems(segment).some((item) => item.type === "weight")) ? (
              <RowMenu
                label="Fill in weights"
                buttonText="Loads"
                buttonClassName="btn-ghost px-3 py-1 text-xs"
                actions={[
                  ...(hasCoachLiftMatch
                    ? [{ label: "Use Coach Targets", onSelect: applyCoachTargets }]
                    : []),
                  ...(hasBaseline
                    ? [
                        { label: "Use Baseline Loads", onSelect: () => applyBaseline(0) },
                        { label: `Baseline + Progress (${progressIncrementLabel})`, onSelect: () => applyBaseline(progressIncrement) },
                      ]
                    : []),
                ]}
              />
            ) : null}
            {showCoachButton ? (
              <button
                type="button"
                className="btn-ghost px-3 py-1 text-xs"
                onClick={() => setCoachOpen(true)}
                disabled={!loaded}
              >
                {coachButtonLabel}
              </button>
            ) : null}
            {dirty ? (
              <button type="button" className="btn-ghost px-3 py-1 text-xs" onClick={discard}>
                {published ? "Discard Changes" : "Delete Draft"}
              </button>
            ) : null}
            <button type="button" className="btn-ghost px-3 py-1 text-xs" onClick={() => setPreviewOpen(true)}>
              Preview
            </button>
            <button type="button" className="btn-ghost px-3 py-1 text-xs" onClick={() => setLibraryOpen((v) => !v)} title="Library (/)">
              Library
            </button>
          </div>
        </div>
        {message ? (
          <p className={clsx("mt-2 text-sm", message.tone === "error" ? "text-[var(--erv-error)]" : "text-muted")} role="status">
            {message.text}
          </p>
        ) : null}
        {error && !clash ? <p className="mt-2 text-sm text-[var(--erv-error)]">{error}</p> : null}
      </div>

      {hasPendingAgentProposal ? (
        <div
          className="card flex flex-wrap items-center justify-between gap-3 border-l-4 border-[var(--erv-primary)] px-4 py-3 text-sm"
          role="status"
        >
          <span>Your agent has a pending proposal for this workout. Reviewing it first avoids version conflicts.</span>
          <Link to="/app/approvals" className="btn-ghost text-xs">
            Review in Approvals
          </Link>
        </div>
      ) : null}

      {aiMeta ? (
        <div className="card flex flex-wrap items-start justify-between gap-3 border-l-4 border-[var(--erv-primary)] px-4 py-3 text-sm">
          <div className="min-w-0 space-y-1">
            <p className="font-semibold text-heading">
              AI Draft · {aiMeta.sourceLabel}
            </p>
            <p className="text-xs text-muted">
              Generated by {aiMeta.modelId}
              {aiMeta.promptVersion ? ` · Prompt ${aiMeta.promptVersion}` : ""}. Review before {words("publishing", "saving")}.
            </p>
            {aiMeta.rationale && aiMeta.rationale.length > 0 ? (
              <ul className="list-disc pl-5 text-xs text-muted">
                {aiMeta.rationale.map((line, i) => (
                  <li key={i}>{line}</li>
                ))}
              </ul>
            ) : null}
          </div>
          <button
            type="button"
            className="btn-ghost px-2 py-1 text-xs"
            onClick={() => {
              clearAiDraftMeta(workoutId);
              setAiMeta(null);
            }}
          >
            Dismiss
          </button>
        </div>
      ) : null}

      {coachChecksOpen && coachIssueCount > 0 ? (
        <div className="card space-y-2 border-l-4 border-amber-500 p-4 text-xs">
          <div className="flex items-center justify-between">
            <p className="font-semibold text-heading">Coach Check</p>
            <button type="button" className="btn-ghost px-2 py-0.5 text-xs" onClick={() => setCoachChecksOpen(false)}>
              Close
            </button>
          </div>
          <ul className="list-disc space-y-1 pl-5 text-muted">
            {coachChecks.errors.map((issue, i) => (
              <li key={`err-${i}`} className="text-error">
                {issue.path ? <span className="font-mono">{issue.path}: </span> : null}
                {issue.message}
              </li>
            ))}
            {coachChecks.warnings.map((issue, i) => (
              <li key={`warn-${i}`}>
                {issue.path ? <span className="font-mono">{issue.path}: </span> : null}
                {issue.message}
              </li>
            ))}
          </ul>
        </div>
      ) : null}

      {latestCoachReview && !latestCoachReview.isStale && (latestCoachReview.headline || latestCoachReview.nextWeek.length > 0) ? (
        <details className="card px-4 py-3 text-sm">
          <summary className="cursor-pointer font-medium text-heading">
            Latest Coach Review
            <span className="ml-2 text-xs font-normal text-muted">
              {latestCoachReview.periodLabel}
              {latestCoachReview.model ? ` · ${latestCoachReview.model}` : ""}
            </span>
          </summary>
          <div className="mt-2 space-y-2 text-xs">
            {latestCoachReview.headline ? <p className="text-heading">{latestCoachReview.headline}</p> : null}
            {latestCoachReview.nextWeek.length > 0 ? (
              <ul className="list-disc space-y-0.5 pl-5 text-muted">
                {latestCoachReview.nextWeek.map((item, idx) => (
                  <li key={idx}>
                    <span className="font-medium text-heading">{item.action}</span>
                    {item.why ? ` — ${item.why}` : ""}
                  </li>
                ))}
              </ul>
            ) : null}
          </div>
        </details>
      ) : null}

      {clash ? (
        <WorkoutClash
          mine={{ name, segments }}
          theirs={published ?? null}
          exercises={exercises}
          stretchCatalog={catalogs.stretch}
          cardioCatalog={catalogs.cardio}
          cardioRoutines={cardioRoutines}
          weightLoadUnit={weightLoadUnit}
          onKeepMine={() => void publish()}
          onUseTheirs={useTheirs}
          onKeepBoth={keepBoth}
        />
      ) : null}

      {!loaded ? (
        <p className="text-sm text-muted">Loading workout…</p>
      ) : (
        <DndContext
          sensors={sensors}
          collisionDetection={editorCollisions}
          onDragStart={onDragStart}
          onDragEnd={onDragEnd}
          onDragCancel={() => setDragLabel(null)}
        >
        <div className="grid gap-5 lg:grid-cols-[12rem_minmax(0,1fr)]">
          <nav className="space-y-4 lg:sticky lg:top-32 lg:self-start" aria-label="Workout outline">
            {segments.length > 0 ? (
              <div className="space-y-1">
                {segments.length > 1 ? (
                  <div className="flex justify-end px-1">
                    <button
                      type="button"
                      className="text-xs text-muted hover:text-heading"
                      onClick={() => {
                        const allCollapsed = segments.every((s) => s.id && collapsedSegments.has(s.id));
                        if (allCollapsed) {
                          setCollapsedSegments(new Set());
                        } else {
                          setCollapsedSegments(new Set(segments.map((s) => s.id!).filter(Boolean)));
                        }
                      }}
                    >
                      {segments.every((s) => s.id && collapsedSegments.has(s.id)) ? "Expand All" : "Collapse All"}
                    </button>
                  </div>
                ) : null}
                <SortableContext items={segments.map((segment) => `seg:${segment.id}`)} strategy={verticalListSortingStrategy}>
                  <ol className="space-y-1">
                    {segments.map((segment, index) => (
                      <OutlineItem
                        key={segment.id}
                        segment={segment}
                        index={index}
                        active={segment.id === editor.activeSegmentId}
                        onSelect={() => selectSegment(segment.id, true)}
                      />
                    ))}
                  </ol>
                </SortableContext>
              </div>
            ) : null}
            <div className="space-y-1">
              <p className="px-2 text-xs font-semibold text-muted">Add Segment</p>
              {ADD_SEGMENT_CHOICES.map((choice) => (
                <button
                  key={choice.kind}
                  type="button"
                  className="block w-full rounded-lg px-2 py-1 text-left text-sm text-muted hover:bg-[var(--erv-surface-variant)] hover:text-heading"
                  onClick={() => addSegment(emptySegmentForKind(choice.kind))}
                >
                  + {choice.label}
                </button>
              ))}
              <select
                className="input mt-1 py-1 text-xs"
                value=""
                aria-label="Add a template"
                onChange={(e) => {
                  const template = WORKOUT_SEGMENT_TEMPLATES.find((t) => t.id === e.target.value);
                  if (template) addSegment(instantiateSegmentTemplate(template));
                }}
              >
                <option value="">+ From a template…</option>
                {WORKOUT_SEGMENT_TEMPLATES.map((t) => (
                  <option key={t.id} value={t.id}>
                    {t.label}
                  </option>
                ))}
              </select>
            </div>
          </nav>

          <div className="min-w-0 space-y-4">
            {segments.length === 0 ? (
              <div className="card space-y-4 p-6">
                <div className="space-y-1">
                  <p className="font-semibold text-heading">Start building your workout</p>
                  <p className="text-sm text-muted">
                    Add a segment below to type exercises right in place, or open the library to browse and filter by
                    muscle group or equipment.
                  </p>
                </div>
                <div className="flex flex-wrap gap-2">
                  {STARTER_SEGMENT_CHOICES.map((choice) => (
                    <button
                      key={choice.kind}
                      type="button"
                      className="btn-ghost text-sm"
                      onClick={() => addSegment(emptySegmentForKind(choice.kind))}
                    >
                      + {choice.label}
                    </button>
                  ))}
                  <button type="button" className="btn-primary text-sm" onClick={() => setLibraryOpen(true)}>
                    Open the Library
                  </button>
                </div>
              </div>
            ) : null}
            {segments.map((segment, index) => {
              const segmentId = segment.id!;
              const segmentWarnings = warnings.filter((w) => w.segmentIndex === index);
              const moveUp = index > 0 ? () => dispatch({ type: "moveSegment", from: index, to: index - 1 }) : undefined;
              const moveDown =
                index < segments.length - 1 ? () => dispatch({ type: "moveSegment", from: index, to: index + 1 }) : undefined;
              return (
                <SegmentCard
                  key={segmentId}
                  segment={segment}
                  position={index + 1}
                  active={segmentId === editor.activeSegmentId}
                  collapsed={collapsedSegments.has(segmentId)}
                  onToggleCollapsed={() => toggleSegmentCollapsed(segmentId)}
                  estimatedSeconds={preview.segments[index]?.estimatedSeconds}
                  exercises={exercises}
                  snapshot={snapshot}
                  weightLoadUnit={weightLoadUnit}
                  warnings={segmentWarnings}
                  onSelect={() => selectSegment(segmentId)}
                  onChange={(next, separate) => updateSegment(segmentId, next, separate)}
                  onRemove={() => dispatch({ type: "removeSegment", segmentId })}
                  onDuplicate={() =>
                    dispatch({
                      type: "duplicateSegment",
                      segmentId,
                      newSegmentId: crypto.randomUUID(),
                    })
                  }
                  onConvertKind={(nextKind) => {
                    const converted = convertSegmentKind(segment, nextKind);
                    if (converted !== segment) updateSegment(segmentId, converted, true);
                  }}
                  onMoveUp={moveUp}
                  onMoveDown={moveDown}
                  onOpenLibrary={() => {
                    selectSegment(segmentId);
                    setSwapTarget(null);
                    setLibraryOpen(true);
                  }}
                  onEdit={(edit) =>
                    dispatch({ type: "editSegments", edit: (list) => list.map((s) => (s.id === segmentId ? edit(s) : s)) })
                  }
                  onSwapItem={(itemId) => {
                    selectSegment(segmentId);
                    setSwapTarget({ segmentId, itemId });
                    setLibrarySearchFocus(true);
                    setLibraryOpen(true);
                  }}
                  lastLifts={lastLifts}
                  todayIso={todayIso}
                  stretchCatalog={catalogs.stretch}
                  cardioCatalog={catalogs.cardio}
                  cardioRoutines={cardioRoutines}
                  ownedEquipment={equipment}
                  enabledWeightExercisePackIds={enabledWeightExercisePackIds}
                  weightFilter={weightFilter}
                  onWeightFilterChange={setWeightFilter}
                  onQuickPick={(kind, id) => pickIntoSegment(segment, kind, id)}
                  coachTargets={coachTargets}
                />
              );
            })}
          </div>
        </div>
        <DragOverlay dropAnimation={null}>
          {dragLabel ? (
            <div className="inline-block rounded-lg border border-[var(--erv-primary)] bg-[var(--erv-surface)] px-3 py-1.5 text-sm font-semibold text-heading shadow-xl">
              {dragLabel}
            </div>
          ) : null}
        </DragOverlay>
        </DndContext>
      )}

      <LibraryPanel
        open={libraryOpen}
        focusSearchOnOpen={librarySearchFocus}
        onClose={() => setLibraryOpen(false)}
        targetLabel={
          swapping
            ? `Swapping ${swapping.id ? rowLabel(swapTarget?.segmentId ?? "", swapping.id) : "this row"}`
            : `Adding to ${activeSegment ? activeSegment.title?.trim() || segmentKindLabel(activeSegment.kind) : "a new segment"}`
        }
        kinds={libraryKinds}
        weightCatalog={exercises}
        stretchCatalog={catalogs.stretch}
        cardioCatalog={catalogs.cardio}
        ownedEquipment={equipment}
        enabledWeightExercisePackIds={enabledWeightExercisePackIds}
        weightFilter={weightFilter}
        onWeightFilterChange={setWeightFilter}
        alreadyInSegment={alreadyInSegment}
        onPick={onPick}
      />

      {previewOpen ? (
        <div className="fixed inset-0 z-40 flex items-start justify-center overflow-y-auto bg-black/40 p-4" onClick={() => setPreviewOpen(false)}>
          <div className="w-full max-w-3xl space-y-2" onClick={(e) => e.stopPropagation()}>
            <div className="flex justify-end">
              <button type="button" className="btn-ghost bg-[var(--erv-surface)] text-sm" onClick={() => setPreviewOpen(false)}>
                Close Preview
              </button>
            </div>
            <WorkoutPreviewCard
              name={name}
              segments={segments}
              exercises={exercises}
              stretchCatalog={catalogs.stretch}
              cardioCatalog={catalogs.cardio}
              cardioRoutines={cardioRoutines}
              weightLoadUnit={weightLoadUnit}
            />
          </div>
        </div>
      ) : null}

      {coachOpen ? (
        <AskCoachModal
          mode="workout_edit"
          coach={coachMode.coach}
          mapleEnabled={coachMode.mapleEnabled}
          settings={coachMode.settings}
          models={coachMode.models}
          bundleInput={bundleInput}
          weightLoadUnit={weightLoadUnit}
          subjectWorkout={{ id: workoutId, name, segments }}
          latestCoachReview={latestCoachReview}
          onClose={() => setCoachOpen(false)}
          onApplyWorkout={(nextWorkout, meta) => {
            dispatch({
              type: "load",
              name: nextWorkout.name,
              segments: withStableIds(structuredClone(nextWorkout.segments), workoutId),
            });
            writeAiDraftMeta(workoutId, meta);
            setAiMeta(meta);
            setMessage({
              tone: "ok",
              text: `Applied selected AI changes to your draft. Review and click ${words("Publish Changes", "Save Changes")} when ready.`,
            });
          }}
        />
      ) : null}
    </div>
  );
}

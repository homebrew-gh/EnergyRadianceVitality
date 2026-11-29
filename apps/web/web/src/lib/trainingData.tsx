import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from "react";
import { ApiError, api } from "./api";
import {
  APP_DATA_TTL_MS,
  appDataCacheAgeMs,
  getAppData,
  invalidateAppDataCache,
} from "./appDataCache";
import {
  CARDIO_ROUTINES_D_TAG,
  cardioMasterPayload,
  parseCardioMasterPayload,
  type CardioMasterPayload,
  type CardioRoutine,
} from "./cardioTraining";
import {
  CATALOG_PUBLISHED_EVENT,
  catalogsFromAppData,
  type CardioCatalogActivity,
  type ErvCatalogs,
  EMPTY_CATALOGS,
  type StretchCatalogEntry,
} from "./catalog";
import {
  parseStretchRoutinesPayload,
  STRETCHING_ROUTINES_D_TAG,
  stretchRoutinesPayload,
  type StretchRoutine,
} from "./stretchTraining";
import {
  mergeExerciseCatalog,
  parseExercisesPayload,
  parseRoutinesPayload,
  routinesPayload,
  WEIGHT_EXERCISES_D_TAG,
  WEIGHT_ROUTINES_D_TAG,
  type WeightExercise,
  type WeightRoutine,
} from "./weightTraining";
import {
  buildWorkoutLibraryPublishEntries,
  nextWorkoutDeleteMarkers,
  parseWorkoutLibraryFromAppDataRecords,
  rebaseWorkoutSave,
  WorkoutLibraryPublishError,
  type Workout,
  type WorkoutDeleteMarkers,
} from "./workoutTraining";
import {
  emptyProgramMaster,
  parseProgramMasterPayload,
  PROGRAMS_MASTER_D_TAG,
  programMasterPayload,
  type ProgramMasterPayload,
} from "./programTraining";

export const ROUTINES_PUBLISHED_EVENT = "erv-routines-published";

function workoutSnapshotById(workouts: Workout[]): Map<string, string> {
  return new Map(workouts.map((workout) => [workout.id, JSON.stringify(workout)]));
}

export function notifyRoutinesPublished() {
  invalidateAppDataCache();
  window.dispatchEvent(new CustomEvent(ROUTINES_PUBLISHED_EVENT));
}

type TrainingContextValue = {
  routines: WeightRoutine[];
  stretchRoutines: StretchRoutine[];
  cardioRoutines: CardioRoutine[];
  workouts: Workout[];
  programMaster: ProgramMasterPayload;
  exercises: WeightExercise[];
  catalogs: ErvCatalogs;
  stretchCatalog: StretchCatalogEntry[];
  cardioCatalog: CardioCatalogActivity[];
  loading: boolean;
  saving: boolean;
  error: string | null;
  lastEventId: string | null;
  lastLoadedAt: number | null;
  reload: (force?: boolean) => Promise<void>;
  saveWeightRoutines: (routines: WeightRoutine[]) => Promise<void>;
  saveStretchRoutines: (routines: StretchRoutine[]) => Promise<void>;
  saveCardioRoutines: (routines: CardioRoutine[]) => Promise<void>;
  saveWorkouts: (workouts: Workout[]) => Promise<void>;
  saveProgramMaster: (programMaster: ProgramMasterPayload) => Promise<void>;
  /** @deprecated Use saveWeightRoutines */
  createWeightRoutine: (input: {
    name: string;
    exerciseIds: string[];
    notes?: string;
  }) => Promise<void>;
  /** @deprecated Use saveWeightRoutines */
  createRoutine: TrainingContextValue["createWeightRoutine"];
};

const TrainingContext = createContext<TrainingContextValue | null>(null);

export function TrainingProvider({ children }: { children: ReactNode }) {
  const [routines, setRoutines] = useState<WeightRoutine[]>([]);
  const [stretchRoutines, setStretchRoutines] = useState<StretchRoutine[]>([]);
  const [cardioRoutines, setCardioRoutines] = useState<CardioRoutine[]>([]);
  const [workouts, setWorkouts] = useState<Workout[]>([]);
  /** Workout JSON by id as last loaded from or published to the relay; saves only resend shards that differ. */
  const relayWorkoutsRef = useRef<Map<string, string>>(new Map());
  /** Delete markers from the relay index; carried forward and extended on every save. */
  const deletedWorkoutsRef = useRef<WorkoutDeleteMarkers>({});
  const [programMaster, setProgramMaster] = useState<ProgramMasterPayload>(emptyProgramMaster);
  const [exercises, setExercises] = useState<WeightExercise[]>([]);
  const [catalogs, setCatalogs] = useState<ErvCatalogs>(EMPTY_CATALOGS);
  const [cardioMaster, setCardioMaster] = useState<CardioMasterPayload>({
    routines: [],
    customActivityTypes: [],
    quickLaunches: [],
  });
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [lastEventId, setLastEventId] = useState<string | null>(null);
  const [lastLoadedAt, setLastLoadedAt] = useState<number | null>(null);

  const reload = useCallback(async (force = false) => {
    setError(null);
    const cacheFresh =
      !force &&
      appDataCacheAgeMs() != null &&
      appDataCacheAgeMs()! < APP_DATA_TTL_MS;
    if (!cacheFresh) {
      setLoading(true);
    }
    try {
      const { records } = await getAppData({ force });
      const routinesRecord = records.find(
        (r) => r.d_tag === WEIGHT_ROUTINES_D_TAG,
      );
      const exercisesRecord = records.find(
        (r) => r.d_tag === WEIGHT_EXERCISES_D_TAG,
      );
      const stretchRecord = records.find(
        (r) => r.d_tag === STRETCHING_ROUTINES_D_TAG,
      );
      const cardioRecord = records.find(
        (r) => r.d_tag === CARDIO_ROUTINES_D_TAG,
      );
      const programMasterRecord = records.find(
        (r) => r.d_tag === PROGRAMS_MASTER_D_TAG,
      );

      const nextRoutines = routinesRecord?.plaintext
        ? parseRoutinesPayload(routinesRecord.plaintext)
        : [];
      const relayUserExercises = exercisesRecord?.plaintext
        ? parseExercisesPayload(exercisesRecord.plaintext)
        : [];
      const nextCatalogs = catalogsFromAppData(records);
      const nextStretch = stretchRecord?.plaintext
        ? parseStretchRoutinesPayload(stretchRecord.plaintext)
        : [];
      const nextCardioMaster = cardioRecord?.plaintext
        ? parseCardioMasterPayload(cardioRecord.plaintext)
        : { routines: [], customActivityTypes: [], quickLaunches: [] };
      const { workouts: nextWorkouts, deletedWorkouts: nextDeletedWorkouts } =
        parseWorkoutLibraryFromAppDataRecords(records);
      const nextProgramMaster = programMasterRecord?.plaintext
        ? parseProgramMasterPayload(programMasterRecord.plaintext)
        : emptyProgramMaster();

      setRoutines(nextRoutines);
      setStretchRoutines(nextStretch);
      setCardioRoutines(nextCardioMaster.routines);
      setWorkouts(nextWorkouts);
      relayWorkoutsRef.current = workoutSnapshotById(nextWorkouts);
      deletedWorkoutsRef.current = nextDeletedWorkouts;
      setProgramMaster(nextProgramMaster);
      setCardioMaster(nextCardioMaster);
      setCatalogs(nextCatalogs);
      setExercises(
        mergeExerciseCatalog(nextCatalogs.weight, relayUserExercises),
      );
      setLastLoadedAt(Date.now());
    } catch (e) {
      setError(
        e instanceof ApiError ? e.message : "Could not load training data.",
      );
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void reload();
  }, [reload]);

  useEffect(() => {
    const onRefresh = () => void reload(true);
    window.addEventListener(CATALOG_PUBLISHED_EVENT, onRefresh);
    return () => window.removeEventListener(CATALOG_PUBLISHED_EVENT, onRefresh);
  }, [reload]);

  const saveWeightRoutines = useCallback(async (nextRoutines: WeightRoutine[]) => {
    setSaving(true);
    setError(null);
    try {
      const sorted = [...nextRoutines].sort((a, b) => a.name.localeCompare(b.name));
      const result = await api.publishAppData({
        d_tag: WEIGHT_ROUTINES_D_TAG,
        plaintext: routinesPayload(sorted),
      });
      setRoutines(sorted);
      setLastEventId(result.event_id);
      notifyRoutinesPublished();
    } catch (e) {
      const msg =
        e instanceof ApiError ? e.message : "Could not publish weight routines.";
      setError(msg);
      throw e;
    } finally {
      setSaving(false);
    }
  }, []);

  const createWeightRoutine = useCallback(
    async (input: { name: string; exerciseIds: string[]; notes?: string }) => {
      const name = input.name.trim();
      if (!name) throw new Error("Routine name is required.");
      if (input.exerciseIds.length === 0) {
        throw new Error("Pick at least one exercise.");
      }

      const now = Math.floor(Date.now() / 1000);
      const routine: WeightRoutine = {
        id: crypto.randomUUID(),
        name,
        exerciseIds: input.exerciseIds,
        notes: input.notes?.trim() || null,
        lastModifiedEpochSeconds: now,
      };

      await saveWeightRoutines([...routines, routine]);
    },
    [routines, saveWeightRoutines],
  );

  const saveStretchRoutines = useCallback(
    async (nextRoutines: StretchRoutine[]) => {
      setSaving(true);
      setError(null);
      try {
        const sorted = [...nextRoutines].sort((a, b) =>
          a.name.localeCompare(b.name),
        );
        const result = await api.publishAppData({
          d_tag: STRETCHING_ROUTINES_D_TAG,
          plaintext: stretchRoutinesPayload(sorted),
        });
        setStretchRoutines(sorted);
        setLastEventId(result.event_id);
        notifyRoutinesPublished();
      } catch (e) {
        const msg =
          e instanceof ApiError ? e.message : "Could not publish stretch routines.";
        setError(msg);
        throw e;
      } finally {
        setSaving(false);
      }
    },
    [],
  );

  const saveCardioRoutines = useCallback(
    async (nextRoutines: CardioRoutine[]) => {
      setSaving(true);
      setError(null);
      try {
        const sorted = [...nextRoutines].sort((a, b) =>
          a.name.localeCompare(b.name),
        );
        const payload: CardioMasterPayload = {
          ...cardioMaster,
          routines: sorted,
        };
        const result = await api.publishAppData({
          d_tag: CARDIO_ROUTINES_D_TAG,
          plaintext: cardioMasterPayload(payload),
        });
        setCardioRoutines(sorted);
        setCardioMaster(payload);
        setLastEventId(result.event_id);
        notifyRoutinesPublished();
      } catch (e) {
        const msg =
          e instanceof ApiError ? e.message : "Could not publish cardio routines.";
        setError(msg);
        throw e;
      } finally {
        setSaving(false);
      }
    },
    [cardioMaster],
  );

  const saveWorkouts = useCallback(async (nextWorkouts: Workout[]) => {
    setSaving(true);
    setError(null);
    try {
      // Re-read the library first so a tab left open cannot drop or hide a workout made
      // elsewhere since it loaded. If the read fails, publish from what this page has.
      let toSave = nextWorkouts;
      let published = relayWorkoutsRef.current;
      let previousMarkers = deletedWorkoutsRef.current;
      let listedIds: string[] = [];
      const nextIds = new Set(nextWorkouts.map((workout) => workout.id));
      const removedHere = [...relayWorkoutsRef.current.keys()].filter((id) => !nextIds.has(id));
      try {
        const { records } = await getAppData({ force: true });
        const remote = parseWorkoutLibraryFromAppDataRecords(records);
        toSave = rebaseWorkoutSave(
          relayWorkoutsRef.current,
          nextWorkouts,
          remote.workouts,
          remote.deletedWorkouts,
        );
        published = workoutSnapshotById(remote.workouts);
        previousMarkers = remote.deletedWorkouts;
        listedIds = remote.listedIds;
      } catch {
        // Fall through with the loaded library.
      }
      const sorted = [...toSave].sort((a, b) => a.name.localeCompare(b.name));
      const now = Math.floor(Date.now() / 1000);
      const stamped = sorted.map((workout) => ({
        ...workout,
        lastModifiedEpochSeconds: workout.lastModifiedEpochSeconds ?? now,
      }));
      const changedIds = new Set(
        stamped
          .filter((workout) => published.get(workout.id) !== JSON.stringify(workout))
          .map((workout) => workout.id),
      );
      const deletedWorkouts = nextWorkoutDeleteMarkers(
        previousMarkers,
        published.keys(),
        stamped,
        now,
      );
      // A workout removed in this tab is marked even when the re-read did not return its shard.
      for (const id of removedHere) deletedWorkouts[id] = now;
      const entries = buildWorkoutLibraryPublishEntries(
        stamped,
        now,
        changedIds,
        deletedWorkouts,
        listedIds,
      );
      let lastEventIdLocal: string | null = null;
      for (const entry of entries) {
        const result = await api.publishAppData(entry);
        lastEventIdLocal = result.event_id;
      }
      setWorkouts(stamped);
      relayWorkoutsRef.current = workoutSnapshotById(stamped);
      deletedWorkoutsRef.current = deletedWorkouts;
      setLastEventId(lastEventIdLocal);
      notifyRoutinesPublished();
    } catch (e) {
      invalidateAppDataCache();
      const msg =
        e instanceof WorkoutLibraryPublishError
          ? e.message
          : e instanceof ApiError
            ? e.message
            : "Could not publish workout library.";
      setError(msg);
      throw e;
    } finally {
      setSaving(false);
    }
  }, []);

  const saveProgramMaster = useCallback(async (nextProgramMaster: ProgramMasterPayload) => {
    setSaving(true);
    setError(null);
    try {
      const now = Math.floor(Date.now() / 1000);
      const stamped: ProgramMasterPayload = {
        ...nextProgramMaster,
        masterUpdatedAtEpochSeconds: now,
        programs: nextProgramMaster.programs.map((program) => ({
          ...program,
          lastModifiedEpochSeconds: program.lastModifiedEpochSeconds || now,
        })),
      };
      const result = await api.publishAppData({
        d_tag: PROGRAMS_MASTER_D_TAG,
        plaintext: programMasterPayload(stamped),
      });
      setProgramMaster(stamped);
      setLastEventId(result.event_id);
      notifyRoutinesPublished();
    } catch (e) {
      const msg =
        e instanceof ApiError ? e.message : "Could not publish weekly planner.";
      setError(msg);
      throw e;
    } finally {
      setSaving(false);
    }
  }, []);

  const value = useMemo<TrainingContextValue>(
    () => ({
      routines,
      stretchRoutines,
      cardioRoutines,
      workouts,
      programMaster,
      exercises,
      catalogs,
      stretchCatalog: catalogs.stretch,
      cardioCatalog: catalogs.cardio,
      loading,
      saving,
      error,
      lastEventId,
      lastLoadedAt,
      reload,
      saveWeightRoutines,
      saveStretchRoutines,
      saveCardioRoutines,
      saveWorkouts,
      saveProgramMaster,
      createWeightRoutine,
      createRoutine: createWeightRoutine,
    }),
    [
      routines,
      stretchRoutines,
      cardioRoutines,
      workouts,
      programMaster,
      exercises,
      catalogs,
      loading,
      saving,
      error,
      lastEventId,
      lastLoadedAt,
      reload,
      saveWeightRoutines,
      saveStretchRoutines,
      saveCardioRoutines,
      saveWorkouts,
      saveProgramMaster,
      createWeightRoutine,
    ],
  );

  return (
    <TrainingContext.Provider value={value}>{children}</TrainingContext.Provider>
  );
}

export function useTraining(): TrainingContextValue {
  const ctx = useContext(TrainingContext);
  if (!ctx) throw new Error("useTraining must be used inside <TrainingProvider>");
  return ctx;
}

/** @deprecated Use useTraining */
export function useRoutines(): TrainingContextValue {
  return useTraining();
}

export function useCatalogs(): ErvCatalogs {
  return useTraining().catalogs;
}

/** @deprecated Use TrainingProvider */
export const RoutinesProvider = TrainingProvider;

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
import { ApiError, api, type AppDataRecord } from "./api";
import { SERVER, words } from "./backend";
import { useSeen } from "./seen";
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
  workoutsAfterLoad,
  WorkoutLibraryPublishError,
  WORKOUTS_LIBRARY_D_TAG,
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

/** What to tell the person when the relay did not return the whole workout library. */
function workoutLibraryLoadNotice(
  parsed: ReturnType<typeof parseWorkoutLibraryFromAppDataRecords>,
  afterLoad: ReturnType<typeof workoutsAfterLoad>,
): string | null {
  if (!parsed.hasIndex && afterLoad.keptPrevious) {
    return "Your relay did not return the workout library this time, so this is the list from your last load. Nothing was deleted; reload in a minute.";
  }
  if (afterLoad.unread > 0) {
    const n = afterLoad.unread;
    return `${n} workout${n === 1 ? "" : "s"} in your library did not load from the relay this time (it was slow or busy). Nothing was deleted; reload in a minute.`;
  }
  return null;
}

const versionsIn = (records: AppDataRecord[]): Record<string, number> =>
  JSON.parse(records.find((r) => r.d_tag === WORKOUTS_LIBRARY_D_TAG)?.plaintext ?? "{}").versions ?? {};

export function notifyRoutinesPublished() {
  invalidateAppDataCache();
  window.dispatchEvent(new CustomEvent(ROUTINES_PUBLISHED_EVENT));
}

type TrainingContextValue = {
  routines: WeightRoutine[];
  stretchRoutines: StretchRoutine[];
  cardioRoutines: CardioRoutine[];
  workouts: Workout[];
  /** On ERV's own server: each workout's version, so a draft knows whether it was changed since. */
  workoutVersions: Record<string, number>;
  programMaster: ProgramMasterPayload;
  exercises: WeightExercise[];
  catalogs: ErvCatalogs;
  stretchCatalog: StretchCatalogEntry[];
  cardioCatalog: CardioCatalogActivity[];
  loading: boolean;
  saving: boolean;
  error: string | null;
  /** Set when the last load could not read every workout in the library from the relay. */
  workoutLibraryNotice: string | null;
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
  const seen = useSeen();
  const [routines, setRoutines] = useState<WeightRoutine[]>([]);
  const [stretchRoutines, setStretchRoutines] = useState<StretchRoutine[]>([]);
  const [cardioRoutines, setCardioRoutines] = useState<CardioRoutine[]>([]);
  const [workouts, setWorkouts] = useState<Workout[]>([]);
  const [workoutVersions, setWorkoutVersions] = useState<Record<string, number>>({});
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
  const [workoutLibraryNotice, setWorkoutLibraryNotice] = useState<string | null>(null);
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
      seen.loaded(records, WEIGHT_ROUTINES_D_TAG, STRETCHING_ROUTINES_D_TAG, CARDIO_ROUTINES_D_TAG, PROGRAMS_MASTER_D_TAG, WORKOUTS_LIBRARY_D_TAG);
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
      const parsedLibrary = parseWorkoutLibraryFromAppDataRecords(records);
      // A short read (slow or rate-limited relay) must not make workouts vanish from the list:
      // ones the index still lists keep the copy this page already had.
      const afterLoad = workoutsAfterLoad(parsedLibrary, relayWorkoutsRef.current);
      const nextWorkouts = afterLoad.workouts;
      const nextDeletedWorkouts = afterLoad.keptPrevious && !parsedLibrary.hasIndex
        ? deletedWorkoutsRef.current
        : parsedLibrary.deletedWorkouts;
      const nextProgramMaster = programMasterRecord?.plaintext
        ? parseProgramMasterPayload(programMasterRecord.plaintext)
        : emptyProgramMaster();

      setRoutines(nextRoutines);
      setStretchRoutines(nextStretch);
      setCardioRoutines(nextCardioMaster.routines);
      setWorkouts(nextWorkouts);
      if (SERVER) setWorkoutVersions(versionsIn(records));
      relayWorkoutsRef.current = workoutSnapshotById(nextWorkouts);
      deletedWorkoutsRef.current = nextDeletedWorkouts;
      setWorkoutLibraryNotice(workoutLibraryLoadNotice(parsedLibrary, afterLoad));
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
      const result = await seen.publish(WEIGHT_ROUTINES_D_TAG, routinesPayload(sorted));
      setRoutines(sorted);
      setLastEventId(result.event_id);
      notifyRoutinesPublished();
    } catch (e) {
      const msg =
        e instanceof ApiError ? e.message : words("Could not publish weight routines.", "Could not save. Try again.");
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
        const result = await seen.publish(STRETCHING_ROUTINES_D_TAG, stretchRoutinesPayload(sorted));
        setStretchRoutines(sorted);
        setLastEventId(result.event_id);
        notifyRoutinesPublished();
      } catch (e) {
        const msg =
          e instanceof ApiError ? e.message : words("Could not publish stretch routines.", "Could not save. Try again.");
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
        const result = await seen.publish(CARDIO_ROUTINES_D_TAG, cardioMasterPayload(payload));
        setCardioRoutines(sorted);
        setCardioMaster(payload);
        setLastEventId(result.event_id);
        notifyRoutinesPublished();
      } catch (e) {
        const msg =
          e instanceof ApiError ? e.message : words("Could not publish cardio routines.", "Could not save. Try again.");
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
      if (SERVER) {
        // Each workout is a record of its own there, so only the changed ones are sent.
        const sorted = [...nextWorkouts].sort((a, b) => a.name.localeCompare(b.name));
        const result = await seen.publish(WORKOUTS_LIBRARY_D_TAG, JSON.stringify({ workouts: sorted }));
        setWorkouts(sorted);
        setLastEventId(result.event_id);
        notifyRoutinesPublished();
        // For the new versions, which the next draft starts from.
        await reload(true);
        return;
      }
      // Re-read the library first so a tab left open cannot drop or hide a workout made
      // elsewhere since it loaded. If the read fails, publish from what this page has.
      // Publishing from a library this page could not re-read would replace the relay index
      // with this tab's view of it, so a failed or index-less re-read publishes nothing.
      const loaded = relayWorkoutsRef.current;
      const nextIds = new Set(nextWorkouts.map((workout) => workout.id));
      const removedHere = [...loaded.keys()].filter((id) => !nextIds.has(id));
      let remote: ReturnType<typeof parseWorkoutLibraryFromAppDataRecords>;
      try {
        const { records } = await getAppData({ force: true });
        remote = parseWorkoutLibraryFromAppDataRecords(records);
      } catch {
        throw new Error(
          "Could not read your workout library from the relay, so nothing was published. Your changes are still here; try again in a minute.",
        );
      }
      if (!remote.hasIndex && loaded.size > 0) {
        throw new Error(
          "Your relay did not return the workout library index, so nothing was published. Your changes are still here; try again in a minute.",
        );
      }
      const toSave = rebaseWorkoutSave(loaded, nextWorkouts, remote.workouts, remote.deletedWorkouts);
      const published = workoutSnapshotById(remote.workouts);
      const previousMarkers = remote.deletedWorkouts;
      const listedIds = remote.listedIds;
      // Listed on the relay but not read back this time: the relay still has them, so an
      // untouched one is not resent. Resending every unread shard is a burst that trips relay
      // rate limits and stalls the publishes queued behind it.
      const unreadOnRelay = new Set(remote.missingListedIds);
      const untouchedUnread = new Set(
        toSave
          .filter(
            (workout) =>
              unreadOnRelay.has(workout.id) && loaded.get(workout.id) === JSON.stringify(workout),
          )
          .map((workout) => workout.id),
      );
      const sorted = [...toSave].sort((a, b) => a.name.localeCompare(b.name));
      const now = Math.floor(Date.now() / 1000);
      const stamped = sorted.map((workout) => ({
        ...workout,
        lastModifiedEpochSeconds: workout.lastModifiedEpochSeconds ?? now,
      }));
      const changedIds = new Set(
        stamped
          .filter(
            (workout) =>
              !untouchedUnread.has(workout.id) &&
              published.get(workout.id) !== JSON.stringify(workout),
          )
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
      setWorkoutLibraryNotice(null);
      setLastEventId(lastEventIdLocal);
      notifyRoutinesPublished();
    } catch (e) {
      invalidateAppDataCache();
      const msg =
        e instanceof WorkoutLibraryPublishError
          ? e.message
          : e instanceof ApiError
            ? e.message
            : words("Could not publish workout library.", "Could not save. Try again.");
      setError(msg);
      throw e;
    } finally {
      setSaving(false);
    }
  }, [reload]);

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
      const result = await seen.publish(PROGRAMS_MASTER_D_TAG, programMasterPayload(stamped));
      setProgramMaster(stamped);
      setLastEventId(result.event_id);
      notifyRoutinesPublished();
    } catch (e) {
      const msg =
        e instanceof ApiError ? e.message : words("Could not publish weekly planner.", "Could not save. Try again.");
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
      workoutVersions,
      programMaster,
      exercises,
      catalogs,
      stretchCatalog: catalogs.stretch,
      cardioCatalog: catalogs.cardio,
      loading,
      saving,
      error,
      workoutLibraryNotice,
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
      workoutVersions,
      programMaster,
      exercises,
      catalogs,
      loading,
      saving,
      error,
      workoutLibraryNotice,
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

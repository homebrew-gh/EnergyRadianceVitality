import { words } from "./backend";
import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useState,
  type ReactNode,
} from "react";
import { ApiError } from "./api";
import { useSeen } from "./seen";
import { APP_DATA_TTL_MS, appDataCacheAgeMs, getAppData } from "./appDataCache";
import {
  emptyTrainingProfile,
  isTrainingProfileBlank,
  parseTrainingProfilePayload,
  TRAINING_PROFILE_D_TAG,
  trainingProfileDraftFingerprint,
  trainingProfilePayload,
  type TrainingProfilePayload,
} from "./trainingProfile";

export const TRAINING_PROFILE_PUBLISHED_EVENT = "erv-training-profile-published";

export function notifyTrainingProfilePublished() {
  window.dispatchEvent(new CustomEvent(TRAINING_PROFILE_PUBLISHED_EVENT));
}

type TrainingProfileContextValue = {
  profile: TrainingProfilePayload;
  published: TrainingProfilePayload;
  loading: boolean;
  publishing: boolean;
  dirty: boolean;
  error: string | null;
  lastEventId: string | null;
  reload: (force?: boolean) => Promise<void>;
  updateProfile: (next: TrainingProfilePayload) => void;
  publish: () => Promise<void>;
  /** Publishes [partial] on top of the last published profile, keeping any unsaved draft edits. */
  publishPatch: (partial: Partial<TrainingProfilePayload>) => Promise<void>;
  discardChanges: () => void;
  clearError: () => void;
};

const TrainingProfileContext = createContext<TrainingProfileContextValue | null>(null);

export function TrainingProfileProvider({ children }: { children: ReactNode }) {
  const seen = useSeen();
  const [published, setPublished] = useState<TrainingProfilePayload>(emptyTrainingProfile());
  const [profile, setProfile] = useState<TrainingProfilePayload>(emptyTrainingProfile());
  const [loading, setLoading] = useState(true);
  const [publishing, setPublishing] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [lastEventId, setLastEventId] = useState<string | null>(null);

  const applyPublished = useCallback((payload: TrainingProfilePayload) => {
    setPublished(payload);
    setProfile(payload);
  }, []);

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
      seen.loaded(records, TRAINING_PROFILE_D_TAG);
      const record = records.find((r) => r.d_tag === TRAINING_PROFILE_D_TAG);
      const payload = record?.plaintext
        ? parseTrainingProfilePayload(record.plaintext)
        : emptyTrainingProfile();
      applyPublished(payload);
    } catch (e) {
      setError(e instanceof ApiError ? e.message : "Could not load training profile.");
    } finally {
      setLoading(false);
    }
  }, [applyPublished]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const dirty = useMemo(
    () => trainingProfileDraftFingerprint(profile) !== trainingProfileDraftFingerprint(published),
    [profile, published],
  );

  const updateProfile = useCallback((next: TrainingProfilePayload) => {
    setProfile(next);
  }, []);

  const discardChanges = useCallback(() => {
    setProfile(published);
  }, [published]);

  const publish = useCallback(async () => {
    setPublishing(true);
    setError(null);
    try {
      const toPublish: TrainingProfilePayload = {
        ...profile,
        lastModifiedEpochSeconds: Math.floor(Date.now() / 1000),
      };
      const result = await seen.publish(TRAINING_PROFILE_D_TAG, trainingProfilePayload(toPublish));
      applyPublished(toPublish);
      setLastEventId(result.event_id);
      notifyTrainingProfilePublished();
    } catch (e) {
      const msg = e instanceof ApiError ? e.message : words("Could not publish training profile.", "Could not save. Try again.");
      setError(msg);
      throw e;
    } finally {
      setPublishing(false);
    }
  }, [applyPublished, profile]);

  const publishPatch = useCallback(
    async (partial: Partial<TrainingProfilePayload>) => {
      setPublishing(true);
      setError(null);
      try {
        const toPublish: TrainingProfilePayload = {
          ...published,
          ...partial,
          lastModifiedEpochSeconds: Math.floor(Date.now() / 1000),
        };
        const result = await seen.publish(TRAINING_PROFILE_D_TAG, trainingProfilePayload(toPublish));
        setPublished(toPublish);
        setProfile((draft) => ({ ...draft, ...partial, lastModifiedEpochSeconds: toPublish.lastModifiedEpochSeconds }));
        setLastEventId(result.event_id);
        notifyTrainingProfilePublished();
      } catch (e) {
        const msg = e instanceof ApiError ? e.message : words("Could not publish training profile.", "Could not save. Try again.");
        setError(msg);
        throw e;
      } finally {
        setPublishing(false);
      }
    },
    [published],
  );

  const clearError = useCallback(() => setError(null), []);

  const value = useMemo<TrainingProfileContextValue>(
    () => ({
      profile,
      published,
      loading,
      publishing,
      dirty,
      error,
      lastEventId,
      reload,
      updateProfile,
      publish,
      publishPatch,
      discardChanges,
      clearError,
    }),
    [
      profile,
      published,
      loading,
      publishing,
      dirty,
      error,
      lastEventId,
      reload,
      updateProfile,
      publish,
      publishPatch,
      discardChanges,
      clearError,
    ],
  );

  return (
    <TrainingProfileContext.Provider value={value}>{children}</TrainingProfileContext.Provider>
  );
}

export function useTrainingProfile(): TrainingProfileContextValue {
  const ctx = useContext(TrainingProfileContext);
  if (!ctx) {
    throw new Error("useTrainingProfile must be used inside <TrainingProfileProvider>");
  }
  return ctx;
}

export { isTrainingProfileBlank };

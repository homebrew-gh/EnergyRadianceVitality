import { theApp } from "../lib/server/app";
import { SERVER, words } from "../lib/backend";
import { CatalogGroupSelect } from "../components/CatalogGroupSelect";
import { FieldLabel } from "../components/FieldLabel";
import { useMemo, useState, type FormEvent, type ReactNode } from "react";
import { Link } from "react-router-dom";
import { compactSetsLine, daysBetween, liftDateLabel, liftListStats, type LiftListStat } from "../lib/liftStats";
import { formatIsoDate } from "../lib/trainingHistory";
import { useTrainingHistory } from "../lib/trainingHistoryData";
import { useWeightLoadUnit, weightLoadUnitSuffix } from "../lib/weightLoadUnit";
import { kgToLb, type BodyWeightUnit } from "../lib/fitnessEquipment";
import {
  collectMuscleGroupOptions,
  collectStretchCategoryOptions,
  formatCategoryLabel,
  groupCardioActivities,
  groupStretchEntries,
  groupWeightExercises,
  isBuiltInStretchCatalogId,
  isBuiltInWeightCatalogId,
  newCustomStretchId,
  newCustomWeightExerciseId,
  normalizeCatalogGroupKey,
  STRETCH_TARGET_BODY_PART_OPTIONS,
  WEIGHT_EQUIPMENT_OPTIONS,
  type CardioCatalogActivity,
  type StretchCatalogEntry,
  type WeightCatalogExercise,
} from "../lib/catalog";
import { useCatalogEditor } from "../lib/catalogEditorData";
import { PageHeader } from "../components/PageHeader";

type EditorTab = "weight" | "stretch" | "cardio";

type WeightDraft = WeightCatalogExercise;
type WeightSort = "muscle" | "recent";

/** A record set within this many days gets the PR tag on the list. */
const RECENT_RECORD_DAYS = 14;
type StretchDraft = StretchCatalogEntry;

export function CatalogEditorTab() {
  const editor = useCatalogEditor();
  const [tab, setTab] = useState<EditorTab>("weight");
  const [query, setQuery] = useState("");

  const { weightLogs } = useTrainingHistory();
  const [weightUnit] = useWeightLoadUnit();
  const [weightSort, setWeightSort] = useState<WeightSort>("muscle");
  const liftStats = useMemo(() => liftListStats(weightLogs), [weightLogs]);
  const todayIso = formatIsoDate(new Date());

  const weightGroups = useMemo(() => {
    const filtered = editor.weightExercises.filter((exercise) =>
      matchesQuery(query, exercise.name, exercise.muscleGroup, exercise.equipment),
    );
    if (weightSort === "muscle") return groupWeightExercises(filtered);
    const done = filtered
      .filter((e) => liftStats.has(e.id))
      .sort((a, b) => liftStats.get(b.id)!.lastDate.localeCompare(liftStats.get(a.id)!.lastDate));
    const notDone = filtered
      .filter((e) => !liftStats.has(e.id))
      .sort((a, b) => a.name.localeCompare(b.name));
    return [
      { key: "recent", label: "Recently Done", items: done },
      { key: "not-done", label: "Not Logged Yet", items: notDone },
    ].filter((g) => g.items.length > 0);
  }, [editor.weightExercises, query, weightSort, liftStats]);

  const stretchGroups = useMemo(() => {
    const filtered = editor.stretchEntries.filter((entry) =>
      matchesQuery(query, entry.name, entry.category, entry.procedure),
    );
    return groupStretchEntries(filtered);
  }, [editor.stretchEntries, query]);

  const cardioGroups = useMemo(() => {
    const filtered = editor.cardioActivities.filter((activity) =>
      matchesQuery(query, activity.displayName, activity.id, activity.section),
    );
    return groupCardioActivities(filtered);
  }, [editor.cardioActivities, query]);

  const [weightModal, setWeightModal] = useState<WeightDraft | null>(null);
  const [stretchModal, setStretchModal] = useState<StretchDraft | null>(null);
  const [cardioModal, setCardioModal] = useState<CardioCatalogActivity | null>(null);

  const dirty =
    tab === "weight"
      ? editor.weightDirty
      : tab === "stretch"
        ? editor.stretchDirty
        : editor.cardioDirty;

  const syncing =
    tab === "weight"
      ? editor.weightSyncing
      : tab === "stretch"
        ? editor.stretchSyncing
        : editor.cardioSyncing;

  const version =
    tab === "weight"
      ? editor.weightVersion
      : tab === "stretch"
        ? editor.stretchVersion
        : editor.cardioVersion;

  const count =
    tab === "weight"
      ? editor.weightExercises.length
      : tab === "stretch"
        ? editor.stretchEntries.length
        : editor.cardioActivities.length;

  const retryPublish = () => {
    editor.clearError();
    if (tab === "weight") return editor.retryWeightPublish();
    if (tab === "stretch") return editor.retryStretchPublish();
    return editor.retryCardioPublish();
  };

  const syncStatus = syncing
    ? words(" · syncing to relay…", " · saving…")
    : dirty
      ? words(" · queued for relay sync", " · waiting to be saved")
      : "";

  return (
    <div className="space-y-6">
      <PageHeader
        title="Exercises"
        description={words("Browse and edit your exercises, stretches and cardio activities. Changes publish to your relay on their own.", "Browse and edit your exercises, stretches and cardio activities. Changes are saved on their own.")}
      />

      {editor.error ? (
        <div className="text-sm text-error card p-3 space-y-2" role="alert">
          <p>{editor.error}</p>
          {dirty ? (
            <button
              type="button"
              className="btn-ghost text-sm border-[var(--erv-error)]/40 text-[var(--erv-error)]"
              onClick={() => void retryPublish()}
              disabled={syncing}
            >
              {syncing ? "Retrying…" : words("Retry relay sync", "Try again")}
            </button>
          ) : null}
        </div>
      ) : null}

      <div className="flex flex-wrap gap-2">
        <TabButton active={tab === "weight"} onClick={() => setTab("weight")}>
          Weight ({editor.weightExercises.length})
        </TabButton>
        <TabButton active={tab === "stretch"} onClick={() => setTab("stretch")}>
          Stretch ({editor.stretchEntries.length})
        </TabButton>
        <TabButton active={tab === "cardio"} onClick={() => setTab("cardio")}>
          Cardio ({editor.cardioActivities.length})
        </TabButton>
        <button
          type="button"
          className="btn-ghost text-sm ml-auto"
          onClick={() => void editor.reload(true)}
          disabled={editor.loading || editor.weightDirty || editor.stretchDirty || editor.cardioDirty || editor.weightSyncing || editor.stretchSyncing || editor.cardioSyncing}
          title={
            editor.weightDirty || editor.stretchDirty || editor.cardioDirty
              ? words("Wait for relay sync to finish before refreshing from the relay", "Wait until your changes are saved")
              : undefined
          }
        >
          Refresh
        </button>
      </div>

      <div className="card p-4 space-y-3">
        <div className="flex flex-wrap items-end gap-3">
          <div className="flex-1 min-w-[200px]">
            <label className="label" htmlFor="catalog-search">
              <FieldLabel>Search</FieldLabel>
            </label>
            <input
              id="catalog-search"
              className="input"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder="Filter by name, category, equipment…"
            />
          </div>
          <div className="text-sm text-muted">
            {count} items
            {SERVER ? "" : version != null ? ` · relay v${version}` : " · not on relay yet"}
            {syncStatus}
          </div>
        </div>
        <div className="flex flex-wrap gap-2">
          {tab === "weight" ? (
            <button
              type="button"
              className="btn-ghost text-sm"
              onClick={() =>
                setWeightModal({
                  id: newCustomWeightExerciseId(),
                  name: "",
                  muscleGroup: "chest",
                  pushOrPull: "push",
                  equipment: "dumbbell",
                })
              }
            >
              Add exercise
            </button>
          ) : null}
          {tab === "weight" ? (
            <div className="ml-auto flex gap-1" role="group" aria-label="Sort exercises">
              <button
                type="button"
                className={weightSort === "muscle" ? "btn-primary text-xs py-1 px-3" : "btn-ghost text-xs py-1 px-3"}
                aria-pressed={weightSort === "muscle"}
                onClick={() => setWeightSort("muscle")}
              >
                By Muscle
              </button>
              <button
                type="button"
                className={weightSort === "recent" ? "btn-primary text-xs py-1 px-3" : "btn-ghost text-xs py-1 px-3"}
                aria-pressed={weightSort === "recent"}
                onClick={() => setWeightSort("recent")}
              >
                Recently Done
              </button>
            </div>
          ) : null}
          {tab === "stretch" ? (
            <button
              type="button"
              className="btn-ghost text-sm"
              onClick={() =>
                setStretchModal({
                  id: newCustomStretchId(),
                  name: "",
                  category: "other",
                  requiresBothSides: false,
                  targetBodyParts: [],
                  procedure: "",
                })
              }
            >
              Add stretch
            </button>
          ) : null}
        </div>
      </div>

      {editor.loading ? (
        <p className="text-muted text-sm">Loading catalogs…</p>
      ) : tab === "weight" ? (
        weightGroups.length === 0 ? (
          <EmptyCatalogHint kind="weight" hasFilter={Boolean(query.trim())} onClearFilters={() => setQuery("")} />
        ) : (
          weightGroups.map((group) => (
            <CategorySection
              key={group.key}
              title={group.label}
              count={group.items.length}
              onAdd={weightSort !== "muscle" ? undefined : () =>
                setWeightModal({
                  id: newCustomWeightExerciseId(),
                  name: "",
                  muscleGroup: group.key,
                  pushOrPull: "push",
                  equipment: "dumbbell",
                })
              }
            >
              {group.items.map((exercise) => (
                <CatalogRow
                  key={exercise.id}
                  title={exercise.name}
                  titleTo={`/app/exercises/weight/${encodeURIComponent(exercise.id)}`}
                  subtitle={`${formatCategoryLabel(exercise.equipment)} · ${exercise.pushOrPull}`}
                  stats={liftStatsLine(liftStats.get(exercise.id), weightUnit, todayIso)}
                  badge={liftRecordBadge(liftStats.get(exercise.id), todayIso)}
                  meta={isBuiltInWeightCatalogId(exercise.id) ? "built-in" : "custom"}
                  onEdit={() => setWeightModal({ ...exercise })}
                  removal={removalOf("exercise", exercise.id)}
                  onDelete={() => {
                    if (!confirm(removalQuestion("exercise", exercise.id, exercise.name))) return;
                    editor.setWeightExercises(
                      editor.weightExercises.filter((item) => item.id !== exercise.id),
                    );
                  }}
                />
              ))}
            </CategorySection>
          ))
        )
      ) : tab === "stretch" ? (
        stretchGroups.length === 0 ? (
          <EmptyCatalogHint kind="stretch" hasFilter={Boolean(query.trim())} onClearFilters={() => setQuery("")} />
        ) : (
          stretchGroups.map((group) => (
            <CategorySection
              key={group.key}
              title={group.label}
              count={group.items.length}
              onAdd={() =>
                setStretchModal({
                  id: newCustomStretchId(),
                  name: "",
                  category: group.key,
                  requiresBothSides: false,
                  targetBodyParts: [],
                  procedure: "",
                })
              }
            >
              {group.items.map((entry) => (
                <CatalogRow
                  key={entry.id}
                  title={entry.name}
                  subtitle={
                    entry.requiresBothSides
                      ? "Both sides · " + entry.targetBodyParts.join(", ")
                      : entry.targetBodyParts.join(", ") || "—"
                  }
                  meta={isBuiltInStretchCatalogId(entry.id) ? "built-in" : "custom"}
                  onEdit={() => setStretchModal({ ...entry })}
                  removal={removalOf("stretch", entry.id)}
                  onDelete={() => {
                    if (!confirm(removalQuestion("stretch", entry.id, entry.name))) return;
                    editor.setStretchEntries(
                      editor.stretchEntries.filter((item) => item.id !== entry.id),
                    );
                  }}
                />
              ))}
            </CategorySection>
          ))
        )
      ) : cardioGroups.length === 0 ? (
        <EmptyCatalogHint kind="cardio" hasFilter={Boolean(query.trim())} onClearFilters={() => setQuery("")} />
      ) : (
        cardioGroups.map((group) => (
          <CategorySection key={group.key} title={group.label} count={group.items.length}>
            {group.items.map((activity) => (
              <CatalogRow
                key={activity.id}
                title={activity.displayName}
                onEdit={() => setCardioModal({ ...activity })}
              />
            ))}
          </CategorySection>
        ))
      )}

      {weightModal ? (
        <WeightExerciseModal
          draft={weightModal}
          muscleGroupOptions={collectMuscleGroupOptions(
            editor.weightExercises,
            weightModal.muscleGroup,
          )}
          onClose={() => setWeightModal(null)}
          onSave={(next) => {
            const exists = editor.weightExercises.some((item) => item.id === next.id);
            editor.setWeightExercises(
              exists
                ? editor.weightExercises.map((item) => (item.id === next.id ? next : item))
                : [...editor.weightExercises, next],
            );
            setWeightModal(null);
          }}
        />
      ) : null}

      {stretchModal ? (
        <StretchEntryModal
          draft={stretchModal}
          categoryOptions={collectStretchCategoryOptions(
            editor.stretchEntries,
            stretchModal.category,
          )}
          onClose={() => setStretchModal(null)}
          onSave={(next) => {
            const exists = editor.stretchEntries.some((item) => item.id === next.id);
            editor.setStretchEntries(
              exists
                ? editor.stretchEntries.map((item) => (item.id === next.id ? next : item))
                : [...editor.stretchEntries, next],
            );
            setStretchModal(null);
          }}
        />
      ) : null}

      {cardioModal ? (
        <CardioActivityModal
          draft={cardioModal}
          onClose={() => setCardioModal(null)}
          onSave={(next) => {
            editor.setCardioActivities(
              editor.cardioActivities.map((item) =>
                item.id === next.id ? next : item,
              ),
            );
            setCardioModal(null);
          }}
        />
      ) : null}
    </div>
  );
}

function matchesQuery(query: string, ...fields: string[]): boolean {
  const q = query.trim().toLowerCase();
  if (!q) return true;
  return fields.some((field) => field.toLowerCase().includes(q));
}

function normalizeTargetBodyPart(part: string): string {
  return part.trim().toLowerCase().replace(/\s+/g, " ");
}

function selectedStretchTargetBodyParts(parts: string[]): string[] {
  const selected = new Set(parts.map(normalizeTargetBodyPart));
  return STRETCH_TARGET_BODY_PART_OPTIONS.filter((option) => selected.has(option));
}

function TabButton({
  active,
  onClick,
  children,
}: {
  active: boolean;
  onClick: () => void;
  children: ReactNode;
}) {
  return (
    <button
      type="button"
      className={active ? "btn-primary text-sm" : "btn-ghost text-sm"}
      onClick={onClick}
    >
      {children}
    </button>
  );
}

function CategorySection({
  title,
  count,
  onAdd,
  children,
}: {
  title: string;
  count: number;
  onAdd?: () => void;
  children: ReactNode;
}) {
  return (
    <details className="card group" open>
      <summary className="cursor-pointer list-none px-4 py-3 flex items-center justify-between gap-3">
        <div>
          <h3 className="font-semibold text-heading inline">{title}</h3>
          <span className="text-sm text-muted ml-2">{count}</span>
        </div>
        <div className="flex items-center gap-2">
          {onAdd ? (
            <button
              type="button"
              className="btn-ghost text-xs py-1 px-2"
              onClick={(e) => {
                e.preventDefault();
                onAdd();
              }}
            >
              Add
            </button>
          ) : null}
          <span className="text-muted text-xs group-open:rotate-180 transition-transform">
            ▾
          </span>
        </div>
      </summary>
      <div className="border-t border-outline/30 divide-y divide-outline/20">
        {children}
      </div>
    </details>
  );
}

/** "Last Nov 24 · 230 lb × 5 · 215 lb × 5, 5 · 1RM 268 lb" under a logged exercise. */
function liftStatsLine(stat: LiftListStat | undefined, unit: BodyWeightUnit, todayIso: string): string | undefined {
  if (!stat) return undefined;
  const parts = [`Last ${liftDateLabel(stat.lastDate, todayIso)}`];
  const sets = compactSetsLine(stat.lastEntry, unit, false);
  if (sets) parts.push(sets);
  if (stat.bestEstOneRmKg != null) {
    const v = unit === "KG" ? stat.bestEstOneRmKg : kgToLb(stat.bestEstOneRmKg);
    parts.push(`1RM ${Math.round(v)} ${weightLoadUnitSuffix(unit)}`);
  }
  return parts.join(" · ");
}

function liftRecordBadge(stat: LiftListStat | undefined, todayIso: string): string | undefined {
  if (!stat?.lastRecordDate) return undefined;
  return daysBetween(stat.lastRecordDate, todayIso) <= RECENT_RECORD_DAYS ? "PR" : undefined;
}

function CatalogRow({
  title,
  titleTo,
  subtitle,
  stats,
  badge,
  meta,
  onEdit,
  onDelete,
  removal = "Delete",
}: {
  title: string;
  /** Where the title links to, for an exercise with its own stats page. */
  titleTo?: string;
  subtitle?: string;
  /** A line on what was done last time, under the subtitle. */
  stats?: string;
  /** A short tag after the title, like "PR" for a recent record. */
  badge?: string;
  meta?: string;
  onEdit: () => void;
  onDelete?: () => void;
  /** What taking it away is called, or null when it can't be. */
  removal?: string | null;
}) {
  return (
    <div className="px-4 py-3 flex items-start gap-3">
      <div className="flex-1 min-w-0">
        <p className="font-medium text-heading truncate">
          {titleTo ? (
            <Link to={titleTo} className="hover:underline">
              {title}
            </Link>
          ) : (
            title
          )}
          {badge ? (
            <span className="ml-2 rounded-pill border border-[var(--erv-primary)]/50 px-2 text-xs font-semibold text-[var(--erv-primary)]">
              {badge}
            </span>
          ) : null}
        </p>
        {subtitle ? <p className="text-sm text-muted truncate">{subtitle}</p> : null}
        {stats ? <p className="text-xs text-muted truncate">{stats}</p> : null}
      </div>
      {meta ? (
        <span className="text-[10px] uppercase tracking-wide text-muted border border-outline/40 rounded-pill px-2 py-0.5">
          {meta}
        </span>
      ) : null}
      <div className="flex gap-1 shrink-0">
        {titleTo ? (
          <Link to={titleTo} className="btn-ghost text-xs py-1 px-2">
            Stats
          </Link>
        ) : null}
        <button type="button" className="btn-ghost text-xs py-1 px-2" onClick={onEdit}>
          Edit
        </button>
        {onDelete && removal ? (
          <button type="button" className="btn-ghost text-xs py-1 px-2" onClick={onDelete}>
            {removal}
          </button>
        ) : null}
      </div>
    </div>
  );
}

/**
 * On ERV's own server a built-in entry can't go, because the apps carry it. A changed one can be put
 * back as it was.
 */
function removalOf(type: "exercise" | "stretch", id: string): "Delete" | "Restore" | null {
  if (!SERVER) return "Delete";
  const row = theApp().store.find(type, id);
  return row ? (row.overrides_catalog ? "Restore" : "Delete") : null;
}

function removalQuestion(type: "exercise" | "stretch", id: string, name: string): string {
  if (removalOf(type, id) === "Restore") return `Put “${name}” back as it was built in? Your changes to it go.`;
  return words(`Remove “${name}” from the draft catalog?`, `Delete “${name}”? Workouts you already logged keep it.`);
}

function EmptyCatalogHint({
  kind,
  hasFilter,
  onClearFilters,
}: {
  kind: EditorTab;
  hasFilter?: boolean;
  onClearFilters?: () => void;
}) {
  return (
    <div className="card p-4 text-sm text-muted space-y-3">
      <p>
        {hasFilter
          ? "No items match your filter."
          : kind === "weight"
            ? words("No weight exercises on the relay yet.", "No weight exercises yet.")
            : kind === "stretch"
              ? words("No stretches on the relay yet. Sync ERV on your phone to bootstrap the stretch catalog, or add stretches here.", "No stretches yet.")
              : words("No cardio activities on the relay yet. Sync ERV on your phone to bootstrap the cardio catalog.", "No cardio activities yet.")}
      </p>
      {hasFilter && onClearFilters ? (
        <button type="button" className="btn-ghost text-sm" onClick={onClearFilters}>
          Clear filters
        </button>
      ) : null}
    </div>
  );
}

function ModalShell({
  title,
  onClose,
  onSubmit,
  children,
}: {
  title: string;
  onClose: () => void;
  onSubmit: (e: FormEvent) => void;
  children: ReactNode;
}) {
  return (
    <div
      className="fixed inset-0 z-50 flex items-center justify-center p-4 bg-black/40"
      role="dialog"
      aria-modal="true"
    >
      <div className="card w-full max-w-lg max-h-[90vh] overflow-y-auto p-4 space-y-4">
        <div className="flex items-center justify-between gap-3">
          <h3 className="text-lg font-semibold text-heading">{title}</h3>
          <button type="button" className="btn-ghost text-sm py-1 px-2" onClick={onClose}>
            Close
          </button>
        </div>
        <form className="space-y-4" onSubmit={onSubmit}>
          {children}
          <div className="flex gap-2 justify-end">
            <button type="button" className="btn-ghost text-sm" onClick={onClose}>
              Cancel
            </button>
            <button type="submit" className="btn-primary text-sm">
              Save
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}

function WeightExerciseModal({
  draft,
  muscleGroupOptions,
  onClose,
  onSave,
}: {
  draft: WeightDraft;
  muscleGroupOptions: string[];
  onClose: () => void;
  onSave: (next: WeightDraft) => void;
}) {
  const [form, setForm] = useState(draft);
  const isNew = !draft.name;

  return (
    <ModalShell
      title={isNew ? "Add weight exercise" : "Edit weight exercise"}
      onClose={onClose}
      onSubmit={(e) => {
        e.preventDefault();
        if (!form.name.trim()) return;
        const muscleGroup = normalizeCatalogGroupKey(form.muscleGroup);
        if (!muscleGroup) return;
        onSave({ ...form, name: form.name.trim(), muscleGroup });
      }}
    >
      <Field label="Name">
        <input
          className="input"
          value={form.name}
          onChange={(e) => setForm({ ...form, name: e.target.value })}
          required
        />
      </Field>
      <CatalogGroupSelect
        label="Muscle group"
        value={form.muscleGroup}
        options={muscleGroupOptions}
        onChange={(muscleGroup) => setForm({ ...form, muscleGroup })}
        customHint="This muscle group will appear in the dropdown for future exercises."
      />
      <div className="grid grid-cols-2 gap-3">
        <Field label="Push / pull">
          <select
            className="input"
            value={form.pushOrPull}
            onChange={(e) =>
              setForm({ ...form, pushOrPull: e.target.value as "push" | "pull" })
            }
          >
            <option value="push">Push</option>
            <option value="pull">Pull</option>
          </select>
        </Field>
        <Field label="Equipment">
          <select
            className="input"
            value={form.equipment}
            onChange={(e) => setForm({ ...form, equipment: e.target.value })}
          >
            {WEIGHT_EQUIPMENT_OPTIONS.map((option) => (
              <option key={option} value={option}>
                {formatCategoryLabel(option)}
              </option>
            ))}
          </select>
        </Field>
      </div>
      <div className="flex flex-wrap gap-4 text-sm">
        <label className="flex items-center gap-2">
          <input
            type="checkbox"
            checked={form.hiitCapable ?? false}
            onChange={(e) => setForm({ ...form, hiitCapable: e.target.checked })}
          />
          HIIT capable
        </label>
        <label className="flex items-center gap-2">
          <input
            type="checkbox"
            checked={form.timePerSetCapable ?? false}
            onChange={(e) =>
              setForm({
                ...form,
                timePerSetCapable: e.target.checked,
                repPerSetCapable: e.target.checked ? form.repPerSetCapable ?? true : true,
              })
            }
          />
          Timed sets
        </label>
        {form.timePerSetCapable ? (
          <label className="flex items-center gap-2">
            <input
              type="checkbox"
              checked={form.repPerSetCapable !== false}
              onChange={(e) => setForm({ ...form, repPerSetCapable: e.target.checked })}
            />
            Also allow rep-based sets
          </label>
        ) : null}
      </div>
      <p className="text-xs text-muted font-mono break-all">id: {form.id}</p>
    </ModalShell>
  );
}

function StretchEntryModal({
  draft,
  categoryOptions,
  onClose,
  onSave,
}: {
  draft: StretchDraft;
  categoryOptions: string[];
  onClose: () => void;
  onSave: (next: StretchDraft) => void;
}) {
  const [form, setForm] = useState(draft);
  const selectedTargetBodyParts = selectedStretchTargetBodyParts(form.targetBodyParts);
  const selectedTargetBodyPartSet = new Set(selectedTargetBodyParts);
  const toggleTargetBodyPart = (part: string) => {
    const next = new Set(selectedTargetBodyParts);
    if (next.has(part)) {
      next.delete(part);
    } else {
      next.add(part);
    }
    setForm({
      ...form,
      targetBodyParts: STRETCH_TARGET_BODY_PART_OPTIONS.filter((option) => next.has(option)),
    });
  };

  return (
    <ModalShell
      title={draft.name ? "Edit stretch" : "Add stretch"}
      onClose={onClose}
      onSubmit={(e) => {
        e.preventDefault();
        if (!form.name.trim()) return;
        const category = normalizeCatalogGroupKey(form.category) || "other";
        onSave({
          ...form,
          name: form.name.trim(),
          category,
          targetBodyParts: selectedStretchTargetBodyParts(form.targetBodyParts),
        });
      }}
    >
      <Field label="Name">
        <input
          className="input"
          value={form.name}
          onChange={(e) => setForm({ ...form, name: e.target.value })}
          required
        />
      </Field>
      <CatalogGroupSelect
        label="Category"
        value={form.category}
        options={categoryOptions}
        onChange={(category) => setForm({ ...form, category })}
        customHint="This category will appear in the dropdown for future stretches."
      />
      <Field label="Target body parts">
        <div className="flex flex-wrap gap-2 rounded-card border border-outline/40 bg-[var(--erv-input-bg)] p-2">
          {STRETCH_TARGET_BODY_PART_OPTIONS.map((part) => {
            const selected = selectedTargetBodyPartSet.has(part);
            return (
              <button
                key={part}
                type="button"
                className={selected ? "btn-primary text-xs py-1 px-3" : "btn-ghost text-xs py-1 px-3"}
                aria-pressed={selected}
                onClick={() => toggleTargetBodyPart(part)}
              >
                {formatCategoryLabel(part)}
              </button>
            );
          })}
        </div>
        <p className="mt-1 text-xs text-muted">
          Choose each area this stretch targets.
        </p>
      </Field>
      <Field label="Procedure / cues">
        <textarea
          className="input min-h-[96px]"
          value={form.procedure}
          onChange={(e) => setForm({ ...form, procedure: e.target.value })}
        />
      </Field>
      <label className="flex items-center gap-2 text-sm">
        <input
          type="checkbox"
          checked={form.requiresBothSides}
          onChange={(e) => setForm({ ...form, requiresBothSides: e.target.checked })}
        />
        Requires both sides
      </label>
      <p className="text-xs text-muted font-mono break-all">id: {form.id}</p>
    </ModalShell>
  );
}

function CardioActivityModal({
  draft,
  onClose,
  onSave,
}: {
  draft: CardioCatalogActivity;
  onClose: () => void;
  onSave: (next: CardioCatalogActivity) => void;
}) {
  const [form, setForm] = useState(draft);

  return (
    <ModalShell
      title="Edit cardio activity"
      onClose={onClose}
      onSubmit={(e) => {
        e.preventDefault();
        if (!form.displayName.trim()) return;
        onSave({ ...form, displayName: form.displayName.trim() });
      }}
    >
      <Field label="Display name">
        <input
          className="input"
          value={form.displayName}
          onChange={(e) => setForm({ ...form, displayName: e.target.value })}
          required
        />
      </Field>
      <p className="text-sm text-muted">
        Activity id <code className="text-xs">{form.id}</code> is fixed (matches the Android
        enum). Custom cardio types belong in the cardio routines master, not this catalog.
      </p>
      <div className="flex flex-wrap gap-4 text-sm">
        <label className="flex items-center gap-2">
          <input
            type="checkbox"
            checked={form.offersHiitIntervalTemplate}
            onChange={(e) =>
              setForm({ ...form, offersHiitIntervalTemplate: e.target.checked })
            }
          />
          HIIT interval template
        </label>
        <label className="flex items-center gap-2">
          <input
            type="checkbox"
            checked={form.supportsTreadmillModality}
            onChange={(e) =>
              setForm({ ...form, supportsTreadmillModality: e.target.checked })
            }
          />
          Treadmill modality
        </label>
      </div>
    </ModalShell>
  );
}

function Field({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div>
      <FieldLabel className="label">{label}</FieldLabel>
      {children}
    </div>
  );
}

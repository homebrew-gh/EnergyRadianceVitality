import { useState } from "react";
import { formatWeightKg } from "../../lib/trainingHistory";
import type { BodyWeightUnit } from "../../lib/fitnessEquipment";
import {
  formatWeightLoadNumber,
  parseWeightInputToKg,
  weightLoadUnitSuffix,
} from "../../lib/weightLoadUnit";
import { applyTargetWeightToPrescription } from "../../lib/workoutPrescriptionHints";
import { applySets } from "../../lib/liftRowFields";
import {
  addWarmupSetsToPrescription,
  clearWarmupSets,
  defaultBarWeightKg,
  effectiveWorkingWeightKg,
  isWarmupSet,
  recalculateWarmupSets,
  removeWarmupSetAt,
  splitPrescriptionSets,
  updateWarmupSetAt,
  workingSetCount,
} from "../../lib/warmupSets";
import type { WeightExercise } from "../../lib/weightTraining";
import { PlateLoadHint } from "../PlateLoadHint";
import {
  DEFAULT_TIMED_PREP_SECONDS,
  ensurePrescriptionSets,
  readOptionalNonNegativeInt,
  readOptionalPositiveInt,
  prescriptionSetTargets,
  prescriptionUsesPerSide,
  syncPrescriptionSetCount,
  type WorkoutWeightPrescription,
  type WorkoutPrescriptionSet,
  type WorkoutPrescriptionSetSide,
  type WeightSetLoggingStyle,
} from "../../lib/workoutTraining";
import { FieldLabel, SectionHeader } from "../FieldLabel";

/** Per-set targets for one lift: the set detail editor behind a weight row's settings. */
export function WeightPrescriptionFields({
  prescription,
  loggingStyle,
  onChange,
  compact = false,
  suggestedTargetKg,
  warmupReferenceWeightKg,
  supportsTargetWeight = loggingStyle !== "time_only",
  weightLoadUnit = "LB",
  exercise,
}: {
  prescription: WorkoutWeightPrescription;
  loggingStyle: WeightSetLoggingStyle;
  onChange: (next: WorkoutWeightPrescription) => void;
  compact?: boolean;
  suggestedTargetKg?: number | null;
  warmupReferenceWeightKg?: number | null;
  supportsTargetWeight?: boolean;
  weightLoadUnit?: BodyWeightUnit;
  /** The lift, so barbell exercises can show plates per side. */
  exercise?: WeightExercise | null;
}) {
  const [showPerSetEditor, setShowPerSetEditor] = useState(() => {
    const sets = (prescription.sets ?? []).filter((s) => !isWarmupSet(s));
    if (sets.length < 2) return false;
    const reps = (s: WorkoutPrescriptionSet) => prescriptionSetTargets(s).reps;
    const load = (s: WorkoutPrescriptionSet) => prescriptionSetTargets(s).weightKg;
    const rir = (s: WorkoutPrescriptionSet) => s.rir ?? null;
    const first = sets[0]!;
    return sets.some(
      (s) =>
        reps(s) !== reps(first) ||
        load(s) !== load(first) ||
        rir(s) !== rir(first),
    );
  });
  const gridClass = compact
    ? "grid grid-cols-2 sm:grid-cols-3 gap-2"
    : "grid grid-cols-2 sm:grid-cols-3 lg:grid-cols-6 gap-2";

  const isMaxReps = prescription.mode === "max_reps";
  const timedPrescription =
    loggingStyle === "time_only" ||
    (loggingStyle === "reps_or_time" && prescription.mode === "time_based");
  const perSide = prescriptionUsesPerSide(prescription);

  const field = (
    label: string,
    value: number | null | undefined,
    onValue: (next: number | null) => void,
    opts?: { min?: number; positive?: boolean },
  ) => (
    <label className="text-xs space-y-1">
      <FieldLabel>{label}</FieldLabel>
      <input
        className="input w-full"
        type="number"
        min={opts?.min ?? 0}
        value={value ?? ""}
        onChange={(e) => {
          onValue(
            opts?.positive
              ? readOptionalPositiveInt(e.target.value, value)
              : readOptionalNonNegativeInt(e.target.value, value),
          );
        }}
      />
    </label>
  );

  const loadSuffix = weightLoadUnitSuffix(weightLoadUnit);

  const weightField = (
    label: string,
    kgValue: number | null | undefined,
    onKgValue: (next: number | null) => void,
    ghostHint?: string | null,
  ) => {
    const displayValue =
      kgValue != null ? formatWeightLoadNumber(kgValue, weightLoadUnit) : "";
    return (
      <label className="text-xs space-y-1">
        <FieldLabel>{label}</FieldLabel>
        <input
          className="input w-full"
          type="number"
          min={0}
          step="any"
          placeholder={ghostHint ?? undefined}
          value={displayValue}
          onChange={(e) => {
            const raw = e.target.value.trim();
            if (!raw) {
              onKgValue(null);
              return;
            }
            const kg = parseWeightInputToKg(raw, weightLoadUnit);
            onKgValue(kg ?? kgValue ?? null);
          }}
        />
        {ghostHint && (kgValue == null || kgValue === 0) ? (
          <span className="text-[10px] text-muted block">{ghostHint}</span>
        ) : null}
      </label>
    );
  };

  const weightGhostHint =
    suggestedTargetKg != null && (prescription.targetWeightKg == null || prescription.targetWeightKg === 0)
      ? `Baseline: ${formatWeightKg(suggestedTargetKg, weightLoadUnit)}`
      : null;

  const updateSetAt = (index: number, patch: Partial<WorkoutPrescriptionSet>) => {
    const sets = ensurePrescriptionSets(prescription);
    sets[index] = { ...sets[index], ...patch };
    onChange({ ...prescription, sets, setCount: sets.length });
  };

  const { warmups } = splitPrescriptionSets(prescription);
  const workingCountValue = workingSetCount(prescription);
  const refWorkingKg = effectiveWorkingWeightKg(prescription) ?? warmupReferenceWeightKg ?? suggestedTargetKg ?? null;
  const barWeightKg = defaultBarWeightKg(exercise, weightLoadUnit);
  const firstWorking = (prescription.sets ?? []).find((s) => !isWarmupSet(s));
  const ensureSetsForPerSide = () => {
    const base =
      warmups.length > 0
        ? applySets(prescription, String(workingCountValue))
        : syncPrescriptionSetCount(prescription, workingCountValue);
    const sets = (base.sets ?? []).map((s) => ({ ...s }));
    const idx = Math.max(0, sets.findIndex((s) => !isWarmupSet(s)));
    return { sets, idx };
  };

  return (
    <div className="space-y-2">
      {loggingStyle !== "time_only" ? (
        <div className="flex flex-wrap gap-2">
          <button
            type="button"
            className={`btn-ghost text-xs py-1 px-2 ${
              !isMaxReps && prescription.mode !== "time_based" ? "erv-pulse-border" : ""
            }`}
            onClick={() =>
              onChange({
                ...prescription,
                mode: "straight",
                durationSeconds: null,
              })
            }
          >
            Straight
          </button>
          <button
            type="button"
            className={`btn-ghost text-xs py-1 px-2 ${isMaxReps ? "erv-pulse-border" : ""}`}
            onClick={() =>
              onChange({
                ...prescription,
                mode: "max_reps",
                targetReps: null,
                repRangeMin: null,
                repRangeMax: null,
                durationSeconds: null,
              })
            }
          >
            Max reps
          </button>
          {loggingStyle === "reps_or_time" ? (
            <button
              type="button"
              className={`btn-ghost text-xs py-1 px-2 ${
                prescription.mode === "time_based" ? "erv-pulse-border" : ""
              }`}
              onClick={() =>
                onChange({
                  ...prescription,
                  mode: "time_based",
                  targetReps: null,
                  repRangeMin: null,
                  repRangeMax: null,
                  durationSeconds: prescription.durationSeconds ?? 45,
                  timedPrepSeconds: prescription.timedPrepSeconds ?? DEFAULT_TIMED_PREP_SECONDS,
                })
              }
            >
              Time
            </button>
          ) : null}
        </div>
      ) : null}
      <div className={gridClass}>
        {field(warmups.length > 0 ? "Working sets" : "Sets", workingCountValue, (setCount) => {
          if (setCount == null) return;
          onChange(applySets(prescription, String(setCount)));
        }, { positive: true })}
        {timedPrescription
          ? field(
              loggingStyle === "time_only" ? "Target duration (s)" : "Target hold (s)",
              prescription.durationSeconds ?? null,
              (durationSeconds) =>
                onChange({
                  ...prescription,
                  durationSeconds,
                  mode: "time_based",
                }),
              { positive: true },
            )
          : null}
        {timedPrescription
          ? field(
              "Start countdown (s)",
              prescription.timedPrepSeconds ?? null,
              (timedPrepSeconds) =>
                onChange({
                  ...prescription,
                  timedPrepSeconds,
                  mode: "time_based",
                }),
              { min: 0 },
            )
          : null}
        {!timedPrescription && !isMaxReps && !perSide && !showPerSetEditor
          ? field("Target reps", prescription.targetReps ?? null, (targetReps) =>
              onChange({
                ...prescription,
                targetReps,
                ...(targetReps != null ? { repRangeMin: null, repRangeMax: null } : {}),
              }),
              { positive: true },
            )
          : null}
        {!timedPrescription && !isMaxReps && !perSide && !showPerSetEditor
          ? field("Reps min", prescription.repRangeMin ?? null, (repRangeMin) =>
              onChange({
                ...prescription,
                repRangeMin,
                ...(repRangeMin != null ? { targetReps: null } : {}),
              }),
              { positive: true },
            )
          : null}
        {!timedPrescription && !isMaxReps && !perSide && !showPerSetEditor
          ? field("Reps max", prescription.repRangeMax ?? null, (repRangeMax) =>
              onChange({
                ...prescription,
                repRangeMax,
                ...(repRangeMax != null ? { targetReps: null } : {}),
              }),
              { positive: true },
            )
          : null}
        {supportsTargetWeight && !isMaxReps && !showPerSetEditor
          ? weightField(
              `Target weight (${loadSuffix})`,
              prescription.targetWeightKg ?? null,
              (targetWeightKg) => onChange({ ...prescription, targetWeightKg }),
              weightGhostHint,
            )
          : null}
        {supportsTargetWeight && !isMaxReps && !showPerSetEditor ? (
          <div className="col-span-full">
            <PlateLoadHint
              key={exercise?.id ?? "none"}
              exercise={exercise}
              targetKg={prescription.targetWeightKg}
              weightLoadUnit={weightLoadUnit}
              onUseWeightKg={(targetWeightKg) => onChange({ ...prescription, targetWeightKg })}
            />
          </div>
        ) : null}
        {!timedPrescription && !isMaxReps
          ? field("Target RIR", prescription.targetRir ?? null, (targetRir) =>
              onChange({ ...prescription, targetRir }),
            )
          : null}
        {weightGhostHint ? (
          <div className="col-span-full">
            <button
              type="button"
              className="btn-ghost text-xs py-0.5 px-2"
              onClick={() =>
                onChange(
                  applyTargetWeightToPrescription(prescription, suggestedTargetKg!) ?? prescription,
                )
              }
            >
              Use baseline load ({formatWeightKg(suggestedTargetKg!, weightLoadUnit)})
            </button>
          </div>
        ) : null}
        {field(
          "Rest between sets (s)",
          prescription.restBetweenSetsSeconds ?? null,
          (restBetweenSetsSeconds) => onChange({ ...prescription, restBetweenSetsSeconds }),
        )}
        {field(
          "Rest after exercise (s)",
          prescription.restAfterExerciseSeconds ?? null,
          (restAfterExerciseSeconds) => onChange({ ...prescription, restAfterExerciseSeconds }),
        )}
      </div>
      {!timedPrescription && !isMaxReps && !perSide ? (
        <div className="space-y-2 rounded-card border border-outline/30 p-2">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <SectionHeader className="text-xs font-medium text-muted">
              Warm-up sets
            </SectionHeader>
            <div className="flex flex-wrap gap-1 text-xs">
              <button
                type="button"
                className="btn-ghost px-2 py-0.5 text-xs"
                onClick={() =>
                  onChange(
                    addWarmupSetsToPrescription(prescription, {
                      addCount: 1,
                      workingWeightKg: refWorkingKg,
                      unit: weightLoadUnit,
                      barWeightKg,
                    }),
                  )
                }
              >
                + 1 Warm-up
              </button>
              {warmups.length === 0 ? (
                <button
                  type="button"
                  className="btn-ghost px-2 py-0.5 text-xs"
                  onClick={() =>
                    onChange(
                      addWarmupSetsToPrescription(prescription, {
                        addCount: 2,
                        workingWeightKg: refWorkingKg,
                        unit: weightLoadUnit,
                        barWeightKg,
                      }),
                    )
                  }
                >
                  + 2 Warm-ups
                </button>
              ) : null}
              {warmups.length > 0 && refWorkingKg != null ? (
                <button
                  type="button"
                  className="btn-ghost px-2 py-0.5 text-xs"
                  onClick={() =>
                    onChange(recalculateWarmupSets(prescription, refWorkingKg, weightLoadUnit, barWeightKg))
                  }
                >
                  Recalculate
                </button>
              ) : null}
              {warmups.length > 0 ? (
                <button
                  type="button"
                  className="btn-ghost px-2 py-0.5 text-xs text-[var(--erv-error)]"
                  onClick={() => onChange(clearWarmupSets(prescription))}
                >
                  Clear
                </button>
              ) : null}
            </div>
          </div>
          {warmups.length > 0 ? (
            <div className="space-y-2">
              {warmups.map((set, warmupIndex) => (
                <div key={warmupIndex} className="grid grid-cols-[6rem_1fr_1fr_auto] gap-2 items-end">
                  <span className="text-xs text-muted pb-2">Warm-up {warmupIndex + 1}</span>
                  {field("Reps", prescriptionSetTargets(set).reps, (reps) =>
                    onChange(updateWarmupSetAt(prescription, warmupIndex, { reps, targetReps: reps })),
                    { positive: true },
                  )}
                  {supportsTargetWeight
                    ? weightField(
                        `Weight (${loadSuffix})`,
                        prescriptionSetTargets(set).weightKg,
                        (weightKg) =>
                          onChange(
                            updateWarmupSetAt(prescription, warmupIndex, { weightKg, targetWeightKg: weightKg }),
                          ),
                      )
                    : null}
                  <button
                    type="button"
                    className="btn-ghost px-2 py-1.5 text-xs text-muted hover:text-[var(--erv-error)]"
                    aria-label={`Remove warm-up ${warmupIndex + 1}`}
                    onClick={() => onChange(removeWarmupSetAt(prescription, warmupIndex))}
                  >
                    ×
                  </button>
                </div>
              ))}
            </div>
          ) : (
            <p className="text-xs text-muted">
              Warm-ups run before Working Set 1 and stay out of working-set counts, records, and volume.
            </p>
          )}
        </div>
      ) : null}
      {!timedPrescription && !isMaxReps ? (
        <div className="flex flex-wrap items-center gap-3 text-xs">
          <label className="inline-flex items-center gap-1">
            <input
              type="checkbox"
              checked={perSide}
              onChange={(e) => {
                if (!e.target.checked) {
                  const sets = (prescription.sets ?? []).map((s) =>
                    isWarmupSet(s) ? s : { ...s, repsPerSide: null, side: null },
                  );
                  onChange({ ...prescription, sets });
                  return;
                }
                const { sets, idx } = ensureSetsForPerSide();
                sets[idx] = {
                  ...sets[idx],
                  repsPerSide: sets[idx]?.repsPerSide ?? prescription.targetReps ?? 10,
                  side: (sets[idx]?.side as WorkoutPrescriptionSetSide | null) ?? "each",
                };
                onChange({ ...prescription, sets, setCount: sets.length });
              }}
            />
            Per-side reps
          </label>
          {!perSide ? (
            <button
              type="button"
              className="btn-ghost text-xs py-0.5 px-2"
              onClick={() => setShowPerSetEditor((v) => !v)}
            >
              {showPerSetEditor ? "Hide per-set editor" : "Edit individual sets"}
            </button>
          ) : null}
        </div>
      ) : null}
      {perSide ? (
        <div className="grid grid-cols-2 gap-2">
          {field("Reps per side", firstWorking?.repsPerSide ?? null, (repsPerSide) => {
            const { sets, idx } = ensureSetsForPerSide();
            sets[idx] = {
              ...sets[idx],
              repsPerSide,
              side: sets[idx]?.side ?? "each",
            };
            onChange({ ...prescription, sets, setCount: sets.length });
          }, { positive: true })}
          <label className="text-xs space-y-1">
            <FieldLabel>Side</FieldLabel>
            <select
              className="input w-full"
              value={firstWorking?.side ?? "each"}
              onChange={(e) => {
                const { sets, idx } = ensureSetsForPerSide();
                sets[idx] = {
                  ...sets[idx],
                  side: e.target.value as WorkoutPrescriptionSetSide,
                };
                onChange({ ...prescription, sets, setCount: sets.length });
              }}
            >
              <option value="each">Each side</option>
              <option value="left">Left</option>
              <option value="right">Right</option>
              <option value="alternating">Alternating</option>
            </select>
          </label>
        </div>
      ) : null}
      {showPerSetEditor && !perSide && !isMaxReps && !timedPrescription ? (
        <div className="space-y-2 rounded-card border border-outline/30 p-2">
          {(() => {
            const sets = ensurePrescriptionSets(prescription);
            const workingIndexes = sets
              .map((s, idx) => (!isWarmupSet(s) ? idx : -1))
              .filter((idx) => idx >= 0);
            const canCopyFirstDown = workingIndexes.length >= 2;
            const copyFirstWorkingDown = () => {
              if (!canCopyFirstDown) return;
              const first = sets[workingIndexes[0]!]!;
              const firstTargets = prescriptionSetTargets(first);
              const nextSets = sets.map((s, idx) =>
                idx === workingIndexes[0] || isWarmupSet(s)
                  ? s
                  : {
                      ...s,
                      reps: firstTargets.reps,
                      targetReps: firstTargets.reps,
                      weightKg: firstTargets.weightKg,
                      targetWeightKg: firstTargets.weightKg,
                      rir: first.rir ?? null,
                    },
              );
              onChange({ ...prescription, sets: nextSets, setCount: nextSets.length });
            };
            const addWorkingSet = () => {
              const lastWorking =
                workingIndexes.length > 0 ? sets[workingIndexes[workingIndexes.length - 1]!] : null;
              const nextSet: WorkoutPrescriptionSet = lastWorking
                ? { ...lastWorking, warmup: null }
                : {};
              const nextSets = [...sets, nextSet];
              onChange({ ...prescription, sets: nextSets, setCount: nextSets.length });
            };
            const removeSetAt = (index: number) => {
              const target = sets[index];
              if (!target) return;
              if (!isWarmupSet(target) && workingIndexes.length <= 1) return;
              const nextSets = sets.filter((_, i) => i !== index);
              onChange({ ...prescription, sets: nextSets, setCount: nextSets.length });
            };
            const rowGridClass = supportsTargetWeight
              ? "grid grid-cols-[7.5rem_1fr_1fr_1fr_auto] gap-2 items-end"
              : "grid grid-cols-[7.5rem_1fr_1fr_auto] gap-2 items-end";
            let warmupNumber = 0;
            let workingNumber = 0;
            return (
              <>
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <SectionHeader className="text-xs font-medium text-muted">
                    Per-set targets
                  </SectionHeader>
                  <div className="flex flex-wrap gap-1 text-xs">
                    {canCopyFirstDown ? (
                      <button
                        type="button"
                        className="btn-ghost px-2 py-0.5 text-xs"
                        onClick={copyFirstWorkingDown}
                      >
                        Copy Set 1 Down
                      </button>
                    ) : null}
                    <button
                      type="button"
                      className="btn-ghost px-2 py-0.5 text-xs"
                      onClick={addWorkingSet}
                    >
                      + Add Set
                    </button>
                  </div>
                </div>
                {sets.map((set, index) => {
                  const isWarmup = set.warmup === true;
                  const rowLabel = isWarmup ? `Warm-up ${++warmupNumber}` : `Set ${++workingNumber}`;
                  const canRemove = isWarmup || workingIndexes.length > 1;
                  return (
                    <div key={index} className={rowGridClass}>
                      <div className="text-xs pb-2 space-y-1">
                        <span className="text-muted block">{rowLabel}</span>
                        <label className="inline-flex items-center gap-1" title="Warm-ups stay out of records and volume">
                          <input
                            type="checkbox"
                            checked={isWarmup}
                            onChange={(e) => updateSetAt(index, { warmup: e.target.checked ? true : null })}
                          />
                          <FieldLabel>Warm-up</FieldLabel>
                        </label>
                      </div>
                      {field("Reps", prescriptionSetTargets(set).reps, (reps) =>
                        updateSetAt(index, { reps, targetReps: reps }),
                        { positive: true },
                      )}
                      {supportsTargetWeight
                        ? weightField(
                            `Weight (${loadSuffix})`,
                            prescriptionSetTargets(set).weightKg,
                            (weightKg) => updateSetAt(index, { weightKg, targetWeightKg: weightKg }),
                          )
                        : null}
                      {field("RIR", set.rir ?? null, (rir) => updateSetAt(index, { rir }))}
                      <button
                        type="button"
                        className="btn-ghost px-2 py-1.5 text-xs text-muted hover:text-[var(--erv-error)] disabled:opacity-30"
                        disabled={!canRemove}
                        aria-label={`Remove ${rowLabel.toLowerCase()}`}
                        onClick={() => removeSetAt(index)}
                      >
                        ×
                      </button>
                    </div>
                  );
                })}
              </>
            );
          })()}
        </div>
      ) : null}
    </div>
  );
}

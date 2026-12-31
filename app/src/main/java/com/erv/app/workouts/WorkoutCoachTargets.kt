package com.erv.app.workouts

import com.erv.app.data.BodyWeightUnit
import com.erv.app.data.CoachLiftTarget
import com.erv.app.data.CoachReviewSyncPayload
import com.erv.app.data.ResolvedCoachTarget
import com.erv.app.data.coachWorkoutNamesMatch
import com.erv.app.data.formatCoachLiftTargetLine
import com.erv.app.data.isStale
import com.erv.app.data.resolveCoachTarget
import com.erv.app.weighttraining.WeightExercise
import com.erv.app.weighttraining.WeightSet
import com.erv.app.weighttraining.WeightSetLoggingStyle
import com.erv.app.weighttraining.formatWeightLoadNumber
import com.erv.app.weighttraining.isWarmup
import com.erv.app.weighttraining.nominalWeight
import com.erv.app.weighttraining.nominalWeightToKg
import com.erv.app.weighttraining.setLoggingStyle
import com.erv.app.weighttraining.weightLoadUnitSuffix
import kotlin.math.abs
import kotlin.math.roundToInt

private val TIME_ONLY_LOADABLE_IDS = setOf(
    "erv-weight-exercise-db-farmers-carry-v1",
    "erv-weight-exercise-kb-carry-v1",
)

fun WeightExercise?.supportsCoachTargetWeight(): Boolean =
    !(this != null && setLoggingStyle() == WeightSetLoggingStyle.TIME_ONLY && id !in TIME_ONLY_LOADABLE_IDS)

sealed interface WorkoutCoachTargetMatch {
    data class Matched(
        val liftTarget: CoachLiftTarget,
        val resolved: ResolvedCoachTarget,
        val reviewWeightUnit: String,
        val displayLine: String,
        val scopedByWorkoutName: Boolean,
        val dupMismatch: Boolean,
        val mismatchReason: String? = null,
        val blockedHold: Boolean,
        val alreadyMatchesPlan: Boolean,
        val afterPrescription: WorkoutWeightPrescription,
    ) : WorkoutCoachTargetMatch

    data class ExcludedOtherWorkout(
        val liftTarget: CoachLiftTarget,
        val targetWorkoutName: String,
    ) : WorkoutCoachTargetMatch

    data object None : WorkoutCoachTargetMatch
}

private fun isKgUnit(reviewWeightUnit: String): Boolean =
    reviewWeightUnit.trim().equals("kg", ignoreCase = true)

fun roundCoachWeightKg(
    weightKg: Double,
    loadUnit: BodyWeightUnit,
    reviewWeightUnit: String,
): Double {
    val loadIsKg = loadUnit == BodyWeightUnit.KG
    if (loadIsKg == isKgUnit(reviewWeightUnit)) return weightKg
    val display = nominalWeight(weightKg, loadUnit)
    val rounded = (display * 2.0).roundToInt() / 2.0
    return if (rounded <= 0.0) weightKg else nominalWeightToKg(rounded, loadUnit)
}

fun formatCoachDisplayLine(
    liftTarget: CoachLiftTarget,
    resolved: ResolvedCoachTarget,
    reviewWeightUnit: String,
    loadUnit: BodyWeightUnit,
    supportsWeight: Boolean = true,
): String {
    val sameUnit = (loadUnit == BodyWeightUnit.KG) == isKgUnit(reviewWeightUnit)
    val shouldConvertWeight = !sameUnit && supportsWeight && resolved.weightKg != null
    if (!shouldConvertWeight) {
        formatCoachLiftTargetLine(liftTarget, reviewWeightUnit)?.let { return it }
    }

    val parts = buildString {
        if (supportsWeight && resolved.weightKg != null) {
            val roundedKg = roundCoachWeightKg(resolved.weightKg, loadUnit, reviewWeightUnit)
            val loadStr = formatWeightLoadNumber(roundedKg, loadUnit)
            val unitSuffix = weightLoadUnitSuffix(loadUnit)
            append("$loadStr $unitSuffix")
        }
        val repPart = when {
            resolved.perSetReps != null &&
                resolved.perSetReps.size > 1 &&
                resolved.perSetReps.toSet().size > 1 ->
                resolved.perSetReps.joinToString(", ")
            resolved.durationSeconds != null && resolved.targetReps == null ->
                if (resolved.setCount != null) "${resolved.setCount} × ${resolved.durationSeconds}s" else "${resolved.durationSeconds}s"
            resolved.repRangeMin != null && resolved.repRangeMax != null && resolved.repRangeMax > resolved.repRangeMin ->
                if (resolved.setCount != null) "${resolved.setCount} × ${resolved.repRangeMin}–${resolved.repRangeMax}" else "${resolved.repRangeMin}–${resolved.repRangeMax}"
            resolved.targetReps != null ->
                if (resolved.setCount != null) "${resolved.setCount} × ${resolved.targetReps}" else "${resolved.targetReps} reps"
            resolved.setCount != null ->
                "${resolved.setCount} sets"
            else -> null
        }
        if (repPart != null) {
            if (isNotEmpty()) append(" × ")
            append(repPart)
        }
        resolved.targetRir?.let { rir ->
            val formatted = if (rir % 1.0 == 0.0) rir.toInt().toString() else rir.toString()
            if (isNotEmpty()) append(" · ")
            append("$formatted RIR")
        }
    }
    return if (parts.isNotBlank()) "Coach: $parts" else formatCoachLiftTargetLine(liftTarget, reviewWeightUnit).orEmpty()
}

private fun WorkoutWeightPrescription.leadingWarmups(): List<WeightSet> =
    sets.takeWhile { it.isWarmup() }

private fun WorkoutWeightPrescription.workingSets(): List<WeightSet> =
    if (sets.isNotEmpty()) sets.drop(leadingWarmups().size) else emptyList()

private fun WorkoutWeightPrescription.workingSetCount(): Int? {
    val working = workingSets()
    if (working.isNotEmpty()) return working.size
    return setCount?.takeIf { it > 0 }
}

private fun WorkoutWeightPrescription.effectiveWorkingWeightKgForCoach(): Double? =
    workingSets().firstNotNullOfOrNull { set ->
        set.targetWeightKg?.takeIf { it > 0.0 } ?: set.weightKg?.takeIf { it > 0.0 }
    } ?: targetWeightKg?.takeIf { it > 0.0 }

private fun WorkoutWeightPrescription.currentRepCenter(): Double? {
    val min = repRangeMin?.takeIf { it > 0 }
    val max = repRangeMax?.takeIf { it > 0 }
    if (min != null && max != null && max >= min) return (min + max) / 2.0
    targetReps?.takeIf { it > 0 }?.let { return it.toDouble() }
    val first = workingSets().firstOrNull()
    val firstReps = first?.targetReps?.takeIf { it > 0 } ?: first?.reps?.takeIf { it > 0 }
    return firstReps?.toDouble()
}

private fun ResolvedCoachTarget.targetRepCenter(): Double? {
    if (repRangeMin != null && repRangeMax != null && repRangeMin > 0 && repRangeMax >= repRangeMin) {
        return (repRangeMin + repRangeMax) / 2.0
    }
    return targetReps?.takeIf { it > 0 }?.toDouble()
}

private fun WorkoutWeightPrescription.normalizedSetSignature(
    loadUnit: BodyWeightUnit,
    supportsWeight: Boolean,
): String? {
    val working = workingSets()
    if (working.size <= 1) return null
    val sigs = working.map { s ->
        val reps = s.targetReps?.takeIf { it > 0 }?.toString()
            ?: s.reps.takeIf { it > 0 }?.toString()
            ?: ""
        val wKg = if (supportsWeight) {
            s.targetWeightKg?.takeIf { it > 0.0 } ?: s.weightKg?.takeIf { it > 0.0 }
        } else {
            null
        }
        val w = wKg?.let { formatWeightLoadNumber(it, loadUnit) }.orEmpty()
        val rir = s.rir?.toString().orEmpty()
        "$reps:$w:$rir"
    }
    return if (sigs.toSet().size > 1) sigs.joinToString("|") else null
}

/** Exact parity with web `prescriptionsEquivalent`. */
fun coachPrescriptionsEquivalent(
    a: WorkoutWeightPrescription,
    b: WorkoutWeightPrescription,
    loadUnit: BodyWeightUnit,
    supportsWeight: Boolean = true,
    compareSetCount: Boolean = true,
): Boolean {
    fun weightKey(p: WorkoutWeightPrescription): String {
        if (!supportsWeight) return ""
        val kg = p.effectiveWorkingWeightKgForCoach() ?: return ""
        return formatWeightLoadNumber(kg, loadUnit)
    }
    if (weightKey(a) != weightKey(b)) return false
    if (compareSetCount && a.workingSetCount() != b.workingSetCount()) return false

    fun repsOf(p: WorkoutWeightPrescription): Int? =
        p.targetReps?.takeIf { it > 0 }
            ?: p.repRangeMin?.takeIf { it > 0 }
            ?: p.workingSets().firstOrNull()?.let { s ->
                s.targetReps?.takeIf { it > 0 } ?: s.reps.takeIf { it > 0 }
            }
    if (repsOf(a) != repsOf(b)) return false
    if ((a.repRangeMin ?: 0) != (b.repRangeMin ?: 0)) return false
    if ((a.repRangeMax ?: 0) != (b.repRangeMax ?: 0)) return false
    if ((a.durationSeconds ?: 0) != (b.durationSeconds ?: 0)) return false
    if ((a.targetRir) != (b.targetRir)) return false

    return a.normalizedSetSignature(loadUnit, supportsWeight) ==
        b.normalizedSetSignature(loadUnit, supportsWeight)
}

/**
 * Applies a resolved coach target to a workout prescription while preserving leading warm-ups
 * and keeping compatible double-progression rep ranges intact.
 */
fun WorkoutWeightPrescription.withCoachTargetApplied(
    resolved: ResolvedCoachTarget,
    loadUnit: BodyWeightUnit,
    reviewWeightUnit: String,
    supportsWeight: Boolean = true,
    allowSetCountChange: Boolean = true,
): WorkoutWeightPrescription {
    val nextKg = if (supportsWeight && resolved.weightKg != null) {
        roundCoachWeightKg(resolved.weightKg, loadUnit, reviewWeightUnit)
    } else {
        targetWeightKg
    }
    val nextTargetReps = resolved.targetReps ?: targetReps
    val nextDuration = if (resolved.durationSeconds != null && resolved.targetReps == null) {
        resolved.durationSeconds
    } else {
        durationSeconds
    }
    val nextRir = resolved.targetRir?.roundToInt() ?: targetRir

    val nextRepRangeMin: Int?
    val nextRepRangeMax: Int?
    if (resolved.repRangeMin != null && resolved.repRangeMax != null) {
        nextRepRangeMin = resolved.repRangeMin
        nextRepRangeMax = resolved.repRangeMax
    } else if (resolved.targetReps != null) {
        val hasRange = repRangeMin != null && repRangeMax != null
        val inRange = hasRange && resolved.targetReps >= repRangeMin!! && resolved.targetReps <= repRangeMax!!
        if (inRange) {
            nextRepRangeMin = repRangeMin
            nextRepRangeMax = repRangeMax
        } else {
            nextRepRangeMin = null
            nextRepRangeMax = null
        }
    } else {
        nextRepRangeMin = repRangeMin
        nextRepRangeMax = repRangeMax
    }

    val warmups = leadingWarmups()
    val existingWorking = if (sets.isNotEmpty()) sets.drop(warmups.size) else emptyList()
    val currentWorkingCount = if (sets.isNotEmpty()) {
        existingWorking.size.coerceAtLeast(1)
    } else {
        setCount?.coerceAtLeast(1) ?: 1
    }
    val maxWorking = (SESSION_MAX_SET_COUNT - warmups.size).coerceAtLeast(1)
    val desiredWorking = if (allowSetCountChange && resolved.setCount != null) {
        resolved.setCount.coerceIn(1, maxWorking)
    } else {
        currentWorkingCount
    }
    val hasVaryingReps = resolved.perSetReps != null &&
        resolved.perSetReps.size > 1 &&
        resolved.perSetReps.toSet().size > 1
    val rangeLabel = if (nextRepRangeMin != null && nextRepRangeMax != null && nextRepRangeMax > nextRepRangeMin) {
        "$nextRepRangeMin-$nextRepRangeMax"
    } else {
        null
    }

    return if (warmups.isNotEmpty() || sets.isNotEmpty() || hasVaryingReps) {
        val nextWorking = List(desiredWorking) { idx ->
            val base = existingWorking.getOrNull(idx) ?: existingWorking.lastOrNull() ?: WeightSet()
            val setReps = resolved.perSetReps?.getOrNull(idx) ?: resolved.targetReps
            val effectiveTargetReps = setReps ?: base.targetReps ?: base.reps.takeIf { it > 0 }
            val effectiveTargetWeightKg = if (supportsWeight && resolved.weightKg != null) {
                nextKg
            } else {
                base.targetWeightKg ?: base.weightKg?.takeIf { it > 0.0 }
            }
            val effectiveTargetDuration = if (resolved.durationSeconds != null && resolved.targetReps == null) {
                resolved.durationSeconds
            } else {
                base.targetDurationSeconds ?: base.durationSeconds?.takeIf { it > 0 }
            }
            base.copy(
                reps = 0,
                weightKg = null,
                durationSeconds = null,
                done = null,
                warmup = null,
                targetReps = effectiveTargetReps,
                targetRepsRangeLabel = if (effectiveTargetReps == null) rangeLabel else null,
                targetWeightKg = effectiveTargetWeightKg,
                targetDurationSeconds = effectiveTargetDuration,
                rir = resolved.targetRir?.roundToInt() ?: base.rir,
            )
        }
        val combined = warmups + nextWorking
        copy(
            targetWeightKg = nextKg,
            targetReps = nextTargetReps,
            repRangeMin = nextRepRangeMin,
            repRangeMax = nextRepRangeMax,
            durationSeconds = nextDuration,
            targetRir = nextRir,
            sets = combined,
            setCount = combined.size,
        )
    } else {
        copy(
            targetWeightKg = nextKg,
            targetReps = nextTargetReps,
            repRangeMin = nextRepRangeMin,
            repRangeMax = nextRepRangeMax,
            durationSeconds = nextDuration,
            targetRir = nextRir,
            setCount = if (allowSetCountChange && resolved.setCount != null) desiredWorking else setCount,
        )
    }
}

private data class EvaluatedCandidate(
    val liftTarget: CoachLiftTarget,
    val resolved: ResolvedCoachTarget,
    val dupMismatch: Boolean,
    val mismatchReason: String?,
    val score: Double,
)

fun CoachReviewSyncPayload.matchWorkoutCoachTarget(
    exerciseId: String,
    workoutName: String,
    prescription: WorkoutWeightPrescription?,
    loadUnit: BodyWeightUnit,
    nowEpochSeconds: Long,
    supportsWeight: Boolean = true,
    allowSetCountChange: Boolean = true,
): WorkoutCoachTargetMatch {
    if (isStale(nowEpochSeconds)) return WorkoutCoachTargetMatch.None
    val candidates = liftTargets.filter { it.exerciseId == exerciseId }
    if (candidates.isEmpty()) return WorkoutCoachTargetMatch.None

    val currentPrescription = prescription ?: WorkoutWeightPrescription()

    fun resolveForItem(candidate: CoachLiftTarget): ResolvedCoachTarget? {
        val raw = resolveCoachTarget(candidate, weightUnit) ?: return null
        if (supportsWeight) return raw
        return if (raw.targetReps != null || raw.setCount != null || raw.durationSeconds != null || raw.repRangeMin != null) {
            raw.copy(weightKg = null)
        } else {
            null
        }
    }

    fun buildMatched(
        candidate: CoachLiftTarget,
        resolved: ResolvedCoachTarget,
        scopedByWorkoutName: Boolean,
        dupMismatch: Boolean,
        mismatchReason: String?,
    ): WorkoutCoachTargetMatch.Matched {
        val after = currentPrescription.withCoachTargetApplied(
            resolved = resolved,
            loadUnit = loadUnit,
            reviewWeightUnit = weightUnit,
            supportsWeight = supportsWeight,
            allowSetCountChange = allowSetCountChange,
        )
        val alreadyMatches = coachPrescriptionsEquivalent(
            a = currentPrescription,
            b = after,
            loadUnit = loadUnit,
            supportsWeight = supportsWeight,
            compareSetCount = allowSetCountChange,
        )
        val beforeKg = currentPrescription.effectiveWorkingWeightKgForCoach()
        val afterKg = after.effectiveWorkingWeightKgForCoach()
        val blockedHold = candidate.hasNewData == false &&
            supportsWeight &&
            beforeKg != null &&
            afterKg != null &&
            abs(afterKg - beforeKg) > 0.1
        return WorkoutCoachTargetMatch.Matched(
            liftTarget = candidate,
            resolved = resolved,
            reviewWeightUnit = weightUnit,
            displayLine = formatCoachDisplayLine(candidate, resolved, weightUnit, loadUnit, supportsWeight),
            scopedByWorkoutName = scopedByWorkoutName,
            dupMismatch = dupMismatch,
            mismatchReason = mismatchReason,
            blockedHold = blockedHold,
            alreadyMatchesPlan = alreadyMatches,
            afterPrescription = after,
        )
    }

    // Priority 1: explicit workoutName match
    if (workoutName.isNotBlank()) {
        for (candidate in candidates) {
            if (!coachWorkoutNamesMatch(candidate.target?.workoutName, workoutName)) continue
            val resolved = resolveForItem(candidate) ?: continue
            return buildMatched(
                candidate = candidate,
                resolved = resolved,
                scopedByWorkoutName = true,
                dupMismatch = false,
                mismatchReason = null,
            )
        }

        // Priority 2: all candidates explicitly scoped to OTHER workouts
        if (candidates.all { !it.target?.workoutName.isNullOrBlank() }) {
            val first = candidates.first()
            return WorkoutCoachTargetMatch.ExcludedOtherWorkout(
                liftTarget = first,
                targetWorkoutName = first.target!!.workoutName!!.trim(),
            )
        }
    }

    // Priority 3: unscoped candidates (or all candidates on blank/standalone workout names)
    val pool = if (workoutName.isNotBlank()) {
        candidates.filter { it.target?.workoutName.isNullOrBlank() }
    } else {
        candidates
    }
    val resolvedPool = pool.mapNotNull { candidate ->
        resolveForItem(candidate)?.let { candidate to it }
    }
    if (resolvedPool.isEmpty()) return WorkoutCoachTargetMatch.None

    val currentRepCenter = currentPrescription.currentRepCenter()
    val currentWeightKg = if (supportsWeight) currentPrescription.effectiveWorkingWeightKgForCoach() else null

    val evaluated = resolvedPool.map { (candidate, resolved) ->
        val targetRepCenter = resolved.targetRepCenter()
        val repDiff = if (currentRepCenter != null && targetRepCenter != null) {
            abs(currentRepCenter - targetRepCenter)
        } else {
            0.0
        }
        val repMismatch = currentRepCenter != null && targetRepCenter != null && repDiff > 3.0

        val weightRelDiff = if (
            supportsWeight &&
            currentWeightKg != null &&
            currentWeightKg > 0.0 &&
            resolved.weightKg != null &&
            resolved.weightKg > 0.0
        ) {
            abs(resolved.weightKg - currentWeightKg) / currentWeightKg
        } else {
            0.0
        }
        val weightThreshold = if (candidate.target?.action == "deload") 0.22 else 0.15
        val weightMismatch = weightRelDiff > weightThreshold
        val dupMismatch = repMismatch || weightMismatch

        val mismatchReason = when {
            repMismatch && weightMismatch ->
                "Target rep scheme and load differ significantly from this workout's current prescription — review before using."
            repMismatch ->
                "Target rep range differs significantly from this workout's current rep scheme — review before using."
            weightMismatch ->
                "Target load differs by more than ${(weightRelDiff * 100.0).roundToInt()}% from this workout's current load — review before using."
            else -> null
        }

        EvaluatedCandidate(
            liftTarget = candidate,
            resolved = resolved,
            dupMismatch = dupMismatch,
            mismatchReason = mismatchReason,
            score = weightRelDiff * 10.0 + repDiff,
        )
    }.sortedWith(compareBy<EvaluatedCandidate> { it.dupMismatch }.thenBy { it.score })

    val best = evaluated.first()
    return buildMatched(
        candidate = best.liftTarget,
        resolved = best.resolved,
        scopedByWorkoutName = false,
        dupMismatch = best.dupMismatch,
        mismatchReason = best.mismatchReason,
    )
}

/**
 * True when applying a coach target may also adjust the exercise's set count: straight-set lift,
 * no logged/skipped step yet for this item, and not already committed to the weight log.
 */
fun WorkoutActiveRun.canApplySessionCoachTargetSetCount(
    plan: WorkoutSessionPlan,
    segmentId: String,
    itemId: String,
): Boolean {
    val state = session ?: return false
    val segment = workoutSnapshot.segments.firstOrNull { it.id == segmentId } ?: return false
    if (segment.kind == WorkoutSegmentKind.SUPERSET || segment.kind == WorkoutSegmentKind.CIRCUIT) return false
    if (itemRecaps.any { it.segmentId == segmentId && it.itemId == itemId && it.linkedEntryId != null }) {
        return false
    }
    val hasRecordedStep = plan.steps.indices.any { index ->
        val step = plan.steps[index]
        step is WorkoutSessionStep.LiftSet &&
            step.segmentId == segmentId &&
            step.itemId == itemId &&
            state.recordFor(index) != null
    }
    return !hasRecordedStep
}

/**
 * Applies a resolved coach target to today's session snapshot for ([segmentId], [itemId]) without
 * touching the library workout or any already-logged step records.
 */
fun WorkoutActiveRun.withSessionCoachTargetApplied(
    segmentId: String,
    itemId: String,
    resolved: ResolvedCoachTarget,
    loadUnit: BodyWeightUnit,
    reviewWeightUnit: String,
    supportsWeight: Boolean = true,
): WorkoutActiveRun {
    val plan = sessionPlan()
    val allowSetCountChange = canApplySessionCoachTargetSetCount(plan, segmentId, itemId)
    var changed = false
    val updatedSegments = workoutSnapshot.segments.map { segment ->
        if (segment.id != segmentId) return@map segment
        val updatedItems = segment.items.map { item ->
            if (item !is WorkoutItem.Weight || item.id != itemId) return@map item
            val nextPrescription = item.prescription.withCoachTargetApplied(
                resolved = resolved,
                loadUnit = loadUnit,
                reviewWeightUnit = reviewWeightUnit,
                supportsWeight = supportsWeight,
                allowSetCountChange = allowSetCountChange,
            )
            if (nextPrescription == item.prescription) return@map item
            changed = true
            item.copy(prescription = nextPrescription)
        }
        segment.copy(items = updatedItems)
    }
    if (!changed) return this
    return withSessionWorkout(workoutSnapshot.copy(segments = updatedSegments))
}

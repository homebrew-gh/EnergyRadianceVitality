package com.erv.app.workouts

import com.erv.app.data.BodyWeightUnit
import com.erv.app.weighttraining.WeightEquipment
import com.erv.app.weighttraining.WeightExercise
import com.erv.app.weighttraining.WeightSet
import com.erv.app.weighttraining.isWarmup
import com.erv.app.weighttraining.kgToPounds
import com.erv.app.weighttraining.poundsToKg
import kotlin.math.roundToInt

/** Warm-up rests stay shorter than heavy working rests; capped by working rest if shorter. */
const val WARMUP_REST_MAX_SECONDS = 60

fun warmupRestSeconds(workingRestSeconds: Int): Int =
    workingRestSeconds.coerceIn(0, WARMUP_REST_MAX_SECONDS)

private val BIG_LIFT_IDS = setOf(
    "erv-weight-exercise-bench-v1",
    "erv-weight-exercise-squat-v1",
    "erv-weight-exercise-deadlift-v1",
    "erv-weight-exercise-bb-incline-bench-v1",
    "erv-weight-exercise-bb-front-squat-v1",
    "erv-weight-exercise-bb-sumo-deadlift-v1",
    "erv-weight-exercise-bb-rdl-v1",
    "erv-weight-exercise-ohp-v1",
)

private val BIG_LIFT_NAME_REGEX = Regex("\\b(bench press|squat|deadlift|overhead press)\\b", RegexOption.IGNORE_CASE)

fun isBigLiftExercise(exercise: WeightExercise?): Boolean {
    if (exercise == null) return false
    if (exercise.id in BIG_LIFT_IDS) return true
    if (exercise.equipment == WeightEquipment.BARBELL) return true
    return BIG_LIFT_NAME_REGEX.containsMatchIn(exercise.name)
}

fun defaultBarWeightKg(exercise: WeightExercise?, unit: BodyWeightUnit): Double? {
    if (exercise?.equipment != WeightEquipment.BARBELL) return null
    return if (unit == BodyWeightUnit.LB) poundsToKg(45.0) else 20.0
}

private fun WeightSet.weightKgOrTarget(): Double? =
    (targetWeightKg?.takeIf { it > 0 } ?: weightKg?.takeIf { it > 0 })

fun roundWarmupWeightKg(
    rawKg: Double,
    workingWeightKg: Double,
    unit: BodyWeightUnit,
    barWeightKg: Double? = null,
): Double? {
    if (!rawKg.isFinite() || !workingWeightKg.isFinite() || workingWeightKg <= 0.0) return null
    if (barWeightKg != null && workingWeightKg <= barWeightKg + 0.01) return null

    val stepKg: Double
    var roundedKg: Double
    if (unit == BodyWeightUnit.LB) {
        val rawLb = kgToPounds(rawKg)
        val stepLb = if (rawLb < 25.0) 2.5 else 5.0
        stepKg = poundsToKg(stepLb)
        roundedKg = poundsToKg((rawLb / stepLb).roundToInt() * stepLb)
    } else {
        val step = if (rawKg < 15.0) 1.0 else 2.5
        stepKg = step
        roundedKg = (rawKg / step).roundToInt() * step
    }

    if (barWeightKg != null && roundedKg < barWeightKg) {
        roundedKg = barWeightKg
    }
    if (roundedKg >= workingWeightKg - 0.01) {
        val steppedDown = roundedKg - stepKg
        val floor = barWeightKg ?: 0.0
        if (steppedDown > 0.0 && steppedDown >= floor - 0.01 && steppedDown < workingWeightKg - 0.01) {
            roundedKg = steppedDown
        } else {
            return null
        }
    }
    return roundedKg.takeIf { it > 0.0 }
}

/**
 * Generates warm-up ghost sets ready for live logging (`reps = 0`, `weightKg = null`, targets populated,
 * `warmup = true`), keeping exact ramp parity with `apps/web/web/src/lib/warmupSets.ts`.
 */
fun buildWarmupSets(
    workingWeightKg: Double?,
    unit: BodyWeightUnit,
    existingWarmups: List<WeightSet>,
    addCount: Int,
    barWeightKg: Double? = null,
): List<WeightSet> {
    val existingCount = existingWarmups.size
    val working = workingWeightKg?.takeIf { it.isFinite() && it > 0.0 }
    fun kgFromFraction(fraction: Double): Double? = working?.let { it * fraction }

    val targets: List<Pair<Double?, Int>> = when {
        addCount == 2 && existingCount == 0 -> listOf(
            kgFromFraction(0.50) to 5,
            kgFromFraction(0.75) to 3,
        )
        addCount == 2 -> listOf(
            kgFromFraction(0.65) to 4,
            kgFromFraction(0.80) to 2,
        )
        existingCount == 0 -> listOf(
            kgFromFraction(0.60) to 5,
        )
        existingCount == 1 -> {
            val wPrev = existingWarmups[0].weightKgOrTarget()
            val rawKg = if (wPrev != null && working != null && wPrev >= working * 0.72) {
                (wPrev + working) / 2.0
            } else {
                kgFromFraction(0.75)
            }
            listOf(rawKg to 3)
        }
        else -> {
            val wPrev = existingWarmups.last().weightKgOrTarget()
            val rawKg = if (wPrev != null && working != null && wPrev >= working * 0.82) {
                (wPrev + working) / 2.0
            } else {
                kgFromFraction(0.85)
            }
            listOf(rawKg to 2)
        }
    }

    return targets.map { (rawKg, reps) ->
        val kg = if (rawKg != null && working != null) {
            roundWarmupWeightKg(rawKg, working, unit, barWeightKg)
        } else {
            null
        }
        WeightSet(
            reps = 0,
            weightKg = null,
            targetReps = reps,
            targetWeightKg = kg,
            warmup = true,
        )
    }
}

/**
 * Inserts [addCount] warm-up sets right after any existing leading warm-ups (before working set 1).
 */
fun WorkoutWeightPrescription.withPrependedWarmups(
    addCount: Int,
    workingWeightKg: Double?,
    unit: BodyWeightUnit,
    barWeightKg: Double? = null,
): WorkoutWeightPrescription {
    if (addCount <= 0) return this
    val resolvedWorking = workingWeightKg?.takeIf { it > 0.0 } ?: effectiveTargetWeightKg()
    if (sets.isEmpty()) {
        val working = List(setCount?.coerceAtLeast(1) ?: 1) { WeightSet(reps = 0) }
        val newWarmups = buildWarmupSets(resolvedWorking, unit, emptyList(), addCount, barWeightKg)
        val updated = newWarmups + working
        return copy(sets = updated, setCount = updated.size)
    }
    val existingWarmups = sets.takeWhile { it.isWarmup() }
    val rest = sets.drop(existingWarmups.size)
    val newWarmups = buildWarmupSets(resolvedWorking, unit, existingWarmups, addCount, barWeightKg)
    val updated = existingWarmups + newWarmups + rest
    return copy(sets = updated, setCount = updated.size)
}

package com.erv.app.workouts

import com.erv.app.cardio.CardioDistanceUnit
import com.erv.app.cardio.formatCardioDistanceFromMeters
import com.erv.app.data.BodyWeightUnit
import com.erv.app.weighttraining.WeightSet
import com.erv.app.weighttraining.formatWeightLoadNumber
import com.erv.app.weighttraining.isWarmup
import com.erv.app.weighttraining.repsShadowText
import com.erv.app.weighttraining.weightLoadUnitSuffix

/** One exercise row on a workout library card: what it is and its target, e.g. "3 × 8-12 · 135 lb". */
data class WorkoutLibraryCardLine(
    val name: String,
    val target: String? = null,
)

/** A segment's rows on a library card; [title] is null when the card doesn't need a group header. */
data class WorkoutLibraryCardGroup(
    val title: String?,
    val lines: List<WorkoutLibraryCardLine>,
)

/**
 * Every exercise in the workout, grouped by segment, for the Training > Workouts library cards.
 * Rest and note items are left out. Group headers show only when the workout has more than one
 * segment or the segment is a superset/circuit, where the grouping is the point.
 */
fun Workout.libraryCardGroups(
    context: WorkoutPlannedItemLabelContext,
    loadUnit: BodyWeightUnit,
    distanceUnit: CardioDistanceUnit,
): List<WorkoutLibraryCardGroup> {
    val showHeaders = segments.size > 1
    return segments.mapNotNull { segment ->
        val lines = segment.items.mapNotNull { it.libraryCardLine(context, loadUnit, distanceUnit) }
        if (lines.isEmpty()) {
            null
        } else {
            val grouped = segment.kind == WorkoutSegmentKind.SUPERSET || segment.kind == WorkoutSegmentKind.CIRCUIT
            WorkoutLibraryCardGroup(
                title = if (showHeaders || grouped) segment.libraryCardTitle() else null,
                lines = lines,
            )
        }
    }
}

/** Count of the rows [libraryCardGroups] lists. */
fun List<WorkoutLibraryCardGroup>.exerciseCount(): Int = sumOf { it.lines.size }

fun WorkoutSegment.libraryCardTitle(): String {
    val base = title?.takeIf { it.isNotBlank() } ?: kind.defaultTitle()
    val rounds = effectiveRounds()
    return if (rounds > 1) "$base · $rounds rounds" else base
}

fun WorkoutItem.libraryCardLine(
    context: WorkoutPlannedItemLabelContext,
    loadUnit: BodyWeightUnit,
    distanceUnit: CardioDistanceUnit,
): WorkoutLibraryCardLine? = when (this) {
    is WorkoutItem.Weight -> WorkoutLibraryCardLine(
        name = displayExerciseName(context.weightExerciseName(exerciseId)),
        target = prescription.libraryCardTarget(loadUnit),
    )
    is WorkoutItem.Cardio -> WorkoutLibraryCardLine(
        name = title?.takeIf { it.isNotBlank() }
            ?: context.cardioActivityLabel(cardio.activity)?.takeIf { it.isNotBlank() }
            ?: cardio.activity,
        target = cardio.libraryCardTarget(distanceUnit),
    )
    is WorkoutItem.Mobility -> WorkoutLibraryCardLine(
        name = title?.takeIf { it.isNotBlank() }
            ?: context.stretchName(mobility.catalogId)?.takeIf { it.isNotBlank() }
            ?: mobility.catalogId,
        target = when {
            (mobility.holdSecondsPerSide ?: 0) > 0 -> "${mobility.holdSecondsPerSide}s/side"
            (mobility.holdSeconds ?: 0) > 0 -> "${mobility.holdSeconds}s hold"
            else -> null
        },
    )
    is WorkoutItem.Rest, is WorkoutItem.Note -> null
}

/**
 * Short target for a lift: working sets × reps (or hold), then the load, e.g. "3 × 5 · 135 lb",
 * "4 × 8-12", "3 × 10/8/6 · 135-185 lb", "3 × 30s", "+1 warm-up". Uses the same set targets the
 * session screen shows ([resolvedSets]).
 */
fun WorkoutWeightPrescription.libraryCardTarget(loadUnit: BodyWeightUnit): String? {
    val all = resolvedSets()
    val working = all.filterNot { it.isWarmup() }.ifEmpty { all }
    val warmups = all.size - working.size
    val maxReps = mode == WorkoutWeightPrescriptionMode.MAX_REPS
    val perSet = working.map { it.libraryRepLabel(maxReps) }
    val repPart = when {
        perSet.all { it == null } -> null
        perSet.toSet().size == 1 -> perSet.first()
        perSet.size <= 5 -> perSet.joinToString("/") { it ?: "–" }
        else -> "varied"
    }
    val weights = working.mapNotNull { it.targetWeightKg?.takeIf { kg -> kg > 0 } }
    val suffix = weightLoadUnitSuffix(loadUnit)
    val loadPart = when {
        weights.isEmpty() -> null
        weights.distinct().size == 1 -> "${formatWeightLoadNumber(weights.first(), loadUnit)} $suffix"
        else -> "${formatWeightLoadNumber(weights.min(), loadUnit)}-${formatWeightLoadNumber(weights.max(), loadUnit)} $suffix"
    }
    val parts = buildList {
        add(if (repPart != null) "${working.size} × $repPart" else if (working.size == 1) "1 set" else "${working.size} sets")
        loadPart?.let(::add)
        if (warmups > 0) add("+$warmups warm-up")
    }
    return parts.joinToString(" · ")
}

private fun WeightSet.libraryRepLabel(maxReps: Boolean): String? = when {
    (targetDurationSeconds ?: 0) > 0 -> "${targetDurationSeconds}s"
    (repsPerSide ?: 0) > 0 -> "$repsPerSide/side"
    maxReps -> "max"
    else -> repsShadowText()
}

fun WorkoutCardioPrescription.libraryCardTarget(distanceUnit: CardioDistanceUnit): String? {
    val main = when (mode.lowercase()) {
        "sprint_intervals" -> {
            val rounds = rounds?.takeIf { it > 0 }
            val work = workSeconds?.takeIf { it > 0 }
            if (rounds != null && work != null) {
                "$rounds × ${work}s" + (restSeconds?.takeIf { it > 0 }?.let { "/${it}s" } ?: "")
            } else {
                null
            }
        }
        "interval_template" -> {
            val outer = outerRounds?.takeIf { it > 0 } ?: 1
            val leg = legs.firstOrNull()
            when {
                leg == null -> null
                legs.size == 1 && (leg.distanceMeters ?: 0.0) > 0 ->
                    "$outer × ${formatCardioDistanceFromMeters(leg.distanceMeters!!, distanceUnit)}"
                legs.size == 1 && leg.workSeconds > 0 ->
                    "$outer × ${leg.workSeconds}s" + (leg.restSeconds.takeIf { it > 0 }?.let { "/${it}s" } ?: "")
                else -> if (outer > 1) "$outer rounds · ${legs.size} legs" else "${legs.size} legs"
            }
        }
        else -> targetDistanceMeters?.takeIf { it > 0 }?.let { formatCardioDistanceFromMeters(it, distanceUnit) }
            ?: targetMinutes?.takeIf { it > 0 }?.let { "$it min" }
    }
    val hr = hrZoneLabel?.takeIf { it.isNotBlank() }
        ?: run {
            val min = hrTargetMinBpm?.takeIf { it > 0 }
            val max = hrTargetMaxBpm?.takeIf { it > 0 }
            when {
                min != null && max != null -> "$min-$max bpm"
                (hrTargetBpm ?: 0) > 0 -> "$hrTargetBpm bpm"
                else -> null
            }
        }
    return listOfNotNull(main, hr).joinToString(" · ").ifBlank { null }
}

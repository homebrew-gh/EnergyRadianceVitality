package com.erv.app.workouts

import com.erv.app.stretching.GuidedStretchStep
import com.erv.app.stretching.StretchCatalogEntry
import com.erv.app.stretching.StretchSide

/**
 * A run of stretch holds in a workout that plays in the guided stretch player (the same one as
 * Stretching > Routines > Play), so a workout's stretches get the voice, the calm screen and the
 * gaps between stretches too.
 *
 * [stepIndexes] are the workout session steps, in order; [steps] and [holds] are the guided
 * player's steps for them, one for one, so the player's held steps map straight back.
 */
data class WorkoutGuidedStretchBlock(
    val stepIndexes: List<Int>,
    val entries: List<StretchCatalogEntry>,
    val steps: List<GuidedStretchStep>,
    val holds: List<Int>,
) {
    val firstStepIndex: Int get() = stepIndexes.first()

    /**
     * What the workout records once the guided player ends: each held step done for its hold,
     * every other step skipped, in order from [firstStepIndex].
     */
    fun recordEvents(heldGuidedSteps: Set<Int>): List<WorkoutSessionEvent> =
        holds.indices.map { k ->
            if (k in heldGuidedSteps) WorkoutSessionEvent.TimedStepDone(holds[k]) else WorkoutSessionEvent.SkipStep
        }
}

/**
 * The stretch block that starts at step [fromIndex]: that stretch hold and every stretch hold right
 * after it in the same section. Null when [fromIndex] is not a stretch hold, or a stretch is not in
 * [catalog] (the plain stretch card handles those).
 *
 * The workout builder decides sides: a stretch with a Per Side time plays right then left, one
 * with only a Hold plays once, whatever the catalog says.
 */
fun WorkoutSessionPlan.guidedStretchBlock(
    fromIndex: Int,
    catalog: List<StretchCatalogEntry>,
): WorkoutGuidedStretchBlock? {
    val first = steps.getOrNull(fromIndex) as? WorkoutSessionStep.StretchHold ?: return null
    val holds = mutableListOf<WorkoutSessionStep.StretchHold>()
    val indexes = mutableListOf<Int>()
    var i = fromIndex
    while (true) {
        val step = steps.getOrNull(i) as? WorkoutSessionStep.StretchHold ?: break
        if (step.segmentId != first.segmentId) break
        holds += step
        indexes += i
        i++
    }
    val byId = catalog.associateBy { it.id }
    val guided = mutableListOf<GuidedStretchStep>()
    val entries = mutableListOf<StretchCatalogEntry>()
    holds.forEachIndexed { k, step ->
        val base = byId[step.catalogId] ?: return null
        val sided = step.side != null
        val entry = base.copy(requiresBothSides = sided)
        val sameItemBefore = k > 0 && holds[k - 1].itemId == step.itemId && holds[k - 1].side != null && sided
        val side = when {
            !sided -> null
            // The first side of an item is announced as the right, the second as the left.
            sameItemBefore -> StretchSide.LEFT
            else -> StretchSide.RIGHT
        }
        if (!sameItemBefore) entries += entry
        guided += GuidedStretchStep(entry, side)
    }
    return WorkoutGuidedStretchBlock(indexes, entries, guided, holds.map { it.holdSeconds })
}

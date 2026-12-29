package com.erv.app.workouts

import com.erv.app.ui.workouts.buildWorkoutSessionStoryboardIndex
import com.erv.app.weighttraining.WeightSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorkoutSessionStoryboardIndexTest {

    private fun liftStep(
        segmentId: String,
        itemId: String,
        round: Int,
        setIndex: Int,
        setCount: Int,
        inRounds: Boolean = false,
        warmup: Boolean = false,
    ) = WorkoutSessionStep.LiftSet(
        segmentIndex = 0,
        segmentId = segmentId,
        itemId = itemId,
        round = round,
        exerciseId = "bench",
        setIndex = setIndex,
        setCount = setCount,
        target = WeightSet(reps = 0, targetReps = 5, warmup = warmup.takeIf { it }),
        inRounds = inRounds,
    )

    @Test
    fun returns_empty_index_when_plan_or_session_is_null() {
        val emptyFromNullPlan = buildWorkoutSessionStoryboardIndex(null, WorkoutSessionState())
        assertEquals(emptyMap<Any, Any>(), emptyFromNullPlan.loggedSetsByItem)
        assertEquals(emptyMap<Any, Any>(), emptyFromNullPlan.itemStatusByItem)

        val plan = WorkoutSessionPlan(workoutId = "w", steps = emptyList())
        val emptyFromNullSession = buildWorkoutSessionStoryboardIndex(plan, null)
        assertEquals(emptyMap<Any, Any>(), emptyFromNullSession.loggedSetsByItem)
        assertEquals(emptyMap<Any, Any>(), emptyFromNullSession.itemStatusByItem)
    }

    @Test
    fun labels_single_and_multiple_warmups_working_sets_rounds_and_statuses() {
        val plan = WorkoutSessionPlan(
            workoutId = "w",
            steps = listOf(
                // Single warm-up + 2 working sets (done)
                liftStep("seg-1", "single-wu", round = 1, setIndex = 0, setCount = 3, warmup = true),
                liftStep("seg-1", "single-wu", round = 1, setIndex = 1, setCount = 3),
                liftStep("seg-1", "single-wu", round = 1, setIndex = 2, setCount = 3),
                // Two warm-ups + 1 working set (done)
                liftStep("seg-1", "multi-wu", round = 1, setIndex = 0, setCount = 3, warmup = true),
                liftStep("seg-1", "multi-wu", round = 1, setIndex = 1, setCount = 3, warmup = true),
                liftStep("seg-1", "multi-wu", round = 1, setIndex = 2, setCount = 3),
                // Circuit rounds (done)
                liftStep("seg-2", "circuit", round = 1, setIndex = 0, setCount = 2, inRounds = true),
                liftStep("seg-2", "circuit", round = 2, setIndex = 1, setCount = 2, inRounds = true),
                // All skipped
                liftStep("seg-3", "skipped", round = 1, setIndex = 0, setCount = 2),
                liftStep("seg-3", "skipped", round = 1, setIndex = 1, setCount = 2),
                // Partially complete (status should be null, logged set still shown)
                liftStep("seg-4", "partial", round = 1, setIndex = 0, setCount = 2),
                liftStep("seg-4", "partial", round = 1, setIndex = 1, setCount = 2),
            ),
        )
        val session = WorkoutSessionState(
            stepIndex = 11,
            records = listOf(
                WorkoutStepRecord(0, WorkoutStepOutcome.DONE, WeightSet(reps = 5, weightKg = 40.0, warmup = true)),
                WorkoutStepRecord(1, WorkoutStepOutcome.DONE, WeightSet(reps = 5, weightKg = 80.0)),
                WorkoutStepRecord(2, WorkoutStepOutcome.DONE, WeightSet(reps = 5, weightKg = 80.0)),
                WorkoutStepRecord(3, WorkoutStepOutcome.DONE, WeightSet(reps = 5, weightKg = 20.0, warmup = true)),
                WorkoutStepRecord(4, WorkoutStepOutcome.DONE, WeightSet(reps = 3, weightKg = 50.0, warmup = true)),
                WorkoutStepRecord(5, WorkoutStepOutcome.DONE, WeightSet(reps = 5, weightKg = 80.0)),
                WorkoutStepRecord(6, WorkoutStepOutcome.DONE, WeightSet(reps = 10, weightKg = 30.0)),
                WorkoutStepRecord(7, WorkoutStepOutcome.DONE, WeightSet(reps = 10, weightKg = 30.0)),
                WorkoutStepRecord(8, WorkoutStepOutcome.SKIPPED),
                WorkoutStepRecord(9, WorkoutStepOutcome.SKIPPED),
                WorkoutStepRecord(10, WorkoutStepOutcome.DONE, WeightSet(reps = 8, weightKg = 60.0)),
            ),
        )

        val index = buildWorkoutSessionStoryboardIndex(plan, session)

        assertEquals(
            listOf("Warm-up", "Set 1", "Set 2"),
            index.loggedSetsByItem["seg-1" to "single-wu"]!!.map { it.first },
        )
        assertEquals(
            listOf("Warm-up 1", "Warm-up 2", "Set 1"),
            index.loggedSetsByItem["seg-1" to "multi-wu"]!!.map { it.first },
        )
        assertEquals(
            listOf("Round 1", "Round 2"),
            index.loggedSetsByItem["seg-2" to "circuit"]!!.map { it.first },
        )
        assertNull(index.loggedSetsByItem["seg-3" to "skipped"])
        assertEquals(
            listOf("Set 1"),
            index.loggedSetsByItem["seg-4" to "partial"]!!.map { it.first },
        )

        assertEquals("done", index.itemStatusByItem["seg-1" to "single-wu"])
        assertEquals("done", index.itemStatusByItem["seg-1" to "multi-wu"])
        assertEquals("done", index.itemStatusByItem["seg-2" to "circuit"])
        assertEquals("skipped", index.itemStatusByItem["seg-3" to "skipped"])
        assertNull(index.itemStatusByItem["seg-4" to "partial"])
    }
}

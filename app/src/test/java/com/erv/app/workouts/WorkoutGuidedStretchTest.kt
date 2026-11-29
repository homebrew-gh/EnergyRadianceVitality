package com.erv.app.workouts

import com.erv.app.stretching.StretchCatalogEntry
import com.erv.app.stretching.StretchSide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkoutGuidedStretchTest {

    private val catalog = listOf(
        StretchCatalogEntry(id = "calf", name = "Calf Stretch (Wall)", requiresBothSides = true),
        StretchCatalogEntry(id = "frog", name = "Frog Stretch"),
        StretchCatalogEntry(id = "couch", name = "Couch Stretch", requiresBothSides = true),
    )

    private fun hold(seg: String, item: String, id: String, seconds: Int, side: WorkoutStretchSide? = null, segIndex: Int = 1) =
        WorkoutSessionStep.StretchHold(segIndex, seg, item, 1, id, seconds, side)

    private val plan = WorkoutSessionPlan(
        workoutId = "w",
        steps = listOf(
            WorkoutSessionStep.Note(0, "lift", "n", 1, "Squats first"),
            // The builder's Per Side plays both sides; the session engine runs left first.
            hold("cool", "a", "calf", 30, WorkoutStretchSide.LEFT),
            hold("cool", "a", "calf", 30, WorkoutStretchSide.RIGHT),
            hold("cool", "b", "frog", 45),
            // A Hold only on a two-sided catalog stretch plays once.
            hold("cool", "c", "couch", 40),
            hold("next", "d", "frog", 20, segIndex = 2),
        ),
    )

    @Test
    fun blockIsTheRunOfStretchesInOneSection() {
        val block = plan.guidedStretchBlock(1, catalog)!!
        assertEquals(listOf(1, 2, 3, 4), block.stepIndexes)
        assertEquals(listOf(30, 30, 45, 40), block.holds)
        assertEquals(listOf("calf", "frog", "couch"), block.entries.map { it.id })
    }

    @Test
    fun workoutSidesWinOverTheCatalog() {
        val block = plan.guidedStretchBlock(1, catalog)!!
        assertEquals(listOf(StretchSide.RIGHT, StretchSide.LEFT, null, null), block.steps.map { it.side })
        assertTrue(block.steps[0].entry.requiresBothSides)
        assertFalse(block.steps[3].entry.requiresBothSides)
    }

    @Test
    fun noBlockOffAStretchOrForAnUnknownStretch() {
        assertNull(plan.guidedStretchBlock(0, catalog))
        assertNull(plan.guidedStretchBlock(1, catalog.filter { it.id != "frog" }))
    }

    @Test
    fun heldStepsAreDoneAndTheRestSkipped() {
        val block = plan.guidedStretchBlock(1, catalog)!!
        assertEquals(
            listOf(
                WorkoutSessionEvent.TimedStepDone(30),
                WorkoutSessionEvent.TimedStepDone(30),
                WorkoutSessionEvent.SkipStep,
                WorkoutSessionEvent.TimedStepDone(40),
            ),
            block.recordEvents(setOf(0, 1, 3)),
        )
    }

    @Test
    fun recordingTheBlockMovesTheSessionPastIt() {
        val block = plan.guidedStretchBlock(1, catalog)!!
        var state = WorkoutSessionState(stepIndex = 1)
        for (event in block.recordEvents(setOf(0, 1, 2, 3))) state = WorkoutSessionEngine.reduce(plan, state, event)
        assertEquals(5, state.stepIndex)
    }
}

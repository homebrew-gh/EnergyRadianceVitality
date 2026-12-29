package com.erv.app.workouts

import com.erv.app.data.BodyWeightUnit
import com.erv.app.ui.workouts.adjustQuickInt
import com.erv.app.ui.workouts.adjustQuickWeightKg
import com.erv.app.ui.workouts.quickAdjustBaseInt
import com.erv.app.ui.workouts.sessionEffectiveAmount
import com.erv.app.weighttraining.WeightSet
import com.erv.app.weighttraining.nominalWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkoutSessionErgonomicsTest {

    private fun liftWorkout(restSeconds: Int = 90): Workout = Workout(
        id = "w-lift",
        name = "Push Day",
        segments = listOf(
            WorkoutSegment(
                id = "seg-1",
                kind = WorkoutSegmentKind.STRAIGHT_SETS,
                items = listOf(
                    WorkoutItem.Weight(
                        id = "item-bench",
                        exerciseId = "bench",
                        prescription = WorkoutWeightPrescription(
                            setCount = 3,
                            targetReps = 8,
                            restBetweenSetsSeconds = restSeconds,
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun cardioWorkout(): Workout = Workout(
        id = "w-cardio",
        name = "Run Day",
        segments = listOf(
            WorkoutSegment(
                id = "seg-cardio",
                kind = WorkoutSegmentKind.CARDIO,
                items = listOf(
                    WorkoutItem.Cardio(
                        id = "item-run",
                        title = "Easy Run",
                        cardio = WorkoutCardioPrescription(
                            activity = "RUN",
                            targetMinutes = 20,
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun stretchWorkout(): Workout = Workout(
        id = "w-stretch",
        name = "Cooldown",
        segments = listOf(
            WorkoutSegment(
                id = "seg-stretch",
                kind = WorkoutSegmentKind.MOBILITY,
                items = listOf(
                    WorkoutItem.Mobility(
                        id = "item-ham",
                        title = "Hamstring Stretch",
                        mobility = WorkoutMobilityPrescription(
                            catalogId = "hamstring",
                            holdSeconds = 45,
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun started(workout: Workout, at: Long = 1_000L): WorkoutActiveRun =
        WorkoutActiveRun(
            workoutId = workout.id,
            workoutSnapshot = workout,
            createdAtEpochSeconds = at - 5,
        ).withSessionStarted(at)

    @Test
    fun countdownAdjusted_extendsShortensAndCompletesRest() {
        val rest = started(liftWorkout(restSeconds = 60), at = 1_000L)
            .withSessionEvent(WorkoutSessionEvent.SetLogged(WeightSet(reps = 8, weightKg = 60.0)), 1_010L)
        assertEquals(1_070L, rest.sessionCountdownEndsAtEpochSeconds())

        val extended = rest.withSessionCountdownAdjusted(30, nowEpochSeconds = 1_020L)
        assertEquals(1_100L, extended.sessionCountdownEndsAtEpochSeconds())

        val shortened = extended.withSessionCountdownAdjusted(-15, nowEpochSeconds = 1_020L)
        assertEquals(1_085L, shortened.sessionCountdownEndsAtEpochSeconds())

        // Shortening past now finishes the rest step immediately and advances to the next lift set.
        val finishedRest = rest.withSessionCountdownAdjusted(-15, nowEpochSeconds = 1_060L)
        assertEquals(2, finishedRest.session!!.stepIndex)
        assertEquals(WorkoutStepOutcome.DONE, finishedRest.session!!.recordFor(1)?.outcome)
    }

    @Test
    fun rewind_restoresLoggedSetAndSkippedItem_andGuardsInvalidStates() {
        val base = started(liftWorkout(), at = 1_000L)
        val afterLog = base.withSessionEvent(
            WorkoutSessionEvent.SetLogged(WeightSet(reps = 8, weightKg = 60.0)),
            1_010L,
        )
        assertTrue(afterLog.canRewindSessionTo(0))
        val rewound = afterLog.withSessionRewoundTo(0, nowEpochSeconds = 1_015L)
        assertEquals(0, rewound.session!!.stepIndex)
        assertTrue(rewound.session!!.records.isEmpty())

        // Rewinding a skipped item clears the skipped recap and completed segment too.
        val twoItemWorkout = Workout(
            id = "w-two",
            name = "Two Lifts",
            segments = listOf(
                WorkoutSegment(
                    id = "seg-1",
                    kind = WorkoutSegmentKind.STRAIGHT_SETS,
                    items = listOf(
                        WorkoutItem.Weight(id = "i1", exerciseId = "bench", prescription = WorkoutWeightPrescription(setCount = 1)),
                    ),
                ),
                WorkoutSegment(
                    id = "seg-2",
                    kind = WorkoutSegmentKind.STRAIGHT_SETS,
                    items = listOf(
                        WorkoutItem.Weight(id = "i2", exerciseId = "row", prescription = WorkoutWeightPrescription(setCount = 1)),
                    ),
                ),
            ),
        )
        val afterSkip = started(twoItemWorkout, at = 1_000L)
            .applyingSessionEvent(WorkoutSessionEvent.SkipItem, 1_010L)
        assertTrue(afterSkip.itemRecaps.any { it.itemId == "i1" && it.skipped })
        assertTrue("seg-1" in afterSkip.completedSegmentIds)
        assertTrue(afterSkip.canRewindSessionTo(0))
        val rewoundSkip = afterSkip.withSessionRewoundTo(0, nowEpochSeconds = 1_012L)
        assertEquals(0, rewoundSkip.session!!.stepIndex)
        assertTrue(rewoundSkip.itemRecaps.none { it.itemId == "i1" && it.skipped })
        assertFalse("seg-1" in rewoundSkip.completedSegmentIds)

        // Cannot rewind when the affected item is already committed to a silo log.
        val committed = afterLog.copy(
            itemRecaps = listOf(
                WorkoutItemRecap(
                    segmentId = "seg-1",
                    itemId = "item-bench",
                    kind = WorkoutLoggedItemKind.WEIGHT,
                    linkedLogDate = "2026-12-28",
                    linkedEntryId = "entry-1",
                    skipped = false,
                ),
            ),
        )
        assertFalse(committed.canRewindSessionTo(0))
        assertSame(committed, committed.withSessionRewoundTo(0, nowEpochSeconds = 1_020L))

        // Cannot rewind once the entire session is complete.
        val completed = base.withSessionEvent(WorkoutSessionEvent.EndWorkout, 1_050L)
        assertTrue(completed.isSessionComplete())
        assertFalse(completed.canRewindSessionTo(0))
    }

    @Test
    fun withSessionRestOptions_isNoOpWhenSessionComplete() {
        val completed = started(liftWorkout(), at = 1_000L)
            .withSessionEvent(WorkoutSessionEvent.EndWorkout, 1_050L)
        val updated = completed.withSessionRestOptions(
            WorkoutSessionRestOptions(mode = WorkoutSessionRestMode.OFF, defaultSeconds = 45),
        )
        assertSame(completed, updated)
    }

    @Test
    fun endingEarlyWithRunningTimedStep_logsPartialCardioAndStretch() {
        // Cardio leg awaiting start or with 0 elapsed is not flagged as running.
        val cardioIdle = started(cardioWorkout(), at = 1_000L).copy(sessionStepAwaitingStart = true)
        assertFalse(cardioIdle.hasActiveRunningTimedStep(nowEpochSeconds = 1_050L))

        val cardioZero = started(cardioWorkout(), at = 1_000L).copy(
            sessionStepAwaitingStart = false,
            sessionStepStartedAtEpochSeconds = 1_000L,
        )
        assertFalse(cardioZero.hasActiveRunningTimedStep(nowEpochSeconds = 1_000L))

        // Running cardio leg with elapsed > 0 is logged as DONE with elapsed seconds.
        val cardioRunning = cardioZero
        assertTrue(cardioRunning.hasActiveRunningTimedStep(nowEpochSeconds = 1_125L))
        val cardioEnded = cardioRunning.endingEarlyWithRunningTimedStep(nowEpochSeconds = 1_125L)
        assertTrue(cardioEnded.isSessionComplete())
        val cardioRecord = cardioEnded.session!!.recordFor(0)
        assertEquals(WorkoutStepOutcome.DONE, cardioRecord?.outcome)
        assertEquals(125, cardioRecord?.elapsedSeconds)

        // Running stretch hold with elapsed > 0 is logged as DONE with elapsed seconds.
        val stretchRunning = started(stretchWorkout(), at = 2_000L).copy(
            sessionStepAwaitingStart = false,
            sessionStepStartedAtEpochSeconds = 2_000L,
        )
        assertTrue(stretchRunning.hasActiveRunningTimedStep(nowEpochSeconds = 2_020L))
        val stretchEnded = stretchRunning.endingEarlyWithRunningTimedStep(nowEpochSeconds = 2_020L)
        assertTrue(stretchEnded.isSessionComplete())
        val stretchRecord = stretchEnded.session!!.recordFor(0)
        assertEquals(WorkoutStepOutcome.DONE, stretchRecord?.outcome)
        assertEquals(20, stretchRecord?.elapsedSeconds)
    }

    @Test
    fun sessionProgressFraction_tracksWorkStepsAndHandlesEmptyPlan() {
        val emptyPlan = WorkoutSessionPlan(workoutId = "empty", steps = emptyList())
        assertNull(sessionProgressFraction(emptyPlan, WorkoutSessionState()))

        val base = started(liftWorkout(restSeconds = 60), at = 1_000L)
        val plan = base.sessionPlan()
        assertEquals(0f, sessionProgressFraction(plan, base.session!!)!!, 0.0001f)

        val oneDone = base.withSessionEvent(
            WorkoutSessionEvent.SetLogged(WeightSet(reps = 8, weightKg = 60.0)),
            1_010L,
        )
        assertEquals(1f / 3f, sessionProgressFraction(plan, oneDone.session!!)!!, 0.0001f)

        val finished = oneDone
            .withSessionEvent(WorkoutSessionEvent.StepDone, 1_020L)
            .withSessionEvent(WorkoutSessionEvent.SetLogged(WeightSet(reps = 8, weightKg = 60.0)), 1_030L)
            .withSessionEvent(WorkoutSessionEvent.StepDone, 1_040L)
            .withSessionEvent(WorkoutSessionEvent.SkipStep, 1_050L)
        assertEquals(1f, sessionProgressFraction(plan, finished.session!!)!!, 0.0001f)
    }

    @Test
    fun quickAdjustHelpers_stepAndClampProperly() {
        assertEquals(1, adjustQuickInt(null, -1, minValue = 1))
        assertEquals(9, adjustQuickInt(8, 1, minValue = 1))
        assertEquals(9999, adjustQuickInt(9999, 5, minValue = 1, maxValue = 9999))

        val upLbKg = adjustQuickWeightKg(null, BodyWeightUnit.LB, +1)
        assertEquals(5.0, nominalWeight(upLbKg, BodyWeightUnit.LB), 0.05)

        val downLbKg = adjustQuickWeightKg(upLbKg, BodyWeightUnit.LB, -2)
        assertEquals(0.0, downLbKg, 0.0001)

        val upKg = adjustQuickWeightKg(20.0, BodyWeightUnit.KG, +1)
        assertEquals(22.5, nominalWeight(upKg, BodyWeightUnit.KG), 0.01)

        val downKg = adjustQuickWeightKg(22.5, BodyWeightUnit.KG, -1)
        assertEquals(20.0, nominalWeight(downKg, BodyWeightUnit.KG), 0.01)
    }

    @Test
    fun quickAdjustBaseInt_usesLeadingNumberFromShadowedPlaceholder() {
        assertEquals(9, adjustQuickInt(quickAdjustBaseInt(null, "8-12"), 1, minValue = 1))
        assertEquals(7, adjustQuickInt(quickAdjustBaseInt(null, "8-12"), -1, minValue = 1))
        assertEquals(9, adjustQuickInt(quickAdjustBaseInt(null, "8–12"), 1, minValue = 1))
        assertEquals(11, adjustQuickInt(quickAdjustBaseInt(null, "10+"), 1, minValue = 1))
        assertEquals(11, adjustQuickInt(quickAdjustBaseInt(null, "12"), -1, minValue = 1))

        assertEquals(10, quickAdjustBaseInt(10, "8-12"))

        assertNull(quickAdjustBaseInt(null, null))
        assertNull(quickAdjustBaseInt(null, ""))
        assertNull(quickAdjustBaseInt(null, "   "))
        assertNull(quickAdjustBaseInt(null, "AMRAP"))
        assertEquals(1, adjustQuickInt(quickAdjustBaseInt(null, null), 1, minValue = 1))
        assertEquals(1, adjustQuickInt(quickAdjustBaseInt(null, null), -1, minValue = 1))
    }

    @Test
    fun removingFinalOpenSet_completesSectionAndExposesLoggedSets() {
        val twoSetWorkout = Workout(
            id = "w-two-sets",
            name = "Bench",
            segments = listOf(
                WorkoutSegment(
                    id = "seg-1",
                    kind = WorkoutSegmentKind.STRAIGHT_SETS,
                    items = listOf(
                        WorkoutItem.Weight(
                            id = "item-bench",
                            exerciseId = "bench",
                            prescription = WorkoutWeightPrescription(
                                setCount = 2,
                                targetReps = 8,
                                restBetweenSetsSeconds = 60,
                            ),
                        ),
                    ),
                ),
            ),
        )
        val loggedSet = WeightSet(reps = 8, weightKg = 60.0)
        val onRest = started(twoSetWorkout, at = 1_000L)
            .withSessionEvent(WorkoutSessionEvent.SetLogged(loggedSet), 1_010L)
        assertEquals(1, onRest.session!!.stepIndex)
        assertTrue(onRest.canRemoveSessionSetAt(2))

        val removedOnRest = onRest.withSessionSetRemoved(2)
        assertTrue(removedOnRest.isSessionComplete())
        val restSections = removedOnRest.sessionLiftSectionsToLog()
        assertEquals(1, restSections.size)
        assertEquals(listOf(loggedSet), restSections.single().entries.single().sets)

        val onSecondSet = onRest.withSessionEvent(WorkoutSessionEvent.StepDone, 1_020L)
        assertEquals(2, onSecondSet.session!!.stepIndex)
        assertTrue(onSecondSet.canRemoveSessionSetAt(2))

        val removedOnSecondSet = onSecondSet.withSessionSetRemoved(2)
        assertTrue(removedOnSecondSet.isSessionComplete())
        val secondSetSections = removedOnSecondSet.sessionLiftSectionsToLog()
        assertEquals(1, secondSetSections.size)
        assertEquals(listOf(loggedSet), secondSetSections.single().entries.single().sets)
    }

    @Test
    fun sessionEffectiveAmount_defaultsToRepRangeLowerBound() {
        assertEquals(8, sessionEffectiveAmount("", null, "8-12"))
        assertEquals(8, sessionEffectiveAmount("", null, "8–12"))
        assertEquals(10, sessionEffectiveAmount("", null, "10+"))

        assertEquals(12, sessionEffectiveAmount("", 12, "12"))
        assertEquals(10, sessionEffectiveAmount("10", null, "8-12"))

        assertNull(sessionEffectiveAmount("", null, "AMRAP"))
        assertNull(sessionEffectiveAmount("", null, ""))
        assertNull(sessionEffectiveAmount("", null, null))
    }
}

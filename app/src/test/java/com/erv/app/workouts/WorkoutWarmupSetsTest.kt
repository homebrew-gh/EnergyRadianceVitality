package com.erv.app.workouts

import com.erv.app.data.BodyWeightUnit
import com.erv.app.weighttraining.WeightEquipment
import com.erv.app.weighttraining.WeightExercise
import com.erv.app.weighttraining.WeightPushPull
import com.erv.app.weighttraining.WeightSet
import com.erv.app.weighttraining.isWarmup
import com.erv.app.weighttraining.kgToPounds
import com.erv.app.weighttraining.poundsToKg
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkoutWarmupSetsTest {

    private val bench = WeightExercise(
        id = "erv-weight-exercise-bench-v1",
        name = "Barbell Bench Press",
        muscleGroup = "chest",
        pushOrPull = WeightPushPull.PUSH,
        equipment = WeightEquipment.BARBELL,
    )

    private fun straightWorkout(
        vararg items: WorkoutItem.Weight,
        restBetweenItemsSeconds: Int = 120,
    ): Workout = Workout(
        id = "w-warmup",
        name = "Upper",
        segments = listOf(
            WorkoutSegment(
                id = "main",
                kind = WorkoutSegmentKind.STRAIGHT_SETS,
                items = items.toList(),
                restPolicy = WorkoutRestPolicy(restBetweenItemsSeconds = restBetweenItemsSeconds),
            ),
        ),
    )

    private fun lift(
        id: String,
        exerciseId: String,
        prescription: WorkoutWeightPrescription,
    ) = WorkoutItem.Weight(id = id, exerciseId = exerciseId, prescription = prescription)

    @Test
    fun ramp_math_matches_web_in_lb_and_kg() {
        val lbSets = buildWarmupSets(
            workingWeightKg = poundsToKg(225.0),
            unit = BodyWeightUnit.LB,
            existingWarmups = emptyList(),
            addCount = 2,
            barWeightKg = poundsToKg(45.0),
        )
        assertEquals(2, lbSets.size)
        assertTrue(lbSets.all { it.isWarmup() })
        assertEquals(listOf(5, 3), lbSets.map { it.targetReps })
        assertEquals(115, kgToPounds(lbSets[0].targetWeightKg!!).roundToInt())
        assertEquals(170, kgToPounds(lbSets[1].targetWeightKg!!).roundToInt())

        val kgSets = buildWarmupSets(
            workingWeightKg = 100.0,
            unit = BodyWeightUnit.KG,
            existingWarmups = emptyList(),
            addCount = 2,
            barWeightKg = 20.0,
        )
        assertEquals(listOf(5, 3), kgSets.map { it.targetReps })
        assertEquals(50.0, kgSets[0].targetWeightKg!!, 1e-6)
        assertEquals(75.0, kgSets[1].targetWeightKg!!, 1e-6)
    }

    @Test
    fun bar_floor_blank_weight_and_sequential_plus_one_behave_consistently() {
        val lightBar = buildWarmupSets(
            workingWeightKg = poundsToKg(65.0),
            unit = BodyWeightUnit.LB,
            existingWarmups = emptyList(),
            addCount = 2,
            barWeightKg = poundsToKg(45.0),
        )
        assertEquals(45, kgToPounds(lightBar[0].targetWeightKg!!).roundToInt())
        assertEquals(50, kgToPounds(lightBar[1].targetWeightKg!!).roundToInt())

        val emptyBar = buildWarmupSets(
            workingWeightKg = poundsToKg(45.0),
            unit = BodyWeightUnit.LB,
            existingWarmups = emptyList(),
            addCount = 2,
            barWeightKg = poundsToKg(45.0),
        )
        assertNull(emptyBar[0].targetWeightKg)
        assertNull(emptyBar[1].targetWeightKg)

        val blankWorking = buildWarmupSets(
            workingWeightKg = null,
            unit = BodyWeightUnit.LB,
            existingWarmups = emptyList(),
            addCount = 2,
            barWeightKg = defaultBarWeightKg(bench, BodyWeightUnit.LB),
        )
        assertEquals(listOf(5, 3), blankWorking.map { it.targetReps })
        assertNull(blankWorking[0].targetWeightKg)
        assertNull(blankWorking[1].targetWeightKg)

        val first = buildWarmupSets(
            workingWeightKg = poundsToKg(225.0),
            unit = BodyWeightUnit.LB,
            existingWarmups = emptyList(),
            addCount = 1,
            barWeightKg = poundsToKg(45.0),
        )
        val second = buildWarmupSets(
            workingWeightKg = poundsToKg(225.0),
            unit = BodyWeightUnit.LB,
            existingWarmups = first,
            addCount = 1,
            barWeightKg = poundsToKg(45.0),
        )
        assertEquals(135, kgToPounds(first[0].targetWeightKg!!).roundToInt())
        assertEquals(170, kgToPounds(second[0].targetWeightKg!!).roundToInt())
    }

    @Test
    fun resolvedSets_effectiveWeight_and_displaySummary_isolate_warmups() {
        val prescription = WorkoutWeightPrescription(
            setCount = 5,
            targetReps = 5,
            repRangeMin = 5,
            repRangeMax = 8,
            targetWeightKg = 100.0,
            sets = listOf(
                WeightSet(warmup = true, targetReps = null, targetWeightKg = null),
                WeightSet(warmup = true, targetReps = 3, targetWeightKg = 75.0),
                WeightSet(),
                WeightSet(),
                WeightSet(),
            ),
        )
        val resolved = prescription.resolvedSets()
        assertEquals(5, resolved.size)
        assertTrue(resolved[0].isWarmup())
        assertNull(resolved[0].targetReps)
        assertNull(resolved[0].targetWeightKg)
        assertEquals(3, resolved[1].targetReps)
        assertEquals(75.0, resolved[1].targetWeightKg!!, 1e-6)
        assertEquals(5, resolved[2].targetReps)
        assertEquals(100.0, resolved[2].targetWeightKg!!, 1e-6)

        val noTopLevel = WorkoutWeightPrescription(
            sets = listOf(
                WeightSet(warmup = true, targetReps = 5, targetWeightKg = 50.0),
                WeightSet(targetReps = 5, targetWeightKg = 100.0),
            ),
        )
        assertEquals(100.0, noTopLevel.effectiveTargetWeightKg()!!, 1e-6)

        assertEquals(
            "2 warm-up + 3 sets · 5 reps · 100 kg",
            prescription.displaySummary(BodyWeightUnit.KG),
        )
        assertEquals(
            "3 sets · 5 reps · 100 kg",
            WorkoutWeightPrescription(setCount = 3, targetReps = 5, targetWeightKg = 100.0)
                .displaySummary(BodyWeightUnit.KG),
        )
    }

    @Test
    fun engine_caps_warmup_rest_and_drops_it_when_rest_mode_is_off() {
        val longRestWorkout = straightWorkout(
            lift(
                "b",
                bench.id,
                WorkoutWeightPrescription(
                    setCount = 4,
                    targetReps = 5,
                    targetWeightKg = 100.0,
                    restBetweenSetsSeconds = 180,
                    sets = listOf(
                        WeightSet(warmup = true, targetReps = 5, targetWeightKg = 50.0),
                        WeightSet(warmup = true, targetReps = 3, targetWeightKg = 75.0),
                        WeightSet(),
                        WeightSet(),
                    ),
                ),
            ),
        )
        val plan = WorkoutSessionPlan.from(longRestWorkout)
        val betweenSets = plan.steps.filterIsInstance<WorkoutSessionStep.Rest>()
            .filter { it.kind == WorkoutSessionRestKind.BETWEEN_SETS }
            .map { it.seconds }
        assertEquals(listOf(60, 60, 180), betweenSets)

        val shortRestWorkout = straightWorkout(
            lift(
                "b",
                bench.id,
                WorkoutWeightPrescription(
                    setCount = 3,
                    targetReps = 5,
                    targetWeightKg = 100.0,
                    restBetweenSetsSeconds = 45,
                    sets = listOf(
                        WeightSet(warmup = true, targetReps = 5, targetWeightKg = 50.0),
                        WeightSet(),
                        WeightSet(),
                    ),
                ),
            ),
        )
        val shortBetween = WorkoutSessionPlan.from(shortRestWorkout).steps
            .filterIsInstance<WorkoutSessionStep.Rest>()
            .filter { it.kind == WorkoutSessionRestKind.BETWEEN_SETS }
            .map { it.seconds }
        assertEquals(listOf(45, 45), shortBetween)

        val offPlan = WorkoutSessionPlan.from(
            longRestWorkout,
            WorkoutSessionRestOptions(WorkoutSessionRestMode.OFF, 90),
        )
        assertTrue(offPlan.steps.filterIsInstance<WorkoutSessionStep.Rest>().none { it.kind == WorkoutSessionRestKind.BETWEEN_SETS })
    }

    @Test
    fun withSessionWarmupsAdded_handles_all_four_live_states_without_skipping() {
        val baseWorkout = straightWorkout(
            lift("b", bench.id, WorkoutWeightPrescription(setCount = 3, targetReps = 5, targetWeightKg = 100.0, restBetweenSetsSeconds = 180)),
            lift("r", "row", WorkoutWeightPrescription(setCount = 3, targetReps = 8, targetWeightKg = 60.0, restBetweenSetsSeconds = 90)),
        )
        val started = WorkoutActiveRun(
            workoutId = baseWorkout.id,
            workoutSnapshot = baseWorkout,
            createdAtEpochSeconds = 900,
        ).withSessionStartedAtPosition(1_000)

        // 1. Sitting on Working Set 1 unlogged -> jumps to Warm-up 1, nothing skipped.
        val addedAtStart = started.withSessionWarmupsAdded(
            addCount = 1,
            liftStepIndex = 0,
            loadUnit = BodyWeightUnit.KG,
            barWeightKg = 20.0,
        )
        val plan1 = addedAtStart.sessionPlan()
        val cur1 = WorkoutSessionEngine.currentStep(plan1, addedAtStart.session!!) as WorkoutSessionStep.LiftSet
        assertEquals("b", cur1.itemId)
        assertTrue(cur1.target.isWarmup())
        assertEquals(0, cur1.setIndex)
        assertTrue(addedAtStart.session!!.records.isEmpty())

        // 2. Resting after Warm-up 1 -> stays on rest step with Warm-up 2 next, W1 preserved.
        val restingAfterW1 = addedAtStart.applyingSessionEvent(
            WorkoutSessionEvent.SetLogged(WeightSet(reps = 5, weightKg = 60.0, warmup = true)),
            1_060,
        )
        val restStepBefore = WorkoutSessionEngine.currentStep(restingAfterW1.sessionPlan(), restingAfterW1.session!!)
        assertTrue(restStepBefore is WorkoutSessionStep.Rest)
        val addedDuringRest = restingAfterW1.withSessionWarmupsAdded(
            addCount = 1,
            liftStepIndex = 0,
            loadUnit = BodyWeightUnit.KG,
            barWeightKg = 20.0,
        )
        val plan2 = addedDuringRest.sessionPlan()
        val cur2 = WorkoutSessionEngine.currentStep(plan2, addedDuringRest.session!!)
        assertTrue(cur2 is WorkoutSessionStep.Rest)
        assertEquals(WorkoutStepOutcome.DONE, addedDuringRest.session!!.recordFor(0)?.outcome)
        val nextAfterRest = plan2.steps[addedDuringRest.session!!.stepIndex + 1] as WorkoutSessionStep.LiftSet
        assertTrue(nextAfterRest.target.isWarmup())
        assertEquals(1, nextAfterRest.setIndex)
        assertTrue(addedDuringRest.session!!.records.none { it.outcome == WorkoutStepOutcome.SKIPPED })

        // 3. Sitting on Working Set 1 after logging Warm-up 1 -> jumps to Warm-up 2, W1 preserved.
        val onWorking1AfterW1 = restingAfterW1.applyingSessionEvent(WorkoutSessionEvent.StepDone, 1_120)
        val working1Idx = onWorking1AfterW1.session!!.stepIndex
        assertFalse((onWorking1AfterW1.sessionPlan().steps[working1Idx] as WorkoutSessionStep.LiftSet).target.isWarmup())
        val addedAtWorking1 = onWorking1AfterW1.withSessionWarmupsAdded(
            addCount = 1,
            liftStepIndex = working1Idx,
            loadUnit = BodyWeightUnit.KG,
            barWeightKg = 20.0,
        )
        val plan3 = addedAtWorking1.sessionPlan()
        val cur3 = WorkoutSessionEngine.currentStep(plan3, addedAtWorking1.session!!) as WorkoutSessionStep.LiftSet
        assertTrue(cur3.target.isWarmup())
        assertEquals(1, cur3.setIndex)
        assertEquals(WorkoutStepOutcome.DONE, addedAtWorking1.session!!.recordFor(0)?.outcome)
        assertTrue(addedAtWorking1.session!!.records.none { it.outcome == WorkoutStepOutcome.SKIPPED })

        // 4. Peeking ahead at Exercise 2 while sitting on Exercise 1 -> stays on Exercise 1, Exercise 2 gets warm-ups.
        val rowIndex = started.sessionPlan().steps.indexOfFirst { it is WorkoutSessionStep.LiftSet && it.itemId == "r" }
        val addedAhead = started.withSessionWarmupsAdded(
            addCount = 2,
            liftStepIndex = rowIndex,
            loadUnit = BodyWeightUnit.KG,
        )
        val plan4 = addedAhead.sessionPlan()
        val cur4 = WorkoutSessionEngine.currentStep(plan4, addedAhead.session!!) as WorkoutSessionStep.LiftSet
        assertEquals("b", cur4.itemId)
        assertEquals(0, addedAhead.session!!.stepIndex)
        val rowSteps = plan4.steps.filterIsInstance<WorkoutSessionStep.LiftSet>().filter { it.itemId == "r" }
        assertEquals(2, rowSteps.count { it.target.isWarmup() })
        assertEquals(3, rowSteps.count { !it.target.isWarmup() })
        assertTrue(addedAhead.session!!.records.isEmpty())
    }

    @Test
    fun canAddSessionWarmups_rejects_logged_or_skipped_working_rounds_and_timed_holds() {
        val workout = straightWorkout(
            lift("b", bench.id, WorkoutWeightPrescription(setCount = 3, targetReps = 5, targetWeightKg = 100.0)),
            lift("plank", "plank", WorkoutWeightPrescription(setCount = 2, mode = WorkoutWeightPrescriptionMode.TIME_BASED, durationSeconds = 45)),
        )
        val started = WorkoutActiveRun(
            workoutId = workout.id,
            workoutSnapshot = workout,
            createdAtEpochSeconds = 900,
        ).withSessionStartedAtPosition(1_000)

        assertTrue(started.canAddSessionWarmups(started.sessionPlan(), 0))
        val plankIdx = started.sessionPlan().steps.indexOfFirst { it is WorkoutSessionStep.LiftSet && it.itemId == "plank" }
        assertFalse(started.canAddSessionWarmups(started.sessionPlan(), plankIdx))

        val afterDone = started.applyingSessionEvent(WorkoutSessionEvent.SetLogged(WeightSet(reps = 5, weightKg = 100.0)), 1_060)
        assertFalse(afterDone.canAddSessionWarmups(afterDone.sessionPlan(), 0))

        val afterSkip = started.applyingSessionEvent(WorkoutSessionEvent.SkipStep, 1_060)
        assertFalse(afterSkip.canAddSessionWarmups(afterSkip.sessionPlan(), 0))

        val superset = Workout(
            id = "w-ss",
            name = "Pair",
            segments = listOf(
                WorkoutSegment(
                    id = "ss",
                    kind = WorkoutSegmentKind.SUPERSET,
                    rounds = 2,
                    items = listOf(lift("b", bench.id, WorkoutWeightPrescription(setCount = 2, targetReps = 8))),
                ),
            ),
        )
        val ssRun = WorkoutActiveRun(workoutId = superset.id, workoutSnapshot = superset, createdAtEpochSeconds = 900)
            .withSessionStartedAtPosition(1_000)
        assertFalse(ssRun.canAddSessionWarmups(ssRun.sessionPlan(), 0))
    }

    @Test
    fun progress_labels_withSetCountChange_and_describeAdjustmentsFrom_separate_warmups() {
        val workout = straightWorkout(
            lift(
                "b",
                bench.id,
                WorkoutWeightPrescription(
                    setCount = 5,
                    targetReps = 5,
                    targetWeightKg = 100.0,
                    restBetweenSetsSeconds = 180,
                    sets = listOf(
                        WeightSet(warmup = true, targetReps = 5, targetWeightKg = 50.0),
                        WeightSet(warmup = true, targetReps = 3, targetWeightKg = 75.0),
                        WeightSet(),
                        WeightSet(),
                        WeightSet(),
                    ),
                ),
            ),
        )
        val names = WorkoutSessionNames { step ->
            if (step is WorkoutSessionStep.LiftSet && step.exerciseId == bench.id) "Bench Press" else null
        }
        val started = WorkoutActiveRun(workoutId = workout.id, workoutSnapshot = workout, createdAtEpochSeconds = 900)
            .withSessionStartedAtPosition(1_000)
        val plan = started.sessionPlan()
        assertEquals(
            "Bench Press · Warm-up 2 of 2 · 3 reps at 75 kg",
            started.sessionUpNextLabel(names, BodyWeightUnit.KG, plan),
        )
        val afterW1 = started.applyingSessionEvent(WorkoutSessionEvent.SetLogged(WeightSet(reps = 5, weightKg = 50.0, warmup = true)), 1_060)
            .applyingSessionEvent(WorkoutSessionEvent.StepDone, 1_120)
        assertEquals(
            "Bench Press · Set 1 of 3 · 5 reps at 100 kg",
            afterW1.sessionUpNextLabel(names, BodyWeightUnit.KG, afterW1.sessionPlan()),
        )

        val oneWarmupWorkout = straightWorkout(
            lift(
                "b",
                bench.id,
                WorkoutWeightPrescription(
                    setCount = 3,
                    targetReps = 5,
                    targetWeightKg = 100.0,
                    sets = listOf(
                        WeightSet(warmup = true, targetReps = 5, targetWeightKg = 60.0),
                        WeightSet(),
                        WeightSet(),
                    ),
                ),
            ),
        )
        val oneWarmupRun = WorkoutActiveRun(workoutId = oneWarmupWorkout.id, workoutSnapshot = oneWarmupWorkout, createdAtEpochSeconds = 900)
            .withSessionStartedAtPosition(1_000)
        assertEquals(
            "Bench Press · Warm-up · 5 reps at 60 kg",
            oneWarmupRun.sessionNotificationContent(names, BodyWeightUnit.KG, 1_000)?.text,
        )

        val baseP = WorkoutWeightPrescription(
            setCount = 3,
            sets = listOf(
                WeightSet(warmup = true, targetReps = 5, targetWeightKg = 50.0),
                WeightSet(targetReps = 5, targetWeightKg = 100.0),
                WeightSet(targetReps = 5, targetWeightKg = 100.0),
            ),
        )
        val plusOne = baseP.withSetCountChange(1)
        assertEquals(4, plusOne.sets.size)
        assertEquals(4, plusOne.setCount)
        assertFalse(plusOne.sets.last().isWarmup())
        assertEquals(100.0, plusOne.sets.last().targetWeightKg!!, 1e-6)

        val original = straightWorkout(lift("b", bench.id, WorkoutWeightPrescription(setCount = 3, targetReps = 5)))
        val nameOf: (WorkoutItem) -> String = { "Bench Press" }
        val plus2Warmups = straightWorkout(
            lift(
                "b",
                bench.id,
                original.segments[0].items[0].let { (it as WorkoutItem.Weight).prescription }
                    .withPrependedWarmups(2, 100.0, BodyWeightUnit.KG, 20.0),
            ),
        )
        assertEquals(listOf("Bench Press: +2 warm-ups"), plus2Warmups.describeAdjustmentsFrom(original, nameOf))

        val plusWorking = straightWorkout(lift("b", bench.id, WorkoutWeightPrescription(setCount = 4, targetReps = 5)))
        assertEquals(listOf("Bench Press: 3 → 4 sets"), plusWorking.describeAdjustmentsFrom(original, nameOf))

        val bothChanged = straightWorkout(
            lift(
                "b",
                bench.id,
                WorkoutWeightPrescription(
                    setCount = 6,
                    sets = listOf(
                        WeightSet(warmup = true, targetReps = 5, targetWeightKg = 50.0),
                        WeightSet(warmup = true, targetReps = 3, targetWeightKg = 75.0),
                        WeightSet(targetReps = 5, targetWeightKg = 100.0),
                        WeightSet(targetReps = 5, targetWeightKg = 100.0),
                        WeightSet(targetReps = 5, targetWeightKg = 100.0),
                        WeightSet(targetReps = 5, targetWeightKg = 100.0),
                    ),
                ),
            ),
        )
        assertEquals(listOf("Bench Press: 3 → 2 warm-up + 4 sets"), bothChanged.describeAdjustmentsFrom(original, nameOf))
    }
}

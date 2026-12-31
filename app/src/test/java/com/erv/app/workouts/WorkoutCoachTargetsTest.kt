package com.erv.app.workouts

import com.erv.app.data.BodyWeightUnit
import com.erv.app.data.COACH_REVIEW_STALE_DAYS
import com.erv.app.data.CoachLiftTarget
import com.erv.app.data.CoachReview
import com.erv.app.data.CoachReviewSyncPayload
import com.erv.app.data.CoachStructuredTarget
import com.erv.app.data.ResolvedCoachTarget
import com.erv.app.weighttraining.WeightDayLog
import com.erv.app.weighttraining.WeightEquipment
import com.erv.app.weighttraining.WeightExercise
import com.erv.app.weighttraining.WeightLibraryState
import com.erv.app.weighttraining.WeightPushPull
import com.erv.app.weighttraining.WeightSet
import com.erv.app.weighttraining.WeightWorkoutEntry
import com.erv.app.weighttraining.WeightWorkoutSession
import com.erv.app.weighttraining.WeightWorkoutSource
import com.erv.app.weighttraining.isWarmup
import com.erv.app.weighttraining.nominalWeight
import com.erv.app.weighttraining.poundsToKg
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkoutCoachTargetsTest {

    private val t0 = 1_795_700_000L
    private val nowFresh = t0 + 86_400L

    private fun reviewWith(
        targets: List<CoachLiftTarget>,
        weightUnit: String = "lb",
        generatedAt: Long = t0,
    ) = CoachReviewSyncPayload(
        generatedAtEpochSeconds = generatedAt,
        weightUnit = weightUnit,
        review = CoachReview(headline = "Keep steady."),
        liftTargets = targets,
    )

    private fun straightLiftWorkout(
        name: String = "Upper A",
        prescription: WorkoutWeightPrescription = WorkoutWeightPrescription(
            setCount = 3,
            targetReps = 8,
            targetWeightKg = poundsToKg(180.0),
        ),
    ) = Workout(
        id = "w-upper-a",
        name = name,
        segments = listOf(
            WorkoutSegment(
                id = "seg-1",
                kind = WorkoutSegmentKind.STRAIGHT_SETS,
                items = listOf(
                    WorkoutItem.Weight(
                        id = "item-bench",
                        exerciseId = "bench",
                        prescription = prescription,
                    ),
                ),
            ),
        ),
    )

    @Test
    fun dupScopingMatchesExplicitWorkoutNameAndExcludesOtherWorkouts() {
        val review = reviewWith(
            listOf(
                CoachLiftTarget(
                    exerciseId = "bench",
                    name = "Bench Press",
                    trend = "up",
                    next = "205 lb × 5 × 5",
                    target = CoachStructuredTarget(weight = 205.0, sets = 5, reps = 5, action = "progress", workoutName = "Upper A"),
                ),
                CoachLiftTarget(
                    exerciseId = "bench",
                    name = "Bench Press",
                    trend = "flat",
                    next = "155 lb × 3 × 10",
                    target = CoachStructuredTarget(weight = 155.0, sets = 3, reps = 10, action = "hold", workoutName = "Upper B"),
                ),
            ),
        )

        val matchA = review.matchWorkoutCoachTarget(
            exerciseId = "bench",
            workoutName = "upper a (heavy)",
            prescription = WorkoutWeightPrescription(setCount = 5, targetReps = 5, targetWeightKg = poundsToKg(200.0)),
            loadUnit = BodyWeightUnit.LB,
            nowEpochSeconds = nowFresh,
        )
        assertTrue(matchA is WorkoutCoachTargetMatch.Matched)
        matchA as WorkoutCoachTargetMatch.Matched
        assertTrue(matchA.scopedByWorkoutName)
        assertFalse(matchA.dupMismatch)
        assertEquals("Upper A", matchA.resolved.workoutName)

        val excluded = review.matchWorkoutCoachTarget(
            exerciseId = "bench",
            workoutName = "Full Body C",
            prescription = WorkoutWeightPrescription(setCount = 3, targetReps = 8, targetWeightKg = poundsToKg(175.0)),
            loadUnit = BodyWeightUnit.LB,
            nowEpochSeconds = nowFresh,
        )
        assertTrue(excluded is WorkoutCoachTargetMatch.ExcludedOtherWorkout)
        assertEquals("Upper A", (excluded as WorkoutCoachTargetMatch.ExcludedOtherWorkout).targetWorkoutName)
    }

    @Test
    fun dupImplicitCompatibilityAllows22PercentDeloadButFlags15PercentNormalOrRepGap() {
        val normalReview = reviewWith(
            listOf(
                CoachLiftTarget(
                    exerciseId = "squat",
                    name = "Squat",
                    next = "240 lb × 3 × 5",
                    target = CoachStructuredTarget(weight = 240.0, sets = 3, reps = 5, action = "progress"),
                ),
            ),
        )
        // >15% weight diff on non-deload (240 vs 200 = 20%)
        val normalMismatch = normalReview.matchWorkoutCoachTarget(
            exerciseId = "squat",
            workoutName = "Legs Light",
            prescription = WorkoutWeightPrescription(setCount = 3, targetReps = 5, targetWeightKg = poundsToKg(200.0)),
            loadUnit = BodyWeightUnit.LB,
            nowEpochSeconds = nowFresh,
        ) as WorkoutCoachTargetMatch.Matched
        assertTrue(normalMismatch.dupMismatch)
        assertNotNull(normalMismatch.mismatchReason)

        // >3 rep diff (5 vs 10 = 5 reps)
        val repMismatch = normalReview.matchWorkoutCoachTarget(
            exerciseId = "squat",
            workoutName = "Legs Hypertrophy",
            prescription = WorkoutWeightPrescription(setCount = 3, targetReps = 10, targetWeightKg = poundsToKg(240.0)),
            loadUnit = BodyWeightUnit.LB,
            nowEpochSeconds = nowFresh,
        ) as WorkoutCoachTargetMatch.Matched
        assertTrue(repMismatch.dupMismatch)

        // 20% drop on deload is allowed (<= 22%)
        val deloadReview = reviewWith(
            listOf(
                CoachLiftTarget(
                    exerciseId = "squat",
                    name = "Squat",
                    next = "160 lb × 3 × 5",
                    target = CoachStructuredTarget(weight = 160.0, sets = 3, reps = 5, action = "deload"),
                ),
            ),
        )
        val deloadOk = deloadReview.matchWorkoutCoachTarget(
            exerciseId = "squat",
            workoutName = "Legs",
            prescription = WorkoutWeightPrescription(setCount = 3, targetReps = 5, targetWeightKg = poundsToKg(200.0)),
            loadUnit = BodyWeightUnit.LB,
            nowEpochSeconds = nowFresh,
        ) as WorkoutCoachTargetMatch.Matched
        assertFalse(deloadOk.dupMismatch)
    }

    @Test
    fun blockedHoldBlocksLoadChangeWhenNoNewDataButAllowsBaselineFill() {
        val review = reviewWith(
            listOf(
                CoachLiftTarget(
                    exerciseId = "bench",
                    name = "Bench Press",
                    next = "190 lb × 3 × 8",
                    hasNewData = false,
                    target = CoachStructuredTarget(weight = 190.0, sets = 3, reps = 8, action = "progress"),
                ),
            ),
        )
        val blocked = review.matchWorkoutCoachTarget(
            exerciseId = "bench",
            workoutName = "Upper A",
            prescription = WorkoutWeightPrescription(setCount = 3, targetReps = 8, targetWeightKg = poundsToKg(185.0)),
            loadUnit = BodyWeightUnit.LB,
            nowEpochSeconds = nowFresh,
        ) as WorkoutCoachTargetMatch.Matched
        assertTrue(blocked.blockedHold)

        val baselineFill = review.matchWorkoutCoachTarget(
            exerciseId = "bench",
            workoutName = "Upper A",
            prescription = WorkoutWeightPrescription(setCount = 3, targetReps = 8, targetWeightKg = null),
            loadUnit = BodyWeightUnit.LB,
            nowEpochSeconds = nowFresh,
        ) as WorkoutCoachTargetMatch.Matched
        assertFalse(baselineFill.blockedHold)
    }

    @Test
    fun alreadyMatchesPlanDetectsEquivalentPrescription() {
        val review = reviewWith(
            listOf(
                CoachLiftTarget(
                    exerciseId = "bench",
                    name = "Bench Press",
                    next = "185 lb × 3 × 8",
                    target = CoachStructuredTarget(weight = 185.0, sets = 3, reps = 8, action = "hold"),
                ),
            ),
        )
        val match = review.matchWorkoutCoachTarget(
            exerciseId = "bench",
            workoutName = "Upper A",
            prescription = WorkoutWeightPrescription(setCount = 3, targetReps = 8, targetWeightKg = poundsToKg(185.0)),
            loadUnit = BodyWeightUnit.LB,
            nowEpochSeconds = nowFresh,
        ) as WorkoutCoachTargetMatch.Matched
        assertTrue(match.alreadyMatchesPlan)
    }

    @Test
    fun preservesWarmupsAppliesPerSetRepsAndRepRangeRulesAndHandlesTimeOnly() {
        val existing = WorkoutWeightPrescription(
            setCount = 4,
            repRangeMin = 6,
            repRangeMax = 10,
            sets = listOf(
                WeightSet(targetReps = 5, targetWeightKg = poundsToKg(135.0), warmup = true),
                WeightSet(targetReps = 8, targetWeightKg = poundsToKg(180.0)),
                WeightSet(targetReps = 8, targetWeightKg = poundsToKg(180.0)),
                WeightSet(targetReps = 8, targetWeightKg = poundsToKg(180.0)),
            ),
        )
        val applied = existing.withCoachTargetApplied(
            resolved = ResolvedCoachTarget(
                weightKg = poundsToKg(185.0),
                setCount = 3,
                targetReps = 9,
                perSetReps = listOf(9, 8, 8),
                targetRir = 2.0,
            ),
            loadUnit = BodyWeightUnit.LB,
            reviewWeightUnit = "lb",
        )
        assertEquals(4, applied.sets.size)
        assertTrue(applied.sets[0].isWarmup())
        assertEquals(135.0, nominalWeight(applied.sets[0].targetWeightKg!!, BodyWeightUnit.LB), 0.1)
        assertEquals(listOf(9, 8, 8), applied.sets.drop(1).map { it.targetReps })
        assertEquals(6, applied.repRangeMin)
        assertEquals(10, applied.repRangeMax)
        assertEquals(2, applied.targetRir)

        // Reps outside existing range clear the old rep range
        val clearedRange = applied.withCoachTargetApplied(
            resolved = ResolvedCoachTarget(weightKg = poundsToKg(205.0), setCount = 3, targetReps = 5),
            loadUnit = BodyWeightUnit.LB,
            reviewWeightUnit = "lb",
        )
        assertNull(clearedRange.repRangeMin)
        assertNull(clearedRange.repRangeMax)

        // Cross-unit conversion rounds to nearest 0.5 in loadUnit and updates display line
        val crossUnitKg = roundCoachWeightKg(80.0, BodyWeightUnit.LB, "kg")
        assertEquals(176.5, nominalWeight(crossUnitKg, BodyWeightUnit.LB), 0.01)
        val displayLine = formatCoachDisplayLine(
            liftTarget = CoachLiftTarget(exerciseId = "bench", name = "Bench", next = "80 kg × 3 × 8"),
            resolved = ResolvedCoachTarget(weightKg = 80.0, setCount = 3, targetReps = 8),
            reviewWeightUnit = "kg",
            loadUnit = BodyWeightUnit.LB,
        )
        assertTrue(displayLine.contains("176.5 lb"))

        // Time-only non-loadable (plank) vs loadable (farmers carry)
        val plank = WeightExercise(
            id = "erv-weight-exercise-bw-plank-v1",
            name = "Plank",
            muscleGroup = "core",
            pushOrPull = WeightPushPull.PUSH,
            equipment = WeightEquipment.OTHER,
            timePerSetCapable = true,
            repPerSetCapable = false,
        )
        val carry = WeightExercise(
            id = "erv-weight-exercise-db-farmers-carry-v1",
            name = "Farmer's Carry",
            muscleGroup = "core",
            pushOrPull = WeightPushPull.PULL,
            equipment = WeightEquipment.DUMBBELL,
            timePerSetCapable = true,
            repPerSetCapable = false,
        )
        assertFalse(plank.supportsCoachTargetWeight())
        assertTrue(carry.supportsCoachTargetWeight())

        val plankApplied = WorkoutWeightPrescription(setCount = 3, durationSeconds = 30).withCoachTargetApplied(
            resolved = ResolvedCoachTarget(weightKg = poundsToKg(45.0), setCount = 3, durationSeconds = 45),
            loadUnit = BodyWeightUnit.LB,
            reviewWeightUnit = "lb",
            supportsWeight = false,
        )
        assertNull(plankApplied.targetWeightKg)
        assertEquals(45, plankApplied.durationSeconds)
    }

    @Test
    fun sessionApplyUpdatesSetCountBeforeLoggingFreezesAfterLoggingAndLeavesRoundsFixed() {
        val original = straightLiftWorkout()
        val started = WorkoutActiveRun(
            workoutId = original.id,
            workoutSnapshot = original,
            createdAtEpochSeconds = t0,
        ).withSessionStarted(t0)

        // Before logging: set count changes from 3 to 4
        val appliedBefore = started.withSessionCoachTargetApplied(
            segmentId = "seg-1",
            itemId = "item-bench",
            resolved = ResolvedCoachTarget(weightKg = poundsToKg(190.0), setCount = 4, targetReps = 6),
            loadUnit = BodyWeightUnit.LB,
            reviewWeightUnit = "lb",
        )
        val itemBefore = appliedBefore.workoutSnapshot.segments[0].items[0] as WorkoutItem.Weight
        assertEquals(4, itemBefore.prescription.setCount)
        assertEquals(190.0, nominalWeight(itemBefore.prescription.targetWeightKg!!, BodyWeightUnit.LB), 0.1)

        // Mid-exercise: logged record stays untouched and set count stays fixed
        val afterFirstSet = started.withSessionEvent(
            WorkoutSessionEvent.SetLogged(WeightSet(reps = 8, weightKg = poundsToKg(180.0))),
            t0 + 10,
        )
        assertFalse(afterFirstSet.canApplySessionCoachTargetSetCount(afterFirstSet.sessionPlan(), "seg-1", "item-bench"))
        val appliedMid = afterFirstSet.withSessionCoachTargetApplied(
            segmentId = "seg-1",
            itemId = "item-bench",
            resolved = ResolvedCoachTarget(weightKg = poundsToKg(190.0), setCount = 5, targetReps = 6),
            loadUnit = BodyWeightUnit.LB,
            reviewWeightUnit = "lb",
        )
        val logged = appliedMid.session!!.recordFor(0)!!.set!!
        assertEquals(8, logged.reps)
        assertEquals(180.0, nominalWeight(logged.weightKg!!, BodyWeightUnit.LB), 0.1)
        val itemMid = appliedMid.workoutSnapshot.segments[0].items[0] as WorkoutItem.Weight
        assertEquals(3, itemMid.prescription.setCount)
        assertEquals(190.0, nominalWeight(itemMid.prescription.targetWeightKg!!, BodyWeightUnit.LB), 0.1)

        // Rounds (superset): set count cannot change
        val superset = Workout(
            id = "w-ss",
            name = "Superset",
            segments = listOf(
                WorkoutSegment(
                    id = "seg-ss",
                    kind = WorkoutSegmentKind.SUPERSET,
                    rounds = 3,
                    items = listOf(
                        WorkoutItem.Weight(
                            id = "item-b",
                            exerciseId = "bench",
                            prescription = WorkoutWeightPrescription(setCount = 3, targetReps = 8, targetWeightKg = poundsToKg(180.0)),
                        ),
                    ),
                ),
            ),
        )
        val ssRun = WorkoutActiveRun(workoutId = superset.id, workoutSnapshot = superset, createdAtEpochSeconds = t0)
            .withSessionStarted(t0)
        assertFalse(ssRun.canApplySessionCoachTargetSetCount(ssRun.sessionPlan(), "seg-ss", "item-b"))
        val ssApplied = ssRun.withSessionCoachTargetApplied(
            segmentId = "seg-ss",
            itemId = "item-b",
            resolved = ResolvedCoachTarget(weightKg = poundsToKg(185.0), setCount = 5, targetReps = 8),
            loadUnit = BodyWeightUnit.LB,
            reviewWeightUnit = "lb",
        )
        assertEquals(3, ssApplied.workoutSnapshot.segments[0].rounds)
        val ssItem = ssApplied.workoutSnapshot.segments[0].items[0] as WorkoutItem.Weight
        assertEquals(3, ssItem.prescription.setCount)
        assertEquals(185.0, nominalWeight(ssItem.prescription.targetWeightKg!!, BodyWeightUnit.LB), 0.1)
    }

    @Test
    fun weightTargetChangesUsesBaselineWorkoutAfterLiveCoachTargetApply() {
        val original = straightLiftWorkout(
            prescription = WorkoutWeightPrescription(setCount = 3, targetReps = 8, targetWeightKg = poundsToKg(180.0)),
        )
        val run = WorkoutActiveRun(
            workoutId = original.id,
            workoutSnapshot = original,
            createdAtEpochSeconds = t0,
        ).withSessionStarted(t0)
            .withSessionCoachTargetApplied(
                segmentId = "seg-1",
                itemId = "item-bench",
                resolved = ResolvedCoachTarget(weightKg = poundsToKg(185.0), setCount = 3, targetReps = 8),
                loadUnit = BodyWeightUnit.LB,
                reviewWeightUnit = "lb",
            )
            .copy(
                itemRecaps = listOf(
                    WorkoutItemRecap(
                        segmentId = "seg-1",
                        itemId = "item-bench",
                        kind = WorkoutLoggedItemKind.WEIGHT,
                        linkedLogDate = "2026-12-30",
                        linkedEntryId = "entry-1",
                        skipped = false,
                    ),
                ),
            )
        val weightState = WeightLibraryState(
            logs = listOf(
                WeightDayLog(
                    date = "2026-12-30",
                    workouts = listOf(
                        WeightWorkoutSession(
                            id = "entry-1",
                            source = WeightWorkoutSource.LIVE,
                            entries = listOf(
                                WeightWorkoutEntry(
                                    exerciseId = "bench",
                                    sets = listOf(WeightSet(reps = 8, weightKg = poundsToKg(185.0))),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        // Without baselineWorkout, snapshot already holds 185 so no change is proposed
        assertTrue(run.weightTargetChanges(weightState).isEmpty())
        // With original library workout as baselineWorkout, 180 -> 185 is proposed
        val changes = run.weightTargetChanges(weightState, baselineWorkout = original)
        assertEquals(1, changes.size)
        assertEquals(180.0, nominalWeight(changes.single().beforeKg.single()!!, BodyWeightUnit.LB), 0.1)
        assertEquals(185.0, nominalWeight(changes.single().afterKg.single()!!, BodyWeightUnit.LB), 0.1)
    }

    @Test
    fun staleReviewReturnsNone() {
        val review = reviewWith(
            listOf(CoachLiftTarget(exerciseId = "bench", name = "Bench", next = "185 lb × 3 × 8")),
        )
        val staleNow = t0 + (COACH_REVIEW_STALE_DAYS + 1) * 86_400L
        val match = review.matchWorkoutCoachTarget(
            exerciseId = "bench",
            workoutName = "Upper A",
            prescription = WorkoutWeightPrescription(setCount = 3, targetReps = 8, targetWeightKg = poundsToKg(180.0)),
            loadUnit = BodyWeightUnit.LB,
            nowEpochSeconds = staleNow,
        )
        assertEquals(WorkoutCoachTargetMatch.None, match)
    }
}

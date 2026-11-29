package com.erv.app.workouts

import com.erv.app.cardio.CardioDistanceUnit
import com.erv.app.data.BodyWeightUnit
import com.erv.app.weighttraining.WeightSet
import com.erv.app.weighttraining.poundsToKg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorkoutLibraryCardsTest {
    private val lb = BodyWeightUnit.LB
    private val names = WorkoutPlannedItemLabelContext(
        weightExerciseName = { id -> mapOf("bench" to "Bench Press", "row" to "Barbell Row", "squat" to "Back Squat")[id] },
        cardioActivityLabel = { if (it == "BIKE") "Stationary Bike" else null },
        stretchName = { if (it == "hip") "Hip Flexor Stretch" else null },
    )

    @Test
    fun straightSetsShowSetsRepsAndPounds() {
        val p = WorkoutWeightPrescription(setCount = 3, targetReps = 5, targetWeightKg = poundsToKg(135.0))
        assertEquals("3 × 5 · 135 lb", p.libraryCardTarget(lb))
    }

    @Test
    fun webRowsWithOnlyWeightTakePrescriptionReps() {
        val p = WorkoutWeightPrescription(
            targetReps = 8,
            sets = listOf(
                WeightSet(weightKg = poundsToKg(135.0)),
                WeightSet(weightKg = poundsToKg(155.0)),
                WeightSet(weightKg = poundsToKg(185.0)),
            ),
        )
        assertEquals("3 × 8 · 135-185 lb", p.libraryCardTarget(lb))
    }

    @Test
    fun repRangeAndWarmupsAreShown() {
        val p = WorkoutWeightPrescription(
            repRangeMin = 8,
            repRangeMax = 12,
            sets = listOf(
                WeightSet(warmup = true),
                WeightSet(),
                WeightSet(),
                WeightSet(),
            ),
        )
        assertEquals("3 × 8-12 · +1 warm-up", p.libraryCardTarget(lb))
    }

    @Test
    fun descendingRepsListEachSet() {
        val p = WorkoutWeightPrescription(
            sets = listOf(WeightSet(targetReps = 10), WeightSet(targetReps = 8), WeightSet(targetReps = 6)),
        )
        assertEquals("3 × 10/8/6", p.libraryCardTarget(lb))
    }

    @Test
    fun timedHoldShowsSeconds() {
        val p = WorkoutWeightPrescription(
            mode = WorkoutWeightPrescriptionMode.TIME_BASED,
            setCount = 3,
            durationSeconds = 45,
        )
        assertEquals("3 × 45s", p.libraryCardTarget(lb))
    }

    @Test
    fun cardioShowsMinutesAndZone() {
        val c = WorkoutCardioPrescription(activity = "BIKE", targetMinutes = 10, hrZoneLabel = "Zone 2")
        assertEquals("10 min · Zone 2", c.libraryCardTarget(CardioDistanceUnit.MILES))
        assertNull(WorkoutCardioPrescription(activity = "BIKE").libraryCardTarget(CardioDistanceUnit.MILES))
    }

    @Test
    fun groupsListEveryExerciseWithHeadersForMultiSegmentWorkouts() {
        val workout = Workout(
            name = "Push Day",
            segments = listOf(
                WorkoutSegment(
                    kind = WorkoutSegmentKind.CARDIO,
                    items = listOf(WorkoutItem.Cardio(cardio = WorkoutCardioPrescription(activity = "BIKE", targetMinutes = 10))),
                ),
                WorkoutSegment(
                    kind = WorkoutSegmentKind.SUPERSET,
                    rounds = 3,
                    items = listOf(
                        WorkoutItem.Weight(exerciseId = "bench", prescription = WorkoutWeightPrescription(setCount = 1, targetReps = 8)),
                        WorkoutItem.Rest(durationSeconds = 60),
                        WorkoutItem.Weight(exerciseId = "row", prescription = WorkoutWeightPrescription(setCount = 1, targetReps = 10)),
                    ),
                ),
                WorkoutSegment(
                    kind = WorkoutSegmentKind.MOBILITY,
                    title = "Cool Down",
                    items = listOf(WorkoutItem.Mobility(mobility = WorkoutMobilityPrescription(catalogId = "hip", holdSecondsPerSide = 30))),
                ),
            ),
        )
        val groups = workout.libraryCardGroups(names, lb, CardioDistanceUnit.MILES)
        assertEquals(listOf("Cardio", "Superset · 3 rounds", "Cool Down"), groups.map { it.title })
        assertEquals(4, groups.exerciseCount())
        assertEquals(
            listOf("Stationary Bike", "Bench Press", "Barbell Row", "Hip Flexor Stretch"),
            groups.flatMap { g -> g.lines.map { it.name } },
        )
        assertEquals("30s/side", groups.last().lines.single().target)
    }

    @Test
    fun singleStraightSegmentHasNoHeader() {
        val workout = Workout(
            name = "Legs",
            segments = listOf(
                WorkoutSegment(
                    kind = WorkoutSegmentKind.STRAIGHT_SETS,
                    items = listOf(WorkoutItem.Weight(exerciseId = "squat", prescription = WorkoutWeightPrescription(setCount = 5, targetReps = 5))),
                ),
            ),
        )
        val groups = workout.libraryCardGroups(names, lb, CardioDistanceUnit.MILES)
        assertNull(groups.single().title)
        assertEquals(WorkoutLibraryCardLine("Back Squat", "5 × 5"), groups.single().lines.single())
    }
}

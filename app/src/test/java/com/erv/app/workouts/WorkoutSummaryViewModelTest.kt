package com.erv.app.workouts

import com.erv.app.cardio.CardioActivitySnapshot
import com.erv.app.cardio.CardioBuiltinActivity
import com.erv.app.cardio.CardioSession
import com.erv.app.stretching.StretchSession
import com.erv.app.ui.workouts.PendingWorkoutSummary
import com.erv.app.ui.workouts.WorkoutSummaryViewModel
import com.erv.app.weighttraining.WeightWorkoutSession
import com.erv.app.weighttraining.WeightWorkoutSource
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkoutSummaryViewModelTest {

    private fun cardioSummary(key: String, logged: Boolean = false) = PendingWorkoutSummary.Cardio(
        key = key,
        session = CardioSession(
            id = key,
            activity = CardioActivitySnapshot(
                builtin = CardioBuiltinActivity.RUN,
                displayLabel = "Run",
            ),
            durationMinutes = 30,
        ),
        logDate = LocalDate.of(2026, 12, 28),
        elapsedSeconds = 1800,
        logged = logged,
    )

    @Test
    fun showHasSummaryForAndDismissRespectKeys() {
        val vm = WorkoutSummaryViewModel()
        assertNull(vm.pendingSummary.value)
        assertFalse(vm.hasSummaryFor("a"))

        val weight = PendingWorkoutSummary.Weight(
            key = "a",
            session = WeightWorkoutSession(id = "a", source = WeightWorkoutSource.LIVE),
            logDate = LocalDate.of(2026, 12, 28),
        )
        vm.show(weight)
        assertTrue(vm.hasSummaryFor("a"))
        assertFalse(vm.hasSummaryFor("b"))

        // Dismissing a non-matching key keeps the current summary visible.
        vm.dismiss("b")
        assertEquals(weight, vm.pendingSummary.value)

        // Dismissing the matching key clears it.
        vm.dismiss("a")
        assertNull(vm.pendingSummary.value)

        val stretch = PendingWorkoutSummary.Stretch(
            key = "s-1",
            session = StretchSession(id = "s-1", stretchIds = listOf("pigeon"), totalMinutes = 5),
            logDate = LocalDate.of(2026, 12, 28),
            activeSeconds = 300,
        )
        vm.show(stretch)
        vm.dismiss()
        assertNull(vm.pendingSummary.value)
    }

    @Test
    fun markCardioLogged_onlyUpdatesMatchingCardioSummary() {
        val vm = WorkoutSummaryViewModel()
        vm.show(cardioSummary("c-1", logged = false))

        vm.markCardioLogged("other")
        assertFalse((vm.pendingSummary.value as PendingWorkoutSummary.Cardio).logged)

        vm.markCardioLogged("c-1")
        assertTrue((vm.pendingSummary.value as PendingWorkoutSummary.Cardio).logged)

        val stretch = PendingWorkoutSummary.Stretch(
            key = "c-1",
            session = StretchSession(id = "c-1", totalMinutes = 3),
            logDate = LocalDate.of(2026, 12, 28),
            activeSeconds = 180,
        )
        vm.show(stretch)
        vm.markCardioLogged("c-1")
        assertEquals(stretch, vm.pendingSummary.value)
    }
}

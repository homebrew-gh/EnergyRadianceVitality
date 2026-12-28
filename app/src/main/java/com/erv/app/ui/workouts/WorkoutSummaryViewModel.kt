package com.erv.app.ui.workouts

import androidx.lifecycle.ViewModel
import com.erv.app.cardio.CardioSession
import com.erv.app.stretching.StretchSession
import com.erv.app.weighttraining.WeightWorkoutSession
import com.erv.app.workouts.ComposedWorkoutHrSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.time.LocalDate

/** A finished workout summary held at the activity level so navigation or rebuilds never lose it. */
sealed class PendingWorkoutSummary {
    abstract val key: String

    data class Composed(
        val sessionId: String,
        val summary: ComposedWorkoutHrSummary,
    ) : PendingWorkoutSummary() {
        override val key: String get() = sessionId
    }

    data class Weight(
        override val key: String,
        val session: WeightWorkoutSession,
        val logDate: LocalDate,
        val fromWorkoutRun: Boolean = false,
    ) : PendingWorkoutSummary()

    data class Cardio(
        override val key: String,
        val session: CardioSession,
        val logDate: LocalDate,
        val elapsedSeconds: Int?,
        val logged: Boolean = true,
        val fromWorkoutRun: Boolean = false,
    ) : PendingWorkoutSummary()

    data class Stretch(
        override val key: String,
        val session: StretchSession,
        val logDate: LocalDate,
        val activeSeconds: Int?,
    ) : PendingWorkoutSummary()
}

/** Holds the active post-workout summary across destination changes and configuration changes. */
class WorkoutSummaryViewModel : ViewModel() {
    private val _pendingSummary = MutableStateFlow<PendingWorkoutSummary?>(null)
    val pendingSummary: StateFlow<PendingWorkoutSummary?> = _pendingSummary.asStateFlow()

    fun show(summary: PendingWorkoutSummary) {
        _pendingSummary.value = summary
    }

    fun hasSummaryFor(key: String): Boolean = _pendingSummary.value?.key == key

    fun markCardioLogged(key: String) {
        _pendingSummary.update { current ->
            if (current is PendingWorkoutSummary.Cardio && current.key == key) {
                current.copy(logged = true)
            } else {
                current
            }
        }
    }

    fun dismiss(key: String? = null) {
        _pendingSummary.update { current ->
            if (key == null || current?.key == key) null else current
        }
    }
}

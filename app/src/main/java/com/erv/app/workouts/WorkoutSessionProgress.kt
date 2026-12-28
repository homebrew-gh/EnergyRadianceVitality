package com.erv.app.workouts

import com.erv.app.data.BodyWeightUnit
import kotlinx.serialization.Serializable
import com.erv.app.weighttraining.formatWeightLoadNumber
import com.erv.app.weighttraining.weightLoadUnitSuffix

/**
 * The session engine as the saved run sees it: starting a session, applying events with the time
 * each step began, and what the ongoing notification shows. Pure, so the foreground service and
 * the session screen agree on one set of rules that are unit tested.
 */

/** The plan for this run, built from the workout as it was when the run started. */
fun WorkoutActiveRun.sessionPlan(): WorkoutSessionPlan = WorkoutSessionPlan.from(workoutSnapshot, sessionRestOptions)

/** Starts the single-screen session at its first step, or keeps one already under way. */
fun WorkoutActiveRun.withSessionStarted(nowEpochSeconds: Long): WorkoutActiveRun =
    if (session != null) {
        this
    } else {
        copy(
            startedAtEpochSeconds = startedAtEpochSeconds ?: nowEpochSeconds,
            session = WorkoutSessionState(),
            sessionStepStartedAtEpochSeconds = nowEpochSeconds,
        )
    }

/**
 * This run after [event]. The step clock restarts whenever the session moves to another step, so
 * a rest or a timed hold counts down from when it came on screen.
 */
fun WorkoutActiveRun.withSessionEvent(event: WorkoutSessionEvent, nowEpochSeconds: Long): WorkoutActiveRun {
    val current = session ?: return this
    val reduced = WorkoutSessionEngine.reduce(sessionPlan(), current, event)
    if (reduced == current) return this
    // Stamp each newly finished step, so a section's log gets its start and end times.
    val next = reduced.copy(
        records = reduced.records.map { record ->
            if (record.atEpochSeconds == null && current.recordFor(record.stepIndex) == null) {
                record.copy(atEpochSeconds = nowEpochSeconds)
            } else {
                record
            }
        },
    )
    return copy(
        session = next,
        sessionStepStartedAtEpochSeconds = if (next.stepIndex != current.stepIndex) {
            nowEpochSeconds
        } else {
            sessionStepStartedAtEpochSeconds
        },
    )
}

/** How long the step runs on its own: a rest, a cardio leg with a target, or a stretch hold. */
fun WorkoutSessionStep.countdownSeconds(): Int? = when (this) {
    is WorkoutSessionStep.Rest -> seconds
    is WorkoutSessionStep.CardioLeg -> targetSeconds
    is WorkoutSessionStep.StretchHold -> holdSeconds
    is WorkoutSessionStep.LiftSet, is WorkoutSessionStep.Note -> null
}

/** A pause of the step at [stepIndex]; it only counts while that step is on screen. */
@Serializable
data class WorkoutSessionPause(val stepIndex: Int, val atEpochSeconds: Long)

/** The pause of the step on screen, or null when it is running (a stale one is ignored). */
fun WorkoutActiveRun.activeSessionPause(): WorkoutSessionPause? {
    val pause = sessionPause ?: return null
    if (sessionStepAwaitingStart || session?.stepIndex != pause.stepIndex) return null
    return pause
}

/** Pauses the step on screen once its clock is running; its clock and countdown stop. */
fun WorkoutActiveRun.withSessionStepPaused(nowEpochSeconds: Long): WorkoutActiveRun {
    val state = session ?: return this
    if (sessionStepAwaitingStart || sessionStepStartedAtEpochSeconds == null || activeSessionPause() != null) return this
    return copy(sessionPause = WorkoutSessionPause(state.stepIndex, nowEpochSeconds))
}

/** Resumes a paused step: its clock picks up where it stopped, as if the pause never happened. */
fun WorkoutActiveRun.withSessionStepResumed(nowEpochSeconds: Long): WorkoutActiveRun {
    val pause = activeSessionPause() ?: return if (sessionPause != null) copy(sessionPause = null) else this
    val started = sessionStepStartedAtEpochSeconds ?: return copy(sessionPause = null)
    val pausedFor = (nowEpochSeconds - pause.atEpochSeconds).coerceAtLeast(0L)
    return copy(sessionPause = null, sessionStepStartedAtEpochSeconds = started + pausedFor)
}

/** Seconds the step on screen has run, not counting pauses; frozen while paused. */
fun WorkoutActiveRun.sessionStepElapsedSeconds(nowEpochSeconds: Long): Int {
    val started = sessionStepStartedAtEpochSeconds ?: return 0
    if (sessionStepAwaitingStart) return 0
    val now = activeSessionPause()?.atEpochSeconds ?: nowEpochSeconds
    return (now - started).toInt().coerceAtLeast(0)
}

/**
 * When the current step's countdown ends, or null when the step waits for the athlete or is
 * paused (so nothing moves on, alerts or rings while paused).
 */
fun WorkoutActiveRun.sessionCountdownEndsAtEpochSeconds(plan: WorkoutSessionPlan = sessionPlan()): Long? {
    val state = session ?: return null
    val step = WorkoutSessionEngine.currentStep(plan, state) ?: return null
    val seconds = step.countdownSeconds() ?: return null
    if (sessionStepAwaitingStart || activeSessionPause() != null) return null
    val started = sessionStepStartedAtEpochSeconds ?: return null
    return started + seconds
}

/**
 * Shifts the running countdown by [deltaSeconds] (positive adds time, negative shortens it).
 * If shortening pushes a rest to or past zero, the rest completes immediately.
 */
fun WorkoutActiveRun.withSessionCountdownAdjusted(
    deltaSeconds: Int,
    nowEpochSeconds: Long,
): WorkoutActiveRun {
    if (deltaSeconds == 0) return this
    val plan = sessionPlan()
    val state = session ?: return this
    val countdownEnd = sessionCountdownEndsAtEpochSeconds(plan) ?: return this
    val started = sessionStepStartedAtEpochSeconds ?: return this
    if (countdownEnd + deltaSeconds <= nowEpochSeconds) {
        val current = WorkoutSessionEngine.currentStep(plan, state)
        return if (current is WorkoutSessionStep.Rest) {
            applyingSessionEvent(WorkoutSessionEvent.StepDone, nowEpochSeconds)
        } else {
            this
        }
    }
    return copy(sessionStepStartedAtEpochSeconds = started + deltaSeconds)
}

/** Names the notification needs; the screen looks them up in the weight and stretch catalogs. */
fun interface WorkoutSessionNames {
    /** Display name for a weight exercise or a stretch catalog id, or null to fall back. */
    fun nameFor(step: WorkoutSessionStep): String?
}

data class WorkoutSessionNotificationContent(
    val title: String,
    val text: String,
    /** "Step 4 of 18", counting the steps the athlete does (lifts, legs, holds), not rests or notes. */
    val progress: String?,
    /**
     * The chronometer: counts down to this time when [countDown], otherwise counts up from it
     * (the start of the workout).
     */
    val chronometerEpochSeconds: Long,
    val countDown: Boolean,
    val complete: Boolean,
    /** The workout clock's start, which the notification falls back to when a countdown ends. */
    val workoutStartedAtEpochSeconds: Long,
    /** A cardio leg is running: the notification offers Pause (or Resume) and Lap. */
    val cardioControls: Boolean = false,
    /** The cardio leg is paused: the action reads Resume. */
    val paused: Boolean = false,
)

/**
 * What the ongoing notification shows for this run: the workout name, the step on screen (or
 * the step after a rest) and a clock. [heartRateBpm] is the live reading, when a strap is on.
 */
fun WorkoutActiveRun.sessionNotificationContent(
    names: WorkoutSessionNames,
    loadUnit: BodyWeightUnit,
    nowEpochSeconds: Long,
    heartRateBpm: Int? = null,
): WorkoutSessionNotificationContent? {
    val state = session ?: return null
    val plan = sessionPlan()
    val title = workoutSnapshot.name.ifBlank { "Workout" }
    val workoutStart = startedAtEpochSeconds ?: nowEpochSeconds
    val step = WorkoutSessionEngine.currentStep(plan, state)
    if (step == null && isSessionWaitingForMore(plan)) {
        return WorkoutSessionNotificationContent(
            title = title,
            text = if (plan.size == 0) "Add an exercise to start" else "Add an exercise or finish",
            progress = sessionProgressLabel(plan, state),
            chronometerEpochSeconds = workoutStart,
            countDown = false,
            complete = false,
            workoutStartedAtEpochSeconds = workoutStart,
        )
    }
    step
        ?: return WorkoutSessionNotificationContent(
            title = title,
            text = "Workout complete",
            progress = null,
            chronometerEpochSeconds = workoutStart,
            countDown = false,
            complete = true,
            workoutStartedAtEpochSeconds = workoutStart,
        )
    val stepText = when (step) {
        is WorkoutSessionStep.Rest -> {
            val label = when (step.kind) {
                WorkoutSessionRestKind.AFTER_SECTION -> "Rest before the next section"
                else -> "Rest"
            }
            val after = sessionUpNextLabel(names, loadUnit, plan)
            if (after == null) label else "$label · Next: $after"
        }
        else -> describe(plan, step, names, loadUnit)
    }
    val paused = activeSessionPause() != null
    val withHr = heartRateBpm?.takeIf { it > 0 }?.let { "$stepText · $it bpm" } ?: stepText
    val text = if (paused) "Paused · $withHr" else withHr
    val cardioControls = step is WorkoutSessionStep.CardioLeg && step.cardioRoutineId == null &&
        !sessionStepAwaitingStart && sessionStepStartedAtEpochSeconds != null
    val countdownEnd = sessionCountdownEndsAtEpochSeconds(plan)?.takeIf { it > nowEpochSeconds }
    return WorkoutSessionNotificationContent(
        title = title,
        text = text,
        progress = sessionProgressLabel(plan, state),
        chronometerEpochSeconds = countdownEnd ?: workoutStart,
        countDown = countdownEnd != null,
        complete = false,
        workoutStartedAtEpochSeconds = workoutStart,
        cardioControls = cardioControls,
        paused = paused,
    )
}

/** The next step still to do after the one on screen, rests left out: "Bench Press · Set 1 of 3 · 8 reps at 135 lb". */
fun WorkoutActiveRun.sessionUpNextLabel(
    names: WorkoutSessionNames,
    loadUnit: BodyWeightUnit,
    plan: WorkoutSessionPlan = sessionPlan(),
): String? {
    val state = session ?: return null
    val next = ((state.stepIndex + 1) until plan.size)
        .firstOrNull { plan.steps[it] !is WorkoutSessionStep.Rest && state.recordFor(it) == null }
        ?: return null
    return describe(plan, plan.steps[next], names, loadUnit)
}

private fun WorkoutSessionStep.isWork(): Boolean =
    this is WorkoutSessionStep.LiftSet || this is WorkoutSessionStep.CardioLeg || this is WorkoutSessionStep.StretchHold

/** "Step 4 of 18" over lifts, legs and holds; the step on screen counts as the one you're on. */
fun sessionProgressLabel(plan: WorkoutSessionPlan, state: WorkoutSessionState): String? {
    val work = plan.steps.indices.filter { plan.steps[it].isWork() }
    if (work.isEmpty()) return null
    val current = work.count { it < state.stepIndex } + 1
    return "Step ${current.coerceAtMost(work.size)} of ${work.size}"
}

/** Fraction (0f..1f) of work steps completed or skipped, or null when there are no work steps. */
fun sessionProgressFraction(plan: WorkoutSessionPlan, state: WorkoutSessionState): Float? {
    val work = plan.steps.indices.filter { plan.steps[it].isWork() }
    if (work.isEmpty()) return null
    val finished = work.count { state.recordFor(it) != null }
    return (finished.toFloat() / work.size.toFloat()).coerceIn(0f, 1f)
}

private fun describe(
    plan: WorkoutSessionPlan,
    step: WorkoutSessionStep,
    names: WorkoutSessionNames,
    loadUnit: BodyWeightUnit,
): String =
    when (step) {
        is WorkoutSessionStep.LiftSet -> {
            val name = names.nameFor(step) ?: step.exerciseId
            val count = when {
                step.target.warmup == true -> {
                    val warmups = plan.steps.filterIsInstance<WorkoutSessionStep.LiftSet>()
                        .filter { it.segmentId == step.segmentId && it.itemId == step.itemId && it.target.warmup == true }
                    val pos = warmups.indexOfFirst { it.setIndex == step.setIndex }
                    if (warmups.size > 1 && pos >= 0) "Warm-up ${pos + 1} of ${warmups.size}" else "Warm-up"
                }
                step.inRounds -> if (step.setCount <= 1) null else "Round ${step.round} of ${step.setCount}"
                else -> {
                    val working = plan.steps.filterIsInstance<WorkoutSessionStep.LiftSet>()
                        .filter { it.segmentId == step.segmentId && it.itemId == step.itemId && it.target.warmup != true }
                    val pos = working.indexOfFirst { it.setIndex == step.setIndex }
                    if (working.size <= 1 || pos < 0) null else "Set ${pos + 1} of ${working.size}"
                }
            }
            val target = liftTarget(step, loadUnit)
            listOfNotNull(name, count, target).joinToString(" · ")
        }
        is WorkoutSessionStep.CardioLeg -> {
            val name = if (step.isRecovery) "Recovery" else names.nameFor(step) ?: step.label ?: "Cardio"
            val length = step.targetSeconds?.let(::formatStepSeconds)
            val leg = if (step.legCount > 1) "Leg ${step.legIndex + 1} of ${step.legCount}" else null
            listOfNotNull(name, length, leg).joinToString(" · ")
        }
        is WorkoutSessionStep.StretchHold -> {
            val name = names.nameFor(step) ?: step.catalogId
            val side = when (step.side) {
                WorkoutStretchSide.LEFT -> "Left side"
                WorkoutStretchSide.RIGHT -> "Right side"
                null -> null
            }
            listOfNotNull(name, side, formatStepSeconds(step.holdSeconds)).joinToString(" · ")
        }
        is WorkoutSessionStep.Note -> step.text.lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { "Note" }
        is WorkoutSessionStep.Rest -> "Rest"
    }

private fun liftTarget(step: WorkoutSessionStep.LiftSet, loadUnit: BodyWeightUnit): String? {
    val target = step.target
    val reps = target.targetReps?.takeIf { it > 0 }
    val seconds = target.targetDurationSeconds?.takeIf { it > 0 }
    val load = target.targetWeightKg?.takeIf { it > 0 }
        ?.let { "${formatWeightLoadNumber(it, loadUnit)} ${weightLoadUnitSuffix(loadUnit)}" }
    val amount = when {
        reps != null -> "$reps reps"
        seconds != null -> formatStepSeconds(seconds)
        else -> null
    }
    return when {
        amount != null && load != null -> "$amount at $load"
        else -> amount ?: load
    }
}

/** "30 s", "1:30" or "5 min". */
fun formatStepSeconds(seconds: Int): String = when {
    seconds < 60 -> "$seconds s"
    seconds % 60 == 0 -> "${seconds / 60} min"
    else -> "%d:%02d".format(seconds / 60, seconds % 60)
}

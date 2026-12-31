package com.erv.app.workouts

import com.erv.app.data.preserveUnreadableState
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.erv.app.local.ervDataStore
import com.erv.app.nostr.LibraryStateMerge
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

private val Context.workoutDataStore: DataStore<Preferences> by ervDataStore("erv_workouts")

class WorkoutRepository(context: Context) {

    private val appContext = context.applicationContext

    private object Keys {
        val STATE = stringPreferencesKey("workout_library_state")
        val ACTIVE_RUN = stringPreferencesKey("workout_active_run_state")
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
        prettyPrint = false
    }

    private val libraryCacheLock = Any()
    private var cachedLibraryRaw: String? = null
    private var cachedLibraryState: WorkoutLibraryState = WorkoutLibraryState()

    val state: Flow<WorkoutLibraryState> = appContext.workoutDataStore.data.map { prefs ->
        decodePrefs(prefs)
    }

    suspend fun currentState(): WorkoutLibraryState =
        decodePrefs(appContext.workoutDataStore.data.first())

    suspend fun replaceAll(newState: WorkoutLibraryState) {
        updateLibraryState { newState.sanitized() }
    }

    /**
     * Merges [remote] (from the relays) into what is stored, in one write, so a run started or
     * changed while the relays were being read is not overwritten. Returns the merged state.
     */
    suspend fun mergeRemote(remote: WorkoutLibraryState): WorkoutLibraryState {
        var merged = WorkoutLibraryState()
        updateLibraryState { current -> LibraryStateMerge.mergeWorkouts(current, remote).also { merged = it } }
        return merged
    }

    suspend fun clearAllData() {
        replaceAll(WorkoutLibraryState())
    }

    suspend fun mergeImported(envelope: WorkoutImportEnvelope) {
        updateLibraryState { current ->
            mergeWorkoutImport(current, envelope).copy(
                libraryUpdatedAtEpochSeconds = nowWorkoutEpochSeconds(),
            ).sanitized()
        }
    }

    suspend fun upsertWorkout(workout: Workout) {
        val now = nowWorkoutEpochSeconds()
        val stamped = workout.copy(lastModifiedEpochSeconds = now)
        updateLibraryState { state ->
            state.copy(
                workouts = state.workouts.upsertById(stamped) { it.id },
                libraryUpdatedAtEpochSeconds = now,
                deletedWorkouts = state.deletedWorkouts - stamped.id,
            ).sanitized()
        }
    }

    suspend fun deleteWorkout(workoutId: String) {
        val now = nowWorkoutEpochSeconds()
        updateLibraryState { state ->
            state.copy(
                workouts = state.workouts.filterNot { it.id == workoutId },
                activeRun = state.activeRun?.takeUnless { it.workoutId == workoutId },
                libraryUpdatedAtEpochSeconds = now,
                deletedWorkouts = state.deletedWorkouts + (workoutId to now),
            ).sanitized()
        }
    }

    suspend fun startRun(workoutId: String) {
        updateActiveRunWithLibrary { library, currentRun ->
            val existing = currentRun?.takeIf { it.workoutId == workoutId }
            if (existing != null) return@updateActiveRunWithLibrary currentRun
            val workout = library.workoutById(workoutId) ?: return@updateActiveRunWithLibrary currentRun
            WorkoutActiveRun(
                workoutId = workout.id,
                workoutSnapshot = workout,
            )
        }
    }

    /** The workout a training block's Run Workout is opening; [beginRun] takes it once. */
    @Volatile
    private var trainingBlockLaunchWorkoutId: String? = null

    /** Called just before a training block opens [workoutId], so its run can offer the skip buttons. */
    fun noteTrainingBlockLaunch(workoutId: String) {
        trainingBlockLaunchWorkoutId = workoutId
    }

    suspend fun beginRun(workoutId: String) {
        val fromBlock = trainingBlockLaunchWorkoutId == workoutId
        if (fromBlock) trainingBlockLaunchWorkoutId = null
        updateActiveRunWithLibrary { library, currentRun ->
            val run = currentRun?.takeIf { it.workoutId == workoutId }
            if (run != null) {
                return@updateActiveRunWithLibrary if (run.startedAtEpochSeconds == null) {
                    run.copy(
                        startedAtEpochSeconds = nowWorkoutEpochSeconds(),
                        fromTrainingBlock = run.fromTrainingBlock || fromBlock,
                    )
                } else {
                    run
                }
            }
            val workout = library.workoutById(workoutId) ?: return@updateActiveRunWithLibrary currentRun
            WorkoutActiveRun(
                workoutId = workout.id,
                workoutSnapshot = workout,
                startedAtEpochSeconds = nowWorkoutEpochSeconds(),
                fromTrainingBlock = fromBlock,
            )
        }
    }

    /**
     * Starts [run], a standalone workout from [standaloneRun], unless another workout is already
     * under way. Returns false when one is, so the caller can offer to resume it instead.
     */
    suspend fun startStandaloneRun(run: WorkoutActiveRun): Boolean {
        var started = false
        updateActiveRun { currentRun ->
            if (currentRun?.isStarted() == true) return@updateActiveRun currentRun
            started = true
            run
        }
        return started
    }

    /** Applies the rest timer setting to the run in progress (see [withSessionRestOptions]). */
    suspend fun setSessionRestOptions(options: WorkoutSessionRestOptions) {
        updateActiveRun { run ->
            if (run == null || run.session == null || run.sessionRestOptions == options) return@updateActiveRun run
            run.withSessionRestOptions(options)
        }
    }

    /** Takes one set (logged or still to come) out of today's run (see [withSessionSetRemoved]). */
    suspend fun removeSessionSet(stepIndex: Int) {
        updateActiveRun { run ->
            run?.withSessionSetRemoved(stepIndex)
        }
    }

    /** The exercise on screen done on the interval timer (see [withSessionHiitBlockLogged]). */
    suspend fun logSessionHiitBlock(block: com.erv.app.weighttraining.WeightHiitBlockLog) {
        updateActiveRun { run ->
            run?.withSessionHiitBlockLogged(block, nowWorkoutEpochSeconds())
        }
    }

    suspend fun updateRunPosition(position: WorkoutRunPosition) {
        updateActiveRun { run ->
            run?.copy(position = position)
        }
    }

    /** Starts the single-screen session on the active run (see [withSessionStarted]). */
    suspend fun startSession(workoutId: String) {
        updateActiveRun { run ->
            if (run?.workoutId != workoutId) return@updateActiveRun run
            run.withSessionStartedAtPosition(nowWorkoutEpochSeconds())
        }
    }

    /**
     * Applies [event] to the active run's session; does nothing when no session is running. With
     * [atStepIndex], only while that step is still on screen, so a late or doubled tap (a rest
     * ending as Skip Rest is pressed) can't act on the step after it.
     */
    suspend fun applySessionEvent(event: WorkoutSessionEvent, atStepIndex: Int? = null) {
        updateActiveRun { run ->
            if (run == null) return@updateActiveRun null
            if (atStepIndex != null && run.session?.stepIndex != atStepIndex) return@updateActiveRun run
            run.applyingSessionEvent(event, nowWorkoutEpochSeconds())
        }
    }

    /**
     * Applies [events] one after another, starting at step [atStepIndex] (a guided stretch block
     * recording each of its holds). Ignored when the session has already moved off that step.
     */
    suspend fun applySessionEvents(events: List<WorkoutSessionEvent>, atStepIndex: Int) {
        updateActiveRun { run ->
            if (run == null || run.session?.stepIndex != atStepIndex) return@updateActiveRun run
            val now = nowWorkoutEpochSeconds()
            events.fold(run) { acc, event -> acc.applyingSessionEvent(event, now) }
        }
    }

    /** Links a lifting section to the weight log entry saved for it (see [sessionLiftSectionsToLog]). */
    suspend fun recordSessionLiftLog(section: WorkoutSessionLiftSection, logDate: String, entryId: String) {
        updateActiveRun { run ->
            run?.withSessionLiftLogged(section, logDate, entryId, nowWorkoutEpochSeconds())
        }
    }

    /** Does [exerciseId] in place of the planned exercise for this item, for today only. */
    suspend fun swapSessionExercise(segmentId: String, itemId: String, exerciseId: String) {
        updateActiveRun { run ->
            if (run == null) return@updateActiveRun null
            val key = sessionItemKey(segmentId, itemId)
            run.copy(sessionExerciseSwaps = run.sessionExerciseSwaps + (key to exerciseId))
        }
    }

    /**
     * Adds a set to the exercise on screen ([delta] 1) or takes one away ([delta] -1), for today
     * only (see [withSessionSetCountChanged]). Ignored once [atStepIndex] has left the screen.
     */
    suspend fun changeSessionSetCount(delta: Int, atStepIndex: Int? = null, liftStepIndex: Int? = null) {
        updateActiveRun { run ->
            if (run == null) return@updateActiveRun null
            if (atStepIndex != null && run.session?.stepIndex != atStepIndex) return@updateActiveRun run
            run.withSessionSetCountChanged(delta, liftStepIndex)
        }
    }

    /** Prepends [addCount] warm-up sets before working set 1 for today's run (see [withSessionWarmupsAdded]). */
    suspend fun addSessionWarmups(
        addCount: Int,
        liftStepIndex: Int? = null,
        referenceWorkingWeightKg: Double? = null,
        loadUnit: com.erv.app.data.BodyWeightUnit = com.erv.app.data.BodyWeightUnit.LB,
        barWeightKg: Double? = null,
    ) {
        updateActiveRun { run ->
            run?.withSessionWarmupsAdded(
                addCount = addCount,
                liftStepIndex = liftStepIndex,
                referenceWorkingWeightKg = referenceWorkingWeightKg,
                loadUnit = loadUnit,
                barWeightKg = barWeightKg,
            )
        }
    }

    /** Applies a resolved coach target to today's session snapshot without mutating the library copy. */
    suspend fun applySessionCoachTarget(
        segmentId: String,
        itemId: String,
        resolved: com.erv.app.data.ResolvedCoachTarget,
        loadUnit: com.erv.app.data.BodyWeightUnit,
        reviewWeightUnit: String,
        supportsWeight: Boolean = true,
    ) {
        updateActiveRun { run ->
            run?.withSessionCoachTargetApplied(
                segmentId = segmentId,
                itemId = itemId,
                resolved = resolved,
                loadUnit = loadUnit,
                reviewWeightUnit = reviewWeightUnit,
                supportsWeight = supportsWeight,
            )
        }
    }

    /**
     * Logs the set after the rest on screen, cutting the rest short (see [withSessionRestCutForSet]);
     * only while the rest at [restStepIndex] is still on screen.
     */
    suspend fun logSessionSetOverRest(restStepIndex: Int, set: com.erv.app.weighttraining.WeightSet) {
        updateActiveRun { run ->
            if (run == null || run.session?.stepIndex != restStepIndex) return@updateActiveRun run
            run.withSessionRestCutForSet(set, nowWorkoutEpochSeconds())
        }
    }

    /** Adds a lift, cardio or stretch after the item on screen, for today only (see [withSessionItemAdded]). */
    suspend fun addSessionItem(addition: WorkoutSessionAddition, atStepIndex: Int? = null) {
        updateActiveRun { run ->
            if (run == null) return@updateActiveRun null
            if (atStepIndex != null && run.session?.stepIndex != atStepIndex) return@updateActiveRun run
            run.withSessionItemAdded(addition)
        }
    }

    /** Adds several items after the one on screen, in order (see [withSessionItemsAdded]). */
    suspend fun addSessionItems(additions: List<WorkoutSessionAddition>) {
        if (additions.isEmpty()) return
        updateActiveRun { run ->
            run?.withSessionItemsAdded(additions)
        }
    }

    /** Takes an item that hasn't started out of today's run (see [withSessionItemRemoved]). */
    suspend fun removeSessionItem(segmentId: String, itemId: String) {
        updateActiveRun { run ->
            run?.withSessionItemRemoved(segmentId, itemId)
        }
    }

    /** Moves an item that hasn't started up (-1) or down (1) in its section, for today. */
    suspend fun moveSessionItem(segmentId: String, itemId: String, delta: Int) {
        updateActiveRun { run ->
            run?.withSessionItemMoved(segmentId, itemId, delta)
        }
    }

    /** Moves a section that hasn't started up (-1) or down (1), for today. */
    suspend fun moveSessionSection(segmentId: String, delta: Int) {
        updateActiveRun { run ->
            run?.withSessionSectionMoved(segmentId, delta)
        }
    }

    /** Starts the clock of the cardio or stretch step waiting on screen for Start. */
    suspend fun startSessionStep(atStepIndex: Int? = null) {
        updateActiveRun { run ->
            if (run == null || !run.sessionStepAwaitingStart) return@updateActiveRun run
            if (atStepIndex != null && run.session?.stepIndex != atStepIndex) return@updateActiveRun run
            run.copy(
                sessionStepAwaitingStart = false,
                sessionStepStartedAtEpochSeconds = nowWorkoutEpochSeconds(),
            )
        }
    }

    /** Pauses or resumes the step on screen (a cardio leg). */
    suspend fun setSessionStepPaused(paused: Boolean) {
        updateActiveRun { run ->
            if (run == null) return@updateActiveRun null
            val now = nowWorkoutEpochSeconds()
            if (paused) run.withSessionStepPaused(now) else run.withSessionStepResumed(now)
        }
    }

    /** Pauses the running step, or resumes it when paused. Returns true when it is now paused. */
    suspend fun toggleSessionStepPaused(): Boolean {
        var pausedNow = false
        updateActiveRun { run ->
            if (run == null) return@updateActiveRun null
            val now = nowWorkoutEpochSeconds()
            val next = if (run.activeSessionPause() != null) run.withSessionStepResumed(now) else run.withSessionStepPaused(now)
            pausedNow = next.activeSessionPause() != null
            next
        }
        return pausedNow
    }

    /** Marks a lap on the running cardio leg (see [withSessionLap]). */
    suspend fun markSessionLap() {
        updateActiveRun { run ->
            run?.withSessionLap(nowWorkoutEpochSeconds())
        }
    }

    /** Links a cardio item the session finished to the cardio log entry saved for it. */
    suspend fun recordSessionCardioLog(item: WorkoutSessionCardioItem, logDate: String, entryId: String) {
        updateActiveRun { run ->
            run?.withSessionCardioLogged(item, logDate, entryId, nowWorkoutEpochSeconds())
        }
    }

    /** Links a stretch section the session finished to the stretch log entry saved for it. */
    suspend fun recordSessionStretchLog(section: WorkoutSessionStretchSection, logDate: String, entryId: String) {
        updateActiveRun { run ->
            run?.withSessionStretchLogged(section, logDate, entryId, nowWorkoutEpochSeconds())
        }
    }

    /** Adds [seconds] to (or subtracts from) the rest or timed step on screen. */
    suspend fun extendSessionCountdown(seconds: Int) {
        adjustSessionCountdown(seconds)
    }

    /** Shifts the active countdown by [deltaSeconds] (completing a rest if it hits zero). */
    suspend fun adjustSessionCountdown(deltaSeconds: Int) {
        updateActiveRun { run ->
            run?.withSessionCountdownAdjusted(deltaSeconds, nowWorkoutEpochSeconds())
        }
    }

    /** Rewinds the active session to [targetStepIndex] if it is safe to undo. */
    suspend fun rewindSessionTo(targetStepIndex: Int): Boolean {
        var rewound = false
        updateActiveRun { run ->
            if (run == null) return@updateActiveRun null
            val next = run.withSessionRewoundTo(targetStepIndex, nowWorkoutEpochSeconds())
            if (next === run) return@updateActiveRun run
            rewound = true
            next
        }
        return rewound
    }

    suspend fun markSegmentCompleted(segmentId: String) {
        updateActiveRun { run ->
            if (run == null) return@updateActiveRun null
            val completed = (run.completedSegmentIds + segmentId).distinct()
            run.copy(completedSegmentIds = completed)
        }
    }

    suspend fun setLastLaunchedItem(segmentId: String, itemId: String) {
        setLastLaunchedItems(segmentId, listOf(itemId))
    }

    suspend fun setLastLaunchedItems(segmentId: String, itemIds: List<String>) {
        val ids = itemIds.distinct()
        updateActiveRun { run ->
            run?.copy(
                lastLaunchedSegmentId = segmentId,
                lastLaunchedItemId = ids.firstOrNull(),
                lastLaunchedItemIds = ids,
            )
        }
    }

    suspend fun clearPendingNextSegmentPrompt() {
        updateActiveRun { run ->
            if (run == null) return@updateActiveRun null
            if (run.pendingNextSegmentTitle == null && run.pendingCompletedSegmentTitle == null) {
                return@updateActiveRun run
            }
            run.copy(
                pendingNextSegmentTitle = null,
                pendingCompletedSegmentTitle = null,
            )
        }
    }

    suspend fun clearAutoAdvance() {
        updateActiveRun { run ->
            if (run == null || !run.autoAdvanceRequested) return@updateActiveRun run
            run.copy(autoAdvanceRequested = false)
        }
    }

    /**
     * Records a silo log entry for the launched storyboard item and advances the run position.
     * Returns null when there is no active launched item.
     */
    suspend fun completeLaunchedItem(
        logDate: String,
        entryId: String,
        kind: WorkoutLoggedItemKind,
        /** Weight exercises the athlete skipped inside the batched silo session; their storyboard items are recapped as skipped. */
        skippedExerciseIds: Collection<String> = emptyList(),
    ): WorkoutItemCompletionResult? {
        var result: WorkoutItemCompletionResult? = null
        updateActiveRun { run ->
            if (run == null) {
                return@updateActiveRun null
            }
            val workout = run.workoutSnapshot
            val position = run.position
            // Prefer the explicit launch pointer, but fall back to the current run
            // position so a finished section still advances even if the launch write
            // never persisted (e.g. navigation cancelled the storyboard coroutine).
            val fallbackStep = WorkoutRunEngine.currentStep(workout, position)
            val segmentId = run.lastLaunchedSegmentId
                ?: workout.segments.getOrNull(position.segmentIndex)?.id
                ?: return@updateActiveRun run
            val itemId = run.lastLaunchedItemId
                ?: fallbackStep?.item?.id
                ?: return@updateActiveRun run
            val now = nowWorkoutEpochSeconds()
            if (run.session != null) {
                // The single-screen session: mark the item's steps done and follow the session.
                val updated = run.withSessionItemLoggedElsewhere(segmentId, itemId, kind, logDate, entryId, now)
                val plan = updated.sessionPlan()
                val segmentDone = WorkoutSessionEngine.isSectionFinished(plan, updated.session!!, run.position.segmentIndex)
                result = WorkoutItemCompletionResult(
                    segmentJustCompleted = segmentDone,
                    completedSegmentId = if (segmentDone) workout.segments.getOrNull(run.position.segmentIndex)?.id else null,
                    workoutComplete = updated.isSessionComplete(plan),
                    nextSegmentTitle = null,
                )
                return@updateActiveRun updated
            }
            val recap = WorkoutItemRecap(
                segmentId = segmentId,
                itemId = itemId,
                kind = kind,
                linkedLogDate = logDate,
                linkedEntryId = entryId,
                finishedAtEpochSeconds = now,
            )
            val segment = workout.segments.firstOrNull { it.id == segmentId }
            val skippedRecaps = if (skippedExerciseIds.isEmpty() || segment == null) {
                emptyList()
            } else {
                val batchIds = run.lastLaunchedItemIds.toSet()
                segment.items
                    .filterIsInstance<WorkoutItem.Weight>()
                    .filter { it.id != itemId && (batchIds.isEmpty() || it.id in batchIds) && it.exerciseId in skippedExerciseIds }
                    .map {
                        WorkoutItemRecap(
                            segmentId = segmentId,
                            itemId = it.id,
                            kind = WorkoutLoggedItemKind.WEIGHT,
                            finishedAtEpochSeconds = now,
                            skipped = true,
                        )
                    }
            }
            val batchSize = run.lastLaunchedItemIds.size.takeIf { it > 0 }
                ?: WorkoutRunEngine.consecutiveWeightItemRun(workout, position).size.coerceAtLeast(1)
            val nextPosition = WorkoutRunEngine.advanceBy(workout, position, batchSize)
            val outcome = run.advancedTo(nextPosition, listOf(recap) + skippedRecaps)
            result = outcome.result
            outcome.run
        }
        return result
    }

    /**
     * Skip the current storyboard step (whole circuit for circuit/superset segments) without
     * logging anything. Returns null when there is no active run or it is already complete.
     */
    suspend fun skipCurrentStep(): WorkoutItemCompletionResult? {
        var result: WorkoutItemCompletionResult? = null
        updateActiveRun { run ->
            if (run == null) return@updateActiveRun null
            val outcome = run.skippingCurrentStep() ?: return@updateActiveRun run
            result = outcome.result
            outcome.run
        }
        return result
    }

    /**
     * Skip the launched (batched) section — the silo session ended with nothing logged.
     * Returns null when there is no active run or it is already complete.
     */
    suspend fun skipLaunchedSection(): WorkoutItemCompletionResult? {
        var result: WorkoutItemCompletionResult? = null
        updateActiveRun { run ->
            if (run == null) return@updateActiveRun null
            val outcome = run.skippingLaunchedSection() ?: return@updateActiveRun run
            result = outcome.result
            outcome.run
        }
        return result
    }

    /**
     * End the active run now, recapping every remaining step as skipped, so the finish summary
     * shows what was logged. Returns null when there is no active run or it is already complete.
     */
    suspend fun endRunEarly(): WorkoutItemCompletionResult? {
        var result: WorkoutItemCompletionResult? = null
        updateActiveRun { run ->
            if (run == null) return@updateActiveRun null
            if (run.session != null) {
                val plan = run.sessionPlan()
                if (run.isSessionComplete(plan)) return@updateActiveRun run
                val ended = run.endingEarlyWithRunningTimedStep(nowWorkoutEpochSeconds())
                result = WorkoutItemCompletionResult(
                    segmentJustCompleted = true,
                    completedSegmentId = null,
                    workoutComplete = true,
                    nextSegmentTitle = null,
                )
                return@updateActiveRun ended
            }
            val outcome = run.endingEarly() ?: return@updateActiveRun run
            result = outcome.result
            outcome.run
        }
        return result
    }

    suspend fun clearActiveRun() {
        updateActiveRun { null }
        // Whichever screen ended the run, its notification and rest alarm go with it.
        if (WorkoutSessionForegroundService.isRunning) WorkoutSessionNotifier.stop(appContext)
    }

    private suspend fun updateLibraryState(transform: (WorkoutLibraryState) -> WorkoutLibraryState) {
        appContext.workoutDataStore.edit { prefs ->
            val rawLibrary = prefs[Keys.STATE]
            val library = decodeLibraryState(rawLibrary) {
                prefs.preserveUnreadableState(Keys.STATE, rawLibrary)
            }
            val rawRun = prefs[Keys.ACTIVE_RUN]
            val currentRun = if (rawRun != null) {
                decodeActiveRun(rawRun) { prefs.preserveUnreadableState(Keys.ACTIVE_RUN, rawRun) }
            } else {
                library.activeRun
            }
            val next = transform(library.copy(activeRun = currentRun)).sanitized()
            val libraryOnly = next.copy(activeRun = null)
            val encodedLib = json.encodeToString(WorkoutLibraryState.serializer(), libraryOnly)
            prefs[Keys.STATE] = encodedLib
            synchronized(libraryCacheLock) {
                cachedLibraryRaw = encodedLib
                cachedLibraryState = libraryOnly
            }
            if (next.activeRun == null) {
                prefs.remove(Keys.ACTIVE_RUN)
            } else {
                prefs[Keys.ACTIVE_RUN] = json.encodeToString(WorkoutActiveRun.serializer(), next.activeRun)
            }
        }
    }

    private suspend fun updateActiveRun(transform: (WorkoutActiveRun?) -> WorkoutActiveRun?) {
        updateActiveRunInternal(needsLibrary = false) { _, currentRun -> transform(currentRun) }
    }

    private suspend fun updateActiveRunWithLibrary(
        transform: (WorkoutLibraryState, WorkoutActiveRun?) -> WorkoutActiveRun?,
    ) {
        updateActiveRunInternal(needsLibrary = true) { library, currentRun ->
            transform(library ?: WorkoutLibraryState(), currentRun)
        }
    }

    private suspend fun updateActiveRunInternal(
        needsLibrary: Boolean,
        transform: (WorkoutLibraryState?, WorkoutActiveRun?) -> WorkoutActiveRun?,
    ) {
        appContext.workoutDataStore.edit { prefs ->
            val rawRun = prefs[Keys.ACTIVE_RUN]
            val library = if (needsLibrary || rawRun == null) {
                val rawLibrary = prefs[Keys.STATE]
                decodeLibraryState(rawLibrary)
            } else {
                null
            }
            var unreadableRun = false
            val currentRun = if (rawRun != null) {
                decodeActiveRun(rawRun) {
                    unreadableRun = true
                    prefs.preserveUnreadableState(Keys.ACTIVE_RUN, rawRun)
                }
            } else {
                library?.activeRun
            }
            val hadLegacyRun = rawRun == null && library?.activeRun != null
            val nextRun = transform(library, currentRun)
            if (nextRun == currentRun && !hadLegacyRun && !unreadableRun) return@edit
            if (nextRun == null) {
                prefs.remove(Keys.ACTIVE_RUN)
            } else {
                prefs[Keys.ACTIVE_RUN] = json.encodeToString(WorkoutActiveRun.serializer(), nextRun)
            }
            if (hadLegacyRun) {
                val libraryOnly = library!!.copy(activeRun = null)
                val encodedLib = json.encodeToString(WorkoutLibraryState.serializer(), libraryOnly)
                prefs[Keys.STATE] = encodedLib
                synchronized(libraryCacheLock) {
                    cachedLibraryRaw = encodedLib
                    cachedLibraryState = libraryOnly
                }
            }
        }
    }

    private fun decodePrefs(prefs: Preferences): WorkoutLibraryState {
        val library = decodeLibraryState(prefs[Keys.STATE])
        val rawActiveRun = prefs[Keys.ACTIVE_RUN]
        val activeRun = if (rawActiveRun != null) decodeActiveRun(rawActiveRun) else library.activeRun
        val validActiveRun = activeRun?.takeIf { run ->
            run.standalone != null || library.workouts.any { it.id == run.workoutId }
        }
        return library.copy(activeRun = validActiveRun)
    }

    private fun decodeLibraryState(raw: String?, onUnreadable: () -> Unit = {}): WorkoutLibraryState {
        if (raw.isNullOrBlank()) return WorkoutLibraryState()
        synchronized(libraryCacheLock) {
            if (raw == cachedLibraryRaw) return cachedLibraryState
        }
        val decoded = try {
            json.decodeFromString(WorkoutLibraryState.serializer(), raw).sanitized()
        } catch (_: SerializationException) {
            onUnreadable()
            return WorkoutLibraryState()
        }
        synchronized(libraryCacheLock) {
            cachedLibraryRaw = raw
            cachedLibraryState = decoded
        }
        return decoded
    }

    private fun decodeActiveRun(raw: String?, onUnreadable: () -> Unit = {}): WorkoutActiveRun? {
        if (raw.isNullOrBlank()) return null
        return try {
            json.decodeFromString(WorkoutActiveRun.serializer(), raw)
        } catch (_: SerializationException) {
            onUnreadable()
            null
        }
    }
}

private fun List<Workout>.upsertById(entry: Workout, idSelector: (Workout) -> String): List<Workout> {
    val items = toMutableList()
    val id = idSelector(entry)
    val index = items.indexOfFirst { idSelector(it) == id }
    if (index >= 0) items[index] = entry else items.add(entry)
    return items
}

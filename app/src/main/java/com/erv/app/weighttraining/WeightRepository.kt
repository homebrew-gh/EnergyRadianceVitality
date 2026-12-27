package com.erv.app.weighttraining

import com.erv.app.data.preserveUnreadableState
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.erv.app.local.ErvData
import com.erv.app.local.ervDataStore
import com.erv.app.nostr.CatalogStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import com.erv.app.nostr.LibraryStateMerge
import com.erv.app.nostr.SessionMediaBackupRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import com.erv.app.weighttraining.WeightSync
import java.time.LocalDate

private val Context.weightTrainingDataStore: DataStore<Preferences> by ervDataStore("erv_weight_training")

class WeightRepository(context: Context) {

    private val appContext = context.applicationContext

    /** Relay upload must not block leaving a live workout for the summary screen. */
    private val relaySyncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private object Keys {
        val STATE = stringPreferencesKey("weight_training_state")
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    val state: Flow<WeightLibraryState> = appContext.weightTrainingDataStore.data.map { prefs ->
        decodeState(prefs[Keys.STATE])
    }

    suspend fun currentState(): WeightLibraryState =
        decodeState(appContext.weightTrainingDataStore.data.first()[Keys.STATE])

    suspend fun replaceAll(state: WeightLibraryState) {
        updateState { state }
    }

    suspend fun clearAllData() {
        replaceAll(WeightLibraryState())
    }

    suspend fun upsertExercise(exercise: WeightExercise) {
        updateState { it.copy(exercises = it.exercises.upsertById(exercise) { e -> e.id }) }
    }

    suspend fun deleteExercise(exerciseId: String) {
        updateState { it.copy(exercises = it.exercises.filterNot { e -> e.id == exerciseId }) }
    }

    suspend fun upsertRoutine(routine: WeightRoutine) {
        val stamped = routine.copy(lastModifiedEpochSeconds = System.currentTimeMillis() / 1000)
        updateState { it.copy(routines = it.routines.upsertById(stamped) { r -> r.id }) }
    }

    /**
     * Applies a relay snapshot like [replaceAll] for exercises and logs, but merges [WeightLibraryState.routines]
     * so a fetch that returns data older than a just-saved local edit cannot revert routine names or lists.
     */
    suspend fun mergeRemoteFetch(remote: WeightLibraryState) {
        updateState { local -> LibraryStateMerge.mergeWeight(local, remote) }
    }

    suspend fun deleteRoutine(routineId: String) {
        updateState { it.copy(routines = it.routines.filterNot { r -> r.id == routineId }) }
    }

    suspend fun addWorkout(date: LocalDate, session: WeightWorkoutSession) {
        SessionMediaBackupRuntime.scheduleWeightBackup(appContext, session, date.toString())
        updateState { current ->
            val log = current.logFor(date) ?: WeightDayLog(date = date.toString())
            current.copy(
                logs = current.logs.upsertLog(
                    log.copy(workouts = log.workouts + session)
                )
            )
        }
        syncDayLogToRelay(date)
    }

    suspend fun updateWorkout(date: LocalDate, session: WeightWorkoutSession) {
        var changed = false
        updateState { current ->
            val log = current.logFor(date) ?: return@updateState current
            val idx = log.workouts.indexOfFirst { it.id == session.id }
            if (idx < 0) return@updateState current
            if (log.workouts[idx] == session) return@updateState current
            changed = true
            val updated = log.workouts.toMutableList().also { it[idx] = session }
            current.copy(logs = current.logs.upsertLog(log.copy(workouts = updated)))
        }
        if (changed) syncDayLogToRelay(date)
    }

    suspend fun deleteWorkout(date: LocalDate, workoutId: String) {
        updateState { current ->
            val log = current.logFor(date) ?: return@updateState current
            val newWorkouts = log.workouts.filterNot { it.id == workoutId }
            if (newWorkouts.size == log.workouts.size) return@updateState current
            current.copy(logs = current.logs.upsertLog(log.copy(workouts = newWorkouts)))
        }
        syncDayLogToRelay(date)
    }

    /**
     * Queues the day log after the local save has returned. Network drain stays off the caller
     * so Finish can close the live session and show the summary immediately.
     */
    private fun syncDayLogToRelay(date: LocalDate) {
        val dateIso = date.toString()
        relaySyncScope.launch {
            runCatching {
                // Waits for the save this may be part of.
                ErvData.atomically(appContext) { }
                currentState().logFor(LocalDate.parse(dateIso))?.let { log ->
                    WeightSync.queueDayLogForRelay(appContext, log)
                }
            }
        }
    }

    private fun parseImportEnvelope(text: String): Pair<ErvWeightHistoryImportEnvelope?, List<String>> {
        val trimmed = text.trim()
        val (jsonEnv, jsonErr) = WeightHistoryImport.parseJsonEnvelope(trimmed)
        if (jsonEnv != null) return jsonEnv to emptyList()
        val (csvEnv, csvErr) = WeightCsvHistoryImport.parse(trimmed)
        if (csvEnv != null) return csvEnv to csvErr
        return null to (jsonErr + csvErr).distinct().ifEmpty { listOf("Unrecognized import format") }
    }

    /**
     * Parses JSON or CSV and computes the merged state **without** persisting.
     * On success, show a preview then call [commitImportedMerge].
     */
    suspend fun previewImportedWeightText(text: String): WeightImportOutcome {
        val (envelope, parseErr) = parseImportEnvelope(text)
        if (envelope == null) return WeightImportOutcome.Failure(parseErr)
        return WeightHistoryImport.merge(currentState(), envelope)
    }

    /** Persists a successful preview from [previewImportedWeightText]. */
    suspend fun commitImportedMerge(outcome: WeightImportOutcome.Success) {
        replaceAll(outcome.newState)
    }

    /**
     * Parses **JSON** ([ErvWeightHistoryImportEnvelope]) or **ERV CSV** (see in-app CSV guide),
     * then merges into local state (new sessions use [WeightWorkoutSource.IMPORTED]).
     */
    suspend fun mergeImportedWeightText(text: String): WeightImportOutcome {
        val o = previewImportedWeightText(text)
        if (o is WeightImportOutcome.Success) commitImportedMerge(o)
        return o
    }

    private suspend fun updateState(transform: (WeightLibraryState) -> WeightLibraryState) {
        appContext.weightTrainingDataStore.edit { prefs ->
            val raw = prefs[Keys.STATE]
            val current = decodeState(raw) { prefs.preserveUnreadableState(Keys.STATE, raw) }
            val updated = transform(current).withRebuiltExerciseSessionSummaries()
            prefs[Keys.STATE] = json.encodeToString(WeightLibraryState.serializer(), updated)
        }
    }

    private fun catalogExercises(): List<WeightExercise> {
        CatalogStore.get(appContext).ensureHydratedBlocking()
        return CatalogStore.get(appContext).effectiveWeightExercisesBlocking()
    }

    private fun decodeState(raw: String?, onUnreadable: () -> Unit = {}): WeightLibraryState {
        val base = if (raw.isNullOrBlank()) {
            WeightLibraryState()
        } else {
            try {
                json.decodeFromString(WeightLibraryState.serializer(), raw)
            } catch (_: SerializationException) {
                onUnreadable()
                WeightLibraryState()
            } catch (_: IllegalArgumentException) {
                onUnreadable()
                WeightLibraryState()
            }
        }
        val merged = when {
            base.exercises.isEmpty() -> base.copy(exercises = catalogExercises())
            else -> base.mergeMissingCatalogExercises(catalogExercises())
        }
        val catalogById = catalogExercises().associateBy { it.id }
        return merged
            .copy(
                exercises = merged.exercises.map { ex ->
                    val fromCatalog = catalogById[ex.id]
                    val migrated = ex.withMigratedArmsMuscleGroup()
                    fromCatalog?.let {
                        migrated.copy(
                            hiitCapable = it.hiitCapable,
                            timePerSetCapable = it.timePerSetCapable,
                        )
                    } ?: migrated
                }
            )
            .withRebuiltExerciseSessionSummaries()
    }
}

private fun WeightLibraryState.mergeMissingCatalogExercises(
    catalog: List<WeightExercise>,
): WeightLibraryState {
    val existingIds = exercises.map { it.id }.toSet()
    val toAdd = catalog.filter { it.id !in existingIds }
    return if (toAdd.isEmpty()) this else copy(exercises = exercises + toAdd)
}

private fun <T : Any> List<T>.upsertById(entry: T, idSelector: (T) -> String): List<T> {
    val items = toMutableList()
    val id = idSelector(entry)
    val index = items.indexOfFirst { idSelector(it) == id }
    if (index >= 0) items[index] = entry else items.add(entry)
    return items
}

private fun List<WeightDayLog>.upsertLog(log: WeightDayLog): List<WeightDayLog> {
    val items = toMutableList()
    val index = items.indexOfFirst { it.date == log.date }
    if (index >= 0) items[index] = log else items.add(log)
    return items.sortedBy { it.date }
}

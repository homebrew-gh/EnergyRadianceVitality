package com.erv.app.cardio

import com.erv.app.data.preserveUnreadableState
import android.content.Context
import com.erv.app.data.UserPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.erv.app.local.ErvData
import com.erv.app.local.ervDataStore
import com.erv.app.nostr.SessionMediaBackupRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import com.erv.app.cardio.CardioSync
import java.time.LocalDate

private val Context.cardioDataStore: DataStore<Preferences> by ervDataStore("erv_cardio")

class CardioRepository(
    context: Context,
    private val userPreferences: UserPreferences
) {

    private val appContext = context.applicationContext

    private val relaySyncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private object Keys {
        val STATE = stringPreferencesKey("cardio_state")
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    val state: Flow<CardioLibraryState> = appContext.cardioDataStore.data.map { prefs ->
        decodeState(prefs[Keys.STATE])
    }

    suspend fun currentState(): CardioLibraryState =
        decodeState(appContext.cardioDataStore.data.first()[Keys.STATE])

    private fun parseImportEnvelope(
        text: String,
        existingCustomTypes: List<CardioCustomActivityType>,
    ): Pair<ErvCardioHistoryImportEnvelope?, List<String>> {
        val trimmed = text.trim()
        val (jsonEnv, jsonErr) = CardioHistoryImport.parseJsonEnvelope(trimmed)
        if (jsonEnv != null) return jsonEnv to emptyList()
        val (csvEnv, csvErr) = CardioCsvHistoryImport.parse(trimmed, existingCustomTypes)
        if (csvEnv != null) return csvEnv to csvErr
        return null to (jsonErr + csvErr).distinct().ifEmpty { listOf("Unrecognized import format") }
    }

    /**
     * Parses JSON ([ErvCardioHistoryImportEnvelope]) or ERV cardio CSV, then computes merged state **without** persisting.
     */
    suspend fun previewImportedCardioText(text: String): CardioImportOutcome {
        val current = currentState()
        val (envelope, parseErr) = parseImportEnvelope(text, current.customActivityTypes)
        if (envelope == null) return CardioImportOutcome.Failure(parseErr)
        return CardioHistoryImport.merge(current, envelope)
    }

    /** Persists a successful preview from [previewImportedCardioText]. */
    suspend fun commitImportedCardioMerge(outcome: CardioImportOutcome.Success) {
        replaceAll(outcome.newState)
    }

    suspend fun replaceAll(state: CardioLibraryState) {
        updateState { state }
    }

    suspend fun clearAllData() {
        replaceAll(CardioLibraryState())
    }

    suspend fun addRoutine(routine: CardioRoutine) {
        updateState { it.copy(routines = it.routines.upsertById(routine)) }
    }

    suspend fun updateRoutine(routine: CardioRoutine) {
        updateState { it.copy(routines = it.routines.upsertById(routine)) }
    }

    suspend fun deleteRoutine(routineId: String) {
        updateState { it.copy(routines = it.routines.filterNot { r -> r.id == routineId }) }
    }

    suspend fun addQuickLaunch(launch: CardioQuickLaunch) {
        updateState { it.copy(quickLaunches = it.quickLaunches + launch) }
    }

    suspend fun updateQuickLaunch(launch: CardioQuickLaunch) {
        updateState { it.copy(quickLaunches = it.quickLaunches.upsertQuickLaunchById(launch)) }
    }

    suspend fun deleteQuickLaunch(id: String) {
        updateState { it.copy(quickLaunches = it.quickLaunches.filterNot { q -> q.id == id }) }
    }

    suspend fun addCustomType(type: CardioCustomActivityType) {
        updateState { it.copy(customActivityTypes = it.customActivityTypes.upsertById(type)) }
    }

    suspend fun updateCustomType(type: CardioCustomActivityType) {
        updateState { it.copy(customActivityTypes = it.customActivityTypes.upsertById(type)) }
    }

    suspend fun deleteCustomType(typeId: String) {
        updateState { it.copy(customActivityTypes = it.customActivityTypes.filterNot { t -> t.id == typeId }) }
    }

    suspend fun addSession(date: LocalDate, session: CardioSession) {
        SessionMediaBackupRuntime.scheduleCardioBackup(appContext, session, date.toString())
        val retain = userPreferences.cardioGpsTrackRetainOnDevice.first()
        val toStore = if (retain) session else session.copy(gpsTrack = null)
        updateState { current ->
            val log = current.logFor(date) ?: CardioDayLog(date = date.toString())
            current.copy(
                logs = current.logs.upsertLog(
                    log.copy(sessions = log.sessions + toStore)
                )
            )
        }
        syncDayLogToRelay(date)
    }

    suspend fun deleteSession(date: LocalDate, sessionId: String) {
        updateState { current ->
            val log = current.logFor(date) ?: return@updateState current
            val newSessions = log.sessions.filterNot { it.id == sessionId }
            if (newSessions.size == log.sessions.size) return@updateState current
            current.copy(logs = current.logs.upsertLog(log.copy(sessions = newSessions)))
        }
        syncDayLogToRelay(date)
    }

    suspend fun updateSession(
        date: LocalDate,
        sessionId: String,
        transform: (CardioSession) -> CardioSession
    ) {
        val retain = userPreferences.cardioGpsTrackRetainOnDevice.first()
        var changed = false
        updateState { current ->
            val log = current.logFor(date) ?: return@updateState current
            val idx = log.sessions.indexOfFirst { it.id == sessionId }
            if (idx < 0) return@updateState current
            val transformed = transform(log.sessions[idx])
            val updated = if (retain) transformed else transformed.copy(gpsTrack = null)
            if (updated == log.sessions[idx]) return@updateState current
            changed = true
            val newSessions = log.sessions.toMutableList()
            newSessions[idx] = updated
            current.copy(logs = current.logs.upsertLog(log.copy(sessions = newSessions)))
        }
        if (changed) syncDayLogToRelay(date)
    }

    /** Queues the day log after the save, in the background: saving a workout never waits for a relay. */
    private fun syncDayLogToRelay(date: LocalDate) {
        relaySyncScope.launch {
            runCatching {
                // Waits for the save this may be part of.
                ErvData.atomically(appContext) { }
                currentState().logFor(date)?.let { log -> CardioSync.queueDayLogForRelay(appContext, log) }
            }
        }
    }

    private suspend fun updateState(transform: (CardioLibraryState) -> CardioLibraryState) {
        appContext.cardioDataStore.edit { prefs ->
            val raw = prefs[Keys.STATE]
            val current = decodeState(raw) { prefs.preserveUnreadableState(Keys.STATE, raw) }
            val updated = transform(current)
            prefs[Keys.STATE] = json.encodeToString(CardioLibraryState.serializer(), updated)
        }
    }

    private fun decodeState(raw: String?, onUnreadable: () -> Unit = {}): CardioLibraryState {
        if (raw.isNullOrBlank()) return CardioLibraryState()
        return try {
            json.decodeFromString(CardioLibraryState.serializer(), raw)
        } catch (_: SerializationException) {
            onUnreadable()
            CardioLibraryState()
        } catch (_: IllegalArgumentException) {
            onUnreadable()
            CardioLibraryState()
        }
    }
}

private fun <T : Any> List<T>.upsertById(entry: T, idSelector: (T) -> String): List<T> {
    val items = toMutableList()
    val id = idSelector(entry)
    val index = items.indexOfFirst { idSelector(it) == id }
    if (index >= 0) items[index] = entry else items.add(entry)
    return items
}

private fun List<CardioRoutine>.upsertById(routine: CardioRoutine): List<CardioRoutine> =
    upsertById(routine) { it.id }

private fun List<CardioCustomActivityType>.upsertById(type: CardioCustomActivityType): List<CardioCustomActivityType> =
    upsertById(type) { it.id }

private fun List<CardioQuickLaunch>.upsertQuickLaunchById(launch: CardioQuickLaunch): List<CardioQuickLaunch> =
    upsertById(launch) { it.id }

private fun List<CardioDayLog>.upsertLog(log: CardioDayLog): List<CardioDayLog> {
    val items = toMutableList()
    val index = items.indexOfFirst { it.date == log.date }
    if (index >= 0) items[index] = log else items.add(log)
    return items.sortedBy { it.date }
}

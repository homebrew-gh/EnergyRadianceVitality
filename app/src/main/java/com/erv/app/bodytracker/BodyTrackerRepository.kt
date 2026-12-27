package com.erv.app.bodytracker

import com.erv.app.data.preserveUnreadableState
import android.content.Context
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.erv.app.local.ErvData
import com.erv.app.local.ervDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate
import java.util.UUID

private val Context.bodyTrackerDataStore: DataStore<Preferences> by ervDataStore("erv_body_tracker")

class BodyTrackerRepository(context: Context) {

    private val appContext = context.applicationContext

    private object Keys {
        val STATE = stringPreferencesKey("body_tracker_state")
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    val state: Flow<BodyTrackerLibraryState> = appContext.bodyTrackerDataStore.data.map { prefs ->
        decodeState(prefs[Keys.STATE])
    }

    suspend fun currentState(): BodyTrackerLibraryState =
        decodeState(appContext.bodyTrackerDataStore.data.first()[Keys.STATE])

    suspend fun setLengthUnit(unit: BodyMeasurementLengthUnit) {
        updateState {
            it.copy(
                lengthUnit = unit,
                lengthUnitUpdatedAtEpochSeconds = nowEpochSeconds()
            )
        }
    }

    suspend fun setTrackedMeasurements(keys: Collection<BodyMeasurementKey>) {
        updateState {
            it.copy(
                trackedMeasurements = BodyMeasurementKey.entries.filter { k -> k in keys }.map { k -> k.name },
                trackedMeasurementsUpdatedAtEpochSeconds = nowEpochSeconds()
            )
        }
    }

    /**
     * @param fromMeasurementFormSave When true (Body tracker "Save this day"), clearing all relay-visible
     * fields while keeping photos bumps [BodyTrackerDayLog.updatedAtEpochSeconds] so an empty payload can
     * replace older data on Nostr. Photo-only adds use false.
     */
    suspend fun saveDayLog(log: BodyTrackerDayLog, fromMeasurementFormSave: Boolean = false) {
        if (log.isEffectivelyEmpty()) photos().delete(log.photos.map { it.id })
        updateState { current ->
            if (log.isEffectivelyEmpty()) {
                current.copy(logs = current.logs.filter { it.date != log.date })
            } else {
                val parsedDate = runCatching { LocalDate.parse(log.date) }.getOrNull()
                val prev = parsedDate?.let { current.logFor(it) }
                val hadRelayVisibleBefore = prev?.isNostrEmpty() == false
                val stored = when {
                    log.isNostrEmpty() && fromMeasurementFormSave && hadRelayVisibleBefore ->
                        log.copy(updatedAtEpochSeconds = nowEpochSeconds())
                    log.isNostrEmpty() ->
                        log.copy(updatedAtEpochSeconds = prev?.updatedAtEpochSeconds ?: 0L)
                    else ->
                        log.copy(updatedAtEpochSeconds = nowEpochSeconds())
                }
                current.copy(logs = current.logs.upsertLog(stored))
            }
        }
    }

    suspend fun replaceAll(newState: BodyTrackerLibraryState) {
        appContext.bodyTrackerDataStore.edit { prefs ->
            prefs[Keys.STATE] = json.encodeToString(BodyTrackerLibraryState.serializer(), newState)
        }
    }

    suspend fun clearAllData() {
        withContext(Dispatchers.IO) { photos().clear() }
        replaceAll(BodyTrackerLibraryState())
    }

    suspend fun addPhotoFromUri(date: LocalDate, uri: Uri) {
        val id = UUID.randomUUID().toString()
        val success = withContext(Dispatchers.IO) {
            try {
                appContext.contentResolver.openInputStream(uri)?.use { input -> photos().add(id, input) }
                photoFile(id).length() > 0L
            } catch (_: Exception) {
                false
            }
        }
        if (!success) {
            photos().delete(listOf(id))
            return
        }
        updateState { current ->
            val existing = current.logFor(date) ?: BodyTrackerDayLog(date = date.toString())
            val photo = BodyTrackerPhoto(id = id)
            val updated = existing.copy(photos = existing.photos + photo)
            current.copy(logs = current.logs.upsertLog(updated))
        }
    }

    suspend fun deleteDayLog(date: LocalDate) {
        ErvData.atomically(appContext) {
            val log = currentState().logFor(date) ?: return@atomically
            updateState { current -> current.copy(logs = current.logs.filter { it.date != date.toString() }) }
            photos().delete(log.photos.map { it.id })
        }
    }

    suspend fun removePhoto(date: LocalDate, photoId: String) {
        photos().delete(listOf(photoId))
        updateState { current ->
            val existing = current.logFor(date) ?: return@updateState current
            val nextPhotos = existing.photos.filterNot { it.id == photoId }
            val next = existing.copy(photos = nextPhotos)
            if (next.isEffectivelyEmpty()) {
                current.copy(logs = current.logs.filter { it.date != date.toString() })
            } else {
                current.copy(logs = current.logs.upsertLog(next))
            }
        }
    }

    fun photoFile(photoId: String): File = ErvData.placeNow(appContext).photos.file(photoId)

    /** Files a photo that came from a backup; the day that lists it is saved separately. */
    suspend fun restorePhoto(photoId: String, bytes: ByteArray) =
        withContext(Dispatchers.IO) { photos().add(photoId, bytes.inputStream()) }

    private suspend fun photos() = ErvData.place(appContext).photos

    private suspend fun updateState(transform: (BodyTrackerLibraryState) -> BodyTrackerLibraryState) {
        appContext.bodyTrackerDataStore.edit { prefs ->
            val raw = prefs[Keys.STATE]
            val current = decodeState(raw) { prefs.preserveUnreadableState(Keys.STATE, raw) }
            val updated = transform(current)
            prefs[Keys.STATE] = json.encodeToString(BodyTrackerLibraryState.serializer(), updated)
        }
    }

    private fun decodeState(raw: String?, onUnreadable: () -> Unit = {}): BodyTrackerLibraryState {
        if (raw.isNullOrBlank()) return BodyTrackerLibraryState()
        return try {
            json.decodeFromString(BodyTrackerLibraryState.serializer(), raw)
        } catch (_: SerializationException) {
            onUnreadable()
            BodyTrackerLibraryState()
        } catch (_: IllegalArgumentException) {
            onUnreadable()
            BodyTrackerLibraryState()
        }
    }
}

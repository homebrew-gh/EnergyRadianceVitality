package com.erv.app.local

import com.erv.app.heatcold.HeatColdSession
import com.erv.app.heatcold.stableLegacyHeatColdSessionId
import com.erv.app.lighttherapy.LightSession
import com.erv.app.lighttherapy.stableLegacyLightSessionId
import com.erv.app.stretching.StretchSession
import com.erv.app.stretching.stableLegacyStretchSessionId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.security.MessageDigest

/**
 * Where one kind of record sits in a stored value. [list] is the list or map that holds it (null:
 * the value itself), and [inner] the list inside each of its days.
 */
internal class Part(
    val place: String,
    val type: String,
    val list: String?,
    val inner: String? = null,
    val isMap: Boolean = false,
) {
    /** Names this part in the database, such as `erv_cardio/cardio_state/logs.sessions`. */
    val name: String = listOfNotNull(place, listOfNotNull(list?.ifEmpty { null }, inner).joinToString(".").ifEmpty { null }).joinToString("/")
}

/**
 * Which stored values are split into records, and how. A value that isn't here is a setting and is
 * kept whole. The types and ids are those the importer on the server gives the same entries
 * (`server/src/import/phone.rs`), so a record has one id on both sides.
 */
internal object Shapes {
    private fun list(place: String, type: String, list: String) = Part(place, type, list)
    private fun days(place: String, type: String, list: String, inner: String) = Part(place, type, list, inner)
    private fun map(place: String, type: String, list: String) = Part(place, type, list, isMap = true)

    private const val WEIGHT = "erv_weight_training/weight_training_state"
    private const val CARDIO = "erv_cardio/cardio_state"
    private const val UNIFIED = "erv_unified_routines/unified_routine_state"
    private const val STRETCH = "erv_stretching/stretching_state"
    private const val HEAT = "erv_heat_cold/heat_cold_state"
    private const val LIGHT = "erv_light_therapy/light_state"
    private const val SUPPLEMENTS = "erv_supplements/supplement_state"
    private const val PROGRAMS = "erv_programs/programs_library_state"

    private val parts = listOf(
        list(WEIGHT, "exercise", "exercises"),
        list(WEIGHT, "weight_routine", "routines"),
        days(WEIGHT, "weight_workout", "logs", "workouts"),
        list(CARDIO, "cardio_routine", "routines"),
        list(CARDIO, "cardio_activity", "customActivityTypes"),
        list(CARDIO, "cardio_quick_launch", "quickLaunches"),
        days(CARDIO, "cardio_session", "logs", "sessions"),
        list("erv_workouts/workout_library_state", "workout", "workouts"),
        list(PROGRAMS, "program", "programs"),
        map(PROGRAMS, "program_mark", "completionState"),
        map(PROGRAMS, "program_mark", "checklistCompletion"),
        list(UNIFIED, "unified_routine", "routines"),
        list(UNIFIED, "unified_session", "sessions"),
        list(STRETCH, "stretch_routine", "routines"),
        days(STRETCH, "stretch_session", "logs", "sessions"),
        days(HEAT, "heat_cold_session", "saunaLogs", "sessions"),
        days(HEAT, "heat_cold_session", "coldLogs", "sessions"),
        list(LIGHT, "light_device", "devices"),
        list(LIGHT, "light_routine", "routines"),
        days(LIGHT, "light_session", "logs", "sessions"),
        list(SUPPLEMENTS, "supplement", "supplements"),
        list(SUPPLEMENTS, "supplement_routine", "routines"),
        days(SUPPLEMENTS, "supplement_log", "logs", "routineRuns"),
        days(SUPPLEMENTS, "supplement_log", "logs", "adHocIntakes"),
        Part("erv_fasting/active_session_json_v1", "fast", null),
        list("erv_fasting/history_json_v1", "fast", ""),
        list("erv_body_tracker/body_tracker_state", "body_day", "logs"),
        list("erv_routine_reminders/routine_reminder_state", "reminder", "reminders"),
        list("erv_prefs/goals_json_v1", "goal", ""),
        list("erv_prefs/owned_equipment_json_v1", "equipment", ""),
        Part("erv_prefs/training_profile_json_v1", "training_profile", null),
        Part("erv_prefs/coach_review_json_v1", "coach_review", null),
        list("erv_prefs/coach_weekly_archive_json_v1", "coach_review", "updates"),
        list("erv_prefs/standard_results_json_v1", "standard_result", "results"),
        list("erv_prefs/custom_standards_json_v1", "standard", "standards"),
    )

    val byPlace: Map<String, List<Part>> = parts.groupBy { it.place }
    val byName: Map<String, Part> = parts.associateBy { it.name }

    /** The id of [entry], a record as it is stored, without its recordings. */
    fun idOf(part: Part, entry: String, date: String?): String {
        val fields = RawJson.fields(entry)
        fun raw(key: String) = fields.lastOrNull { it.key == key }?.let { entry.substring(it.start, it.end) }?.takeIf { it != "null" }
        fun text(key: String) = raw(key)?.takeIf { it.startsWith('"') }?.let(RawJson::unquote)
        fun number(key: String) = raw(key)?.toLongOrNull()?.takeIf { it > 0 }
        val weekly = part.list == "updates" || text("kind") == "weekly"
        val id = when (part.type) {
            "training_profile" -> "me"
            "body_day" -> text("date")?.let { "day-$it" }
            "reminder" -> text("routineId")
            "coach_review" ->
                if (weekly) text("weekStart")?.let { "week-$it" }
                else "review-${CREATED.firstNotNullOfOrNull(::number) ?: number("lastModifiedEpochSeconds") ?: number("updatedAtEpochSeconds") ?: 0}"
            else -> text("id")?.takeIf { it.isNotBlank() } ?: legacyId(part.type, entry)
        } ?: sha256("${date.orEmpty()}\u0000${sorted(Json.parseToJsonElement(entry))}")
        return usable(id)
    }

    /** An id as the server can hold it. */
    fun usable(id: String): String =
        if (id.toByteArray().size > 180 || id.any { it.isWhitespace() || it.isISOControl() }) sha256(id) else id

    /** What the app already works out for a session stored before sessions had ids. */
    private fun legacyId(type: String, entry: String): String? = runCatching {
        when (type) {
            "heat_cold_session" -> stableLegacyHeatColdSessionId(LENIENT.decodeFromString(HeatColdSession.serializer(), entry))
            "light_session" -> stableLegacyLightSessionId(LENIENT.decodeFromString(LightSession.serializer(), entry))
            "stretch_session" -> stableLegacyStretchSessionId(LENIENT.decodeFromString(StretchSession.serializer(), entry))
            else -> null
        }.takeIf { RawJson.fields(entry).any { f -> f.key == "loggedAtEpochSeconds" } }
    }.getOrNull()

    private fun sorted(e: JsonElement): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.toSortedMap().mapValues { sorted(it.value) })
        is JsonArray -> JsonArray(e.map(::sorted))
        else -> e
    }

    private val LENIENT = Json { ignoreUnknownKeys = true }
    private val CREATED = listOf(
        "createdAtEpochSeconds", "startedAtEpochSeconds", "startEpochSeconds", "loggedAtEpochSeconds", "takenAtEpochSeconds", "generatedAtEpochSeconds",
    )
}

internal fun sha256(text: String): String = sha256(text.toByteArray())
internal fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

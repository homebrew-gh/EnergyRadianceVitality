package com.erv.app.sync

import com.erv.app.bodytracker.BodyTrackerDayLog
import com.erv.app.cardio.CardioCustomActivityType
import com.erv.app.cardio.CardioQuickLaunch
import com.erv.app.cardio.CardioRoutine
import com.erv.app.cardio.CardioSession
import com.erv.app.data.CoachReviewSyncPayload
import com.erv.app.data.OwnedEquipmentItem
import com.erv.app.data.TrainingProfileNostrPayload
import com.erv.app.data.UserGoalDefinition
import com.erv.app.data.decodeOwnedEquipmentList
import com.erv.app.data.encodeOwnedEquipmentList
import com.erv.app.fasting.FastingSession
import com.erv.app.heatcold.HeatColdSession
import com.erv.app.lighttherapy.LightDevice
import com.erv.app.lighttherapy.LightRoutine
import com.erv.app.lighttherapy.LightSession
import com.erv.app.local.Shapes
import com.erv.app.local.withUnknownFields
import com.erv.app.nostr.CardioCatalogActivity
import com.erv.app.programs.FitnessProgram
import com.erv.app.programs.ProgramCompletionMark
import com.erv.app.reminders.RoutineReminder
import com.erv.app.stretching.StretchCatalogEntry
import com.erv.app.stretching.StretchRoutine
import com.erv.app.stretching.StretchSession
import com.erv.app.supplements.SupplementEntry
import com.erv.app.supplements.SupplementIntake
import com.erv.app.supplements.SupplementRoutine
import com.erv.app.supplements.SupplementRoutineRun
import com.erv.app.unifiedroutines.UnifiedRoutine
import com.erv.app.unifiedroutines.UnifiedWorkoutSession
import com.erv.app.weighttraining.WeightExercise
import com.erv.app.weighttraining.WeightRoutine
import com.erv.app.weighttraining.WeightWorkoutSession
import com.erv.app.workouts.Workout
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/** A record as the phone keeps it: which list, its place there, and its text without recordings. */
internal data class Placed(val part: String, val id: String, val date: String?, val mapKey: String?, val json: String)

/** The run a session was part of, for the link the app keeps in each session. */
internal class RunInfo(val workoutId: String, val displayRef: String, val heartRate: JsonObject?)

/**
 * Between a record as the phone keeps it and its body on the server. It adds what the phone keeps
 * around an entry (the day, which list it is in, the workout it was part of), and leaves out what
 * travels as files.
 */
internal object Shaper {
    const val RUNS = "erv_sync/workout_run"
    const val STRETCHES = "erv_sync/stretch"
    const val ACTIVITIES = "erv_sync/cardio_activity"
    const val REVIEWS = "erv_sync/coach_review"
    const val LATEST_REVIEW = "erv_prefs/coach_review_json_v1"

    /** Lists only sync knows. The app's screens get to them another way, or not at all. */
    val HIDDEN = setOf(RUNS, STRETCHES, ACTIVITIES, REVIEWS)

    /** Keys the importer adds to say where an entry came from. The phone doesn't have or miss them. */
    val IMPORTERS_OWN = setOf(Mapping.IMPORTED, "workoutLinkOwn")

    /** When an entry was last saved. Two sides never disagree about it: the later one counts. */
    val STAMPS = setOf("lastModifiedEpochSeconds", "updatedAtEpochSeconds")

    private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
    private val BRIEF = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    private fun <T> full(s: KSerializer<T>): (String) -> String = { JSON.encodeToString(s, JSON.decodeFromString(s, it)) }
    private fun <T> brief(s: KSerializer<T>): (String) -> String = { BRIEF.encodeToString(s, BRIEF.decodeFromString(s, it)) }

    /** How the app itself writes an entry of each list. */
    private val WRITERS: Map<String, (String) -> String> = mapOf(
        "exercise" to full(WeightExercise.serializer()),
        "weight_routine" to full(WeightRoutine.serializer()),
        "weight_workout" to full(WeightWorkoutSession.serializer()),
        "cardio_routine" to full(CardioRoutine.serializer()),
        "cardio_quick_launch" to full(CardioQuickLaunch.serializer()),
        "cardio_session" to full(CardioSession.serializer()),
        "workout" to full(Workout.serializer()),
        "program" to full(FitnessProgram.serializer()),
        "program_mark" to full(ProgramCompletionMark.serializer()),
        "unified_routine" to full(UnifiedRoutine.serializer()),
        "unified_session" to full(UnifiedWorkoutSession.serializer()),
        "stretch_routine" to full(StretchRoutine.serializer()),
        "stretch_session" to full(StretchSession.serializer()),
        "stretch" to full(StretchCatalogEntry.serializer()),
        "heat_cold_session" to full(HeatColdSession.serializer()),
        "light_device" to full(LightDevice.serializer()),
        "light_routine" to full(LightRoutine.serializer()),
        "light_session" to full(LightSession.serializer()),
        "supplement" to full(SupplementEntry.serializer()),
        "supplement_routine" to full(SupplementRoutine.serializer()),
        "fast" to full(FastingSession.serializer()),
        "body_day" to full(BodyTrackerDayLog.serializer()),
        "reminder" to full(RoutineReminder.serializer()),
        "coach_review" to full(CoachReviewSyncPayload.serializer()),
        "goal" to brief(UserGoalDefinition.serializer()),
        "training_profile" to { com.erv.app.data.encodeTrainingProfile(BRIEF.decodeFromString(TrainingProfileNostrPayload.serializer(), it)) },
        "equipment" to { text ->
            BRIEF.decodeFromString(ListSerializer(OwnedEquipmentItem.serializer()), "[$text]")
            Json.parseToJsonElement(encodeOwnedEquipmentList(decodeOwnedEquipmentList("[$text]"))).let { it as JsonArray }.single().toString()
        },
        // The app reads these one by one and skips what it can't.
        "standard" to { it },
        "standard_result" to { it },
        "workout_run" to { it },
    )

    private val FULL_INTAKE = full(SupplementIntake.serializer())
    private val FULL_RUN = full(SupplementRoutineRun.serializer())
    private val FULL_CUSTOM_ACTIVITY = full(CardioCustomActivityType.serializer())
    private val FULL_ACTIVITY = full(CardioCatalogActivity.serializer())

    /** [raw] as the app would write it, so that saving it again changes nothing. Throws when the app can't read it. */
    private fun asWritten(type: String, part: String, raw: String): String {
        val write = when {
            type == "supplement_log" -> if (part.endsWith("adHocIntakes")) FULL_INTAKE else FULL_RUN
            type == "cardio_activity" -> if (part == ACTIVITIES) FULL_ACTIVITY else FULL_CUSTOM_ACTIVITY
            else -> WRITERS.getValue(type)
        }
        val written = write(raw)
        // The lists in `erv_prefs` are written without what the app doesn't know.
        return if (part.startsWith("erv_prefs/")) written else withUnknownFields(raw, written)
    }

    /** An entry stored by an older version of the app, as this one would write it. */
    private fun canonical(type: String, at: Placed): String =
        if (at.part.endsWith("checklistCompletion")) at.json else runCatching { asWritten(type, at.part, at.json) }.getOrDefault(at.json)

    private fun text(o: JsonObject?, key: String): String? = (o?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun number(o: JsonObject, key: String): Long? = (o[key] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
    private fun JsonObject.with(vararg of: Pair<String, JsonElement?>): JsonObject = JsonObject(LinkedHashMap(this).apply { for ((k, v) in of) if (v == null) remove(k) else put(k, v) })
    private fun quote(s: String?): JsonElement? = s?.let(::JsonPrimitive)

    private fun withoutSamples(v: JsonElement?): JsonElement? = (v as? JsonObject)?.let { JsonObject(it - "samples") } ?: v?.takeIf { it !is JsonNull }

    fun parse(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    /** The run a session names, if it was part of one. */
    fun runOf(json: String): String? = if ("\"workoutLink\"" !in json) null else text(parse(json)["workoutLink"] as? JsonObject, "sessionId")?.let(Shapes::usable)

    /** The body for a record of the phone's. Recordings and photos aren't in it. */
    fun bodyOf(type: String, at: Placed): JsonObject {
        // A tick from before ticks had a time is only `true` or `false`.
        var e = Json.parseToJsonElement(canonical(type, at)).let { it as? JsonObject ?: JsonObject(mapOf("done" to it)) }
        when (type) {
            "exercise" -> e = e.with("sessionSummaries" to null)
            "goal" -> e = e.with("selected" to null)
            "body_day" -> e = e.with("photos" to null)
            "cardio_session" -> e = e.with("gpsTrack" to null)
            "unified_session" -> if (e["date"] == null) e = e.with("date" to quote(number(e, "startedAtEpochSeconds")?.let(Mapping::utcOf)?.take(10)))
            "coach_review" -> if (at.id.startsWith("week-")) e = e.with("kind" to JsonPrimitive("weekly"))
            "heat_cold_session" -> e = e.with("mode" to JsonPrimitive(if ("saunaLogs" in at.part) "SAUNA" else "COLD_PLUNGE"))
            "program_mark" -> {
                val key = at.mapKey ?: at.id
                val end = key.split('|')
                // The program's id may hold a bar itself; the rest never does.
                if (end.size >= 4) e = e.with(
                    "date" to JsonPrimitive(end[end.size - 1]), "item" to JsonPrimitive(end[end.size - 2]), "blockId" to JsonPrimitive(end[end.size - 3]),
                    "programId" to JsonPrimitive(end.dropLast(3).joinToString("|")),
                )
            }
            "supplement_log" -> e = if (at.part.endsWith("adHocIntakes")) {
                JsonObject(emptyMap()).with("kind" to JsonPrimitive("single"), "takenAtEpochSeconds" to (e["takenAtEpochSeconds"] ?: JsonNull), "stepIntakes" to JsonArray(listOf(if (text(e, "id") == null) e.with("id" to JsonPrimitive(at.id)) else e)))
            } else {
                e.with("kind" to JsonPrimitive("routine"))
            }
        }
        val link = e["workoutLink"] as? JsonObject
        val old = e["unifiedLink"] as? JsonObject
        if ("workoutLink" in e) e = e.with("workoutLink" to null)
        if (e["heartRate"] != null) e = e.with("heartRate" to withoutSamples(e["heartRate"]))
        if (at.date != null) e = e.with("date" to JsonPrimitive(at.date))

        val body = LinkedHashMap(Mapping.bodyOf(type, e))
        val own = LinkedHashMap<String, JsonElement>()
        for (k in body.keys.filter { it.endsWith("_id") }) {
            val id = (body[k] as? JsonPrimitive)?.contentOrNull ?: continue
            val usable = Shapes.usable(id)
            if (usable != id) { own[k] = JsonPrimitive(id); body[k] = JsonPrimitive(usable) }
        }
        fun refer(from: JsonObject?, vararg to: Pair<String, String>) {
            for ((k, field) in to) text(from, k)?.let { body[field] = JsonPrimitive(Shapes.usable(it)) }
        }
        refer(link, "sessionId" to "run_id", "segmentId" to "run_segment_id", "itemId" to "run_item_id")
        refer(old, "sessionId" to "unified_session_id", "blockId" to "unified_block_id")
        if (own.isNotEmpty()) body[Mapping.IMPORTED] = ((body[Mapping.IMPORTED] as? JsonObject) ?: JsonObject(emptyMap())).with("ids" to JsonObject(own))
        return JsonObject(body)
    }

    /** Fields of a session that say which run it was part of. */
    private val LINK_FIELDS = setOf("run_id", "run_segment_id", "run_item_id", "unified_session_id", "unified_block_id")

    /** The names of the fields and kept keys that make up a record, out of what the server sends with it. */
    fun contentOf(type: String, record: JsonObject): JsonObject {
        val fields = Mapping.pairs.getValue(type).map { it.field }.toSet() + LINK_FIELDS
        val kept = (record["extensions"] as? JsonObject).orEmpty()
        return JsonObject(record.filterKeys { it in fields && it !in kept }.filterValues { it !is JsonNull } + kept)
    }

    fun appId(record: JsonObject): String = text(record, "external_id")?.takeIf { it.startsWith("client:") }?.removePrefix("client:") ?: text(record, "id")!!

    /**
     * Where a record of the server's goes on the phone, and its text. [content] is [contentOf] it.
     * Throws when this version of the app can't read it.
     */
    fun place(type: String, id: String, content: JsonObject, was: String?, run: (String) -> RunInfo?, inCatalog: (String, String) -> Boolean): Placed {
        val imported = content[Mapping.IMPORTED] as? JsonObject
        val ids = (imported?.get("ids") as? JsonObject).orEmpty()
        var c = JsonObject(content + ids)
        if (imported != null) c = c.with(Mapping.IMPORTED to JsonObject(imported - "ids" - "same_photos"))
        val pairs = Mapping.pairs.getValue(type)
        val names = pairs.map { it.field }.toSet()
        var e = Mapping.entryOf(type, id, JsonObject(c.filterKeys { it in names }), JsonObject(c.filterKeys { it !in names && it !in LINK_FIELDS }))
        val before = was?.let { Json.parseToJsonElement(it) as? JsonObject }
        var date: String? = null
        var mapKey: String? = null
        fun dayOf() { date = text(e, "date"); e = e.with("date" to null) }
        val part = when (type) {
            "exercise" -> { e = e.with("sessionSummaries" to before?.get("sessionSummaries")); "erv_weight_training/weight_training_state/exercises" }
            "weight_routine" -> "erv_weight_training/weight_training_state/routines"
            "weight_workout" -> { dayOf(); "erv_weight_training/weight_training_state/logs.workouts" }
            "cardio_routine" -> "erv_cardio/cardio_state/routines"
            "cardio_quick_launch" -> "erv_cardio/cardio_state/quickLaunches"
            "cardio_activity" ->
                if (text(e, "section") != null || inCatalog(type, id)) { e = e.with("displayName" to e["name"], "name" to null); ACTIVITIES } else "erv_cardio/cardio_state/customActivityTypes"
            "cardio_session" -> { dayOf(); "erv_cardio/cardio_state/logs.sessions" }
            "workout" -> "erv_workouts/workout_library_state/workouts"
            "program" -> "erv_programs/programs_library_state/programs"
            "program_mark" -> {
                val key = listOf("programId", "blockId", "item", "date").joinToString("|") { text(e, it).orEmpty() }
                mapKey = key.takeIf { it != id }
                e = JsonObject(e - "id" - "programId" - "blockId" - "item" - "date")
                "erv_programs/programs_library_state/completionState"
            }
            "unified_routine" -> "erv_unified_routines/unified_routine_state/routines"
            "unified_session" -> "erv_unified_routines/unified_routine_state/sessions"
            "stretch_routine" -> "erv_stretching/stretching_state/routines"
            "stretch_session" -> { dayOf(); "erv_stretching/stretching_state/logs.sessions" }
            "stretch" -> STRETCHES
            "heat_cold_session" -> {
                val sauna = text(e, "mode") == "SAUNA"
                e = e.with("mode" to null); dayOf()
                "erv_heat_cold/heat_cold_state/${if (sauna) "saunaLogs" else "coldLogs"}.sessions"
            }
            "light_device" -> "erv_light_therapy/light_state/devices"
            "light_routine" -> "erv_light_therapy/light_state/routines"
            "light_session" -> { dayOf(); "erv_light_therapy/light_state/logs.sessions" }
            "supplement" -> "erv_supplements/supplement_state/supplements"
            "supplement_routine" -> "erv_supplements/supplement_state/routines"
            "supplement_log" -> {
                val single = text(e, "kind") == "single"
                dayOf()
                if (single) {
                    val intake = (e["stepIntakes"] as? JsonArray)?.firstOrNull() as? JsonObject ?: throw IllegalArgumentException("an intake without anything taken")
                    e = intake.with("id" to (intake["id"]?.takeIf { it !is JsonNull } ?: JsonPrimitive(id)), "takenAtEpochSeconds" to (e["takenAtEpochSeconds"] ?: intake["takenAtEpochSeconds"]))
                    "erv_supplements/supplement_state/logs.adHocIntakes"
                } else {
                    e = e.with("kind" to null)
                    "erv_supplements/supplement_state/logs.routineRuns"
                }
            }
            "fast" -> if (text(e, "status") == "ACTIVE") "erv_fasting/active_session_json_v1" else "erv_fasting/history_json_v1"
            "body_day" -> { e = e.with("id" to null, "photos" to (before?.get("photos") ?: JsonArray(emptyList()))); "erv_body_tracker/body_tracker_state/logs" }
            "reminder" -> { e = e.with("id" to null); "erv_routine_reminders/routine_reminder_state/reminders" }
            "goal" -> { e = e.with("selected" to null); "erv_prefs/goals_json_v1" }
            "equipment" -> "erv_prefs/owned_equipment_json_v1"
            "training_profile" -> "erv_prefs/training_profile_json_v1"
            "standard" -> "erv_prefs/custom_standards_json_v1/standards"
            "standard_result" -> "erv_prefs/standard_results_json_v1/results"
            "coach_review" -> { e = e.with("id" to null); if (text(e, "kind") == "weekly") "erv_prefs/coach_weekly_archive_json_v1/updates" else REVIEWS }
            "workout_run" -> RUNS
            else -> throw IllegalArgumentException("not a type this app knows")
        }
        text(c, "run_id")?.let { runId ->
            val info = run(runId)
            val had = before?.get("workoutLink") as? JsonObject
            e = e.with("workoutLink" to JsonObject(emptyMap()).with(
                "sessionId" to JsonPrimitive(runId),
                "workoutId" to JsonPrimitive(info?.workoutId ?: text(had, "workoutId").orEmpty()),
                "segmentId" to JsonPrimitive(text(c, "run_segment_id").orEmpty()),
                "itemId" to JsonPrimitive(text(c, "run_item_id").orEmpty()),
                "displayRef" to JsonPrimitive(info?.displayRef ?: text(had, "displayRef").orEmpty()),
                "sessionHeartRate" to (info?.heartRate ?: had?.get("sessionHeartRate") ?: JsonNull),
            ))
        }
        return Placed(part, id, date, mapKey, asWritten(type, part, e.toString()))
    }

    /** The photos a body day lists: each id, and when it was added. */
    fun photosOf(json: String): Map<String, Long?> = (parse(json)["photos"] as? JsonArray).orEmpty()
        .mapNotNull { p -> (p as? JsonObject)?.let { o -> text(o, "id")?.let { it to number(o, "addedAtEpochSeconds") } } }.toMap()

    fun withPhotos(json: String, photos: Map<String, Long?>): String = parse(json).with(
        "photos" to JsonArray(photos.map { (id, at) -> JsonObject(listOfNotNull("id" to JsonPrimitive(id), at?.let { "addedAtEpochSeconds" to JsonPrimitive(it) }).toMap()) }),
    ).toString()
}

package com.erv.app.sync

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.time.Instant

/**
 * The phone's entries as the server's records, and back (SCHEMA §8.4). The same table as
 * `server/src/import/map.rs` and the web app's `entries.ts`; `shared/test-cases/entries.json` holds
 * the three to each other (H10).
 */
internal object Mapping {
    /** Each type's route. */
    val PLURAL: Map<String, String> = mapOf(
        "exercise" to "exercises",
        "stretch" to "stretches",
        "cardio_activity" to "cardio-activities",
        "workout" to "workouts",
        "program" to "programs",
        "program_mark" to "program-marks",
        "weight_routine" to "weight-routines",
        "cardio_routine" to "cardio-routines",
        "cardio_quick_launch" to "cardio-quick-launches",
        "stretch_routine" to "stretch-routines",
        "workout_run" to "workout-runs",
        "weight_workout" to "weight-workouts",
        "cardio_session" to "cardio-sessions",
        "stretch_session" to "stretch-sessions",
        "unified_session" to "unified-sessions",
        "unified_routine" to "unified-routines",
        "heat_cold_session" to "heat-cold-sessions",
        "light_device" to "light-devices",
        "light_routine" to "light-routines",
        "light_session" to "light-sessions",
        "supplement" to "supplements",
        "supplement_routine" to "supplement-routines",
        "supplement_log" to "supplement-logs",
        "fast" to "fasts",
        "body_day" to "body-days",
        "reminder" to "reminders",
        "goal" to "goals",
        "equipment" to "equipment",
        "training_profile" to "training-profiles",
        "standard" to "standards",
        "standard_result" to "standard-results",
        "coach_review" to "coach-reviews",
    )

    /** Each type's pairs, `entry key:record field`. `@` is a time, `*` the whole entry, `+` what is left of it. */
    private val TABLE: Map<String, String> = mapOf(
        "exercise" to
            "name:name muscleGroup:muscle_group pushOrPull:push_or_pull equipment:equipment exercisePackId:exercise_pack_id " +
                "hiitCapable:hiit_capable timePerSetCapable:time_per_set_capable repPerSetCapable:rep_per_set_capable",
        "stretch" to
            "name:name category:category requiresBothSides:requires_both_sides defaultHoldSeconds:default_hold_seconds procedure:procedure " +
                "targetBodyParts:target_body_parts muscleGroups:muscle_groups",
        "cardio_activity" to
            "name:name displayName:name optionalMet:optional_met section:section offersHiitIntervalTemplate:offers_hiit_interval_template " +
                "supportsTreadmillModality:supports_treadmill_modality",
        "workout" to
            "name:name description:description sourceLabel:source_label tags:tags segments:segments",
        "program" to
            "name:name description:description sourceLabel:source_label weeklySchedule:weekly_schedule",
        "program_mark" to
            "date:date programId:program_id blockId:block_id item:item done:done",
        "weight_routine" to
            "name:name exerciseIds:exercise_ids notes:notes",
        "cardio_routine" to
            "name:name activity:activity modality:modality treadmill:treadmill targetDurationMinutes:target_duration_minutes steps:steps " +
                "repeatDays:repeat_days notes:notes",
        "cardio_quick_launch" to
            "name:name activity:activity modality:modality treadmill:treadmill timerMode:timer_mode countDownMinutes:count_down_minutes " +
                "outdoorPaceSpeed:outdoor_pace_speed outdoorPaceSpeedUnit:outdoor_pace_speed_unit defaultRuckLoadKg:default_ruck_load_kg",
        "stretch_routine" to
            "name:name stretchIds:stretch_ids holdSecondsPerStretch:hold_seconds_per_stretch " +
                "holdSecondsByStretchId:hold_seconds_by_stretch gapSeconds:gap_seconds settleAndRest:settle_and_rest",
        "weight_workout" to
            "date:date source:source startedAtEpochSeconds:@started_utc finishedAtEpochSeconds:@finished_utc " +
                "durationSeconds:duration_seconds routineId:routine_id routineName:routine_name entries:entries estimatedKcal:estimated_kcal " +
                "heartRate:heart_rate heartRateExerciseSegments:heart_rate_exercise_segments",
        "cardio_session" to
            "date:date activity:activity modality:modality treadmill:treadmill source:source startEpochSeconds:@started_utc " +
                "endEpochSeconds:@ended_utc loggedAtEpochSeconds:@logged_utc durationMinutes:duration_minutes distanceMeters:distance_meters " +
                "estimatedKcal:estimated_kcal elevationGainMeters:elevation_gain_meters elevationLossMeters:elevation_loss_meters " +
                "ruckLoadKg:ruck_load_kg routineId:routine_id routineName:routine_name segments:segments splits:splits erg:erg " +
                "heartRate:heart_rate routeImageUrl:route_image_url",
        "stretch_session" to
            "date:date loggedAtEpochSeconds:@logged_utc totalMinutes:total_minutes routineId:routine_id routineName:routine_name " +
                "stretchIds:stretch_ids",
        "workout_run" to
            "date:date workoutId:workout_id workoutName:workout_name displayRef:display_ref startedAtEpochSeconds:@started_utc " +
                "finishedAtEpochSeconds:@finished_utc heartRate:heart_rate",
        "unified_session" to
            "date:date routineId:routine_id routineName:routine_name displayRef:display_ref startedAtEpochSeconds:@started_utc " +
                "finishedAtEpochSeconds:@finished_utc heartRate:heart_rate *:session",
        "unified_routine" to
            "name:name *:routine",
        "heat_cold_session" to
            "date:date mode:mode durationSeconds:duration_seconds tempValue:temp_value tempUnit:temp_unit loggedAtEpochSeconds:@logged_utc " +
                "contrastId:contrast_id",
        "light_device" to
            "name:name brand:brand deviceType:device_type wavelengths:wavelengths powerOutput:power_output " +
                "recommendedDurationMinutes:recommended_duration_minutes notes:notes",
        "light_routine" to
            "name:name timeOfDay:time_of_day durationMinutes:duration_minutes deviceId:device_id repeatDays:repeat_days notes:notes",
        "light_session" to
            "date:date minutes:minutes deviceId:device_id deviceName:device_name routineId:routine_id routineName:routine_name " +
                "loggedAtEpochSeconds:@logged_utc",
        "supplement" to
            "name:name brand:brand dosagePlan:dosage_plan notes:notes productId:product_id info:info",
        "supplement_routine" to
            "name:name timeOfDay:time_of_day steps:steps notes:notes",
        "supplement_log" to
            "date:date kind:kind routineId:routine_id routineName:routine_name takenAtEpochSeconds:@taken_utc stepIntakes:intakes",
        "fast" to
            "kind:kind status:status startedAtEpochSeconds:@started_utc targetEndEpochSeconds:@target_end_utc " +
                "endedAtEpochSeconds:@ended_utc targetDays:target_days targetHours:target_hours fastingHours:fasting_hours " +
                "eatingHours:eating_hours protocolLabel:protocol_label mood:mood weight:weight notes:notes",
        "body_day" to
            "date:date weightKg:weight_kg measurementsCm:measurements_cm note:note",
        "reminder" to
            "routineId:routine_id routineName:routine_name enabled:enabled hour:hour minute:minute frequency:frequency " +
                "repeatDays:repeat_days",
        "goal" to
            "title:title metricType:metric_type target:target cardioFilter:cardio_filter selected:selected",
        "equipment" to
            "name:name catalogKind:catalog_kind modalities:modalities +:details",
        "training_profile" to
            "*:profile",
        "standard" to
            "name:name description:description source:source events:events",
        "standard_result" to
            "date:date standardId:standard_id eventId:event_id value:value note:note",
        "coach_review" to
            "kind:kind weekStart:week_start periodLabel:period_label periodStart:period_start periodEnd:period_end " +
                "generatedAtEpochSeconds:@generated_utc weightUnit:weight_unit model:model promptVersion:prompt_version review:review " +
                "liftTargets:lift_targets",
    )

    class Pair(val key: String, val field: String, val time: Boolean)

    val pairs: Map<String, List<Pair>> = TABLE.mapValues { (_, text) ->
        text.split(" ").map { p -> p.substringBefore(':').let { k -> Pair(k, p.substringAfter(':').removePrefix("@"), "@" in p) } }
    }

    private fun obj(vararg of: kotlin.Pair<String, Any>) = of.associate { (k, v) ->
        k to when (v) { is JsonElement -> v; is Number -> JsonPrimitive(v); is Boolean -> JsonPrimitive(v); else -> JsonPrimitive(v.toString()) }
    }
    private val NO_LIST = JsonArray(emptyList())
    private val NO_OBJECT = JsonObject(emptyMap())

    /** What the app takes a missing key to mean, for the fields a record must have. */
    private val WHEN_MISSING: Map<String, Map<String, JsonElement>> = mapOf(
        "cardio_routine" to obj("modality" to "OUTDOOR"),
        "cardio_quick_launch" to obj("modality" to "OUTDOOR", "timerMode" to "COUNT_UP"),
        "cardio_session" to obj("modality" to "OUTDOOR", "source" to "MANUAL"),
        "stretch_session" to obj("totalMinutes" to 0),
        "light_device" to obj("deviceType" to "RED_NIR"),
        "light_routine" to obj("timeOfDay" to "MORNING", "durationMinutes" to 15),
        "supplement_routine" to obj("timeOfDay" to "MORNING"),
        "fast" to obj("status" to "ACTIVE", "kind" to "EXTENDED"),
        "reminder" to obj("enabled" to false, "hour" to 8, "minute" to 0, "frequency" to "DAILY"),
        "equipment" to obj("catalogKind" to "MANUAL"),
        "coach_review" to obj("kind" to "review", "review" to NO_OBJECT),
        "supplement_log" to obj("stepIntakes" to NO_LIST),
        "program_mark" to obj("done" to false),
    )

    /** What a field is when it has nothing in it, where that isn't null, an empty text or an empty list. */
    private val EMPTY: Map<String, JsonElement> = obj(
        "category" to "other", "rep_per_set_capable" to true, "hiit_capable" to false, "time_per_set_capable" to false,
        "requires_both_sides" to false, "offers_hiit_interval_template" to false, "supports_treadmill_modality" to false,
        "settle_and_rest" to false, "hold_seconds_per_stretch" to 30, "cardio_filter" to "any",
        "target_days" to 0, "target_hours" to 0, "fasting_hours" to 0, "eating_hours" to 0,
        "hold_seconds_by_stretch" to NO_OBJECT, "measurements_cm" to NO_OBJECT, "dosage_plan" to NO_OBJECT, "details" to NO_OBJECT,
    )

    /** Fields that hold text and can be empty, but never null. */
    private val TEXT: Set<String> = setOf("procedure", "note", "brand", "wavelengths", "power_output", "protocol_label", "weight", "period_label", "description", "notes")

    /** Those of [TEXT] that can be null on these types. */
    private val NULLABLE = setOf(
        "workout/description", "program/description", "weight_routine/notes", "standard_result/note",
    )

    const val IMPORTED = "imported"

    /** Keys the server reads as something else, or drops, when a body has them. */
    private val NOT_FREE = setOf(
        "visibility", "external_id", "expected_version", "links", "files", "remove_files", "photos_on_phone", "gpsTrack", "gps_track", "heartRate", IMPORTED,
    )

    /** What to send for a field that was cleared. */
    fun cleared(type: String, field: String, was: JsonElement?): JsonElement = EMPTY[field] ?: when {
        field in TEXT && "$type/$field" !in NULLABLE -> JsonPrimitive("")
        was is JsonArray -> NO_LIST
        else -> JsonNull
    }

    /** Whether a field says nothing: missing, null, empty, or what it is when nobody set it. */
    fun blank(field: String, v: JsonElement?): Boolean = when (v) {
        null, JsonNull -> true
        is JsonArray -> v.isEmpty()
        is JsonObject -> v.isEmpty()
        is JsonPrimitive -> v.isString && v.content.isEmpty() || EMPTY[field]?.let { same(it, v) } == true
    }

    /** Whether two values of [field] say the same. */
    fun same(field: String, a: JsonElement?, b: JsonElement?): Boolean = same(a, b) || (blank(field, a) && blank(field, b))

    /** Whether two JSON values say the same. A key that is missing and one that is null are alike, and so are 5 and 5.0. */
    fun same(a: JsonElement?, b: JsonElement?): Boolean {
        val (x, y) = (a ?: JsonNull) to (b ?: JsonNull)
        return when {
            x == y -> true
            x is JsonArray && y is JsonArray -> x.size == y.size && x.indices.all { same(x[it], y[it]) }
            x is JsonObject && y is JsonObject -> (x.keys + y.keys).all { same(x[it], y[it]) }
            x is JsonPrimitive && y is JsonPrimitive && !x.isString && !y.isString ->
                x.booleanOrNull == null && y.booleanOrNull == null && x.doubleOrNull != null && x.doubleOrNull == y.doubleOrNull
            else -> false
        }
    }

    fun utcOf(epoch: Long): String? = runCatching { Instant.ofEpochSecond(epoch).toString().takeIf { it.length == 20 }?.replace("Z", ".000Z") }.getOrNull()
    fun epochOf(utc: JsonElement?): Long? = (utc as? JsonPrimitive)?.contentOrNull?.let { runCatching { Instant.parse(it).epochSecond }.getOrNull() }

    /** The record's body for one entry. */
    fun bodyOf(type: String, entry: JsonObject): JsonObject {
        val pairs = pairs.getValue(type)
        val whole = pairs.firstOrNull { it.key == "*" || it.key == "+" }
        val body = LinkedHashMap<String, JsonElement>()
        val imported = LinkedHashMap<String, JsonElement>()
        for ((k, v) in entry) {
            if (k == "id") continue
            val pair = pairs.firstOrNull { it.key == k }
            if (pair == null) {
                if (whole == null) (if (k.any { it in 'A'..'Z' } && k !in NOT_FREE) body else imported)[k] = v
                continue
            }
            if (v is JsonNull) continue
            val value = if (pair.time) (v as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.let(::utcOf)?.let(::JsonPrimitive) else v
            if (value != null && pair.field !in body) body[pair.field] = value else imported[k] = v
        }
        for ((key, v) in WHEN_MISSING[type].orEmpty()) {
            val field = pairs.first { it.key == key }.field
            if (field !in body) body[field] = v
        }
        if (whole?.key == "*") body[whole.field] = entry
        if (whole?.key == "+") body[whole.field] = JsonObject(entry.filterKeys { k -> k != "id" && pairs.none { it.key == k } })
        if (imported.isNotEmpty()) body[IMPORTED] = JsonObject(imported)
        return JsonObject(body)
    }

    /** The entry again, from the record's fields and what it keeps beside them. Keys that were null are left out. */
    fun entryOf(type: String, id: String, fields: JsonObject, kept: JsonObject): JsonObject {
        val pairs = pairs.getValue(type)
        pairs.firstOrNull { it.key == "*" }?.let { return fields[it.field] as? JsonObject ?: NO_OBJECT }
        val out = linkedMapOf<String, JsonElement>("id" to JsonPrimitive(id))
        val taken = HashSet<String>()
        for (p in pairs) {
            val v = fields[p.field]?.takeIf { it !is JsonNull } ?: continue
            if (p.key == "+") out += (v as? JsonObject).orEmpty()
            else if (taken.add(p.field)) out[p.key] = if (p.time) JsonPrimitive(epochOf(v)) else v
        }
        for ((k, v) in kept) if (k == IMPORTED && v is JsonObject) out += v else if (v !is JsonNull) out[k] = v
        return JsonObject(out)
    }
}

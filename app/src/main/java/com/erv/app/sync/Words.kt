package com.erv.app.sync

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Records in words a person can choose by. [names]: what an id inside a record is called. */
internal class Words(private val names: Map<String, String>, private val pounds: Boolean, private val zone: ZoneId = ZoneId.systemDefault()) {

    /** "Strength workout, Jul 1, 2024: Orbit" */
    fun title(type: String, body: JsonObject): String {
        val name = NAME.firstNotNullOfOrNull { body.str(it)?.takeIf(String::isNotBlank) } ?: (body.obj("activity"))?.let { it.str("displayLabel") ?: it.str("customName") }
        val day = (body.str("date") ?: body.str("started_utc")?.take(10) ?: body.str("week_start"))?.let(::day)
        return TYPE.getOrDefault(type, plain(type)) + (day?.let { ", $it" } ?: "") + (name?.let { ": $it" } ?: "")
    }

    fun day(iso: String): String = runCatching { LocalDate.parse(iso).format(DAY) }.getOrDefault(iso)
    fun moment(epoch: Long): String = Instant.ofEpochSecond(epoch).atZone(zone).format(MOMENT)

    /** What a field is called, with its unit when its name has one. */
    fun field(key: String): String = FIELD[key] ?: run {
        val words = key.replace(Regex("([a-z])([A-Z])"), "$1_$2").lowercase().split('_').filter { it.isNotEmpty() && it != "utc" }
        val unit = UNIT[words.lastOrNull()].takeIf { words.size > 1 }
        (if (unit == null) words else words.dropLast(1)).joinToString(" ").replaceFirstChar(Char::uppercase) + (unit?.let { " ($it)" } ?: "")
    }

    fun value(key: String, v: JsonElement?): String = when {
        v == null || v is JsonNull -> "Nothing"
        key == "entries" && v is JsonArray -> v.filterIsInstance<JsonObject>().joinToString("\n") { e -> "${name(e.str("exerciseId"))}: ${sets(e.list("sets"))}" }.ifEmpty { "Nothing" }
        v is JsonPrimitive -> when {
            v.isString && (key.endsWith("_utc")) -> Mapping.epochOf(v)?.let(::moment) ?: v.content
            v.isString && v.content.isBlank() -> "Nothing"
            v.isString && (key == "date" || key.endsWith("_start") || key.endsWith("_end")) -> day(v.content)
            // The app's own words for a choice, not something the person typed.
            v.isString && key in CHOICES && v.content == v.content.uppercase() -> if (key == "unit") v.content.lowercase() else plain(v.content)
            v.isString -> name(v.content).let { if (it == it.uppercase() && it.any(Char::isLetter) && '_' in it) plain(it) else it }
            v.booleanOrNull != null -> if (v.booleanOrNull == true) "Yes" else "No"
            key.endsWith("EpochSeconds") -> v.doubleOrNull?.toLong()?.let(::moment) ?: v.content
            else -> number(v)
        }
        v is JsonArray -> if (v.isEmpty()) "Nothing" else if (v.all { it is JsonPrimitive }) v.joinToString(", ") { value("", it) } else v.joinToString("\n") { value("", it) }
        v is JsonObject -> v.filterValues { it !is JsonNull && !Mapping.blank("", it) }.filterKeys { it != "id" }.entries.joinToString(", ") { (k, x) -> "${field(k)}: ${value(k, x).replace("\n", "; ")}" }.ifEmpty { "Nothing" }
        else -> v.toString()
    }.let { if (it.length > 600) it.take(600) + "…" else it }

    private fun name(id: String?): String = id?.let { names[it] ?: it } ?: "?"

    private fun number(v: JsonPrimitive): String = v.doubleOrNull?.let { if (it == Math.rint(it) && Math.abs(it) < 1e15) it.toLong().toString() else "%.2f".format(Locale.US, it).trimEnd('0').trimEnd('.') } ?: v.content

    private fun sets(sets: List<JsonObject>): String = if (sets.isEmpty()) "no sets" else sets.joinToString(", ") { s ->
        val load = (s["weightKg"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it > 0 }?.let { kg -> number(JsonPrimitive(if (pounds) Math.round(kg * 2.2046226218 * 10) / 10.0 else kg)) + if (pounds) " lb" else " kg" }
        val held = (s["durationSeconds"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }
        val times = if (held != null) "$held s" else "${(s["reps"] as? JsonPrimitive)?.intOrNull ?: 0}"
        if (load != null) "$times × $load" else if (held != null) times else "$times reps"
    }

    companion object {
        private val DAY = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)
        private val MOMENT = DateTimeFormatter.ofPattern("MMM d, yyyy, h:mm a", Locale.US)
        private val NAME = listOf("name", "title", "routine_name", "workout_name", "period_label", "device_name", "protocol_label")
        private val UNIT = mapOf("minutes" to "minutes", "seconds" to "seconds", "meters" to "meters", "kg" to "kg", "cm" to "cm", "kcal" to "kcal", "bpm" to "bpm")
        private val CHOICES = setOf("unit", "form", "frequency", "time_of_day", "timeOfDay", "mode", "modality", "equipment", "push_pull", "kind", "builtin", "status", "source", "device_type")
        private val FIELD = mapOf(
            "entries" to "Exercises and sets", "started_utc" to "Started", "finished_utc" to "Finished", "ended_utc" to "Ended", "logged_utc" to "Logged", "taken_utc" to "Taken",
            "target_end_utc" to "Planned end", "exercise_ids" to "Exercises", "stretch_ids" to "Stretches", "activity" to "Activity", "displayLabel" to "Name", "weekly_schedule" to "Week",
            "date" to "Day", "erg" to "Machine", "avgBpm" to "Average bpm", "maxBpm" to "Highest bpm", "minBpm" to "Lowest bpm", "events" to "Events",
        )
        private val TYPE = mapOf(
            "weight_workout" to "Strength workout", "cardio_session" to "Cardio workout", "stretch_session" to "Stretching", "heat_cold_session" to "Sauna or cold plunge", "light_session" to "Light therapy",
            "workout_run" to "Workout", "unified_session" to "Old unified workout", "unified_routine" to "Old unified routine", "body_day" to "Body day", "fast" to "Fast", "workout" to "Planned workout",
            "weight_routine" to "Strength routine", "cardio_quick_launch" to "Cardio quick start", "cardio_activity" to "Cardio activity", "program_mark" to "Program check mark", "equipment" to "Equipment",
            "standard_result" to "Standard result", "coach_review" to "Coach review", "setting" to "Setting", "training_profile" to "Training profile",
        )

        fun plain(name: String): String = name.lowercase().replace('_', ' ').replaceFirstChar(Char::uppercase)
        fun type(type: String): String = TYPE.getOrDefault(type, plain(type))
    }
}

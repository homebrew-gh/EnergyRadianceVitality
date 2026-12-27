package com.erv.app.sync

import com.erv.app.local.LocalStores
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The person's own settings, one by one (SCHEMA §2.8). Settings the phone doesn't know are the web app's and stay. */
internal class Settings(private val stores: LocalStores, private val net: Net, private val base: String, private val now: () -> Long) {

    suspend fun sync() {
        repeat(3) {
            val there = net.send("GET", "$base/preferences") as JsonObject
            val all = there.obj("preferences").orEmpty()
            val send = stores.sync { db, touched ->
                val rows = Rows(db, touched, now())
                val last = db.fact(BASE)?.let(Shaper::parse)
                val mine = read(rows)
                val next = LinkedHashMap<String, JsonElement>()
                val out = LinkedHashMap(all)
                var changed = false
                for (k in KEYS) {
                    val m = mine[k]; val t = all[k]?.takeIf { it !is JsonNull }; val b = last?.get(k)
                    val keep = when {
                        same(m, t) -> true
                        last == null -> m != null
                        same(m, b) -> false
                        else -> true
                    }
                    if (keep) {
                        if (!same(m, t)) {
                            // The phone's stays. A different one from the server is put aside.
                            if (t != null && !same(t, b)) rows.keep("setting", Placed(k, k, null, null, t.toString()), "server", "replaced")
                            if (m == null) out.remove(k) else out[k] = m
                            changed = true
                        }
                        m?.let { next[k] = it }
                    } else {
                        write(rows, k, t)
                        t?.let { next[k] = it }
                    }
                }
                if (!changed) db.setFact(BASE, JsonObject(next).toString())
                if (changed) JsonObject(out) to JsonObject(next) else null
            } ?: return
            try {
                net.send("PUT", "$base/preferences", Engine.obj("preferences" to send.first, "expected_version" to there["version"]))
            } catch (e: ApiError) {
                if (e.status == 409) return@repeat
                throw e
            }
            stores.sync { db, _ -> db.setFact(BASE, send.second.toString()) }
            return
        }
    }

    private fun same(a: JsonElement?, b: JsonElement?): Boolean = Mapping.same(a, b)

    private fun read(rows: Rows): Map<String, JsonElement> {
        val out = LinkedHashMap<String, JsonElement>()
        for ((key, kind, value) in rows.db.sql.query("SELECT key, kind, value FROM settings WHERE store = 'erv_prefs'") { Triple(it.text(0)!!, it.text(1)!!, it.text(2)!!) }) {
            if (key in OF_PREFS) out[key] = if (kind == "string") JsonPrimitive(value) else Json.parseToJsonElement(value)
        }
        for ((name, at) in INSIDE) {
            val rest = setting(rows, at.store, at.key) ?: continue
            val v = if (at.field == null) rest else (rest as? JsonObject)?.get(at.field)
            if (v != null && v !is JsonNull) out[name] = v
        }
        return out
    }

    private class Inside(val store: String, val key: String, val field: String?)

    companion object {
        private fun setting(rows: Rows, store: String, key: String): JsonElement? =
            rows.db.sql.query("SELECT value FROM settings WHERE store = ? AND key = ?", store, key) { it.text(0)!! }.singleOrNull()?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() }

        fun write(rows: Rows, name: String, value: JsonElement?) {
            val sql = rows.db.sql
            val at = INSIDE[name]
            if (at == null) {
                if (value == null) sql.exec("DELETE FROM settings WHERE store = 'erv_prefs' AND key = ?", name)
                else {
                    val kind = OF_PREFS.getValue(name)
                    val p = value as? JsonPrimitive
                    val text = when (kind) {
                        "string" -> p?.takeIf { it.isString }?.content
                        "boolean" -> p?.content?.takeIf { !p.isString && it in setOf("true", "false") }
                        else -> p?.content?.takeIf { !p.isString }?.toDoubleOrNull()?.toInt()?.toString()
                    } ?: return
                    sql.exec("INSERT OR REPLACE INTO settings (store, key, kind, value) VALUES ('erv_prefs', ?, ?, ?)", name, kind, text)
                }
                rows.touchStore("erv_prefs")
                return
            }
            if (at.field == null) {
                if (value == null) sql.exec("DELETE FROM settings WHERE store = ? AND key = ?", at.store, at.key)
                else sql.exec("INSERT OR REPLACE INTO settings (store, key, kind, value) VALUES (?, ?, 'string', ?)", at.store, at.key, value.toString())
            } else {
                val rest = setting(rows, at.store, at.key) as? JsonObject ?: JsonObject(emptyMap())
                val next = LinkedHashMap(rest).apply { if (value == null) remove(at.field) else put(at.field, value) }
                sql.exec("INSERT OR REPLACE INTO settings (store, key, kind, value) VALUES (?, ?, 'records', ?)", at.store, at.key, JsonObject(next).toString())
            }
            rows.touchStore(at.store)
        }

        const val BASE = "sync_preferences"

        /** Settings in `erv_prefs` that are the person's, with how the app stores each. */
        val OF_PREFS: Map<String, String> = (
            "body_weight_value body_weight_unit cardio_distance_unit weight_training_load_unit temperature_unit enabled_weight_exercise_pack_ids_v1 " +
                "ble_saved_devices_json_v1 ble_heart_rate_device_address_v1 ble_csc_device_address_v1 ble_concept2_device_address_v1 " +
                "ble_ftms_device_address_v1 heart_rate_max_bpm_v1 heart_rate_age_years_v1 heart_rate_resting_bpm_v1 heart_rate_zone_method_v1 " +
                "local_profile_display_name_v1 local_profile_picture_url_v1 local_profile_bio_v1 launch_pad_tile_order_json_v1 " +
                "launch_pad_hidden_tiles_json_v1 plate_calculator_bar_by_exercise_v1"
            ).split(" ").associateWith { "string" } + mapOf("gym_membership" to "boolean", "cycling_wheel_circumference_mm_v1" to "int")
        private val INSIDE = mapOf(
            "fasting_plan" to Inside("erv_fasting", "intermittent_plan_json_v1", null),
            "active_program_id" to Inside("erv_programs", "programs_library_state", "activeProgramId"),
            "program_strategy" to Inside("erv_programs", "programs_library_state", "strategy"),
            "body_length_unit" to Inside("erv_body_tracker", "body_tracker_state", "lengthUnit"),
            "tracked_measurements" to Inside("erv_body_tracker", "body_tracker_state", "trackedMeasurements"),
        )
        val KEYS: List<String> = (OF_PREFS.keys + INSIDE.keys).toList()
    }
}

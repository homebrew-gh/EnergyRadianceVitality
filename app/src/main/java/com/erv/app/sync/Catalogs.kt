package com.erv.app.sync

import com.erv.app.local.LocalDb
import com.erv.app.local.Shapes
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/**
 * Stretches and cardio activities the person changed or added in the web app (SCHEMA §2.4). The app
 * reads them from the catalogs it once got from relays; connected, they are records like any other
 * and that value is put together from them.
 */
internal object Catalogs {
    private const val STORE = "erv_relay_catalogs"
    private const val KEY = "relay_catalogs_json"
    private const val EXERCISES = "erv_weight_training/weight_training_state/exercises"

    private class Of(val name: String, val type: String, val part: String, val list: String)
    private val LISTS = listOf(
        Of("stretch", "stretch", Shaper.STRETCHES, "stretches"),
        Of("cardio", "cardio_activity", Shaper.ACTIVITIES, "activities"),
        Of("weight", "exercise", EXERCISES, "exercises"),
    )

    private fun stored(rows: Rows): JsonObject? =
        rows.db.sql.query("SELECT value FROM settings WHERE store = '$STORE' AND key = '$KEY'") { it.text(0)!! }.singleOrNull()?.let { runCatching { Shaper.parse(it) }.getOrNull() }

    /** Before the first round: what a catalog from a relay has that the app doesn't come with becomes a record. */
    fun take(rows: Rows, catalog: Engine.Catalog) {
        val stored = stored(rows) ?: return
        for (l in LISTS) for (e in stored.obj(l.name)?.list(l.list).orEmpty()) {
            val id = e.str("id")?.let(Shapes::usable) ?: continue
            // The person's own copy says more than the catalog's.
            if (rows.byAppId(l.type, id) != null) continue
            val at = Placed(l.part, id, null, null, e.toString())
            val mine = runCatching { Shaper.bodyOf(l.type, at) }.getOrNull() ?: continue
            val ours = catalog.builtIn(l.type, id)?.let { Shaper.bodyOf(l.type, at.copy(json = it)) }
            if (ours != null && (mine.keys + ours.keys).all { Mapping.same(it, mine[it], ours[it]) }) continue
            rows.insert(l.type, at)
            rows.set(l.part, id, "state" to LocalDb.PHONE_ONLY)
        }
    }

    /** Lets the app see them as they are now. */
    fun show(rows: Rows) {
        val was = stored(rows)
        val now = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>(was.orEmpty())
        for (l in LISTS) {
            // Exercises are in the app's own list already.
            val all = if (l.part == EXERCISES) emptyList() else rows.find("part = ? AND state <> '${LocalDb.DELETED}' ORDER BY position", l.part).map { Shaper.parse(it.json) }
            if (all.isEmpty()) { if (l.name in now) now[l.name] = JsonNull } else now[l.name] = JsonObject(was?.obj(l.name).orEmpty() + (l.list to JsonArray(all)))
        }
        val next = JsonObject(now)
        if (next == (was ?: JsonObject(emptyMap()))) return
        rows.db.sql.exec("INSERT OR REPLACE INTO settings (store, key, kind, value) VALUES ('$STORE', '$KEY', 'string', ?)", next.toString())
        rows.touchStore(STORE)
    }
}

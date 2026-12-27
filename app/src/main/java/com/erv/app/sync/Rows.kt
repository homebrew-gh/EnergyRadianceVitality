package com.erv.app.sync

import com.erv.app.local.LocalDb
import com.erv.app.local.LocalStores
import com.erv.app.local.RawJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
internal fun JsonObject.list(key: String): List<JsonObject> = (this[key] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

/** One of the server's files, as a record lists it. */
internal class ServerFile(val id: String, val role: String, val appId: String?, val hash: String?, val count: Long, val addedAt: Long?, val preview: JsonArray?, val json: JsonObject) {
    val stored get() = json.str("status") != "missing" && hash != null
    /** The server said that its copy can't be read. */
    val damaged get() = "damaged" in json
    companion object {
        fun of(o: JsonObject) = ServerFile(
            o.str("id")!!, o.str("role")!!, o.str("app_id"), o.str("content_sha256"), o.long("item_count") ?: 0, Mapping.epochOf(o["added_utc"]), o["preview"] as? JsonArray, o,
        )
        fun listOf(files: JsonArray?): List<ServerFile> = files.orEmpty().filterIsInstance<JsonObject>().map(::of)
    }
}

/** A row of `records` with what sync knows of it. */
internal class Row(
    val part: String, val id: String, val type: String, val date: String?, val mapKey: String?, val json: String,
    val state: String, val ask: Int, val serverId: String?, val version: Long?, val base: JsonObject?, val sent: JsonObject?,
    val theirs: JsonObject?, val files: List<ServerFile>, val filesKnown: Boolean, val derived: JsonObject?, val runId: String?,
    val changedAt: Long, val note: String?,
) {
    val placed get() = Placed(part, id, date, mapKey, json)
    val alive get() = state != LocalDb.DELETED
    val body: JsonObject by lazy { Shaper.bodyOf(type, placed) }
}

/** What sync reads and writes in the phone's database. Inside a transaction. */
internal class Rows(val db: LocalDb, private val touched: LocalStores.Touched, private val now: Long) {
    private val sql get() = db.sql

    fun find(where: String, vararg args: Any?): List<Row> = sql.query("SELECT part, app_id FROM records WHERE $where", *args) { it.text(0)!! to it.text(1)!! }.map { (p, i) -> get(p, i)!! }

    fun get(part: String, id: String): Row? {
        val small = "COALESCE(length(json), 0) + COALESCE(length(base_json), 0) + COALESCE(length(sent_json), 0) + COALESCE(length(server_json), 0) + COALESCE(length(files_json), 0) < 400000"
        fun text(column: String) = if (sql.query("SELECT 1 FROM records WHERE part = ? AND app_id = ? AND $column IS NOT NULL", part, id) { 1 }.isEmpty()) null else db.longText("records", column, "part = ? AND app_id = ?", part, id)
        val whole = sql.query("SELECT 1 FROM records WHERE part = ? AND app_id = ? AND $small", part, id) { 1 }.isNotEmpty()
        val big = if (whole) "json, base_json, sent_json, server_json, files_json" else "NULL, NULL, NULL, NULL, NULL"
        return sql.query(
            "SELECT type, date, map_key, state, ask, server_id, server_version, run_id, changed_at, note, derived_json, $big FROM records WHERE part = ? AND app_id = ?", part, id,
        ) { r ->
            val texts = (11..15).map { r.text(it) }
            RowText(r.text(0)!!, r.text(1), r.text(2), r.text(3)!!, r.long(4)!!.toInt(), r.text(5), r.long(6), r.text(7), r.long(8)!!, r.text(9), r.text(10), texts)
        }.singleOrNull()?.let { r ->
            val t = if (whole) r.texts else listOf("json", "base_json", "sent_json", "server_json", "files_json").map(::text)
            fun o(s: String?) = s?.takeIf { it != "null" }?.let(Shaper::parse)
            Row(
                part, id, r.type, r.date, r.mapKey, t[0]!!, r.state, r.ask, r.serverId, r.version, o(t[1]), o(t[2]), o(t[3]),
                t[4]?.let { ServerFile.listOf(kotlinx.serialization.json.Json.parseToJsonElement(it) as? JsonArray) }.orEmpty(), t[4] != null,
                o(r.derived), r.runId, r.changedAt, r.note,
            )
        }
    }

    private class RowText(
        val type: String, val date: String?, val mapKey: String?, val state: String, val ask: Int, val serverId: String?, val version: Long?, val runId: String?,
        val changedAt: Long, val note: String?, val derived: String?, val texts: List<String?>,
    )

    /** Sets columns of one row. */
    fun set(part: String, id: String, vararg to: Pair<String, Any?>) {
        sql.exec("UPDATE records SET ${to.joinToString(", ") { "${it.first} = ?" }} WHERE part = ? AND app_id = ?", *to.map { it.second }.toTypedArray(), part, id)
    }
    fun set(row: Row, vararg to: Pair<String, Any?>) = set(row.part, row.id, *to)

    fun byServerId(id: String): Row? = find("server_id = ? AND state <> '${LocalDb.COPY}'", id).firstOrNull()
    fun byAppId(type: String, id: String): Row? = find("type = ? AND app_id = ? AND state NOT IN ('${LocalDb.COPY}', '${LocalDb.UNREADABLE}') ORDER BY state = '${LocalDb.DELETED}'", type, id).firstOrNull()

    /** A new row for a record from the server. */
    fun insert(type: String, at: Placed) {
        val last = sql.query("SELECT COALESCE(max(position), 0) FROM records WHERE part = ?", at.part) { it.long(0)!! }.single()
        sql.exec(
            "INSERT INTO records (part, app_id, type, date, position, map_key, json, state, changed_at, run_id) VALUES (?, ?, ?, ?, ?, ?, ?, '${LocalDb.SAME}', ?, ?)",
            at.part, at.id, type, at.date, last + 1, at.mapKey, at.json, now, Shaper.runOf(at.json),
        )
        needPlace(at.part)
        touched.record(at.part, at.id)
    }

    /** The app's stored value for a list, which has to be there for the list to be shown. */
    private fun needPlace(part: String) {
        if (part.startsWith("erv_sync/")) return
        val (store, key) = part.split('/')
        if (sql.query("SELECT 1 FROM settings WHERE store = ? AND key = ?", store, key) { 1 }.isNotEmpty()) return
        val inside = part.split('/').getOrNull(2)
        sql.exec("INSERT INTO settings (store, key, kind, value) VALUES (?, ?, 'records', ?)", store, key, if (part in SINGLE) "" else if (inside != null) "{}" else "[]")
        touched.store(store)
    }

    /** A value that was one record is gone with it. */
    private fun leavePlace(part: String) {
        if (part !in SINGLE || sql.query("SELECT 1 FROM records WHERE part = ? AND state <> '${LocalDb.DELETED}'", part) { 1 }.isNotEmpty()) return
        val (store, key) = part.split('/')
        sql.exec("DELETE FROM settings WHERE store = ? AND key = ?", store, key)
    }

    /** Puts a new text, day or list in a row. What the server knows of it stays. */
    fun rewrite(row: Row, at: Placed) {
        if (at.part != row.part) {
            sql.exec("DELETE FROM records WHERE part = ? AND app_id = ? AND state = '${LocalDb.DELETED}'", at.part, at.id)
            sql.exec("UPDATE records SET part = ? WHERE part = ? AND app_id = ?", at.part, row.part, row.id)
            sql.exec("UPDATE details SET part = ? WHERE part = ? AND app_id = ? AND app_id <> ''", at.part, row.part, row.id)
            needPlace(at.part)
            leavePlace(row.part)
            touched.record(row.part, row.id)
        }
        set(at.part, at.id, "json" to at.json, "date" to at.date, "map_key" to at.mapKey, "run_id" to Shaper.runOf(at.json))
        touched.record(at.part, at.id)
    }

    /** Takes a record off the phone, with nothing left to tell the server. */
    fun drop(row: Row) {
        sql.exec("DELETE FROM records WHERE part = ? AND app_id = ?", row.part, row.id)
        sql.exec("DELETE FROM details WHERE part = ? AND app_id = ? AND app_id <> ''", row.part, row.id)
        if (row.type == "body_day" && row.alive) for (id in Shaper.photosOf(row.json).keys) db.deletePhoto(id)
        leavePlace(row.part)
        touched.record(row.part, row.id)
    }

    // --- detail ---

    /** Recordings of a record, or a body day's photos: what the phone knows of, here or on the server. */
    fun recordings(row: Row): List<LocalDb.Detail> = when (row.type) {
        "body_day" -> if (!row.alive) emptyList() else Shaper.photosOf(row.json).keys.let { ids -> db.details(LocalDb.PHOTO_PART).filter { it.role == LocalDb.PHOTO && it.item in ids } }
        else -> sql.query("SELECT role, content_sha256, item_count, on_phone FROM details WHERE part = ? AND app_id = ? AND role IN ('gps', 'heart_rate')", row.part, row.id) {
            LocalDb.Detail(row.part, row.id, it.text(0)!!, it.text(1)!!, it.long(2)!!, "", it.long(3) == 1L)
        }
    }

    fun addDetail(part: String, id: String, role: String, hash: String, count: Long, item: String = "", confirmed: Boolean = true) {
        sql.exec(
            "INSERT OR IGNORE INTO details (part, app_id, role, content_sha256, item_count, item_id, on_phone, confirmed_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            part, id, role, hash, count, item, if (db.details.has(hash)) 1 else 0, if (confirmed) now else null,
        )
    }

    fun removeDetail(d: LocalDb.Detail) {
        sql.exec("DELETE FROM details WHERE part = ? AND app_id = ? AND role = ? AND content_sha256 = ? AND item_id = ?", d.part, d.id, d.role, d.hash, d.item.orEmpty())
        touched.record(d.part, d.id)
    }

    // --- versions not chosen ---

    /** Puts [json] with its recordings aside for a year. [side]: whose it was. */
    fun keep(type: String, at: Placed, side: String, why: String, details: List<LocalDb.Detail> = emptyList()) {
        sql.exec("INSERT INTO kept_versions (type, app_id, part, date, map_key, json, side, why, at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", type, at.id, at.part, at.date, at.mapKey, at.json, side, why, now)
        val id = sql.query("SELECT max(id) FROM kept_versions") { it.long(0)!! }.single().toString()
        for (d in details) if (d.onPhone) addDetail(KEPT, id, d.role, d.hash, d.count, d.item.orEmpty(), confirmed = false)
    }
    fun keepMine(row: Row, why: String) { if (row.alive) keep(row.type, row.placed, "phone", why, recordings(row)) }

    fun forgetKept(id: Long) {
        sql.exec("DELETE FROM kept_versions WHERE id = ?", id)
        sql.exec("DELETE FROM details WHERE part = '$KEPT' AND app_id = ?", id.toString())
    }
    fun forgetOldKept() = sql.query("SELECT id FROM kept_versions WHERE at < ?", now - YEAR) { it.long(0)!! }.forEach(::forgetKept)

    fun touch(part: String, id: String) = touched.record(part, id)
    fun touchStore(name: String) = touched.store(name)

    companion object {
        private val SINGLE = setOf("erv_fasting/active_session_json_v1", "erv_prefs/training_profile_json_v1", "erv_prefs/coach_review_json_v1")
        const val KEPT = "erv_sync/kept"
        const val UNREADABLE_PART = "erv_sync/unreadable"
        const val YEAR = 366L * 86_400
    }
}

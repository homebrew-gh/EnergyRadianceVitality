package com.erv.app.local

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.erv.app.data.UNREADABLE_STATE_BACKUP_SUFFIX
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * The phone's database (SCHEMA §9.1). What the app calls a store is a set of named values here, as
 * before; the values that hold lists are kept as one row per record, with recordings in [details].
 *
 * Every write takes the store as it was and as it should be, and touches only the rows that differ.
 */
class LocalDb(internal val sql: Sql, internal val details: DetailFiles, private val now: () -> Long = { System.currentTimeMillis() / 1000 }) {

    init {
        sql.transaction {
            val version = sql.query("PRAGMA user_version") { it.long(0) }.single() ?: 0
            check(version <= VERSION) { "the database was written by a newer version of ERV" }
            if (version == 0L) SCHEMA.forEach { sql.exec(it) }
            if (version < 2L) {
                FOR_SYNC.forEach { sql.exec(it) }
                noteRuns()
            }
            if (version != VERSION) sql.exec("PRAGMA user_version = $VERSION")
        }
    }

    /** Which run each session was part of, for sessions stored before the column was there. */
    private fun noteRuns() {
        for ((part, id) in sql.query("SELECT part, app_id FROM records WHERE instr(json, '\"workoutLink\"') > 0") { it.text(0)!! to it.text(1)!! }) {
            runOf(longText("records", "json", "part = ? AND app_id = ?", part, id))?.let { sql.exec("UPDATE records SET run_id = ? WHERE part = ? AND app_id = ?", it, part, id) }
        }
    }

    private fun runOf(json: String): String? {
        val link = RawJson.fields(json).lastOrNull { it.key == "workoutLink" }?.takeIf { json[it.start] == '{' } ?: return null
        val run = RawJson.fields(json, link.start).lastOrNull { it.key == "sessionId" }?.takeIf { json[it.start] == '"' } ?: return null
        return Shapes.usable(RawJson.unquote(json.substring(run.start, run.end)))
    }

    // --- facts about the database itself ---

    fun fact(key: String): String? = sql.query("SELECT value FROM facts WHERE key = ?", key) { it.text(0) }.singleOrNull()
    fun setFact(key: String, value: String?) {
        if (value == null) sql.exec("DELETE FROM facts WHERE key = ?", key)
        else sql.exec("INSERT OR REPLACE INTO facts (key, value) VALUES (?, ?)", key, value)
    }

    // --- reading ---

    /**
     * Every value of [store], put together as the app's repositories know it. With [old], the store as
     * it was before only the records in [changed] changed, the others are taken from it.
     */
    fun load(store: String, old: Preferences? = null, changed: Set<Pair<String, String>> = emptySet()): Preferences {
        val was = old?.asMap().orEmpty().mapKeys { it.key.name }
        val out = mutablePreferencesOf()
        val rows = sql.query("SELECT key, kind FROM settings WHERE store = ? ORDER BY key", store) { it.text(0)!! to it.text(1)!! }
        for ((key, kind) in rows) {
            val value = longText("settings", "value", "store = ? AND key = ?", store, key)
            out.put(key, kind, if (kind == RECORDS) join(store, key, value, was[key] as? String, changed) else value)
        }
        return out.toPreferences()
    }

    private fun join(store: String, key: String, rest: String, old: String?, changed: Set<Pair<String, String>>): String {
        val parts = Shapes.byPlace.getValue("$store/$key")
        val before = old?.let { Splitter.split(parts, it) }
        val had = before?.items.orEmpty().associateBy { it.part.name to it.id }
        val items = parts.flatMap { part ->
            val recordings = details(part.name).groupBy { it.id }
            sql.query(
                "SELECT app_id, date, map_key, length(json), substr(json, 1, $PIECE), position FROM records WHERE part = ? AND state NOT IN ('$DELETED', '$UNREADABLE') ORDER BY position, app_id",
                part.name,
            ) { r -> Row(r.text(0)!!, r.text(1), r.text(2), r.long(3)!!, r.text(4)!!) }.map { r ->
                had[part.name to r.id]?.takeIf { (part.name to r.id) !in changed }?.let { return@map JoinItem(part, r.id, r.date, before!!.raw(it), r.key) }
                val json = if (r.length <= PIECE) r.json else longText("records", "json", "part = ? AND app_id = ?", part.name, r.id)
                val texts = recordings[r.id].orEmpty().filter { it.role != PHOTO }
                    .mapNotNull { d -> details.readText(d.hash)?.let { d.role to it } }.toMap()
                JoinItem(part, r.id, r.date, Recordings.putBack(part.type, json, texts), r.key)
            }
        }
        return Splitter.join(parts, rest, items)
    }

    private class Row(val id: String, val date: String?, val key: String?, val length: Long, val json: String)

    class Detail(val part: String, val id: String, val role: String, val hash: String, val count: Long, val item: String?, val onPhone: Boolean)

    fun details(part: String): List<Detail> = detailRows("WHERE part = ?", part)
    fun allDetails(): List<Detail> = detailRows("")

    private fun detailRows(where: String, vararg args: Any?): List<Detail> = sql.query(
        "SELECT part, app_id, role, content_sha256, item_count, item_id, on_phone FROM details $where", *args,
    ) { Detail(it.text(0)!!, it.text(1)!!, it.text(2)!!, it.text(3)!!, it.long(4)!!, it.text(5), it.long(6) == 1L) }

    /** How many records of each type there are. One that is in two lists counts once, and a workout's parts name their run. */
    fun counts(): Map<String, Long> = sql.query(
        "SELECT type, count(DISTINCT app_id) FROM (SELECT type, app_id FROM records WHERE state NOT IN ('$DELETED', '$UNREADABLE') " +
            "UNION ALL SELECT 'workout_run', run_id FROM records WHERE run_id IS NOT NULL AND state NOT IN ('$DELETED', '$UNREADABLE')) GROUP BY type ORDER BY type"
    ) { it.text(0)!! to it.long(1)!! }.toMap()

    /** Android can't hand over a row of more than about 2 MB, so a long text is read in pieces. */
    internal fun longText(table: String, column: String, where: String, vararg args: Any?): String {
        val out = StringBuilder()
        var from = 1
        while (true) {
            val piece = sql.query("SELECT substr($column, $from, $PIECE) FROM $table WHERE $where", *args) { it.text(0)!! }.single()
            out.append(piece)
            // SQLite counts whole characters, Kotlin counts an emoji as two.
            if (piece.codePointCount(0, piece.length) < PIECE) return out.toString()
            from += PIECE
        }
    }

    // --- writing (inside a transaction) ---

    /** Stores [new] over [old], the values of [store] as last read or written. */
    fun save(store: String, old: Preferences, new: Preferences) {
        val before = old.asMap().mapKeys { it.key.name }
        val after = new.asMap().mapKeys { it.key.name }
        for ((key, value) in after) {
            val was = before[key]
            if (was == value) continue
            val parts = Shapes.byPlace["$store/$key"]
            val next = (value as? String)?.let { text -> parts?.let { Splitter.split(it, text) } }
            val last = (was as? String)?.let { text -> parts?.let { Splitter.split(it, text) } }
            // The app could not read this value and has put a copy aside: its records are in the
            // copy, and nobody deleted them.
            val setAside = after.keys.any { it !in before && it.startsWith(key + UNREADABLE_STATE_BACKUP_SUFFIX) }
            if (next == null) {
                last?.let { removeAll(it, deleted = false) }
                putSetting(store, key, kindOf(value), encode(value))
            } else {
                if (last == null || last.rest != next.rest) putSetting(store, key, RECORDS, next.rest)
                saveRecords(last, next, keepsUnknown = store != "erv_prefs", deleted = !setAside)
            }
        }
        for (key in before.keys - after.keys) {
            val parts = Shapes.byPlace["$store/$key"]
            (before[key] as? String)?.let { text -> parts?.let { Splitter.split(it, text) } }?.let { removeAll(it, deleted = true) }
            sql.exec("DELETE FROM settings WHERE store = ? AND key = ?", store, key)
        }
    }

    private fun removeAll(split: Split, deleted: Boolean) = split.items.forEach { remove(it.part.name, it.id, deleted) }

    private fun saveRecords(old: Split?, new: Split, keepsUnknown: Boolean, deleted: Boolean) {
        val before = old?.items.orEmpty().associateByTo(HashMap()) { it.part to it.id }
        for (item in new.items) {
            val was = before.remove(item.part to item.id)
            val same = was != null && was.end - was.start == item.end - item.start &&
                old!!.text.regionMatches(was.start, new.text, item.start, item.end - item.start)
            if (same) {
                if (was!!.position != item.position || was.date != item.date) {
                    sql.exec("UPDATE records SET position = ?, date = ? WHERE part = ? AND app_id = ?", item.position, item.date, item.part.name, item.id)
                }
            } else {
                put(item, new.raw(item), was != null, keepsUnknown)
            }
        }
        for (gone in before.values) remove(gone.part.name, gone.id, deleted)
    }

    private fun put(item: SplitItem, raw: String, known: Boolean, keepsUnknown: Boolean) {
        val part = item.part.name
        val light = Recordings.takeOut(item.part.type, raw)
        val state = sql.query("SELECT state FROM records WHERE part = ? AND app_id = ?", part, item.id) { it.text(0)!! }.singleOrNull()
        val stored = if (known && state != null) longText("records", "json", "part = ? AND app_id = ?", part, item.id) else null
        val json = if (stored == null || !keepsUnknown) light.json else withUnknownFields(stored, light.json)
        if (state == null) {
            sql.exec(
                "INSERT INTO records (part, app_id, type, date, position, map_key, json, state, changed_at) VALUES (?, ?, ?, ?, ?, ?, ?, '$PHONE_ONLY', ?)",
                part, item.id, item.part.type, item.date, item.position, item.key, json, now(),
            )
            // It moved here from another of the app's lists, such as a fast that ended: still the same record.
            sql.query("SELECT part FROM records WHERE type = ? AND app_id = ? AND part <> ? AND state = '$DELETED'", item.part.type, item.id, part) { it.text(0)!! }.firstOrNull()?.let {
                handOver(it, part, item.id)
            }
        } else {
            sql.exec("UPDATE records SET date = ?, position = ?, map_key = ? WHERE part = ? AND app_id = ?", item.date, item.position, item.key, part, item.id)
            if (json != stored) {
                if (stored != null) keepWhatCame(part, item.id)
                sql.exec("UPDATE records SET json = ?, state = $AFTER_EDIT, note = $NOTE_AFTER_EDIT, changed_at = ? WHERE part = ? AND app_id = ?", json, now(), part, item.id)
            }
        }
        if (Recordings.linked(item.part.type)) sql.exec("UPDATE records SET run_id = ? WHERE part = ? AND app_id = ?", runOf(json), part, item.id)
        if (Recordings.holds(item.part.type)) {
            val have = detailRows("WHERE part = ? AND app_id = ?", part, item.id).filter { it.role != PHOTO }
            val want = light.recordings.associateBy { sha256(it.text) to it.role }
            for ((id, recording) in want) {
                details.writeText(id.first, recording.text)
                putDetail(part, item.id, recording.role, id.first, recording.count.toLong(), null)
            }
            // One whose file isn't here was never shown to the app, so it can't have been removed by it.
            for (d in have) if ((d.hash to d.role) !in want && details.has(d.hash)) {
                deleteDetail(d)
                sql.exec("UPDATE records SET state = $AFTER_EDIT, note = $NOTE_AFTER_EDIT, changed_at = ? WHERE part = ? AND app_id = ?", now(), part, item.id)
            }
            if (want.keys.any { (hash, role) -> have.none { it.hash == hash && it.role == role } }) {
                sql.exec("UPDATE records SET state = $AFTER_EDIT, note = $NOTE_AFTER_EDIT, changed_at = ? WHERE part = ? AND app_id = ?", now(), part, item.id)
            }
        }
    }

    /**
     * A screen that was open when a change came in from the server may be saving what it showed
     * before it. So what came in is put aside, if it is no more than a day old.
     */
    private fun keepWhatCame(part: String, id: String) {
        val came = sql.query("SELECT came_at FROM records WHERE part = ? AND app_id = ?", part, id) { it.long(0) }.singleOrNull() ?: return
        sql.exec("UPDATE records SET came_at = NULL WHERE part = ? AND app_id = ?", part, id)
        if (now() - came > 86_400) return
        sql.exec(
            "INSERT INTO kept_versions (type, app_id, part, date, map_key, json, side, why, at) SELECT type, app_id, part, date, map_key, json, 'server', 'written_over', ? FROM records WHERE part = ? AND app_id = ?",
            now(), part, id,
        )
        sql.exec(
            "INSERT OR IGNORE INTO details (part, app_id, role, content_sha256, item_count, item_id, on_phone) SELECT 'erv_sync/kept', (SELECT max(id) FROM kept_versions), role, content_sha256, item_count, item_id, on_phone FROM details WHERE part = ? AND app_id = ? AND on_phone = 1",
            part, id,
        )
    }

    /** What the server knows of a record goes with it when it moves to another of the app's lists. */
    private fun handOver(from: String, to: String, id: String) {
        val known = sql.query("SELECT 1 FROM records WHERE part = ? AND app_id = ? AND server_id IS NOT NULL", to, id) { 1 }.isNotEmpty()
        if (!known) {
            sql.exec(
                "UPDATE records SET " + SERVER_SIDE.joinToString(", ") { "$it = (SELECT o.$it FROM records o WHERE o.part = ? AND o.app_id = ?)" } + " WHERE part = ? AND app_id = ?",
                *SERVER_SIDE.flatMap { listOf(from, id) }.toTypedArray(), to, id,
            )
            sql.exec("UPDATE records SET state = $AFTER_EDIT, note = $NOTE_AFTER_EDIT, changed_at = ? WHERE part = ? AND app_id = ?", now(), to, id)
        }
        sql.exec("DELETE FROM records WHERE part = ? AND app_id = ?", from, id)
    }

    private fun remove(part: String, id: String, deleted: Boolean) {
        val type = Shapes.byName[part]?.type
        val twin = if (!deleted) null else sql.query(
            "SELECT part FROM records WHERE type = ? AND app_id = ? AND part <> ? AND part NOT LIKE 'erv_sync/%' AND state NOT IN ('$DELETED', '$UNREADABLE')", type, id, part,
        ) { it.text(0)!! }.firstOrNull()
        // The mark stays, without the content, so the server can be told once there is one.
        if (twin != null) handOver(part, twin, id)
        // A newer coach review takes the last one's place; nobody deleted that.
        else if (deleted && type != "coach_review") sql.exec("UPDATE records SET state = '$DELETED', note = NULL, ask = 0, json = '{}', changed_at = ? WHERE part = ? AND app_id = ?", now(), part, id)
        else sql.exec("DELETE FROM records WHERE part = ? AND app_id = ?", part, id)
        sql.exec("DELETE FROM details WHERE part = ? AND app_id = ? AND role <> '$PHOTO'", part, id)
    }

    fun putDetail(part: String, id: String, role: String, hash: String, count: Long, item: String?) = sql.exec(
        "INSERT OR IGNORE INTO details (part, app_id, role, content_sha256, item_count, item_id, on_phone) VALUES (?, ?, ?, ?, ?, ?, 1)",
        part, id, role, hash, count, item.orEmpty(),
    )

    private fun deleteDetail(d: Detail) =
        sql.exec("DELETE FROM details WHERE part = ? AND app_id = ? AND role = ? AND content_sha256 = ? AND item_id = ?", d.part, d.id, d.role, d.hash, d.item)

    private fun putSetting(store: String, key: String, kind: String, value: String) =
        sql.exec("INSERT OR REPLACE INTO settings (store, key, kind, value) VALUES (?, ?, ?, ?)", store, key, kind, value)

    // --- photos ---

    /** Photo ids and the hash each is filed under. */
    fun photos(): Map<String, String> = sql.query("SELECT item_id, content_sha256 FROM details WHERE part = '$PHOTO_PART' AND role = '$PHOTO'") { it.text(0)!! to it.text(1)!! }.toMap()
    fun putPhoto(id: String, hash: String) = putDetail(PHOTO_PART, "", PHOTO, hash, 0, id)
    fun deletePhoto(id: String) = sql.exec("DELETE FROM details WHERE part = '$PHOTO_PART' AND role = '$PHOTO' AND item_id = ?", id)

    /** Removes files no record names: left by a stop half way, or of something since deleted. */
    fun sweepFiles() = details.keepOnly(allDetails().mapTo(HashSet()) { it.hash })

    // --- a workout in progress ---

    fun live(id: String): String? = sql.query("SELECT state_json FROM live WHERE id = ?", id) { it.text(0) }.singleOrNull()
    fun putLive(id: String, kind: String, json: String) =
        sql.exec("INSERT OR REPLACE INTO live (id, kind, state_json, updated_at) VALUES (?, ?, ?, ?)", id, kind, json, now())
    fun deleteLive(id: String) {
        sql.exec("DELETE FROM live WHERE id = ?", id)
        sql.exec("DELETE FROM live_samples WHERE live_id = ?", id)
    }
    fun samples(id: String): List<String> = sql.query("SELECT json FROM live_samples WHERE live_id = ? ORDER BY seq", id) { it.text(0)!! }
    fun addSample(id: String, seq: Long, json: String) = sql.exec("INSERT OR REPLACE INTO live_samples (live_id, seq, json) VALUES (?, ?, ?)", id, seq, json)

    /** Drops samples whose workout has ended; they are in its record by now. */
    fun dropFinishedSamples() {
        val draft = load("erv_prefs").asMap().any { it.key.name == "live_weight_workout_draft_json_v1" }
        val splitActiveRun = sql.query("SELECT value FROM settings WHERE store = 'erv_workouts' AND key = 'workout_active_run_state'") { it.text(0)!! }.singleOrNull()
        val hasSplitRun = !splitActiveRun.isNullOrBlank() && splitActiveRun.trimStart().startsWith('{')
        val library = sql.query("SELECT value FROM settings WHERE store = 'erv_workouts' AND key = 'workout_library_state' AND kind = '$RECORDS'") { it.text(0)!! }.singleOrNull()
        val hasLegacyRun = library != null && RawJson.fields(library).any { it.key == "activeRun" && library[it.start] == '{' }
        if (draft || hasSplitRun || hasLegacyRun || live(CARDIO_TIMER) != null) return
        sql.transaction { sql.exec("DELETE FROM live"); sql.exec("DELETE FROM live_samples") }
    }

    /** What was deleted here, as its list, its id and when. */
    fun deletedHere(): List<Triple<String, String, Long>> =
        sql.query("SELECT part, app_id, changed_at FROM records WHERE state = '$DELETED' AND part NOT LIKE 'erv_sync/%' ORDER BY part, app_id") { Triple(it.text(0)!!, it.text(1)!!, it.long(2)!!) }

    /** Versions put aside because of the server, for the export. */
    fun keptVersions(): List<JsonObject> = sql.query("SELECT id, type, app_id, part, date, side, why, at FROM kept_versions ORDER BY id") { r ->
        r.long(0)!! to listOf("type", "app_id", "list", "date", "side", "why").mapIndexed { i, k -> k to JsonPrimitive(r.text(i + 1)) }.toMap() + ("at" to JsonPrimitive(r.long(7)))
    }.map { (id, about) -> JsonObject(about + ("json" to JsonPrimitive(longText("kept_versions", "json", "id = ?", id)))) }

    /** Takes away the marks of deleted records too, for a person who deletes everything. */
    fun forgetDeleted() {
        sql.exec("DELETE FROM records WHERE state = '$DELETED' OR part LIKE 'erv_sync/%'")
        sql.exec("DELETE FROM details WHERE part LIKE 'erv_sync/%'")
        sql.exec("DELETE FROM kept_versions")
        setFact(CLEARING, null)
    }

    /**
     * Deleting everything has begun. If it is stopped half way, the marks it left are taken away the
     * next time ERV opens: connected later, they would delete the same records on the server.
     */
    fun startClearing() = setFact(CLEARING, "1")
    fun finishClearing() { if (fact(CLEARING) != null) sql.transaction { forgetDeleted() } }

    companion object {
        /** The [live] row of the cardio timer. */
        const val CARDIO_TIMER = "cardio"
        private const val CLEARING = "clearing"
        const val VERSION = 2L

        // --- a record's state (SCHEMA §9.1) ---
        /** The server was never told of it, or no longer has it. */
        const val PHONE_ONLY = "phone_only"
        /** The server has it as it is here. */
        const val SAME = "same"
        /** Changed here since the server had it. */
        const val CHANGED = "changed"
        const val DELETED = "deleted_here"
        /** Changed on both sides, or deleted on one: the person says. */
        const val NEEDS_CHOICE = "needs_choice"
        /** The server won't take it; `note` says why. Changing it tries again. */
        const val REFUSED = "refused"
        /** Someone deleted it on the server before this phone was connected. */
        const val DELETED_THERE = "deleted_there"
        /** One of the app's own entries, unchanged. Every device has it. */
        const val BUILT_IN = "built_in"
        /** A second place the app keeps the same record in. */
        const val COPY = "copy"
        /** From a newer version of ERV. Kept, and not shown. */
        const val UNREADABLE = "unreadable"

        /** The state after a change here, in SQL. */
        private const val AFTER_EDIT = "(CASE WHEN state IN ('$NEEDS_CHOICE', '$DELETED_THERE') THEN state WHEN server_json IS NOT NULL THEN '$NEEDS_CHOICE' WHEN server_id IS NOT NULL THEN '$CHANGED' ELSE '$PHONE_ONLY' END)"
        private const val NOTE_AFTER_EDIT = "(CASE WHEN state = '$NEEDS_CHOICE' THEN note END)"
        /** The columns that say what the server has. */
        private val SERVER_SIDE = listOf("server_id", "server_version", "base_json", "sent_json", "files_json", "server_json", "ask", "confirmed_at")

        const val PHOTO = "photo"
        internal const val PHOTO_PART = "erv_body_tracker/body_tracker_state/logs"
        private const val RECORDS = "records"
        private const val PIECE = 400_000

        internal val SCHEMA = listOf(
            "CREATE TABLE facts (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
            """CREATE TABLE settings (store TEXT NOT NULL, key TEXT NOT NULL, kind TEXT NOT NULL, value TEXT NOT NULL,
                 PRIMARY KEY (store, key))""",
            """CREATE TABLE records (
                 part TEXT NOT NULL, app_id TEXT NOT NULL, type TEXT NOT NULL, date TEXT, position INTEGER NOT NULL, map_key TEXT,
                 json TEXT NOT NULL, server_id TEXT, server_version INTEGER, base_json TEXT, state TEXT NOT NULL, sent_json TEXT,
                 changed_at INTEGER NOT NULL, confirmed_at INTEGER,
                 PRIMARY KEY (part, app_id))""",
            "CREATE INDEX idx_records_state ON records (state) WHERE state <> 'same'",
            """CREATE TABLE details (
                 part TEXT NOT NULL, app_id TEXT NOT NULL, role TEXT NOT NULL, content_sha256 TEXT NOT NULL, item_count INTEGER NOT NULL,
                 item_id TEXT NOT NULL DEFAULT '', on_phone INTEGER NOT NULL, confirmed_at INTEGER,
                 PRIMARY KEY (part, app_id, role, content_sha256, item_id))""",
            "CREATE TABLE live (id TEXT PRIMARY KEY, kind TEXT NOT NULL, state_json TEXT NOT NULL, updated_at INTEGER NOT NULL)",
            "CREATE TABLE live_samples (live_id TEXT NOT NULL, seq INTEGER NOT NULL, json TEXT NOT NULL, PRIMARY KEY (live_id, seq))",
        )

        private val FOR_SYNC = listOf(
            "ALTER TABLE records ADD COLUMN run_id TEXT",
            "ALTER TABLE records ADD COLUMN note TEXT",
            "ALTER TABLE records ADD COLUMN server_json TEXT",
            "ALTER TABLE records ADD COLUMN files_json TEXT",
            "ALTER TABLE records ADD COLUMN derived_json TEXT",
            "ALTER TABLE records ADD COLUMN ask INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE records ADD COLUMN seen INTEGER NOT NULL DEFAULT 0",
            "CREATE INDEX idx_records_server ON records (server_id) WHERE server_id IS NOT NULL",
            "CREATE INDEX idx_records_run ON records (run_id) WHERE run_id IS NOT NULL",
            "CREATE INDEX idx_records_id ON records (type, app_id)",
            // When a change made elsewhere was last put into this record here, until it is next edited.
            "ALTER TABLE records ADD COLUMN came_at INTEGER",
            "ALTER TABLE details ADD COLUMN loaded_at INTEGER",
            "CREATE INDEX idx_details_hash ON details (content_sha256)",
            """CREATE TABLE kept_versions (
                 id INTEGER PRIMARY KEY, type TEXT NOT NULL, app_id TEXT NOT NULL, part TEXT NOT NULL, date TEXT, map_key TEXT,
                 json TEXT NOT NULL, side TEXT NOT NULL, why TEXT NOT NULL, at INTEGER NOT NULL)""",
        )

        private fun kindOf(value: Any): String = when (value) {
            is Boolean -> "boolean"; is Int -> "int"; is Long -> "long"; is Float -> "float"; is Double -> "double"
            is Set<*> -> "string_set"; else -> "string"
        }

        private fun encode(value: Any): String =
            if (value is Set<*>) JsonArray(value.map { JsonPrimitive(it.toString()) }).toString() else value.toString()

        private fun MutablePreferences.put(key: String, kind: String, value: String) {
            when (kind) {
                "boolean" -> this[booleanPreferencesKey(key)] = value.toBoolean()
                "int" -> this[intPreferencesKey(key)] = value.toInt()
                "long" -> this[longPreferencesKey(key)] = value.toLong()
                "float" -> this[floatPreferencesKey(key)] = value.toFloat()
                "double" -> this[doublePreferencesKey(key)] = value.toDouble()
                "string_set" -> this[stringSetPreferencesKey(key)] = Json.parseToJsonElement(value).jsonArray.map { it.jsonPrimitive.content }.toSet()
                else -> this[stringPreferencesKey(key)] = value
            }
        }
    }
}

/** Fields the app leaves out when they are empty. One that is missing was cleared, not unknown. */
private val LEFT_OUT_WHEN_EMPTY = setOf("sessionSummaries", "done", "warmup", "heartRateExerciseSegments")

/** [new] with the fields of [old] that this version of the app doesn't know and so left out. */
internal fun withUnknownFields(old: String, new: String): String {
    if (old == new) return new
    val before = Json.parseToJsonElement(old)
    val after = Json.parseToJsonElement(new)
    val merged = merge(before, after)
    return when (merged) {
        after -> new
        before -> old
        else -> merged.toString()
    }
}

private fun merge(old: JsonElement, new: JsonElement): JsonElement = when {
    old is JsonObject && new is JsonObject -> {
        val out = new.mapValuesTo(LinkedHashMap()) { (k, v) -> old[k]?.let { merge(it, v) } ?: v }
        for ((k, v) in old) if (k !in new && k !in LEFT_OUT_WHEN_EMPTY) out[k] = v
        JsonObject(out)
    }
    old is JsonArray && new is JsonArray -> JsonArray(
        new.mapIndexed { i, v ->
            val id = (v as? JsonObject)?.get("id")
            val was = if (id != null) old.firstOrNull { (it as? JsonObject)?.get("id") == id } else old.getOrNull(i)?.takeIf { holdsAllOf(it, v) }
            was?.let { merge(it, v) } ?: v
        },
    )
    else -> new
}

/** True when [old] says everything [new] does: the same entry, perhaps with fields unknown here. */
private fun holdsAllOf(old: JsonElement, new: JsonElement): Boolean = when {
    old is JsonObject && new is JsonObject -> new.all { (k, v) -> old[k]?.let { holdsAllOf(it, v) } ?: false }
    old is JsonArray && new is JsonArray -> old.size == new.size && old.indices.all { holdsAllOf(old[it], new[it]) }
    else -> old == new
}

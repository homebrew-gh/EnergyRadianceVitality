package com.erv.app.local

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.erv.app.fullexport.ExportMetrics
import com.erv.app.fullexport.JsonScanResult
import com.erv.app.fullexport.JsonStreamScanner
import com.erv.app.fullexport.PreferencesFileVisitor
import com.erv.app.fullexport.readPreferencesFile
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/** What is wrong with the copy, in words for the person. Never says what the data is. */
class MoveException(message: String) : Exception(message)

/** The stores ERV kept its data in before it had a database. They are only ever read. */
class OldStores(private val filesDir: File) {
    val photosDir = File(filesDir, "body_tracker_photos")

    fun read(name: String): Preferences {
        val out = mutablePreferencesOf()
        val file = File(filesDir, "datastore/$name.preferences_pb")
        if (!file.exists()) return out
        FileInputStream(file).use { input ->
            readPreferencesFile(input.buffered(64 * 1024), object : PreferencesFileVisitor {
                override fun string(key: String, byteCount: Long, content: InputStream) {
                    out[stringPreferencesKey(key)] = content.readBytes().toString(Charsets.UTF_8)
                }
                override fun scalar(key: String, value: Any) {
                    when (value) {
                        is Boolean -> out[booleanPreferencesKey(key)] = value
                        is Int -> out[intPreferencesKey(key)] = value
                        is Long -> out[longPreferencesKey(key)] = value
                        is Float -> out[floatPreferencesKey(key)] = value
                        is Double -> out[doublePreferencesKey(key)] = value
                        is Set<*> -> out[stringSetPreferencesKey(key)] = value.map { it.toString() }.toSet()
                    }
                }
            })
        }
        return out.toPreferences()
    }

    /** A recording that is running lives partly in memory, so nothing moves until it is finished. */
    fun workoutInProgress(): Boolean {
        if (File(filesDir, "cardio_live_session.json").exists()) return true
        if (!read("erv_prefs")[stringPreferencesKey("live_weight_workout_draft_json_v1")].isNullOrBlank()) return true
        val workouts = read("erv_workouts")
        val splitRun = workouts[stringPreferencesKey("workout_active_run_state")]
        if (!splitRun.isNullOrBlank()) {
            val started = try {
                splitRun.startsWith("{") && RawJson.fields(splitRun).any { it.key == "startedAtEpochSeconds" && !splitRun.startsWith("null", it.start) }
            } catch (_: RawJsonException) {
                false
            }
            if (started) return true
        }
        val run = workouts[stringPreferencesKey("workout_library_state")] ?: return false
        return try {
            val active = RawJson.fields(run).lastOrNull { it.key == "activeRun" } ?: return false
            run[active.start] == '{' && RawJson.fields(run, active.start).any { it.key == "startedAtEpochSeconds" && !run.startsWith("null", it.start) }
        } catch (_: RawJsonException) {
            false
        }
    }
}

/**
 * Copies the old stores into [db], once, in one transaction: stopped anywhere, the next start begins
 * again. It reads everything back and compares before it counts as done (SCHEMA §10).
 */
class Move(private val db: LocalDb, private val old: OldStores, private val stores: List<String>, private val onProgress: (String) -> Unit = {}) {

    fun isDone(): Boolean = db.fact(DONE) != null

    fun run(nowEpochSeconds: Long) {
        if (isDone()) return
        db.sweepFiles()
        db.sql.transaction {
            val totals = sortedMapOf<String, Long>()
            for (store in stores) {
                onProgress(store)
                val before = old.read(store)
                db.save(store, mutablePreferencesOf(), before)
                compare(store, before, db.load(store), totals)
            }
            onProgress("photos")
            photos(totals)
            db.setFact("moved_counts", buildJsonObject { totals.forEach { (k, v) -> put(k, JsonPrimitive(v)) } }.toString())
            db.setFact(DONE, nowEpochSeconds.toString())
        }
    }

    private fun compare(store: String, before: Preferences, after: Preferences, totals: MutableMap<String, Long>) {
        val a = before.asMap().mapKeys { it.key.name }
        val b = after.asMap().mapKeys { it.key.name }
        if (a.keys != b.keys) throw MoveException("$store: a value is missing from the copy")
        for ((key, value) in a) {
            val copy = b.getValue(key)
            val metrics = ExportMetrics.byKey["$store/$key"]
            val counted = if (metrics != null && value is String) JsonStreamScanner(metrics).read(value) else null
            counted?.counts?.forEach { (k, v) -> totals.merge(k, v, Long::plus) }
            if (copy == value) continue
            // Only the order of days and empty lists may differ, so take both apart and compare.
            if (value !is String || copy !is String || !sameRecords("$store/$key", value, copy)) {
                throw MoveException("$store: a value came out different in the copy")
            }
            val again = metrics?.let { JsonStreamScanner(it).read(copy) }
            if (again?.counts != counted?.counts || again?.spans != counted?.spans) throw MoveException("$store: the copy counts differently")
        }
    }

    private fun sameRecords(place: String, x: String, y: String): Boolean {
        val parts = Shapes.byPlace[place] ?: return false
        val a = Splitter.split(parts, x) ?: return false
        val b = Splitter.split(parts, y) ?: return false
        if (a.items.size != b.items.size) return false
        val others = b.items.associateBy { it.part to it.id }
        for (item in a.items) {
            val other = others[item.part to item.id] ?: return false
            if (other.date != item.date || a.raw(item) != b.raw(other)) return false
        }
        // What is left of each: the same fields, and the same days with something else in them.
        return leftOf(a.rest) == leftOf(b.rest)
    }

    private fun leftOf(rest: String): Any {
        if (!rest.startsWith("{")) return rest
        return RawJson.fields(rest).associate { f ->
            val value = rest.substring(f.start, f.end)
            f.key to (if (value.startsWith("[")) RawJson.items(value).map { value.substring(it.start, it.end) }.sorted() else value)
        }.filterValues { it != emptyList<String>() }
    }

    private fun photos(totals: MutableMap<String, Long>) {
        val listed = old.photosDir.let { if (it.exists()) it.listFiles() ?: throw MoveException("the body photos could not be listed") else emptyArray() }
        val files = listed.filter { it.isFile }
        for (file in files) {
            val hash = FileInputStream(file).use { db.details.copyIn(it) }
            val again = FileInputStream(db.details.file(hash)).use { input -> sha256Of(input) }
            if (again != hash || db.details.file(hash).length() != file.length()) throw MoveException("a body photo came out different in the copy")
            db.putPhoto(file.name.removeSuffix(".jpg"), hash)
        }
        if (db.photos().size != files.size) throw MoveException("a body photo is missing from the copy")
        totals["photo_files"] = files.size.toLong()
    }

    private fun JsonStreamScanner.read(text: String): JsonScanResult {
        val bytes = text.toByteArray()
        write(bytes, 0, bytes.size)
        return finish()
    }

    companion object {
        const val DONE = "moved_at"
    }
}

internal fun sha256Of(input: InputStream): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val n = input.read(buffer)
        if (n < 0) return digest.digest().hex()
        digest.update(buffer, 0, n)
    }
}

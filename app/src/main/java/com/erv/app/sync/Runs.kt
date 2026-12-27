package com.erv.app.sync

import com.erv.app.local.LocalDb
import com.erv.app.local.Shapes
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A composed workout as one record, made from the links its sessions carry (SCHEMA §8.4). The app
 * has no such record of its own, so it is worked out here when a round starts, never while saving.
 */
internal object Runs {
    private const val LIBRARY = "erv_workouts/workout_library_state/workouts"

    fun derive(rows: Rows) {
        val db = rows.db
        val parts = db.sql.query("SELECT run_id, part, app_id FROM records WHERE run_id IS NOT NULL AND state <> '${LocalDb.DELETED}' AND part NOT LIKE 'erv_sync/%' ORDER BY run_id, date, position") {
            Triple(it.text(0)!!, it.text(1)!!, it.text(2)!!)
        }.groupBy({ it.first }, { it.second to it.third })
        // Reading every session each time would be slow: only runs whose sessions changed are looked at.
        for ((id, of) in parts) {
            val stamp = db.sql.query("SELECT count(*) || ':' || COALESCE(max(changed_at), 0) || ':' || group_concat(part || app_id || length(json)) FROM records WHERE run_id = ? AND state <> '${LocalDb.DELETED}' AND part NOT LIKE 'erv_sync/%'", id) { it.text(0) }.single()
            val run = rows.get(Shaper.RUNS, id)
            if (run?.derived?.str("stamp") == stamp && run?.alive == true) continue
            one(rows, id, of.mapNotNull { rows.get(it.first, it.second) }, run, stamp!!)
        }
        for (run in rows.find("part = '${Shaper.RUNS}' AND state <> '${LocalDb.DELETED}' AND derived_json IS NOT NULL")) {
            if (run.id in parts) continue
            // Its sessions were all deleted here. When the server took them away it takes the run too.
            val marks = db.sql.query("SELECT 1 FROM records WHERE run_id = ? AND state = '${LocalDb.DELETED}' LIMIT 1", run.id) { 1 }
            if (marks.isEmpty()) continue
            if (run.serverId == null) rows.drop(run)
            else {
                rows.set(run, "state" to LocalDb.DELETED, "json" to "{}", "note" to null)
                db.sql.exec("DELETE FROM details WHERE part = ? AND app_id = ?", run.part, run.id)
            }
        }
    }

    private fun one(rows: Rows, id: String, of: List<Row>, run: Row?, stamp: String) {
        if (of.isEmpty()) return
        val entries = of.map { it to Shaper.parse(it.json) }
        val link = entries.first().second.obj("workoutLink") ?: return
        fun times(vararg keys: String) = entries.mapNotNull { (_, e) -> keys.firstNotNullOfOrNull { e.long(it) }?.takeIf { it > 0 } }
        val workout = link.str("workoutId").orEmpty()
        val library = rows.get(LIBRARY, Shapes.usable(workout))?.takeIf { it.alive }?.let { Shaper.parse(it.json) }
        val heart = entries.mapNotNull { (_, e) -> e.obj("workoutLink")?.obj("sessionHeartRate") }.firstOrNull()
        val now = LinkedHashMap<String, JsonElement>()
        now["date"] = JsonPrimitive(of.mapNotNull { it.date }.minOrNull())
        now["workoutId"] = JsonPrimitive(workout)
        now["displayRef"] = JsonPrimitive(link.str("displayRef").orEmpty())
        times("startedAtEpochSeconds", "startEpochSeconds").minOrNull()?.let { now["startedAtEpochSeconds"] = JsonPrimitive(it) }
        times("finishedAtEpochSeconds", "endEpochSeconds").maxOrNull()?.let { now["finishedAtEpochSeconds"] = JsonPrimitive(it) }
        heart?.let { now["heartRate"] = JsonObject(it - "samples") }
        (library?.get("name"))?.let { now["workoutName"] = it }

        val derived = run?.derived
        val next = LinkedHashMap<String, JsonElement>(run?.takeIf { it.alive }?.let { Shaper.parse(it.json) } ?: mapOf("id" to JsonPrimitive(id)))
        // One that came from the server without having been worked out here: only what it lacks is added.
        for ((k, v) in now) if (if (run != null && derived == null) (next[k] ?: JsonNull) is JsonNull else derived?.get(k) != v) next[k] = v
        val text = JsonObject(next).toString()
        val note = JsonObject(now + ("stamp" to JsonPrimitive(stamp))).toString()
        if (run == null) {
            rows.insert("workout_run", Placed(Shaper.RUNS, id, null, null, text))
            rows.set(Shaper.RUNS, id, "state" to LocalDb.PHONE_ONLY)
        } else if (!run.alive || text != run.json) {
            rows.set(run, "json" to text, "state" to if (run.serverId == null) LocalDb.PHONE_ONLY else if (run.state == LocalDb.NEEDS_CHOICE) run.state else LocalDb.CHANGED)
        }
        rows.set(Shaper.RUNS, id, "derived_json" to note)

        // The longest recording is the run's; the others are of the same workout and stay too.
        val copies = rows.db.sql.query(
            "SELECT DISTINCT d.content_sha256, d.item_count FROM details d JOIN records r ON r.part = d.part AND r.app_id = d.app_id WHERE r.run_id = ? AND d.role = 'run_heart_rate' ORDER BY d.item_count DESC", id,
        ) { it.text(0)!! to it.long(1)!! }
        val had = rows.recordings(rows.get(Shaper.RUNS, id)!!).map { it.hash }.toSet()
        for ((hash, count) in copies) if (hash !in had) {
            rows.addDetail(Shaper.RUNS, id, "heart_rate", hash, count, confirmed = false)
            if (run?.serverId != null && run.files.none { it.hash == hash }) rows.set(Shaper.RUNS, id, "state" to LocalDb.CHANGED)
        }
    }

    /** The workout as it was when it was done, which goes with a run the phone makes. */
    fun snapshot(rows: Rows, run: Row): JsonObject? =
        Shaper.parse(run.json).str("workoutId")?.let { rows.get(LIBRARY, Shapes.usable(it)) }?.takeIf { it.alive }?.let { Shaper.parse(it.json) }
}

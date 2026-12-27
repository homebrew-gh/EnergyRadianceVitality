package com.erv.app.sync

import com.erv.app.local.LocalDb
import com.erv.app.local.LocalStores
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

/** What the person decides about records both sides changed, deleted or refused (SCHEMA §9.4, §9.6). Nothing here needs a connection. */
internal class Choices(private val stores: LocalStores, private val owner: String, private val catalog: Engine.Catalog, private val now: () -> Long = { System.currentTimeMillis() / 1000 }) {

    enum class Kind {
        /** Both changed the same thing. */
        CHANGED_BOTH,
        /** Deleted on the server, changed here. */
        GONE_THERE,
        /** Deleted here, changed on the server. */
        GONE_HERE,
    }

    /** One record to decide about. [mine] and [theirs] are bodies; a side that deleted it has none. */
    class Question(val part: String, val id: String, val type: String, val kind: Kind, val mine: JsonObject?, val theirs: JsonObject?, val differs: List<String>, val canKeepBoth: Boolean)

    private suspend fun <R> step(change: (Rows, Apply) -> R): R = stores.sync { db, touched ->
        val rows = Rows(db, touched, now())
        val apply = Apply(rows, Apply.Here(owner, catalog::has)).also { it.at = now() }
        change(rows, apply).also { apply.relink(); touched.stores.remove(Apply.REVIEWS_CHANGED) }
    }

    /** What things are called, for the ids inside a record. */
    suspend fun names(): Map<String, String> = stores.sync { db, _ ->
        db.sql.query("SELECT app_id, json FROM records WHERE type IN ('exercise', 'stretch', 'equipment', 'light_device', 'supplement', 'workout', 'program', 'weight_routine', 'cardio_routine', 'stretch_routine', 'light_routine', 'supplement_routine')") { it.text(0)!! to it.text(1)!! }
            .mapNotNull { (id, json) -> Shaper.parse(json).str("name")?.let { id to it } }.toMap()
    }

    suspend fun questions(): List<Question> = step { rows, _ ->
        rows.find("state = '${LocalDb.NEEDS_CHOICE}' OR note = '${Apply.GONE_HERE}' ORDER BY changed_at DESC").map { row ->
            val theirs = row.theirs?.let { Shaper.contentOf(row.type, it) }
            val kind = if (!row.alive) Kind.GONE_HERE else if (theirs == null) Kind.GONE_THERE else Kind.CHANGED_BOTH
            val mine = row.body.takeIf { row.alive }
            val seen = theirs?.let { t -> runCatching { Shaper.bodyOf(row.type, Shaper.place(row.type, row.id, t, null, { null }, catalog::has)) }.getOrDefault(t) }
            val differs = if (mine == null || seen == null) emptyList() else Merge.of(row.type, mine, row.base, seen, row.sent).clash.toList()
            Question(row.part, row.id, row.type, kind, mine, seen, differs, kind == Kind.CHANGED_BOTH && row.type in COPYABLE)
        }
    }

    suspend fun keepMine(part: String, id: String) = step { rows, apply ->
        val row = rows.get(part, id) ?: return@step
        val theirs = row.theirs
        when {
            !row.alive && theirs != null -> {
                keepTheirs(rows, row, theirs, "deleted_here")
                rows.set(row, "note" to null, "server_json" to null, "server_version" to theirs.long("version"))
            }
            theirs != null -> apply.record(theirs, choice = Apply.Choice.MINE)
            row.note == Apply.GONE_THERE -> startAnew(rows, row)
        }
    }

    suspend fun keepTheirs(part: String, id: String) = step { rows, apply ->
        val row = rows.get(part, id) ?: return@step
        val theirs = row.theirs
        when {
            !row.alive && theirs != null -> { rows.drop(row); apply.record(theirs) }
            theirs != null -> apply.record(theirs, choice = Apply.Choice.THEIRS)
            row.note == Apply.GONE_THERE -> { rows.keepMine(row, "deleted_there"); rows.drop(row) }
        }
    }

    /** The phone's version becomes a record of its own, and this one becomes the server's. */
    suspend fun keepBoth(part: String, id: String) = step { rows, apply ->
        val row = rows.get(part, id) ?: return@step
        val theirs = row.theirs ?: return@step
        check(row.type in COPYABLE)
        val copy = UUID.randomUUID().toString()
        rows.insert(row.type, row.placed.copy(id = copy, json = JsonObject(LinkedHashMap(Shaper.parse(row.json)).apply { put("id", JsonPrimitive(copy)) }).toString()))
        rows.set(row.part, copy, "state" to LocalDb.PHONE_ONLY, "ask" to Apply.UNKNOWN)
        for (d in rows.db.details(row.part)) if (d.id == row.id) rows.addDetail(row.part, copy, d.role, d.hash, d.count, confirmed = false)
        apply.record(theirs, choice = Apply.Choice.THEIRS)
        rows.db.sql.exec("DELETE FROM kept_versions WHERE id = (SELECT max(id) FROM kept_versions WHERE type = ? AND app_id = ? AND why = 'not_chosen')", row.type, row.id)
    }

    /** Records the server says were deleted there before this phone was connected. */
    suspend fun deletedThere(): List<Pair<Placed, String>> = step { rows, _ -> rows.find("state = '${LocalDb.DELETED_THERE}' ORDER BY date DESC").map { it.placed to it.type } }

    suspend fun sendAgain(part: String, id: String) = step { rows, _ -> rows.get(part, id)?.let { startAnew(rows, it) } }

    suspend fun agreeDeleted(part: String, id: String) = step { rows, _ ->
        rows.get(part, id)?.takeIf { it.state == LocalDb.DELETED_THERE }?.let { rows.keepMine(it, "deleted_there"); rows.drop(it) }
    }

    /** Records the server wouldn't take, with its words. */
    suspend fun refused(): List<Triple<Placed, String, String?>> = step { rows, _ -> rows.find("state = '${LocalDb.REFUSED}' ORDER BY changed_at DESC").map { Triple(it.placed, it.type, it.note) } }

    suspend fun tryAgain() = step { rows, _ ->
        for (row in rows.find("state = '${LocalDb.REFUSED}'")) rows.set(row, "state" to if (row.serverId == null) LocalDb.PHONE_ONLY else LocalDb.CHANGED, "note" to null)
        rows.db.sql.exec("UPDATE records SET note = NULL WHERE state = '${LocalDb.DELETED}' AND note IS NOT NULL AND note <> '${Apply.GONE_HERE}'")
    }

    // --- versions put aside ---

    class Kept(val id: Long, val type: String, val appId: String, val part: String, val date: String?, val json: String, val side: String, val why: String, val at: Long)

    suspend fun kept(): List<Kept> = step { rows, _ ->
        rows.db.sql.query("SELECT id, type, app_id, part, date, side, why, at FROM kept_versions ORDER BY at DESC, id DESC") { r ->
            listOf(r.long(0)!!.toString(), r.text(1), r.text(2), r.text(3), r.text(4), r.text(5), r.text(6), r.long(7)!!.toString())
        }.map { r -> Kept(r[0]!!.toLong(), r[1]!!, r[2]!!, r[3]!!, r[4], rows.db.longText("kept_versions", "json", "id = ?", r[0]!!.toLong()), r[5]!!, r[6]!!, r[7]!!.toLong()) }
    }

    /** Makes a version that was put aside the current one. The one it replaces is put aside in turn. */
    suspend fun putBack(id: Long) = step { rows, apply ->
        val k = rows.db.sql.query("SELECT type, app_id, part, date, map_key FROM kept_versions WHERE id = ?", id) { r -> (0..4).map { r.text(it) } }.singleOrNull() ?: return@step
        val at = Placed(k[2]!!, k[1]!!, k[3], k[4], rows.db.longText("kept_versions", "json", "id = ?", id))
        val details = rows.db.details(Rows.KEPT).filter { it.id == id.toString() }
        if (k[0] == SETTING) {
            Settings.write(rows, at.id, kotlinx.serialization.json.Json.parseToJsonElement(at.json))
            return@step rows.forgetKept(id)
        }
        val now = rows.byAppId(k[0]!!, at.id)
        if (now == null || !now.alive) {
            if (now != null) rows.rewrite(now, at) else rows.insert(k[0]!!, at)
            startAnew(rows, rows.get(at.part, at.id)!!)
        } else {
            rows.keepMine(now, "put_back")
            rows.rewrite(now, at)
        }
        for (d in details) {
            if (d.role == LocalDb.PHOTO) rows.addDetail(LocalDb.PHOTO_PART, "", LocalDb.PHOTO, d.hash, 0, d.item.orEmpty(), confirmed = false)
            else rows.addDetail(at.part, at.id, d.role, d.hash, d.count, confirmed = false)
        }
        rows.forgetKept(id)
        rows.set(at.part, at.id, "changed_at" to now())
        if (now?.alive == true && now.state != LocalDb.NEEDS_CHOICE) apply.settle(at.part, at.id)
    }

    /**
     * The same person's server was set up again: everything here is met by it as if it had never been
     * connected. Nothing leaves the phone.
     */
    suspend fun meetNewServer(also: (LocalDb) -> Unit) = step { rows, _ ->
        for (row in rows.find("server_json IS NOT NULL")) keepTheirs(rows, row, row.theirs!!, "not_chosen")
        rows.db.sql.exec(
            "UPDATE records SET server_id = NULL, server_version = NULL, base_json = NULL, sent_json = NULL, files_json = NULL, server_json = NULL, note = NULL, confirmed_at = NULL, ask = ${Apply.ASK}, " +
                "state = CASE WHEN state IN ('${LocalDb.SAME}', '${LocalDb.CHANGED}', '${LocalDb.REFUSED}', '${LocalDb.NEEDS_CHOICE}') THEN '${LocalDb.PHONE_ONLY}' ELSE state END WHERE state <> '${LocalDb.UNREADABLE}'",
        )
        rows.db.sql.exec("DELETE FROM records WHERE state = '${LocalDb.UNREADABLE}'")
        rows.db.sql.exec("UPDATE details SET confirmed_at = NULL")
        for (fact in listOf(Engine.CURSOR, Engine.REFILL, Engine.FIRST_DONE, Engine.ALL_THERE, Settings.BASE)) rows.db.setFact(fact, null)
        also(rows.db)
    }

    private fun keepTheirs(rows: Rows, row: Row, theirs: JsonObject, why: String) {
        runCatching { Shaper.place(row.type, row.id, Shaper.contentOf(row.type, theirs), null, { null }, catalog::has) }.getOrNull()?.let { rows.keep(row.type, it, "server", why) }
    }

    /** The server's record of it is gone: it goes there as a new one, because the person said so. */
    private fun startAnew(rows: Rows, row: Row) = rows.set(
        row, "state" to LocalDb.PHONE_ONLY, "ask" to Apply.SEND, "server_id" to null, "server_version" to null, "base_json" to null, "sent_json" to null,
        "files_json" to null, "server_json" to null, "note" to null, "changed_at" to now(),
    )

    companion object {
        const val SETTING = "setting"
        /** Two of these can stand side by side: what was done, and what the person made. Not a day, a profile or a mark. */
        val COPYABLE = setOf(
            "exercise", "weight_routine", "cardio_routine", "cardio_quick_launch", "cardio_activity", "workout", "program", "stretch_routine", "light_device", "light_routine",
            "supplement", "supplement_routine", "goal", "equipment", "weight_workout", "cardio_session", "stretch_session", "heat_cold_session", "light_session", "supplement_log", "standard_result",
        )
    }
}

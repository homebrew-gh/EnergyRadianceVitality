package com.erv.app.sync

import com.erv.app.local.LocalDb
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What the server says, taken into the phone's records (SCHEMA §9.3, §9.4, §9.6, §9.7). Everything
 * here happens inside one transaction and nothing waits for the network.
 */
internal class Apply(private val rows: Rows, private val here: Here) {
    /** What holds for this phone. */
    class Here(
        val owner: String,
        /** Whether an id is one of the app's own catalog entries. */
        val inCatalog: (type: String, id: String) -> Boolean,
        /** The phone went back to an older copy of its data: the server's is newer (§9.7). */
        val recovering: Boolean = false,
        /** Everything is being read again after the server went back in time. */
        val refilling: Long = 0,
    )

    private val db get() = rows.db
    private val runs = LinkedHashSet<String>()

    /** One record as the server has it now. [sent]: this is the answer to what the phone just sent. */
    fun record(r: JsonObject, sent: JsonObject? = null, choice: Choice? = null) {
        val type = r.str("type") ?: return
        if (type !in Mapping.PLURAL || r.str("owner_user_id") != here.owner) return
        val id = Shaper.appId(r)
        val known = rows.byServerId(r.str("id")!!)?.takeIf { it.state != LocalDb.UNREADABLE } ?: rows.byAppId(type, id)
        rows.find("part = '${Rows.UNREADABLE_PART}' AND server_id = ?", r.str("id")).forEach(rows::drop)
        // Another record of the server's with the same app id: the one the phone knows stays.
        if (known?.serverId != null && known.serverId != r.str("id") && known.state == LocalDb.SAME && r.str("external_id") == null) return
        val content = Shaper.contentOf(type, r)
        val place = try {
            Shaper.place(type, id, content, known?.takeIf { it.alive }?.json, ::runInfo, here.inCatalog)
        } catch (e: Exception) {
            if (e is NullPointerException) throw e
            return unreadable(type, id, r, known)
        }
        when {
            known == null -> add(type, place, r)
            !known.alive -> deletedHere(known, r, place)
            else -> meet(known, r, content, place, sent, choice)
        }
        if (type == "workout_run") runs += id else content.str("run_id")?.let(runs::add)
        if (type == "coach_review") rows.touchStore(REVIEWS_CHANGED)
    }

    private fun runInfo(id: String): RunInfo? = rows.get(Shaper.RUNS, id)?.takeIf { it.alive }?.let(::infoOf)
    private fun infoOf(run: Row): RunInfo = Shaper.parse(run.json).let { RunInfo(it.str("workoutId").orEmpty(), it.str("displayRef").orEmpty(), it.obj("heartRate")) }

    private fun fromServer(r: JsonObject): Array<Pair<String, Any?>> = arrayOf(
        "server_id" to r.str("id"), "server_version" to r.long("version"), "files_json" to (r["files"] as? JsonArray ?: JsonArray(emptyList())).toString(),
        "confirmed_at" to here.now, "seen" to here.refilling, "server_json" to null, "note" to null, "ask" to 0,
    )
    private val Here.now get() = this@Apply.at
    var at: Long = 0

    private fun add(type: String, place: Placed, r: JsonObject) {
        rows.insert(type, place)
        rows.set(place.part, place.id, *fromServer(r), "base_json" to Shaper.bodyOf(type, place).toString())
        val row = rows.get(place.part, place.id)!!
        files(row, emptyList(), ServerFile.listOf(r["files"] as? JsonArray), first = true)
    }

    private fun unreadable(type: String, id: String, r: JsonObject, known: Row?) {
        if (known != null) {
            // The phone's own copy stays as it is until this version of the app is updated.
            return
        }
        rows.insert(type, Placed(Rows.UNREADABLE_PART, "$type/$id", null, null, "{}"))
        rows.set(Rows.UNREADABLE_PART, "$type/$id", *fromServer(r), "state" to LocalDb.UNREADABLE, "server_json" to r.toString())
    }

    /** The phone deleted it, and the server still has it. */
    private fun deletedHere(row: Row, r: JsonObject, place: Placed) {
        val now = Shaper.bodyOf(row.type, place)
        val base = row.base
        val untouched = when {
            row.version != null && row.version == r.long("version") -> true
            base != null -> (now.keys + base.keys).all { Mapping.same(it, now[it], base[it]) || Mapping.same(it, now[it], row.sent?.get(it)) }
            // Its answer was lost, and it is still what was sent.
            row.sent != null -> now.all { (k, v) -> Mapping.blank(k, v) || Merge.near(k, row.sent[k], v) }
            else -> row.ask == LINKED
        }
        if (untouched) rows.set(row, *fromServer(r), "base_json" to now.toString(), "state" to LocalDb.DELETED)
        else rows.set(row, "server_id" to r.str("id"), "server_json" to r.toString(), "note" to GONE_HERE, "seen" to here.refilling)
    }

    /** Which version of what both sides changed is kept. */
    enum class Choice { MINE, THEIRS }

    private fun meet(row: Row, r: JsonObject, content: JsonObject, place: Placed, answerTo: JsonObject?, choice: Choice?) {
        val mine = row.body
        var theirs = Shaper.bodyOf(row.type, place)
        // The app sets these two on its own exercises whatever is saved, so the phone has no say in them.
        if (row.type == "exercise" && here.inCatalog(row.type, row.id)) theirs = JsonObject(theirs + CATALOG_FLAGS.associateWith { mine[it] ?: JsonNull }.filterValues { it !is JsonNull })
        val version = r.long("version") ?: 0
        val pairs = Mapping.pairs.getValue(row.type).map { it.field }.toSet()
        val wentBack = here.refilling > 0 && row.version != null && version < row.version
        val base = when {
            answerTo != null -> answerTo
            wentBack -> theirs
            row.base != null && row.serverId == r.str("id") -> row.base
            row.type == "workout_run" -> mine
            // One of the app's own, untouched here: whoever changed it is right.
            row.state == LocalDb.BUILT_IN -> mine
            // An import made it from this phone's own data, and nobody touched it since: what differs is newer here.
            row.ask == LINKED && Merge.changedAt(theirs) <= Merge.changedAt(mine) -> JsonObject(theirs.filterKeys { it in pairs || it in mine })
            row.ask == LINKED || here.recovering -> mine
            else -> null
        }
        var m = Merge.of(row.type, mine, base, theirs, row.sent)
        if (row.state == LocalDb.NEEDS_CHOICE && row.note == GONE_THERE) {
            // It was deleted there, and is back.
            rows.set(row, "note" to null)
        }
        if (m.clash.isNotEmpty() && choice != null) {
            if (choice == Choice.MINE) rows.keep(row.type, place, "server", "not_chosen") else rows.keepMine(row, "not_chosen")
            m = if (choice == Choice.MINE) Merged(m.mine + m.clash, m.theirs, emptySet()) else Merged(m.mine, m.theirs + m.clash, emptySet())
        }
        if (m.clash.isNotEmpty()) {
            rows.set(row, "state" to LocalDb.NEEDS_CHOICE, "server_id" to r.str("id"), "server_json" to r.toString(), "seen" to here.refilling, "note" to null)
            return
        }
        if (row.ask == LINKED && m.mine.any { !Mapping.blank(it, theirs[it]) && it !in Shaper.STAMPS }) rows.keep(row.type, place, "server", "replaced")
        var stored = row
        if (m.theirs.isNotEmpty()) {
            val lostHere = base === mine && row.type != "workout_run" && row.state != LocalDb.BUILT_IN || here.refilling > 0
            if (lostHere) rows.keepMine(row, if (here.recovering) "recovered" else "older")
            val fields = LinkedHashMap<String, JsonElement>(content)
            for (k in m.mine) mine[k].let { if (it == null) fields.remove(k) else fields[k] = it }
            val at = Shaper.place(row.type, row.id, JsonObject(fields), row.json, ::runInfo, here.inCatalog)
            rows.rewrite(row, at)
            rows.set(at.part, at.id, "came_at" to here.now)
            stored = rows.get(at.part, at.id)!!
        }
        // What both now agree on. A field the phone still has to send keeps the server's value here.
        val agreed = LinkedHashMap<String, JsonElement>(stored.body)
        for (k in m.mine) theirs[k].let { if (it == null) agreed.remove(k) else agreed[k] = it }
        val list = ServerFile.listOf(r["files"] as? JsonArray)
        rows.set(stored, *fromServer(r), "base_json" to JsonObject(agreed).toString(), "sent_json" to null)
        files(stored, if (row.serverId == r.str("id")) row.files else emptyList(), list, first = !row.filesKnown || row.serverId != r.str("id"))
        settle(stored.part, stored.id)
    }

    /** Works out whether anything of a record is still to be sent. */
    fun settle(part: String, id: String) {
        val row = rows.get(part, id) ?: return
        val base = row.base
        val same = base != null && (row.body.keys + base.keys).all { it in Shaper.STAMPS || Mapping.same(it, row.body[it], base[it]) } && !filesDiffer(row)
        rows.set(row, "state" to if (row.serverId == null) LocalDb.PHONE_ONLY else if (same) LocalDb.SAME else LocalDb.CHANGED)
        if (same) rows.set(row, "sent_json" to null)
    }

    private fun filesDiffer(row: Row): Boolean = toAdd(row).isNotEmpty() || toRemove(row).isNotEmpty()

    /** Recordings and photos the server doesn't have yet, that are here to be sent. */
    fun toAdd(row: Row): List<LocalDb.Detail> = rows.recordings(row).filter { d ->
        d.onPhone && row.files.none { it.role == d.role && it.hash == d.hash && !it.damaged } && (d.role != LocalDb.PHOTO || row.files.none { it.stored && it.appId == d.item })
    }

    /** The server's files the person took away here. */
    fun toRemove(row: Row): List<ServerFile> {
        if (Mapping.PLURAL[row.type] == null || row.type.startsWith("unified")) return emptyList()
        if (row.type == "body_day") return Shaper.photosOf(row.json).keys.let { ids -> row.files.filter { it.role == "photo" && (it.appId ?: it.id) !in ids && !twice(row, it) } }
        val mine = rows.recordings(row).map { it.role to it.hash }.toSet()
        return row.files.filter { it.stored && (it.role to it.hash) !in mine }
    }
    private fun twice(row: Row, f: ServerFile) = f.hash != null && rows.recordings(row).any { it.hash == f.hash }

    /** Brings the phone's list of recordings and photos in line with the server's, [was] being what the server had before. */
    private fun files(row: Row, was: List<ServerFile>, now: List<ServerFile>, first: Boolean) {
        fun key(f: ServerFile) = f.role to (if (f.role == "photo") f.appId ?: f.id else f.hash)
        val before = was.map(::key).toSet()
        val mine = rows.recordings(row)
        if (row.type == "body_day") {
            val photos = LinkedHashMap(Shaper.photosOf(row.json))
            for (f in now.filter { it.stored && key(it) !in before }) {
                val id = f.appId ?: f.id
                if (id in photos) { rows.addDetail(LocalDb.PHOTO_PART, "", LocalDb.PHOTO, f.hash!!, 0, id); continue }
                // The same picture under another of its names.
                if (mine.any { it.hash == f.hash }) continue
                photos[id] = f.addedAt
                rows.addDetail(LocalDb.PHOTO_PART, "", LocalDb.PHOTO, f.hash!!, 0, id)
            }
            if (here.refilling == 0L) for (f in was.filter { it.stored && now.none { n -> key(n) == key(it) } }) {
                val id = f.appId ?: f.id
                if (id !in photos) continue
                rows.keepMine(rows.get(row.part, row.id)!!, "photo_deleted")
                photos.remove(id)
                mine.filter { it.item == id }.forEach(rows::removeDetail)
            }
            if (photos != Shaper.photosOf(row.json)) rows.rewrite(row, row.placed.copy(json = Shaper.withPhotos(row.json, photos)))
        } else {
            for (f in now.filter { it.stored && key(it) !in before }) {
                // The phone has one of its own for this and never knew of the server's: both are kept.
                if (mine.none { it.role == f.role && it.hash == f.hash }) { rows.addDetail(row.part, row.id, f.role, f.hash!!, f.count); rows.touch(row.part, row.id) }
            }
            // Taken away somewhere else. After the server went back in time it is only missing, and is sent again.
            if (!first && here.refilling == 0L) for (f in was.filter { it.stored && now.none { n -> key(n) == key(it) } }) {
                val d = mine.firstOrNull { it.role == f.role && it.hash == f.hash } ?: continue
                rows.keepMine(row, "recording_deleted")
                rows.removeDetail(d)
            }
        }
        for (f in now.filter { it.stored }) {
            if (row.type == "body_day") db.sql.exec("UPDATE details SET confirmed_at = COALESCE(confirmed_at, ?) WHERE part = ? AND content_sha256 = ?", at, LocalDb.PHOTO_PART, f.hash)
            else db.sql.exec("UPDATE details SET confirmed_at = COALESCE(confirmed_at, ?) WHERE part = ? AND app_id = ? AND role = ? AND content_sha256 = ?", at, row.part, row.id, f.role, f.hash)
        }
    }

    /** The server no longer has the record with this id, because someone deleted it. */
    fun deleted(serverId: String) {
        rows.find("part = '${Rows.UNREADABLE_PART}' AND server_id = ?", serverId).forEach(rows::drop)
        val row = rows.byServerId(serverId) ?: return
        if (row.type == "coach_review") rows.touchStore(REVIEWS_CHANGED)
        when {
            !row.alive || row.note == GONE_HERE -> rows.drop(row)
            row.state == LocalDb.SAME || row.type == "workout_run" -> { rows.keepMine(row, "deleted_there"); rows.drop(row) }
            else -> rows.set(row, "state" to LocalDb.NEEDS_CHOICE, "server_json" to null, "note" to GONE_THERE)
        }
        row.runId?.let(runs::add)
    }

    // --- runs ---

    /** Puts what a run says in the sessions that were part of it, where the app looks for it. */
    fun relink() {
        for (id in runs) {
            val run = rows.get(Shaper.RUNS, id)?.takeIf { it.alive } ?: continue
            val info = infoOf(run)
            val heart = rows.recordings(run).filter { it.role == "heart_rate" }
            for (part in rows.find("run_id = ? AND part <> '${Shaper.RUNS}' AND state <> '${LocalDb.DELETED}'", id)) {
                val e = Shaper.parse(part.json)
                val link = e.obj("workoutLink") ?: continue
                val next = LinkedHashMap<String, JsonElement>(link)
                if (info.workoutId.isNotEmpty()) next["workoutId"] = JsonPrimitive(info.workoutId)
                if (info.displayRef.isNotEmpty()) next["displayRef"] = JsonPrimitive(info.displayRef)
                if (info.heartRate != null && link.obj("sessionHeartRate") == null) next["sessionHeartRate"] = info.heartRate
                if (JsonObject(next) != link) {
                    val c = Shaper.contentOf(part.type, JsonObject(part.body + ("extensions" to JsonObject(emptyMap()))))
                    val own = JsonObject(LinkedHashMap(e).apply { put("workoutLink", JsonObject(next)) })
                    val text = runCatching { Shaper.place(part.type, part.id, c, own.toString(), { info }, here.inCatalog) }.getOrNull()
                    // Only the link is taken from there: the rest of the entry isn't touched.
                    val placed = text?.let { Shaper.parse(it.json)["workoutLink"] } ?: JsonObject(next)
                    rows.rewrite(part, part.placed.copy(json = JsonObject(LinkedHashMap(e).apply { put("workoutLink", placed) }).toString()))
                }
                for (h in heart) {
                    val had = db.sql.query("SELECT 1 FROM details WHERE part = ? AND app_id = ? AND role = 'run_heart_rate' AND content_sha256 = ?", part.part, part.id, h.hash) { 1 }.isNotEmpty()
                    if (!had) { rows.addDetail(part.part, part.id, "run_heart_rate", h.hash, h.count); rows.touch(part.part, part.id) }
                    db.sql.exec("UPDATE details SET confirmed_at = (SELECT d.confirmed_at FROM details d WHERE d.part = ? AND d.app_id = ? AND d.content_sha256 = ?) WHERE part = ? AND app_id = ? AND content_sha256 = ?",
                        run.part, run.id, h.hash, part.part, part.id, h.hash)
                }
            }
        }
        runs.clear()
    }

    companion object {
        /** `ask`: nothing known; the server doesn't have it; the person wants it sent anyway; the server has it, as imported; it was changed there. */
        const val ASK = 0
        const val UNKNOWN = 1
        const val SEND = 2
        const val LINKED = 3
        const val LINKED_EDITED = 4

        /** `note` of a record that needs a choice. */
        const val GONE_THERE = "deleted_there"
        const val GONE_HERE = "deleted_here"

        /** Not a store: tells the caller to work out which review is shown. */
        const val REVIEWS_CHANGED = "coach reviews"

        private val CATALOG_FLAGS = listOf("hiit_capable", "time_per_set_capable")
    }
}

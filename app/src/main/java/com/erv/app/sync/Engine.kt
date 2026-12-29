package com.erv.app.sync

import com.erv.app.local.LocalDb
import com.erv.app.local.LocalStores
import com.erv.app.local.Shapes
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.time.LocalDate

/**
 * One round of sync between this phone and the server (SCHEMA §9.3). It can be stopped at any
 * request and any write: the next round starts from what the database says.
 */
internal class Engine(
    private val stores: LocalStores,
    private val net: Net,
    /** Whose records these are: the person's id on the server. */
    private val owner: String,
    private val household: String,
    private val catalog: Catalog,
    private val today: () -> LocalDate = LocalDate::now,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    /** What is being done, for the person to see: how many of how many. */
    private val progress: (Step, Int, Int) -> Unit = { _, _, _ -> },
) {
    enum class Step { LOOKING, FETCHING, SENDING, DETAIL }

    /** The app's own catalog entries, as the phone would store them. */
    interface Catalog {
        fun has(type: String, id: String): Boolean
        /** The entry as the app comes with it, as the phone would store it. */
        fun builtIn(type: String, id: String): String?
        object None : Catalog {
            override fun has(type: String, id: String) = false
            override fun builtIn(type: String, id: String): String? = null
        }
    }

    /** What a round did and left. [refused] records the server wouldn't take; [failed] it had trouble with. */
    class Outcome(val refused: Int, val failed: Int, val resent: Int)

    private val base = "/households/$household"
    private var refused = 0
    private var failed = 0
    private var resent = 0

    private suspend fun <R> step(change: (Rows, Apply) -> R): R = stores.sync { db, touched ->
        val rows = Rows(db, touched, now())
        val apply = Apply(rows, Apply.Here(owner, catalog::has, recovering = db.fact(RECOVERING) != null, refilling = db.fact(REFILL)?.toLong() ?: 0)).also { it.at = now() }
        val result = change(rows, apply)
        apply.relink()
        if (touched.stores.remove(Apply.REVIEWS_CHANGED)) showLatestReview(rows)
        result
    }

    suspend fun round(): Outcome {
        progress(Step.LOOKING, 0, 0)
        step { rows, apply -> prepare(rows, apply) }
        match()
        fetch()
        matchAgain()
        if (push()) fetch()
        fetchDetail()
        Settings(stores, net, base, now).sync()
        step { rows, _ -> Catalogs.show(rows) }
        step { rows, _ -> rows.forgetOldKept(); rows.db.setFact(FIRST_DONE, rows.db.fact(FIRST_DONE) ?: now().toString()); rows.db.setFact(RECOVERING, null) }
        return Outcome(refused, failed, resent)
    }

    // --- 1. what is there to say ---

    private fun prepare(rows: Rows, apply: Apply) {
        val sql = rows.db.sql
        // The same record in two of the app's places: one of them speaks for both.
        val twins = "EXISTS (SELECT 1 FROM records o WHERE o.type = records.type AND o.app_id = records.app_id AND o.part <> records.part AND o.state NOT IN ('${LocalDb.DELETED}', '${LocalDb.COPY}', '${LocalDb.UNREADABLE}'))"
        for (part in listOf(CHECKLIST, Shaper.LATEST_REVIEW)) {
            sql.exec("UPDATE records SET state = '${LocalDb.PHONE_ONLY}' WHERE part = ? AND state = '${LocalDb.COPY}' AND NOT $twins", part)
            sql.exec("UPDATE records SET state = '${LocalDb.COPY}' WHERE part = ? AND state = '${LocalDb.PHONE_ONLY}' AND $twins", part)
        }
        for (row in rows.find("type = 'exercise' AND state = '${LocalDb.PHONE_ONLY}'")) {
            val ours = catalog.builtIn("exercise", row.id) ?: continue
            val theirs = Shaper.bodyOf("exercise", row.placed.copy(json = ours))
            if ((row.body.keys + theirs.keys).all { Mapping.same(it, row.body[it], theirs[it]) }) rows.set(row, "state" to LocalDb.BUILT_IN)
        }
        // Changed by hand to what the other side says, or no longer different: there is nothing left to decide.
        for (row in rows.find("state = '${LocalDb.NEEDS_CHOICE}' AND server_json IS NOT NULL")) apply.record(row.theirs!!)
        Runs.derive(rows)
    }

    // --- 2. does the server have it already ---

    /**
     * The server said it has these, and they never came: the connection was lost before they were
     * read, or they were deleted since. Asked again, or they would wait for good.
     */
    private suspend fun matchAgain() {
        val left = step { rows, _ ->
            val which = "server_id IS NULL AND ask IN (${Apply.LINKED}, ${Apply.LINKED_EDITED}) AND state IN ('${LocalDb.PHONE_ONLY}', '${LocalDb.DELETED}')"
            rows.find(which).onEach { rows.set(it, "ask" to Apply.ASK) }.size
        }
        if (left > 0) match(feedRead = true)
    }

    private suspend fun match(feedRead: Boolean = false) {
        val waiting = "server_id IS NULL AND (ask = ${Apply.ASK} OR (ask = ${Apply.SEND} AND sent_json IS NOT NULL)) AND state IN ('${LocalDb.PHONE_ONLY}', '${LocalDb.DELETED}')"
        val all = step { rows, _ -> rows.db.sql.query("SELECT DISTINCT type, app_id FROM records WHERE $waiting ORDER BY type, app_id") { it.text(0)!! to it.text(1)!! } }
        for ((type, ids) in all.groupBy({ it.first }, { it.second })) for (some in ids.chunked(500)) {
            val get = ArrayList<String>()
            val answer = matches(type, some)
            step { rows, _ ->
                // Once the first connection is done, the server never has one of the phone's by way of an import.
                val linked = rows.db.fact(FIRST_DONE) == null
                for (m in answer) for (row in rows.find("type = ? AND app_id = ? AND $waiting", type, m.str("app_id"))) when (m.str("state")) {
                    "here" -> {
                        rows.set(row, "ask" to if (linked && row.sent == null && m["edited"].let { (it as? JsonPrimitive)?.booleanOrNull } == false) Apply.LINKED else Apply.LINKED_EDITED)
                        get += m.str("id")!!
                    }
                    "deleted" -> when {
                        !row.alive -> rows.drop(row)
                        row.ask == Apply.SEND -> rows.set(row, "sent_json" to null)
                        row.type == "workout_run" || row.type == "coach_review" -> rows.set(row, "ask" to Apply.SEND)
                        else -> rows.set(row, "state" to LocalDb.DELETED_THERE)
                    }
                    else -> if (row.alive) rows.set(row, "ask" to Apply.UNKNOWN) else rows.drop(row)
                }
                // The first time, the feed brings everything there is.
                if (linked && !feedRead) get.clear()
            }
            for (id in get) take(type, id)
        }
    }

    private suspend fun matches(type: String, ids: List<String>): List<JsonObject> =
        (net.send("POST", "$base/sync/match", obj("type" to JsonPrimitive(type), "app_ids" to JsonArray(ids.map(::JsonPrimitive)))) as JsonObject).list("matches")

    /** Reads one record and takes it in. */
    private suspend fun take(type: String, serverId: String) {
        val record = try {
            net.send("GET", "$base/${Mapping.PLURAL[type]}/$serverId") as JsonObject
        } catch (e: ApiError) {
            if (e.status != 404) throw e
            return step { _, apply -> apply.deleted(serverId) }
        }
        step { _, apply -> apply.record(record) }
    }

    // --- 3. what is new there ---

    private suspend fun fetch() {
        var read = 0
        while (true) {
            val cursor = step { rows, _ -> rows.db.fact(CURSOR) }
            val page = try {
                net.send("GET", "$base/changes?limit=$PAGE" + cursor?.let { "&cursor=$it" }.orEmpty()) as JsonObject
            } catch (e: ApiError) {
                if (e.status != 410 || cursor == null) throw e
                // The server went back to a backup, or the phone was away too long: everything is read again.
                step { rows, _ -> rows.db.setFact(CURSOR, null); rows.db.setFact(REFILL, now().toString()) }
                continue
            }
            val more = (page["more"] as? JsonPrimitive)?.booleanOrNull == true
            step { rows, apply ->
                for (r in page.list("changed")) if ((r["deleted"] as? JsonPrimitive)?.booleanOrNull == true) apply.deleted(r.str("id")!!) else apply.record(r)
                rows.db.setFact(CURSOR, page.str("next_cursor"))
            }
            read += page.list("changed").size
            progress(Step.FETCHING, read, 0)
            if (!more) break
        }
        refill()
    }

    /** After everything was read again: what the server no longer has, and nobody deleted, it gets back. */
    private suspend fun refill() {
        val since = step { rows, _ -> rows.db.fact(REFILL) }?.toLong() ?: return
        val missing = step { rows, _ -> rows.db.sql.query("SELECT DISTINCT type, app_id, server_id FROM records WHERE server_id IS NOT NULL AND seen <> ? AND state <> '${LocalDb.UNREADABLE}'", since) { Triple(it.text(0)!!, it.text(1)!!, it.text(2)!!) } }
        for ((type, of) in missing.groupBy { it.first }) for (some in of.chunked(500)) {
            val said = matches(type, some.map { it.second }).associateBy { it.str("app_id") }
            step { rows, apply ->
                for ((_, id, serverId) in some) {
                    val row = rows.byServerId(serverId) ?: continue
                    when (said[id]?.str("state")) {
                        "deleted" -> apply.deleted(serverId)
                        "unknown" -> if (!row.alive) rows.drop(row) else {
                            rows.set(row, "server_id" to null, "server_version" to null, "base_json" to null, "sent_json" to null, "files_json" to null, "server_json" to null, "note" to null, "ask" to Apply.UNKNOWN, "state" to LocalDb.PHONE_ONLY)
                            rows.db.sql.exec("UPDATE details SET confirmed_at = NULL WHERE part = ? AND app_id = ?", row.part, row.id)
                            resent++
                        }
                        // It is there under another id: it is met as one made on both sides.
                        "here" -> if (said[id]?.str("id") != serverId) rows.set(row, "server_id" to null, "ask" to Apply.ASK, "state" to if (row.alive) LocalDb.PHONE_ONLY else row.state)
                    }
                }
            }
        }
        step { rows, _ -> rows.db.setFact(REFILL, null) }
    }

    // --- 4. what is new here ---

    /** Sends what is waiting. True when anything went out. */
    private suspend fun push(): Boolean {
        val waiting = step { rows, _ ->
            rows.db.sql.query(
                "SELECT part, app_id FROM records WHERE (state = '${LocalDb.DELETED}' AND server_id IS NOT NULL AND note IS NULL) OR state = '${LocalDb.CHANGED}' OR (state = '${LocalDb.PHONE_ONLY}' AND ask IN (${Apply.UNKNOWN}, ${Apply.SEND})) " +
                    "ORDER BY state = '${LocalDb.DELETED}' DESC, type NOT IN ('exercise', 'workout', 'program', 'workout_run'), changed_at",
            ) { it.text(0)!! to it.text(1)!! }
        }
        var inARow = 0
        for ((n, one) in waiting.withIndex()) {
            val (part, id) = one
            progress(Step.SENDING, n, waiting.size)
            try {
                send(part, id)
                inARow = 0
            } catch (e: ApiError) {
                when {
                    e.status == 401 || e.status == 429 -> throw e
                    e.status >= 500 -> { failed++; if (++inARow >= 3) throw e }
                    else -> { refused++; step { rows, _ -> rows.get(part, id)?.let { rows.set(it, "state" to if (it.alive) LocalDb.REFUSED else it.state, "note" to e.text.take(300)) } } }
                }
            }
        }
        return waiting.isNotEmpty()
    }

    private suspend fun send(part: String, id: String, again: Boolean = true) {
        val row = step { rows, _ -> rows.get(part, id) } ?: return
        val at = "$base/${Mapping.PLURAL.getValue(row.type)}"
        try {
            when {
                !row.alive -> delete(row, at)
                row.serverId == null -> create(row, at)
                else -> edit(row, at)
            }
        } catch (e: ApiError) {
            when {
                // Someone was faster. Their version is taken in and what is left is sent on top of it.
                e.status == 409 && row.serverId != null && again -> {
                    take(row.type, row.serverId)
                    val next = step { rows, _ -> rows.get(part, id) }
                    if (next != null && (next.state == LocalDb.CHANGED || (!next.alive && next.note == null))) {
                        send(part, id, again = false)
                    }
                }
                e.status == 409 && row.serverId != null -> failed++
                e.status == 404 && row.serverId != null -> take(row.type, row.serverId)
                else -> throw e
            }
        }
    }

    private suspend fun delete(row: Row, at: String) {
        val there = try {
            net.send("GET", "$at/${row.serverId}") as JsonObject
        } catch (e: ApiError) {
            if (e.status != 404) throw e
            return step { rows, _ -> rows.drop(row) }
        }
        if (there.long("version") != row.version) {
            step { _, apply -> apply.record(there) }
            val now = step { rows, _ -> rows.get(row.part, row.id) }
            if (now == null || now.alive || now.note != null) return
        }
        try {
            net.send("DELETE", "$at/${row.serverId}")
        } catch (e: ApiError) {
            if (e.status != 404) throw e
        }
        // It may have been made again on the phone meanwhile.
        step { rows, _ ->
            val now = rows.get(row.part, row.id)
            if (now != null && !now.alive) rows.drop(now)
            else if (now != null) rows.set(now, "server_id" to null, "server_version" to null, "base_json" to null, "files_json" to null, "ask" to Apply.SEND, "state" to LocalDb.PHONE_ONLY)
        }
    }

    private suspend fun create(row: Row, at: String) {
        val (files, extra) = step { rows, apply -> apply.toAdd(row) to if (row.type == "workout_run") Runs.snapshot(rows, row) else null }
        val list = upload(row, files)
        val body = LinkedHashMap<String, JsonElement>(row.body.filterValues { it !is kotlinx.serialization.json.JsonNull })
        body["external_id"] = JsonPrimitive("client:${row.id}")
        if (extra != null) body["workout_snapshot"] = extra
        if (list.isNotEmpty()) body["files"] = JsonArray(list)
        // Until the answer is in, nobody knows whether it arrived: the next round asks.
        step { rows, _ -> rows.set(row, "sent_json" to row.body.toString(), "ask" to if (row.ask == Apply.SEND) Apply.SEND else Apply.ASK) }
        val history = row.type.startsWith("unified_")
        val answer = (if (history) net.send("POST", "$base/sync/history", obj("type" to JsonPrimitive(row.type), "record" to JsonObject(body))) else net.send("POST", at, JsonObject(body))) as JsonObject
        step { rows, apply ->
            // The server answers with the one it had when there was one. It is taken for this one only if it says the same.
            val theirs = Shaper.contentOf(row.type, answer)
            val ours = row.body.all { (k, v) -> k in Shaper.STAMPS || theirs[k] == null || Merge.near(k, v, theirs[k]) }
            apply.record(answer, if (ours && answer.long("version") == 1L) row.body else null)
            rows.get(row.part, row.id)?.let { now -> if (now.serverId == null) rows.set(now, "server_id" to answer.str("id"), "server_version" to answer.long("version")) }
        }
    }

    private suspend fun edit(row: Row, at: String) {
        if (row.type.startsWith("unified_")) return step { rows, _ -> rows.set(row, "state" to LocalDb.SAME) }
        val base = row.base ?: JsonObject(emptyMap())
        val (add, remove) = step { _, apply -> apply.toAdd(row) to apply.toRemove(row) }
        val changed = (row.body.keys + base.keys).filter { !Mapping.same(it, row.body[it], base[it]) && it !in Shaper.IMPORTERS_OWN }
        if (changed.all { it in Shaper.STAMPS } && add.isEmpty() && remove.isEmpty()) return step { _, apply -> apply.settle(row.part, row.id) }
        val patch = LinkedHashMap<String, JsonElement>()
        for (k in changed) patch[k] = row.body[k]?.takeIf { it !is kotlinx.serialization.json.JsonNull } ?: Mapping.cleared(row.type, k, base[k])
        // The phone keeps these without what it doesn't know. Sent whole, they would take that away from the server.
        if (row.part.startsWith("erv_prefs/")) WHOLE.filter { it in patch && patch[it] is JsonObject }.takeIf { it.isNotEmpty() }?.let { whole ->
            val there = net.send("GET", "$at/${row.serverId}") as JsonObject
            if (there.long("version") != row.version) throw ApiError(409, "version")
            for (k in whole) patch[k] = JsonObject((there.obj(k).orEmpty() - base.obj(k).orEmpty().keys) + (patch[k] as JsonObject))
        }
        val list = upload(row, add)
        if (list.isNotEmpty()) patch["files"] = JsonArray(list)
        // One the server has damaged goes in the same step as its replacement comes.
        val damaged = add.mapNotNull { d -> row.files.firstOrNull { it.hash == d.hash && it.role == d.role } }
        (remove + damaged).takeIf { it.isNotEmpty() }?.let { gone -> patch["remove_files"] = JsonArray(gone.map { JsonPrimitive(it.id) }) }
        patch["expected_version"] = JsonPrimitive(row.version)
        step { rows, _ -> rows.set(row, "sent_json" to row.body.toString()) }
        val answer = net.send("PATCH", "$at/${row.serverId}", JsonObject(patch)) as JsonObject
        step { rows, apply ->
            // The files taken away here are no longer something the server might have lost.
            rows.get(row.part, row.id)?.let { now ->
                val left = now.files.filter { f -> remove.none { it.id == f.id } && damaged.none { it.id == f.id } }
                rows.set(now, "files_json" to JsonArray(left.map { it.json }).toString())
            }
            apply.record(answer, row.body)
        }
    }

    private suspend fun upload(row: Row, files: List<LocalDb.Detail>): List<JsonObject> {
        val photos = if (row.type == "body_day") Shaper.photosOf(row.json) else emptyMap()
        val sent = HashMap<String, String>()
        return files.mapNotNull { d ->
            val file = stores.db.details.file(d.hash).takeIf { it.length() > 0 } ?: return@mapNotNull null
            val name = sent[d.hash] ?: file.readBytes().let { bytes -> net.upload("$base/files?expect_sha256=${com.erv.app.local.sha256(bytes)}", bytes) }.also { sent[d.hash] = it }
            obj(
                "role" to JsonPrimitive(d.role), "sha256" to JsonPrimitive(name), "content_sha256" to JsonPrimitive(d.hash),
                "app_id" to d.item?.ifEmpty { null }?.let(::JsonPrimitive), "added_utc" to photos[d.item]?.let(Mapping::utcOf)?.let(::JsonPrimitive),
                "item_count" to d.count.takeIf { d.role != LocalDb.PHOTO }?.let(::JsonPrimitive),
            )
        }.distinctBy { it.str("role") to it.str("content_sha256") }
    }

    // --- 5. routes, heart rate and photos ---

    private class Wanted(val hash: String, val path: String, val photo: Boolean)

    /** Photos, and recordings of the last 12 months, that aren't on the phone yet. A run's own is had through its parts. */
    private suspend fun fetchDetail() {
        val wanted = step { rows, _ -> wanted(rows, "d.part <> '${Shaper.RUNS}' AND (d.role = '${LocalDb.PHOTO}' OR r.date >= ? OR r.date IS NULL)", today().minusMonths(MONTHS).toString()) }
        for ((n, some) in wanted.chunked(10).withIndex()) {
            progress(Step.DETAIL, n * 10, wanted.size)
            val got = some.filter { download(it) }.map { it.hash }
            if (got.isNotEmpty()) step { rows, _ -> arrived(rows, got, null) }
        }
    }

    /** Loads a workout's recordings for looking at. They stay for 30 days. False when not all could be had. */
    suspend fun load(part: String, id: String): Boolean {
        val wanted = step { rows, _ -> wanted(rows, "d.part = ? AND d.app_id = ?", part, id) }
        val got = wanted.filter { download(it) }.map { it.hash }
        if (got.isNotEmpty()) step { rows, _ -> arrived(rows, got, now()) }
        return got.size == wanted.size
    }

    private fun wanted(rows: Rows, where: String, vararg args: Any?): List<Wanted> {
        val missing = rows.db.sql.query(
            "SELECT d.content_sha256, d.role, d.part, d.app_id, r.run_id, d.item_id FROM details d LEFT JOIN records r ON r.part = d.part AND r.app_id = d.app_id WHERE d.on_phone = 0 AND d.part <> '${Rows.KEPT}' AND $where ORDER BY r.date DESC", *args,
        ) { r -> (0..5).map { r.text(it) } }.distinctBy { it[0] }
        val days = if (missing.any { it[1] == LocalDb.PHOTO }) rows.find("type = 'body_day' AND files_json IS NOT NULL") else emptyList()
        return missing.mapNotNull { (hash, role, part, id, run) ->
            val of = when (role) {
                LocalDb.PHOTO -> days.firstOrNull { d -> d.files.any { it.hash == hash } }
                "run_heart_rate" -> run?.let { rows.get(Shaper.RUNS, it) }
                else -> rows.get(part!!, id!!)
            }
            val file = of?.files?.firstOrNull { it.hash == hash && it.stored } ?: return@mapNotNull null
            Wanted(hash!!, "$base/${Mapping.PLURAL[of.type]}/${of.serverId}/files/${file.id}", role == LocalDb.PHOTO)
        }
    }

    private suspend fun download(w: Wanted): Boolean = try {
        stores.db.details.has(w.hash) || stores.db.details.putStored(w.hash, net.download(w.path), gzipped = !w.photo)
    } catch (e: ApiError) {
        if (e.status == 401 || e.status == 429) throw e
        false
    }

    private fun arrived(rows: Rows, hashes: List<String>, loadedAt: Long?) {
        for (hash in hashes) {
            for ((part, id) in rows.db.sql.query("SELECT part, app_id FROM details WHERE content_sha256 = ? AND on_phone = 0", hash) { it.text(0)!! to it.text(1)!! }) rows.touch(part, id)
            rows.db.sql.exec("UPDATE details SET on_phone = 1, loaded_at = ? WHERE content_sha256 = ? AND on_phone = 0", loadedAt, hash)
        }
    }

    /** Takes old recordings off the phone, each only after the server has just read its own copy (SCHEMA §9.5). */
    suspend fun dropOld(): Int {
        val old = "d.on_phone = 1 AND d.role IN ('gps', 'heart_rate', 'run_heart_rate') AND d.confirmed_at <= ? AND (d.loaded_at IS NULL OR d.loaded_at <= ?) AND r.date < ? AND r.state = '${LocalDb.SAME}'"
        fun args() = arrayOf<Any?>(now() - MONTH, now() - MONTH, today().minusMonths(MONTHS).toString())
        fun candidates(rows: Rows) = rows.db.sql.query("SELECT DISTINCT d.content_sha256, d.role, d.part, d.app_id, r.run_id FROM details d JOIN records r ON r.part = d.part AND r.app_id = d.app_id WHERE $old", *args()) { r -> (0..4).map { r.text(it) } }
        // A recording some other record still needs stays, whoever else has done with it.
        fun needed(rows: Rows, hash: String) = rows.db.sql.query("SELECT count(*) FROM details d LEFT JOIN records r ON r.part = d.part AND r.app_id = d.app_id WHERE d.content_sha256 = ? AND d.on_phone = 1 AND d.part <> '${Shaper.RUNS}' AND NOT COALESCE($old, 0)", hash, *args()) { it.long(0)!! }.single() > 0
        val asked = step { rows, _ ->
            candidates(rows).filter { !needed(rows, it[0]!!) }.mapNotNull { (hash, role, part, id, run) ->
                val of = if (role == "run_heart_rate") run?.let { rows.get(Shaper.RUNS, it) } else rows.get(part!!, id!!)
                of?.takeIf { it.state == LocalDb.SAME && it.serverId != null }?.let { it to hash!! }
            }.distinctBy { it.second }
        }
        var dropped = 0
        for (some in asked.chunked(100)) {
            val said = (net.send("POST", "$base/sync/held", obj("files" to JsonArray(some.map { (row, hash) -> obj("record_id" to JsonPrimitive(row.serverId), "content_sha256" to JsonPrimitive(hash)) }))) as JsonObject)
                .list("files").associate { it.str("content_sha256") to ((it["held"] as? JsonPrimitive)?.booleanOrNull == true) }
            step { rows, _ ->
                for ((row, hash) in some) {
                    val now = rows.get(row.part, row.id)
                    if (said[hash] == true) {
                        // Anything may have changed while the server was reading.
                        if (now?.state != LocalDb.SAME || candidates(rows).none { it[0] == hash } || needed(rows, hash)) continue
                        rows.db.sql.query("SELECT part, app_id FROM details WHERE content_sha256 = ?", hash) { it.text(0)!! to it.text(1)!! }.forEach { (p, i) -> rows.touch(p, i) }
                        rows.db.sql.exec("UPDATE details SET on_phone = 0, loaded_at = NULL WHERE content_sha256 = ?", hash)
                        rows.db.details.file(hash).delete()
                        dropped++
                    } else if (said[hash] == false && now != null) {
                        // Damaged there. The phone's own is whole, and is sent again for every record that has it.
                        val whose = rows.db.sql.query("SELECT DISTINCT part, app_id FROM details WHERE content_sha256 = ?", hash) { it.text(0)!! to it.text(1)!! }
                        rows.db.sql.exec("UPDATE details SET confirmed_at = NULL WHERE content_sha256 = ?", hash)
                        for ((part, id) in whose) {
                            val one = rows.get(part, id)?.takeIf { r -> r.files.any { it.hash == hash } } ?: continue
                            val files = one.files.map { f -> if (f.hash == hash) JsonObject(f.json + ("damaged" to JsonPrimitive(true))) else f.json }
                            rows.set(one, "files_json" to JsonArray(files).toString(), "state" to if (one.state == LocalDb.SAME) LocalDb.CHANGED else one.state)
                        }
                    }
                }
            }
        }
        return dropped
    }

    // --- the review on the coach screen ---

    /** The app shows one review: the newest there is. */
    private fun showLatestReview(rows: Rows) {
        val all = rows.find("type = 'coach_review' AND state NOT IN ('${LocalDb.DELETED}', '${LocalDb.UNREADABLE}', '${LocalDb.COPY}')")
        fun at(r: Row) = Shaper.parse(r.json).long("generatedAtEpochSeconds") ?: 0
        val shown = all.firstOrNull { it.part == Shaper.LATEST_REVIEW } ?: rows.find("part = ?", Shaper.LATEST_REVIEW).firstOrNull()
        val best = all.maxByOrNull(::at) ?: return
        if (shown != null && at(best) <= at(shown)) return
        if (shown != null && shown.state != LocalDb.COPY) rows.rewrite(shown, shown.placed.copy(part = Shaper.REVIEWS)) else if (shown != null) rows.drop(shown)
        if (best.part == Shaper.REVIEWS) rows.rewrite(best, best.placed.copy(part = Shaper.LATEST_REVIEW))
        else { rows.insert("coach_review", best.placed.copy(part = Shaper.LATEST_REVIEW)); rows.set(Shaper.LATEST_REVIEW, best.id, "state" to LocalDb.COPY) }
    }

    companion object {
        const val CURSOR = "sync_cursor"
        const val REFILL = "sync_refill"
        const val FIRST_DONE = "sync_first_done"
        const val RECOVERING = "sync_recovering"
        /** When everything was first on the server. */
        const val ALL_THERE = "sync_all_there"
        /** Small, so that saving a workout never waits long for a page to be written. */
        const val PAGE = 50
        const val MONTHS = 12L
        const val MONTH = 30L * 86_400
        private const val CHECKLIST = "erv_programs/programs_library_state/checklistCompletion"
        private val WHOLE = listOf("details", "profile")

        fun obj(vararg of: Pair<String, JsonElement?>): JsonObject = JsonObject(of.mapNotNull { (k, v) -> v?.let { k to it } }.toMap())
    }
}

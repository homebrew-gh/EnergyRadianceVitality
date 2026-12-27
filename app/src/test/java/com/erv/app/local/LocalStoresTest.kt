package com.erv.app.local

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.erv.app.cardio.*
import com.erv.app.data.preserveUnreadableState
import com.erv.app.server.ServerGoldenExportTest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalStoresTest {
    @get:Rule val tmp = TemporaryFolder()

    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    private val state = stringPreferencesKey("cardio_state")
    private val run = CardioActivitySnapshot(builtin = CardioBuiltinActivity.RUN, displayLabel = "Running")
    private var written = ArrayList<String>()
    private var stopAt = -1

    private fun open(name: String = "t"): LocalStores {
        val sql = TestSql(File(tmp.root, "$name.db"))
        val db = LocalDb(sql, DetailFiles(File(tmp.root, "$name-details")), now = { 1000 })
        sql.beforeWrite = { if (stopAt >= 0 && written.size == stopAt) throw Killed(); written += it }
        return LocalStores(db)
    }

    private fun session(id: String, n: Int = 5, gps: Boolean = true) = CardioSession(
        id = id, activity = run, durationMinutes = 30, loggedAtEpochSeconds = 5000,
        heartRate = CardioHrScaffolding(avgBpm = 120, samples = (0 until n).map { CardioHrSample(4000L + it, 100 + it) }),
        gpsTrack = if (gps) CardioGpsTrack((0 until n).map { CardioGpsPoint(-30.0 + it * 1.1e-5, -120.0, 4000L + it) }) else null,
    )
    private fun text(vararg sessions: CardioSession) =
        json.encodeToString(CardioLibraryState.serializer(), CardioLibraryState(logs = listOf(CardioDayLog("2024-05-01", sessions.toList()))))

    private suspend fun LocalStores.cardio() = store("erv_cardio").data.first()[state]
    private suspend fun LocalStores.saveCardio(text: String) { store("erv_cardio").edit { it[state] = text } }
    private fun LocalDb.rows() = sql.query("SELECT app_id, state, json FROM records ORDER BY part, position, app_id") { Triple(it.text(0), it.text(1), it.text(2)) }

    @Test
    fun every_kind_of_store_comes_back_the_same() = runBlocking {
        val files = tmp.newFolder("files")
        ServerGoldenExportTest().stores(files)
        val old = OldStores(files)
        val stores = open()
        val names = File(files, "datastore").list()!!.map { it.removeSuffix(".preferences_pb") } - "erv_relay_catalogs"
        assertTrue(names.size >= 12)
        for (name in names) stores.store(name).updateData { old.read(name) }
        val again = open()
        for (name in names - "erv_heat_cold") assertEquals(name, old.read(name).asMap(), again.store(name).data.first().asMap())
        // An empty list of deletions on a day isn't kept; it reads the same.
        val heat = stringPreferencesKey("heat_cold_state")
        fun read(p: Preferences) = json.decodeFromString(com.erv.app.heatcold.HeatColdLibraryState.serializer(), p[heat]!!)
        assertEquals(read(old.read("erv_heat_cold")), read(again.store("erv_heat_cold").data.first()))
        assertEquals(2L, again.db.counts()["weight_workout"])
    }

    @Test
    fun recordings_are_in_files_and_not_in_the_row() = runBlocking {
        val stores = open()
        stores.saveCardio(text(session("a")))
        val row = stores.db.rows().single().third!!
        assertTrue(row, """"samples":[]""" in row && """"gpsTrack":null""" in row)
        val details = stores.db.allDetails().associateBy { it.role }
        assertEquals(5L, details.getValue("gps").count)
        assertEquals(5L, details.getValue("heart_rate").count)
        val gps = stores.db.details.readText(details.getValue("gps").hash)!!
        assertEquals(session("a").gpsTrack, json.decodeFromString(CardioGpsTrack.serializer(), gps))
        assertEquals(sha256(gps), details.getValue("gps").hash)
        assertEquals(text(session("a")), open().cardio())
    }

    @Test
    fun a_change_writes_only_what_changed() = runBlocking {
        val stores = open()
        stores.saveCardio(text(session("a"), session("b"), session("c")))
        written.clear()
        stores.saveCardio(text(session("a"), session("b").copy(durationMinutes = 31), session("c")))
        val updates = written.filter { "records" in it && "json" in it }
        assertEquals(written.toString(), 1, updates.size)
        assertTrue(written.toString(), written.none { "DELETE" in it || "settings" in it })
        assertEquals(text(session("a"), session("b").copy(durationMinutes = 31), session("c")), open().cardio())
    }

    @Test
    fun a_removed_record_leaves_only_a_mark() = runBlocking {
        val stores = open()
        stores.saveCardio(text(session("a"), session("b")))
        stores.saveCardio(text(session("b")))
        assertEquals(Triple("a", LocalDb.DELETED, "{}"), stores.db.rows().single { it.first == "a" })
        assertEquals(setOf("b"), stores.db.allDetails().map { it.id }.toSet())
        assertEquals(text(session("b")), open().cardio())
        // Put back, it is an ordinary record again, with its recordings.
        stores.saveCardio(text(session("a"), session("b")))
        assertEquals(setOf(LocalDb.PHONE_ONLY), stores.db.rows().map { it.second }.toSet())
        assertEquals(text(session("a"), session("b")), open().cardio())
    }

    @Test
    fun a_removed_recording_goes_and_a_missing_file_does_not_take_its_row_with_it() = runBlocking {
        val stores = open()
        stores.saveCardio(text(session("a"), session("b", n = 6)))
        stores.saveCardio(text(session("a").copy(gpsTrack = null), session("b", n = 6)))
        assertEquals(setOf("heart_rate"), stores.db.allDetails().filter { it.id == "a" }.map { it.role }.toSet())
        // The file of b's route is gone. The app sees b without a route, and an edit keeps the row.
        val gps = stores.db.allDetails().single { it.id == "b" && it.role == "gps" }
        assertTrue(stores.db.details.file(gps.hash).delete())
        val later = open()
        later.saveCardio(later.cardio()!!.replace(""""durationMinutes":30""", """"durationMinutes":45"""))
        assertEquals(1, later.db.allDetails().count { it.id == "b" && it.role == "gps" })
    }

    @Test
    fun unknown_fields_outlive_an_edit_by_this_version() = runBlocking {
        val stores = open()
        val stored = text(session("a")).replace(""""id":"a"""", """"id":"a","fromTheFuture":{"x":1.50}""").replace(""""logs":""", """"later":[1],"logs":""")
        stores.saveCardio(stored)
        assertEquals(stored, open().cardio())
        // The repositories write what their models know, twice.
        stores.saveCardio(text(session("a").copy(durationMinutes = 31)))
        stores.saveCardio(text(session("a").copy(durationMinutes = 32)))
        val back = open().cardio()!!
        assertTrue(back, """"fromTheFuture":{"x":1.50}""" in back && """"durationMinutes":32""" in back)
        // One that is left out because it is empty was cleared.
        assertEquals("""{"a":1}""", withUnknownFields("""{"a":2,"done":true}""", """{"a":1}"""))
        assertEquals("""{"s":[{"r":5,"new":1},{"r":7}]}""", withUnknownFields("""{"s":[{"r":5,"new":1},{"r":6,"new":2}]}""", """{"s":[{"r":5},{"r":7}]}"""))
    }

    @Test
    fun text_that_cannot_be_taken_apart_is_kept_as_it_is() = runBlocking {
        for (bad in listOf("{oops", "null", "[1,2", """{"logs":7}""", """{"logs":[{"sessions":[]}]}""", "", """{"logs":[{"date":"2024-05-01","sessions":[5]}]}""")) {
            val stores = open("bad${bad.hashCode()}")
            stores.saveCardio(bad)
            assertEquals(bad, stores.cardio())
            assertEquals(bad, open("bad${bad.hashCode()}").cardio())
            stores.saveCardio(text(session("a")))
            assertEquals(text(session("a")), open("bad${bad.hashCode()}").cardio())
        }
    }

    @Test
    fun a_value_the_app_could_not_read_is_set_aside_and_nothing_counts_as_deleted() = runBlocking {
        val stores = open()
        val stored = text(session("a")).replace(""""durationMinutes":30""", """"durationMinutes":"thirty"""")
        stores.saveCardio(stored)
        stores.store("erv_cardio").edit { it.preserveUnreadableState(state, it[state], 77); it[state] = text(session("b")) }
        assertEquals(listOf("b" to LocalDb.PHONE_ONLY), stores.db.rows().map { it.first to it.second })
        val back = open().store("erv_cardio").data.first()
        assertEquals(stored, back[stringPreferencesKey("cardio_state__unreadable_77")])
    }

    @Test
    fun long_texts_and_emoji_survive() = runBlocking {
        val long = "🏋️é\"\\" .repeat(300_000)
        val stores = open()
        stores.store("erv_prefs").edit { it[stringPreferencesKey("note")] = long }
        stores.saveCardio(text(session("a").copy(routineName = long)))
        val again = open()
        assertEquals(long, again.store("erv_prefs").data.first()[stringPreferencesKey("note")])
        assertEquals(text(session("a").copy(routineName = long)), again.cardio())
    }

    @Test
    fun ids_that_repeat_or_are_missing_keep_every_entry() = runBlocking {
        val stores = open()
        val both = text(session("a"), session("a").copy(durationMinutes = 9), session(""), session("").copy(durationMinutes = 4))
        stores.saveCardio(both)
        assertEquals(4, stores.db.rows().map { it.first }.toSet().size)
        assertEquals(both, open().cardio())
    }

    // --- finishing a workout: several stores, one step ---

    private val prefs = stringPreferencesKey("live_weight_workout_draft_json_v1")

    private suspend fun LocalStores.finish() = atomically {
        store("erv_cardio").edit { it[state] = text(session("a"), session("done")) }
        // What was saved a moment ago is seen inside the step.
        assertEquals(text(session("a"), session("done")), cardio())
        store("erv_prefs").edit { it.remove(prefs) }
        write { it.deleteLive("cardio") }
    }

    private suspend fun LocalStores.beginWorkout() {
        saveCardio(text(session("a")))
        store("erv_prefs").edit { it[prefs] = "{draft}" }
        write { it.putLive("cardio", "timer", "{timer}") }
    }

    @Test
    fun kill_at_every_step_of_finishing() {
        written.clear(); stopAt = -1
        var before = 0
        runBlocking { open("count").apply { beginWorkout(); before = written.size; finish() } }
        val steps = written.size - before
        assertTrue("only $steps steps", steps >= 6)
        for (n in 0..steps) {
            stopAt = -1; written.clear()
            val stores = open("kill$n")
            runBlocking { stores.beginWorkout() }
            written.clear(); stopAt = n
            val killed = try { runBlocking { stores.finish() }; false } catch (_: Killed) { true }
            assertEquals(n < steps, killed)
            stopAt = -1
            val after = open("kill$n").apply { db.sweepFiles() }
            runBlocking {
                val finished = "\"done\"" in after.cardio()!!
                assertEquals("step $n", !killed, finished)
                assertEquals("step $n", if (finished) null else "{draft}", after.store("erv_prefs").data.first()[prefs])
                assertEquals("step $n", if (finished) null else "{timer}", after.db.live("cardio"))
                assertEquals(if (finished) text(session("a"), session("done")) else text(session("a")), after.cardio())
            }
        }
    }

    @Test
    fun a_failed_step_shows_nothing_on_screen() = runBlocking {
        val stores = open()
        stores.saveCardio(text(session("a")))
        try {
            stores.atomically { stores.saveCardio(text(session("b"))); error("stop") }
            fail()
        } catch (_: IllegalStateException) { }
        assertEquals(text(session("a")), stores.cardio())
    }

    @Test
    fun disk_full_keeps_workout_open() = runBlocking {
        var full = false
        var told = 0
        val sql = TestSql(File(tmp.root, "full.db"))
        val db = LocalDb(sql, DetailFiles(File(tmp.root, "full-details")))
        val stores = LocalStores(db, isFull = { it.message == "disk full" }, onFull = { told++ })
        stores.beginWorkout()
        sql.beforeWrite = { if (full && it == "COMMIT") throw java.io.IOException("disk full") }
        full = true
        var cleared = false
        val saving = async { stores.finish(); cleared = true }
        awaitAllQuietly(saving)
        assertFalse("the step after saving must not run", cleared)
        assertEquals(1, told)
        assertEquals("{draft}", stores.store("erv_prefs").data.first()[prefs])
        assertNotNull(db.live("cardio"))
        full = false
        stores.finish()
        assertNull(db.live("cardio"))
        assertTrue("\"done\"" in stores.cardio()!!)
    }

    private suspend fun awaitAllQuietly(vararg jobs: kotlinx.coroutines.Deferred<*>) { jobs.forEach { runCatching { it.await() } } }

    @Test
    fun saves_from_many_places_at_once_lose_nothing() = runBlocking {
        val stores = open()
        val key = stringPreferencesKey("list")
        (1..200).map { n -> async(kotlinx.coroutines.Dispatchers.Default) { stores.store("erv_prefs").edit { it[key] = it[key].orEmpty() + "$n," } } }.awaitAll()
        assertEquals((1..200).toSet(), stores.store("erv_prefs").data.first()[key]!!.split(",").filter { it.isNotEmpty() }.map { it.toInt() }.toSet())
        assertEquals(stores.store("erv_prefs").data.first()[key], open().store("erv_prefs").data.first()[key])
    }
}

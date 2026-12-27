package com.erv.app.sync

import com.erv.app.local.LocalDb
import com.erv.app.sync.FaultyNet.Fault
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** INVARIANTS O7: the phone lets go only of what the server really has, and gets it back. */
internal class DetailTest : SyncTestBase() {
    private val day = 86_400L

    /** A phone with one synced workout (a run with GPS, and heart rate in two places), [days] later. */
    private fun old(days: Long = 400): Pair<TestServer, TestPhone> {
        val s = server(); val p = phone(s)
        p.workout(); assertTrue(p.sync())
        p.later(days)
        return s to p
    }
    private fun TestPhone.later(days: Long) { clock += days * day; today = today.plusDays(days) }
    private fun TestPhone.drop() = runBlocking { engine().dropOld() }
    private fun TestPhone.run() = runBlocking { cardio.currentState() }.logs.single().sessions.single()

    @Test fun drop_needs_every_condition() {
        // All of them hold.
        old().let { (_, p) -> assertTrue("[O7]", p.drop() >= 2); assertEquals(emptyList<String>(), p.detail()) }
        // Less than 12 months old.
        old(360).let { (_, p) -> assertEquals("[O7]", 0, p.drop()) }
        // Something about the run is waiting to be sent: its recordings stay.
        old().let { (_, p) ->
            runBlocking { p.cardio.updateSession(LocalDate.of(2024, 7, 3), p.run().id) { it.copy(routineName = "Lake") } }
            p.drop()
            assertTrue("[O7]", p.detail().any { " gps " in it })
        }
        // The person has to decide about it.
        old().let { (_, p) ->
            p.db.sql.exec("UPDATE records SET state = 'needs_choice' WHERE type = 'cardio_session'")
            p.drop()
            assertTrue("[O7]", p.detail().any { " gps " in it })
        }
        // Confirmed less than 30 days ago.
        server().let { s ->
            val p = phone(s); p.workout(); p.later(400); assertTrue(p.sync())
            assertEquals("[O7]", 0, p.drop())
            p.later(29); assertEquals("[O7]", 0, p.drop())
            p.later(2); assertTrue("[O7]", p.drop() >= 2)
        }
        // No connection, or the answer is lost.
        old().let { (_, p) ->
            for (f in Fault.values()) {
                p.net.fault = { _, _, _ -> f }
                try { p.drop(); org.junit.Assert.fail() } catch (e: Unreachable) {} catch (e: ApiError) { assertTrue(e.status >= 500) }
                assertEquals("[O7]", 5, p.detail().size)
            }
        }
        // The server says no.
        old().let { (s, p) ->
            s.sql("UPDATE record_files SET status = 'missing', sha256 = NULL, content_sha256 = NULL, app_id = id")
            assertEquals("[O7]", 0, p.drop())
            assertEquals("[O7]", 5, p.detail().size)
        }
    }

    @Test fun damaged_server_file_is_not_held() {
        for (gone in listOf(true, false)) {
            val (s, p) = old()
            val files = File(s.data, "files").walk().filter { it.isFile }.toList()
            assertTrue(files.isNotEmpty())
            for (f in files) if (gone) assertTrue(f.delete()) else f.writeBytes(f.readBytes().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() })
            assertEquals("[O7] nothing dropped", 0, p.drop())
            assertEquals("[O7]", 5, p.detail().size)
            // It sends them again, and they are whole.
            assertTrue(p.sync())
            assertEquals("[O7]", emptyList<String>(), p.waiting())
            p.later(31)
            assertTrue("[O7] whole on the server now", p.drop() >= 2)
            assertEquals("[O7]", emptyList<String>(), p.detail())
        }
    }

    @Test fun dropped_detail_round_trips() {
        val s = server(); val p = phone(s)
        p.workout(); assertTrue(p.sync())
        val before = p.detail()
        val run = p.run()
        val lifts = runBlocking { p.weights.currentState() }.logs
        p.later(400); assertTrue(p.drop() >= 2)
        fun open() { for ((part, id) in p.db.allDetails().filter { !it.part.startsWith("erv_sync/") }.map { it.part to it.id }.distinct()) assertTrue("[O7]", runBlocking { p.engine().load(part, id) }) }
        open()
        assertEquals("[O7] byte for byte", before, p.detail())
        assertEquals("[O7]", run, p.run())
        assertEquals("[O7]", lifts, runBlocking { p.weights.currentState() }.logs)
        // Kept for 30 days after it was looked at.
        p.later(29); assertEquals("[O7]", 0, p.drop())
        p.later(2); assertTrue("[O7]", p.drop() >= 2)
        // A new phone gets the old ones only when they are opened.
        val q = phone(s); q.clock = p.clock; q.today = p.today
        assertTrue(q.sync())
        assertEquals(emptyList<String>(), q.detail())
        for ((part, id) in q.db.allDetails().filter { !it.part.startsWith("erv_sync/") }.map { it.part to it.id }.distinct()) assertTrue(runBlocking { q.engine().load(part, id) })
        assertEquals("[O7]", before, q.detail())
    }

    @Test fun old_workouts_open_offline() {
        val (_, p) = old()
        val run = p.run(); val texts = p.texts()
        assertTrue(p.drop() >= 2)
        p.net.fault = { _, _, _ -> Fault.REFUSE }
        p.restart()
        val now = p.run()
        assertNull(now.gpsTrack)
        assertEquals("[O7] its summary", run.copy(gpsTrack = null, heartRate = run.heartRate!!.copy(samples = emptyList()), workoutLink = null), now.copy(heartRate = now.heartRate!!.copy(samples = emptyList()), workoutLink = null))
        assertEquals("[O7]", texts, p.texts())
        val there = runBlocking { Previews.of(p.stores, "erv_cardio/cardio_state/logs.sessions", now.id) }
        assertNotNull("[O7] its small map and graph", there)
        assertTrue("[O7]", there!!.route.size in 2..200 && there.heartRate.size in 2..200)
        assertTrue(there.onServer)
        // Loading it isn't possible now, and says so without harm.
        try { runBlocking { p.engine().load("erv_cardio/cardio_state/logs.sessions", now.id) }; org.junit.Assert.fail() } catch (e: Unreachable) {}
    }

    /** Editing a workout whose recordings are only on the server never takes them away there. */
    @Test fun edit_cannot_drop_files() {
        val s = server(); val p = phone(s)
        p.workout(); assertTrue(p.sync())
        val before = p.detail()
        p.later(400); assertTrue(p.drop() >= 2)
        runBlocking {
            p.cardio.updateSession(LocalDate.of(2024, 7, 3), p.run().id) { it.copy(routineName = "Lake") }
            val w = p.weights.currentState().logs.single().workouts.single()
            p.weights.updateWorkout(LocalDate.of(2024, 7, 3), w.copy(entries = w.entries.drop(1)))
        }
        assertTrue(p.sync())
        assertEquals("[H2]", emptyList<String>(), p.waiting())
        val q = phone(s); q.clock = p.clock
        assertTrue(q.sync())
        assertEquals("[H2]", "Lake", q.run().routineName)
        assertEquals("[H2] every point and sample", before, q.detail())
    }

    @Test fun no_server_never_drops() {
        val s = server(); val p = phone(s)
        p.workout()
        p.later(4000)
        val session = Session(MemoryShelf(), CATALOG)
        val syncer = Syncer(session, { p.stores }, CATALOG, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined), today = { p.today }, now = { p.clock })
        assertTrue(runBlocking { syncer.run() })
        assertEquals("[O7]", 5, p.detail().size)
        assertEquals(0, p.db.sql.query("SELECT count(*) FROM records WHERE state <> '${LocalDb.PHONE_ONLY}'") { it.long(0)!!.toInt() }.single())
    }
}

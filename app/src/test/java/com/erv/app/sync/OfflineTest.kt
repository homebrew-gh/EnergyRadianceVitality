package com.erv.app.sync

import com.erv.app.sync.FaultyNet.Fault
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** INVARIANTS O3, O4 and O5: a workout recorded while the connection comes and goes arrives once, complete. */
internal class OfflineTest : SyncTestBase() {
    /** A server and a phone that is connected and has nothing to send. */
    private fun connected(): Pair<TestServer, TestPhone> = server().let { s -> s to phone(s).also { assertTrue(it.sync()) } }
    private fun check(rule: String, s: TestServer, p: TestPhone) {
        p.net.fault = { _, _, _ -> null }
        p.syncUntilDone()
        assertAllThere(rule, s, p)
        assertEquals("$rule one workout", 1, onServer(s)["weight_workout"])
    }

    @Test fun cut_before_workout() {
        val (s, p) = connected()
        p.net.fault = { _, _, _ -> Fault.REFUSE }
        p.workout { p.sync() }
        assertFalse(p.sync())
        check("[O3]", s, p)
    }

    @Test fun cut_during_workout_returns() {
        val (s, p) = connected()
        p.workout { step -> p.net.fault = if (step in 5..12) { _, _, _ -> Fault.REFUSE } else { _, _, _ -> null }; p.sync() }
        check("[O3]", s, p)
    }

    @Test fun cut_during_workout_returns_days_later() {
        val (s, p) = connected()
        p.workout { step -> if (step == 5) p.net.fault = { _, _, _ -> Fault.REFUSE }; p.sync() }
        repeat(3) { p.clock += 86_400; p.today = p.today.plusDays(1); p.restart(); assertFalse(p.sync()) }
        check("[O3]", s, p)
    }

    @Test fun cut_at_finish() {
        val (s, p) = connected()
        // The connection goes with the first thing that is sent, and what was sent did arrive.
        var gone = false
        p.net.fault = { _, method, path -> if (gone) Fault.REFUSE else if (method == "POST" && "match" !in path) { gone = true; Fault.LOSE_ANSWER } else null }
        p.workout { p.sync() }
        assertTrue(gone)
        check("[O3]", s, p)
    }

    @Test fun cut_at_every_sync_request() {
        val total = connected().let { (_, p) -> val before = p.net.count; p.workout(); assertTrue(p.sync()); p.net.count - before }
        assertTrue("$total requests", total > 10)
        each(0 until total * 2) { n ->
            val (s, p) = connected()
            p.workout()
            val at = p.net.count + n / 2
            p.net.fault = { i, _, _ -> if (i == at) (if (n % 2 == 0) Fault.REFUSE else Fault.LOSE_ANSWER) else null }
            assertFalse("request ${n / 2} is made", p.sync())
            if (n % 3 == 0) p.restart()
            check("[O3] ${p.net.log.last { it.endsWith("REFUSE") || it.endsWith("LOSE_ANSWER") }}:", s, p)
        }
    }

    @Test fun cut_then_reboot() {
        val (s, p) = connected()
        p.net.fault = { _, _, _ -> Fault.REFUSE }
        p.workout()
        p.sync()
        p.restart()
        check("[O3]", s, p)
    }

    @Test fun sixty_days_offline() {
        val (s, p) = connected()
        p.net.fault = { _, _, _ -> Fault.REFUSE }
        p.workout()
        repeat(60) { p.clock += 86_400; p.today = p.today.plusDays(1); if (it % 10 == 0) p.restart(); p.sync() }
        check("[O3]", s, p)
    }

    @Test fun every_request_twice() {
        val s = server()
        val p = phone(s, golden = true)
        p.net.twice = true
        assertTrue(p.sync())
        p.workout()
        assertTrue(p.sync())
        p.net.twice = false
        p.syncUntilDone()
        assertAllThere("[O5]", s, p)
    }

    @Test fun lost_answer_then_deleted_elsewhere() {
        val (s, p) = connected()
        runBlocking { p.weights.upsertRoutine(com.erv.app.weighttraining.WeightRoutine("r1", "Push", listOf("a"))) }
        p.net.fault = { _, method, path -> if (method == "POST" && path.endsWith("/weight-routines")) Fault.LOSE_ANSWER else null }
        assertFalse(p.sync())
        p.net.fault = { _, _, _ -> null }
        val q = phone(s)
        q.sync()
        runBlocking { q.weights.deleteRoutine("r1") }
        assertTrue(q.sync())
        assertEquals(0, onServer(s)["weight_routine"])
        // It isn't made again. The phone still has it, and says that it was deleted there.
        assertTrue(p.sync())
        assertEquals("[O5]", 0, onServer(s)["weight_routine"])
        assertEquals("[O4]", mapOf("deleted_there" to 1L), p.states())
        assertEquals(1, runBlocking { p.weights.currentState() }.routines.size)
        runBlocking { p.choices().sendAgain("erv_weight_training/weight_training_state/routines", "r1") }
        assertTrue(p.sync())
        assertAllThere("[O5]", s, p)
    }

    @Test fun same_day_made_twice() {
        val s = server()
        val (p, q) = phone(s) to phone(s)
        p.sync(); q.sync()
        runBlocking {
            p.body.saveDayLog(com.erv.app.bodytracker.BodyTrackerDayLog("2024-07-01", weightKg = 80.0, note = ""))
            q.body.saveDayLog(com.erv.app.bodytracker.BodyTrackerDayLog("2024-07-01", weightKg = 80.0, note = "slept well", measurementsCm = mapOf("WAIST" to 80.5)))
        }
        p.sync(); q.sync(); p.sync()
        assertEquals("[O5]", 1, onServer(s)["body_day"])
        assertAllThere("[O6]", s, p)
        assertTrue(p.texts().single().contains("slept well"))
        // Two different weights: neither is lost.
        runBlocking {
            p.body.saveDayLog(com.erv.app.bodytracker.BodyTrackerDayLog("2024-07-02", weightKg = 80.0))
            q.body.saveDayLog(com.erv.app.bodytracker.BodyTrackerDayLog("2024-07-02", weightKg = 81.0))
        }
        p.sync(); q.sync()
        assertEquals("[O6]", 1L, q.states()["needs_choice"])
        assertEquals(2, onServer(s)["body_day"])
    }

    // --- O4 ---

    @Test fun unsent_survives_everything() {
        val (s, p) = connected()
        p.workout()
        val texts = p.texts(); val detail = p.detail()
        for (f in listOf(Fault.REFUSE, Fault.ERROR)) { p.net.fault = { _, _, _ -> f }; p.sync(); p.restart() }
        // The sign-in ended.
        p.net.fault = { _, _, _ -> throw ApiError(401, "unauthorized") }
        try { p.sync(); org.junit.Assert.fail() } catch (e: ApiError) { assertEquals(401, e.status) }
        p.clock += 400L * 86_400; p.today = p.today.plusDays(400)
        assertEquals("[O4]", texts, p.texts())
        assertEquals("[O4]", detail, p.detail())
        check("[O4]", s, p)
    }

    @Test fun one_refused_record_does_not_block() {
        val (s, p) = connected()
        val routines = "erv_weight_training/weight_training_state/routines"
        runBlocking {
            p.weights.upsertRoutine(com.erv.app.weighttraining.WeightRoutine("bad", "x".repeat(5000)))
            p.weights.upsertRoutine(com.erv.app.weighttraining.WeightRoutine("good", "Push"))
        }
        assertTrue(p.sync())
        assertEquals("[O4]", mapOf("refused" to 1L, "same" to 1L), p.states())
        assertEquals(1, onServer(s)["weight_routine"])
        assertEquals("bad", runBlocking { p.choices().refused() }.single().first.id)
        // Changing it sends it again.
        runBlocking { p.weights.upsertRoutine(com.erv.app.weighttraining.WeightRoutine("bad", "Better")) }
        assertTrue(p.sync())
        assertEquals("$routines", mapOf("same" to 2L), p.states())
        assertAllThere("[O4]", s, p)
    }

    @Test fun expired_upload_is_sent_again() {
        val (s, p) = connected()
        p.workout()
        p.net.fault = { _, method, path -> if (method == "POST" && "/files" !in path && "match" !in path) Fault.REFUSE else null }
        assertFalse(p.sync())
        assertTrue(p.net.log.any { it.startsWith("UPLOAD") })
        s.sql("DELETE FROM file_uploads")
        check("[O4]", s, p)
    }
}

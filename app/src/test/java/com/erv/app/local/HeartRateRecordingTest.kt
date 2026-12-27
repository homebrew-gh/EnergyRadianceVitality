package com.erv.app.local

import com.erv.app.cardio.CardioHrSample
import com.erv.app.hr.HeartRateRecording
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HeartRateRecordingTest {
    @get:Rule val tmp = TemporaryFolder()

    /** The app as after a start: nothing in memory, the database as it was left. */
    private fun app() = DbLiveLog(LocalDb(TestSql(File(tmp.root, "h.db")), DetailFiles(File(tmp.root, "d"))), everySeconds = 1).let { log ->
        HeartRateRecording(HeartRateRecording.SECTION) { log } to log
    }

    @Test
    fun heart_rate_survives_process_death() {
        val (first, _) = app()
        first.begin("cardio:5")
        for (i in 0 until 600) first.add(1000L + i, 100 + i % 50)
        Thread.sleep(1500)
        val (second, _) = app()
        second.begin("cardio:5")
        for (i in 600 until 700) second.add(1000L + i, 100 + i % 50)
        val all = second.take()!!
        assertEquals((0 until 700).map { CardioHrSample(1000L + it, 100 + it % 50) }, all.samples)
        assertEquals(149, all.maxBpm)
        assertEquals(100, all.minBpm)
        assertEquals((0 until 700).sumOf { 100 + it % 50 } / 700, all.avgBpm)
    }

    @Test
    fun a_kill_after_finish_was_tapped_but_before_it_was_saved_loses_nothing() {
        val (first, log) = app()
        first.begin("weight:5")
        first.add(1, 90)
        first.add(2, 91)
        assertEquals(2, first.take()!!.samples.size)
        log.flush()
        val (second, _) = app()
        second.begin("weight:5")
        assertEquals(2, second.take()!!.samples.size)
    }

    @Test
    fun what_could_not_be_saved_goes_back() {
        val (hr, _) = app()
        hr.begin("weight:5")
        hr.add(1, 90)
        assertEquals(1, hr.take()!!.samples.size)
        hr.giveBack()
        hr.add(2, 95)
        assertEquals(listOf(90, 95), hr.take()!!.samples.map { it.bpm })
        assertNull(hr.take())
        hr.giveBack()
        assertNull("a take that returned nothing has nothing to give back", hr.take())
    }

    @Test
    fun another_workout_and_another_part_start_from_zero() {
        val (hr, log) = app()
        hr.begin("run:a")
        hr.add(1, 90)
        hr.begin("run:a")
        hr.add(2, 91)
        hr.restart()
        hr.add(3, 92)
        log.flush()
        assertEquals("run:a", hr.key)
        val (after, _) = app()
        after.begin("run:a")
        assertEquals(listOf(92), after.take()!!.samples.map { it.bpm })
        after.begin("run:b")
        assertNull(after.take())
        after.discard()
        after.add(4, 99)
        assertTrue(!after.recording)
        assertNull(after.take())
    }

    @Test
    fun it_works_without_a_database() {
        val hr = HeartRateRecording("x") { null }
        hr.begin("k"); hr.add(1, 80); hr.restart(); hr.add(2, 81)
        assertEquals(1, hr.take()!!.samples.size)
    }
}

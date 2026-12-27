package com.erv.app.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

class LiveLogTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun db() = LocalDb(TestSql(File(tmp.root, "l.db")), DetailFiles(File(tmp.root, "d")))

    @Test
    fun samples_are_on_disk_within_five_seconds_and_belong_to_their_recording() {
        val log = DbLiveLog(db(), everySeconds = 1)
        log.begin("hr", "run-1")
        for (i in 0 until 50) log.add("hr", "$i")
        Thread.sleep(TimeUnit.SECONDS.toMillis(2))
        // As after a kill: another process, nothing flushed by the first.
        val later = DbLiveLog(db())
        assertEquals((0 until 50).map { "$it" }, later.read("hr", "run-1"))
        assertNull(later.read("hr", "run-2"))
        later.add("hr", "50")
        assertEquals((0..50).map { "$it" }, later.read("hr", "run-1"))
        later.begin("hr", "run-2")
        assertEquals(emptyList<String>(), later.read("hr", "run-2"))
        assertEquals("run-2", later.key("hr"))
        later.drop("hr")
        assertNull(later.read("hr", "run-2"))
    }

    @Test
    fun a_failed_write_is_tried_again() {
        val sql = TestSql(File(tmp.root, "f.db"))
        val log = DbLiveLog(LocalDb(sql, DetailFiles(File(tmp.root, "d"))), everySeconds = 1000)
        log.begin("gps", "1")
        log.flush()
        log.add("gps", "a")
        sql.beforeWrite = { throw IllegalStateException("full") }
        runCatching { log.flush() }
        sql.beforeWrite = {}
        log.add("gps", "b")
        assertEquals(listOf("a", "b"), log.read("gps", "1"))
    }
}

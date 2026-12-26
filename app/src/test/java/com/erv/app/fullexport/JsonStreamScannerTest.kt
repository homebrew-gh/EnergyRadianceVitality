package com.erv.app.fullexport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonStreamScannerTest {
    private fun scan(json: String, vararg metrics: JsonMetric, chunk: Int = Int.MAX_VALUE): JsonScanResult {
        val bytes = json.toByteArray()
        val s = JsonStreamScanner(metrics.toList())
        var i = 0
        while (i < bytes.size) {
            val n = minOf(chunk, bytes.size - i)
            s.write(bytes, i, n)
            i += n
        }
        return s.finish()
    }

    private val json = """
        {"unknown":{"logs":[1,2,3]},"logs":[
          {"date":"2026-02-03","n":-1.50e+3,"sessions":[
            {"id":"a\"]}","at":1700000000,"track":{"points":[{"lat":1},{"lat":2}]}},
            {"id":"\u00e9😀","at":1600000000,"track":{"points":[]}},
            {"id":"c","at":0,"track":null}]},
          {"date":"2025-12-31","sessions":[]}],
         "marks":{"x":1,"logs":2}, "none":null}
    """.trimIndent()

    private val metrics = arrayOf(
        JsonMetric.Count("logs[].sessions[]", "sessions"),
        JsonMetric.Count("logs[].sessions[].track.points[]", "points"),
        JsonMetric.NonEmpty("logs[].sessions[].track.points", "tracks"),
        JsonMetric.Count("marks.*", "marks"),
        JsonMetric.Count("none", "none"),
        JsonMetric.Count("", "root"),
        JsonMetric.Day("logs[].date", "sessions"),
        JsonMetric.EpochSeconds("logs[].sessions[].at", "at"),
        JsonMetric.Collect("logs[].sessions[].id", "ids"),
    )

    @Test
    fun counts_spans_and_collects_wherever_the_chunks_fall() {
        for (chunk in listOf(1, 2, 3, 7, 64, Int.MAX_VALUE)) {
            val r = scan(json, *metrics, chunk = chunk)
            assertTrue("chunk $chunk", r.valid)
            assertEquals(
                mapOf("sessions" to 3L, "points" to 2L, "tracks" to 1L, "marks" to 2L, "none" to 0L, "root" to 1L),
                r.counts,
            )
            assertEquals(DateSpan("2025-12-31", "2026-02-03"), r.spans["sessions"])
            assertEquals(DateSpan("2020-09-13", "2023-11-14"), r.spans["at"])
            assertEquals(listOf("a\"]}", "é😀", "c"), r.collected["ids"])
        }
    }

    @Test
    fun root_array() {
        val r = scan("[{\"id\":1},{\"id\":2}]", JsonMetric.Count("[]", "items"))
        assertEquals(2L, r.counts["items"])
        assertTrue(r.valid)
    }

    @Test
    fun deep_nesting_does_not_overflow() {
        val n = 100_000
        assertTrue(scan("[".repeat(n) + "]".repeat(n)).valid)
    }

    @Test
    fun broken_json_is_reported() {
        for (bad in listOf("", "  ", "{broken", "{\"a\":1", "[1,2", "{\"a\" 1}", "[1 2]", "{\"a\":1}}", "[}", "tru", "{\"a\":1,}", "[1,]", "\"abc", "{,}", "[nul]", "1 2", "{1:2}")) {
            assertFalse(bad, scan(bad).valid)
        }
        for (ok in listOf("{}", "[]", "null", " 1 ", "\"x\"", "{\"a\":[{}, true, false, -0.1]}")) assertTrue(ok, scan(ok).valid)
    }
}

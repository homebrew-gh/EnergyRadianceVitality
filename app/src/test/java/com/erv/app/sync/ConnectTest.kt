package com.erv.app.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Connecting a phone that already holds data: INVARIANTS O5, O8. */
internal class ConnectTest : SyncTestBase() {
    private fun TestPhone.wrote() = net.log.filter { it.startsWith("POST") && "/sync/match" !in it || it.startsWith("PATCH") || it.startsWith("UPLOAD") || it.startsWith("DELETE") || it.startsWith("PUT") }

    @Test fun connect_later_uploads_all() {
        val s = server()
        val p = phone(s, golden = true)
        fun ids() = p.texts().map { it.split(' ').take(2) }.distinct()
        val before = ids()
        assertTrue(before.size > 30)
        assertTrue(p.sync())
        assertEquals("[O8]", before, ids())
        assertAllThere("[O8]", s, p)
        // A second round has nothing to say.
        p.net.log.clear()
        assertTrue(p.sync())
        assertEquals("[O5]", emptyList<String>(), p.wrote())
    }

    @Test fun connecting_to_the_import_makes_no_copies() {
        val s = server(golden = true)
        val before = onServer(s)
        val p = phone(s, golden = true)
        assertTrue(p.sync())
        assertEquals("[O5] sent", emptyList<String>(), p.wrote())
        assertEquals("[O5]", before, onServer(s))
        assertAllThere("[O5]", s, p)
    }

    @Test fun connect_cut_at_every_request() {
        val total = server().let { s -> phone(s, golden = true).run { sync(); net.count } }
        assertTrue("$total", total > 50)
        // Cut at every fifth, each once before it arrives and once before the answer does; the next round is cut five later.
        each((0 until 10).toList()) { n ->
            val s = server()
            val p = phone(s, golden = true)
            val fault = if (n < 5) FaultyNet.Fault.REFUSE else FaultyNet.Fault.LOSE_ANSWER
            var next = n % 5
            p.net.fault = { i, _, _ -> if (i == next) { next += 6; fault } else null }
            var rounds = 0
            while (!p.sync()) { p.restart(); assertTrue("[O8] it gets nowhere", ++rounds < 200) }
            assertTrue("$rounds", rounds > 5)
            assertAllThere("[O8] $fault from $n:", s, p)
        }
    }
}

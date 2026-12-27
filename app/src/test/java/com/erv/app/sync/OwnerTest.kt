package com.erv.app.sync

import com.erv.app.local.LocalDb
import com.erv.app.nostr.LocalSigner
import com.erv.app.nostr.PrivateRelays
import com.erv.app.weighttraining.WeightRoutine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/** INVARIANTS O9: whose data this phone holds, and that only the person clears it. With the real sign-in. */
internal class OwnerTest : SyncTestBase() {
    /** A phone with ERV's own sign-in and sync loop. */
    private inner class Signed(val p: TestPhone, val shelf: MemoryShelf = MemoryShelf()) {
        var session = Session(shelf, CATALOG, allowHttp = true, now = { p.clock })
        var faulty: FaultyNet? = null
        val asked = ArrayList<Long>()
        fun syncer() = Syncer(session, { p.stores }, CATALOG, CoroutineScope(Dispatchers.Unconfined), later = { asked += it }, today = { p.today }, now = { p.clock }, net = { real -> faulty ?: real })
        fun restart() { p.restart(); session = Session(shelf, CATALOG, allowHttp = true, now = { p.clock }) }
        fun signIn(s: TestServer, user: String = "sam") = runBlocking { session.useAddress(s.url); session.signInWithPassword(p.stores, user, TEST_PASSWORD) }
        fun connect(s: TestServer) = apply { signIn(s); runBlocking { session.connect(p.stores) }; assertTrue(sync()) }
        fun sync() = runBlocking { syncer().run() }
        fun tally() = runBlocking { Syncer.tally(p.stores) }
        fun problem(work: suspend () -> Unit): String = runBlocking { try { work(); fail("it went through"); "" } catch (e: SignInProblem) { e.message!! } }
    }
    private fun bare(s: TestServer) = Signed(phone(s))
    private fun TestPhone.save(id: String, name: String = id) = runBlocking { weights.upsertRoutine(WeightRoutine(id, name)) }

    @Test fun nothing_is_sent_before_yes() {
        val s = server(golden = true); val a = bare(s)
        a.p.save("r")
        val before = onServer(s)
        a.signIn(s)
        val offer = runBlocking { a.session.offer(a.p.stores) }
        assertEquals("[O9] whose", "sam", a.session.account.value.username)
        assertEquals(before, offer.onServer.mapValues { it.value.toInt() })
        assertEquals(1L, offer.onPhone["weight_routine"])
        assertTrue(a.sync())
        assertEquals("[O9]", before, onServer(s))
        assertEquals("[O9]", listOf("r"), runBlocking { a.p.weights.currentState() }.routines.map { it.id })
        runBlocking { a.session.connect(a.p.stores) }
        assertTrue(a.sync())
        assertEquals(before["weight_routine"]!! + 1, onServer(s)["weight_routine"])
        assertEquals(emptyList<String>(), runBlocking { a.p.choices().questions() }.map { "${it.type} ${it.id} ${it.kind} ${it.differs} ${it.mine} ${it.theirs}" })
        assertEquals(Tally(firstDone = true), a.tally())
        assertTrue(a.p.db.fact(Engine.ALL_THERE) != null)
    }

    @Test fun phone_is_never_cleared_by_the_server_side() {
        val s = server(); val a = bare(s)
        a.p.workout(); a.connect(s)
        val texts = a.p.texts(); val detail = a.p.detail()
        fun whole(what: String) { assertEquals("[O9] $what", texts, a.p.texts()); assertEquals("[O9] $what", detail, a.p.detail()) }
        // Signed out, and in again.
        runBlocking { a.session.signOut() }; a.sync(); a.restart(); whole("signed out")
        a.signIn(s); assertTrue(a.sync()); whole("signed in again")
        // The sign-in ended.
        s.sql("DELETE FROM auth_tokens"); assertFalse(a.sync()); assertFalse(a.session.account.value.signedIn); whole("ended")
        a.signIn(s); assertTrue(a.sync()); whole("after it ended")
        // Every kind of trouble, and answers that make no sense.
        for (e in listOf(400, 403, 404, 410, 500, 503)) { a.faulty = FaultyNet(a.session.net()!!).also { it.fault = { _, _, _ -> throw ApiError(e, "x") } }; a.sync(); whole("$e") }
        a.faulty = null
        // An empty server of the same person: nothing is taken for deleted.
        val empty = server()
        runBlocking { a.session.useAddress(empty.url) }
        assertFalse("the sign-in isn't shown to a new address", a.session.account.value.signedIn)
        a.signIn(empty)
        assertTrue("[O9] it asks first", runBlocking { a.session.offer(a.p.stores) }.newServer)
        a.sync(); assertEquals("[O9]", 0, onServer(empty).values.sum()); whole("a new server")
        runBlocking { a.session.connect(a.p.stores) }; assertTrue(a.sync()); whole("connected to a new server")
        assertAllThere("[O9]", empty, a.p)
    }

    @Test fun other_account_uploads_nothing() {
        val s = server(); val a = bare(s)
        a.p.save("mine"); a.connect(s)
        val other = server(key = "cd".repeat(32))
        a.p.save("later")
        val said = a.problem { a.session.useAddress(other.url); a.session.signInWithPassword(a.p.stores, "sam", TEST_PASSWORD) }
        assertTrue(said, "another person's data" in said)
        a.sync()
        assertEquals("[O9]", 0, onServer(other).values.sum())
        assertEquals("[O9]", listOf("mine", "later"), runBlocking { a.p.weights.currentState() }.routines.map { it.id })
        assertEquals(a.p.db.fact(Session.OWNER), a.session.account.value.userId)
        // Back at the right address, it goes on.
        a.signIn(s); assertTrue(a.sync())
        assertEquals(2, onServer(s)["weight_routine"])
    }

    @Test fun deleting_everything_on_the_phone_deletes_nothing_on_the_server() {
        val s = server(); val a = bare(s)
        a.p.workout(); a.p.save("r"); a.p.save("gone"); a.connect(s)
        runBlocking { a.p.weights.deleteRoutine("gone") }
        val before = onServer(s); val texts = a.p.texts().filterNot { "gone" in it }
        // As DataDeletionManager does it: the account first, then everything the app holds.
        // Stopped half way, the marks go when ERV opens again.
        runBlocking { a.p.stores.write { it.startClearing() }; a.session.forget(a.p.stores); a.p.weights.clearAllData() }
        assertTrue(a.sync()); assertTrue(a.p.waiting().any { "deleted_here" in it })
        a.restart(); a.p.db.finishClearing()
        assertEquals("[O9] only the runs that were not reached yet", setOf("cardio_session"), a.p.db.counts().keys - "exercise" - "workout_run" - "workout")
        assertTrue(a.sync())
        assertEquals("[O9]", before, onServer(s))
        assertFalse(a.session.account.value.connected)
        assertEquals("[O9] nothing waits to be deleted there", emptyList<String>(), a.p.waiting().filter { "deleted" in it })
        // Connected again, all of it comes back.
        a.connect(s)
        assertEquals("[O9]", before, onServer(s))
        assertLines("[O9]", texts, a.p.texts().filterNot { "gone" in it })
    }

    @Test fun restored_server_is_refilled() {
        val s = server(); val a = bare(s)
        a.p.save("old"); a.p.save("goes"); a.connect(s)
        s.stop()
        val made = File(s.run("", "backup").trim().lines().last())
        val backup = File(tmp.newFolder(), made.name); assertTrue(made.renameTo(backup) || made.copyRecursively(backup))
        s.start()
        a.p.workout(); a.p.save("new"); runBlocking { a.p.weights.deleteRoutine("goes") }
        assertTrue(a.sync())
        val texts = a.p.texts(); val detail = a.p.detail()
        s.stop(); s.data.listFiles()!!.forEach { it.deleteRecursively() }
        s.run("", "restore", "--from", backup.path); s.start()
        a.signIn(s)
        val syncer = a.syncer()
        assertTrue(runBlocking { syncer.run() }); assertTrue(runBlocking { syncer.run() })
        assertEquals("[O9]", texts, a.p.texts().filter { "goes" !in it })
        assertEquals("[O9]", detail, a.p.detail())
        assertTrue("[O9] it says how many", syncer.state.value.sentBack >= 3)
        assertAllThere("[O9]", s, a.p)
    }

    @Test fun damaged_local_db_is_set_aside() {
        // ErvData renames the file (LocalMoveTest); what is in use then is the copy from before the update.
        val s = server(); val a = bare(s)
        a.p.save("r", "Old"); a.p.save("gone")
        val copy = tmp.newFile(); a.p.db.sql.close(); File(a.p.context.filesDir, "erv_local.db").copyTo(copy, overwrite = true); a.p.restart()
        a.connect(s)
        a.p.save("r", "New"); a.p.save("since"); runBlocking { a.p.weights.deleteRoutine("gone") }
        assertTrue(a.sync())
        a.p.db.sql.close()
        for (end in listOf("-wal", "-shm")) File(a.p.context.filesDir, "erv_local.db$end").delete()
        copy.copyTo(File(a.p.context.filesDir, "erv_local.db"), overwrite = true)
        a.restart()
        a.sync()
        val now = runBlocking { a.p.weights.currentState() }.routines.associate { it.id to it.name }
        assertEquals("[O9] the server's is the newer", "New", now["r"])
        assertTrue("[O9]", "since" in now)
        assertEquals("[O9] deleted stays deleted, and is not lost", 1, a.tally().deletedThere)
        assertTrue("[O9] the old one is kept", runBlocking { a.p.choices().kept() }.any { "Old" in it.json })
        assertEquals(2, onServer(s)["weight_routine"])
    }

    @Test fun sign_in_with_a_key() {
        val signer = LocalSigner(ByteArray(32) { 7 })
        val s = server(key = signer.publicKey); val a = bare(s)
        runBlocking { a.session.useAddress(s.url); a.p.clock = System.currentTimeMillis() / 1000; a.session.signInWithNostr(a.p.stores, signer); a.session.connect(a.p.stores) }
        assertTrue(a.sync())
        assertEquals("sam", a.session.account.value.username)
        assertEquals(signer.publicKey, a.p.db.fact(Session.OWNER_KEYS))
        // A key nobody knows.
        val b = bare(s)
        assertTrue("no account" in b.problem { b.session.useAddress(s.url); b.p.clock = System.currentTimeMillis() / 1000; b.session.signInWithNostr(b.p.stores, LocalSigner(ByteArray(32) { 9 })) })
        assertTrue("not right" in b.problem { b.session.signInWithPassword(b.p.stores, "sam", "wrong") })
        assertNull(b.session.account.value.token)
    }

    @Test fun addresses() {
        val s = server(); val a = bare(s)
        assertTrue("isn't an address" in a.problem { Session(MemoryShelf(), CATALOG).useAddress("http://erv.local") })
        assertTrue("isn't an address" in a.problem { a.session.useAddress("  ") })
        runBlocking { a.session.useAddress(s.url + "/planner?x=1#y") }
        assertEquals(s.url, a.session.account.value.address)
        java.net.ServerSocket(0).use { other ->
            Thread { runCatching { other.accept().use { c -> c.getInputStream().read(ByteArray(4096)); c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nhi".toByteArray()) } } }.start()
            assertTrue("isn't ERV" in a.problem { a.session.useAddress("http://127.0.0.1:${other.localPort}") })
        }
        assertEquals("a wrong address changes nothing", s.url, a.session.account.value.address)
        assertEquals("https://erv.local:4443/", Http.parseAddress("erv.local:4443")!!.toString())
        val shelf = MemoryShelf("not json"); assertEquals(Account(), Session(shelf, CATALOG).account.value)
    }

    @Test fun it_never_gives_up() {
        val s = server(); val a = bare(s)
        a.p.save("r"); a.connect(s); a.p.save("r2")
        a.faulty = FaultyNet(a.session.net()!!).also { it.fault = { _, _, _ -> FaultyNet.Fault.REFUSE } }
        val syncer = a.syncer()
        repeat(12) { assertFalse(runBlocking { syncer.run() }) }
        assertEquals("[O4]", listOf(30L, 60, 120, 240, 480, 960, 1920, 3600, 3600, 3600, 3600, 3600), a.asked)
        assertTrue(syncer.state.value.problem!!.isNotEmpty())
        a.faulty = null
        assertTrue(runBlocking { syncer.run() })
        assertTrue(syncer.state.value.counts.everythingThere)
    }
}

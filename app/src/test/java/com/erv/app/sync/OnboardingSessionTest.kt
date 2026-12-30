package com.erv.app.sync

import com.erv.app.weighttraining.WeightRoutine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Verifies onboarding resume state (`pendingAddress`), `hasLocalRecords`, and address-change survival. */
internal class OnboardingSessionTest : SyncTestBase() {

    @Test
    fun pendingAddress_persistsAcrossRestartAndClearsOnUseOrClear() {
        val s = server()
        val p = phone(s)
        val shelf = MemoryShelf()
        val first = Session(shelf, CATALOG, allowHttp = true, now = { p.clock })

        first.setPendingAddress("${s.url}/app/workouts?x=1#top")
        assertEquals(s.url, first.account.value.pendingAddress)

        // Simulate closing and reopening the app mid-setup.
        val reopened = Session(shelf, CATALOG, allowHttp = true, now = { p.clock })
        assertEquals(s.url, reopened.account.value.pendingAddress)

        reopened.clearPendingAddress()
        assertEquals("", Session(shelf, CATALOG, allowHttp = true, now = { p.clock }).account.value.pendingAddress)

        reopened.setPendingAddress(s.url)
        runBlocking { reopened.useAddress(s.url) }
        assertEquals(s.url, reopened.account.value.address)
        assertEquals("", Session(shelf, CATALOG, allowHttp = true, now = { p.clock }).account.value.pendingAddress)
    }

    @Test
    fun hasLocalRecords_reflectsEmptyAndPopulatedPhone() {
        val s = server()
        val p = phone(s)
        val session = Session(MemoryShelf(), CATALOG, allowHttp = true, now = { p.clock })

        assertFalse(runBlocking { session.hasLocalRecords(p.stores) })
        runBlocking { p.weights.upsertRoutine(WeightRoutine("r1", "Push")) }
        assertTrue(runBlocking { session.hasLocalRecords(p.stores) })
    }

    @Test
    fun changingAddress_preservesRecordsAndUnsentChangesAndClearsToken() {
        val first = server()
        val second = server()
        val p = phone(first)
        val shelf = MemoryShelf()
        val session = Session(shelf, CATALOG, allowHttp = true, now = { p.clock })
        val syncer = Syncer(
            session,
            { p.stores },
            CATALOG,
            CoroutineScope(Dispatchers.Unconfined),
            later = {},
            today = { p.today },
            now = { p.clock },
        )

        runBlocking {
            session.useAddress(first.url)
            session.signInWithPassword(p.stores, "sam", TEST_PASSWORD)
            session.connect(p.stores)
            assertTrue(syncer.run())
        }

        // Save an unsent change locally before switching server address.
        runBlocking { p.weights.upsertRoutine(WeightRoutine("unsent-1", "Pull")) }
        assertTrue(session.account.value.signedIn)
        assertTrue(session.account.value.connected)

        // Switching to another address drops the old token without disconnecting or losing local data.
        runBlocking { session.useAddress(second.url) }
        assertFalse(session.account.value.signedIn)
        assertTrue(session.account.value.connected)
        assertEquals(second.url, session.account.value.address)
        assertEquals(listOf("unsent-1"), runBlocking { p.weights.currentState() }.routines.map { it.id })

        // Signing into the same Nostr identity on a separate server instance prompts to confirm before syncing.
        runBlocking {
            session.signInWithPassword(p.stores, "sam", TEST_PASSWORD)
            assertTrue(session.offer(p.stores).newServer)
            session.connect(p.stores)
            assertTrue(syncer.run())
        }
        assertEquals(1, onServer(second)["weight_routine"])
    }
}

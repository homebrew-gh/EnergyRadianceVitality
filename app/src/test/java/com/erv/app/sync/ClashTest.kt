package com.erv.app.sync

import com.erv.app.sync.FaultyNet.Fault
import com.erv.app.weighttraining.WeightRoutine
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** INVARIANTS O6: when both sides changed something, neither is lost. The other side is a second phone or the server's own API. */
internal class ClashTest : SyncTestBase() {
    private val part = "erv_weight_training/weight_training_state/routines"
    private fun TestPhone.save(r: WeightRoutine) = runBlocking { weights.upsertRoutine(r) }
    private fun TestPhone.routines() = runBlocking { weights.currentState() }.routines
    private fun TestPhone.routine(id: String = "r") = routines().firstOrNull { it.id == id }
    private fun TestPhone.edit(id: String = "r", change: (WeightRoutine) -> WeightRoutine) = save(change(routine(id)!!))
    private fun TestPhone.questions() = runBlocking { choices().questions() }

    /** Two phones of one person that both have the same routine. */
    private fun two(): Triple<TestServer, TestPhone, TestPhone> {
        val s = server()
        val (p, q) = phone(s) to phone(s)
        p.save(WeightRoutine("r", "Push", listOf("a", "b"), "slow"))
        assertTrue(p.sync()); assertTrue(q.sync())
        assertEquals("Push", q.routine()!!.name)
        return Triple(s, p, q)
    }

    @Test fun clash_shows_both() {
        val (s, p, q) = two()
        p.edit { it.copy(name = "Push A") }; q.edit { it.copy(name = "Push B") }
        p.sync(); assertTrue(q.sync())
        val asked = q.questions().single()
        assertEquals("[O6]", Choices.Kind.CHANGED_BOTH, asked.kind)
        assertEquals("[O6]", listOf("name"), asked.differs)
        assertEquals("[O6]", "Push B" to "Push A", asked.mine!!.str("name") to asked.theirs!!.str("name"))
        assertEquals("the phone keeps showing its own", "Push B", q.routine()!!.name)
        // Everything else goes on, also changing this one.
        q.save(WeightRoutine("other", "Pull")); q.edit { it.copy(notes = "fast") }
        q.sync()
        assertEquals(2, onServer(s)["weight_routine"])
        assertEquals(1, q.questions().size)
        runBlocking { q.choices().keepMine(part, "r") }
        q.sync()
        assertEquals("[O6]", emptyList<String>(), q.waiting())
        p.sync()
        assertEquals("[O6]", "Push B" to "fast", p.routine()!!.let { it.name to it.notes })
        assertAllThere("[O6]", s, q)
    }

    /** A form that was open while a change came in is saved with what it showed before. */
    @Test fun a_form_opened_before_a_change_came_in_loses_nothing() {
        val (_, p, q) = two()
        val open = q.routine()!!
        p.edit { it.copy(name = "Push A", notes = "written elsewhere") }
        assertTrue(p.sync()); assertTrue(q.sync())
        q.save(open.copy(name = "Push B"))
        assertTrue(q.sync()); assertTrue(p.sync())
        assertEquals("the last save is what both show", "Push B", p.routine()!!.name)
        val kept = runBlocking { q.choices().kept() }.single()
        assertEquals("[O6]", "server" to "written_over", kept.side to kept.why)
        assertTrue("[O6]", "written elsewhere" in kept.json)
        runBlocking { q.choices().putBack(kept.id) }
        q.sync()
        assertEquals("[O6]", "Push A" to "written elsewhere", q.routine()!!.let { it.name to it.notes })
    }

    /** Both phones made it, this one heard so and was cut off, and then the other deleted it. */
    @Test fun matched_then_cut_then_deleted_elsewhere() {
        val (_, p, q) = two()
        p.save(WeightRoutine("n", "Theirs")); assertTrue(p.sync())
        q.save(WeightRoutine("n", "Mine"))
        q.net.fault = { _, method, path -> if (method == "GET" && "weight-routines/" in path) Fault.REFUSE else null }
        q.sync()
        runBlocking { p.weights.deleteRoutine("n") }; assertTrue(p.sync())
        q.net.fault = { _, _, _ -> null }
        assertTrue(q.sync()); assertTrue(q.sync())
        assertEquals("[O6] it is asked about", listOf("n"), runBlocking { q.choices().deletedThere() }.map { it.first.id })
        assertEquals("[O6]", "Mine", q.routine("n")!!.name)
    }

    @Test fun different_fields_combine() {
        val (s, p, q) = two()
        p.edit { it.copy(name = "Push A") }; q.edit { it.copy(notes = "fast") }
        p.sync(); q.sync(); p.sync()
        for (x in listOf(p, q)) assertEquals("[O6]", "Push A" to "fast", x.routine()!!.let { it.name to it.notes })
        assertEquals("[O6]", 0, q.questions().size)
        assertAllThere("[O6]", s, q)
    }

    @Test fun delete_against_edit_asks() {
        // Deleted there, changed here.
        two().let { (s, p, q) ->
            runBlocking { p.weights.deleteRoutine("r") }
            q.edit { it.copy(name = "Push B") }
            p.sync(); q.sync()
            assertEquals("[O6]", Choices.Kind.GONE_THERE, q.questions().single().kind)
            assertEquals("[O6]", "Push B", q.routine()!!.name)
            runBlocking { q.choices().keepMine(part, "r") }
            q.sync(); p.sync()
            assertEquals("[O6]", "Push B", p.routine()!!.name)
            assertAllThere("[O6]", s, q)
        }
        // Deleted here, changed there.
        for (keepDeletion in listOf(true, false)) two().let { (s, p, q) ->
            p.edit { it.copy(name = "Push A") }
            runBlocking { q.weights.deleteRoutine("r") }
            p.sync(); q.sync()
            assertEquals("[O6] nothing is deleted until answered", 1, onServer(s)["weight_routine"])
            val asked = q.questions().single()
            assertEquals("[O6]", Choices.Kind.GONE_HERE, asked.kind)
            assertEquals("Push A", asked.theirs!!.str("name"))
            runBlocking { if (keepDeletion) q.choices().keepMine(part, "r") else q.choices().keepTheirs(part, "r") }
            q.sync()
            assertEquals("[O6]", if (keepDeletion) 0 else 1, onServer(s)["weight_routine"])
            assertEquals("[O6]", if (keepDeletion) null else "Push A", q.routine()?.name)
            if (keepDeletion) assertTrue("[O6]", runBlocking { q.choices().kept() }.any { "Push A" in it.json })
            assertAllThere("[O6]", s, q)
        }
    }

    @Test fun loser_can_be_put_back() {
        val (s, p, q) = two()
        p.edit { it.copy(name = "Push A") }; q.edit { it.copy(name = "Push B") }
        p.sync(); q.sync()
        runBlocking { q.choices().keepTheirs(part, "r") }
        assertEquals("Push A", q.routine()!!.name)
        val kept = runBlocking { q.choices().kept() }.single()
        assertTrue("[O6]", "Push B" in kept.json)
        runBlocking { q.choices().putBack(kept.id) }
        assertEquals("[O6]", "Push B", q.routine()!!.name)
        assertTrue("[O6] and the other way round", runBlocking { q.choices().kept() }.single().json.contains("Push A"))
        q.sync(); p.sync()
        assertEquals("[O6]", "Push B", p.routine()!!.name)
        assertAllThere("[O6]", s, q)
        // A year later it goes.
        q.clock += 367L * 86_400
        q.sync()
        assertEquals(0, runBlocking { q.choices().kept() }.size)
    }

    @Test fun keep_both_makes_a_second_record() {
        val s = server()
        val (p, q) = phone(s) to phone(s)
        p.sync(); q.sync(); p.workout(); p.sync(); q.sync()
        fun TestPhone.rename(to: String) = runBlocking {
            val (day, c) = cardio.currentState().logs.single().let { it.date to it.sessions.single() }
            cardio.updateSession(java.time.LocalDate.parse(day), c.id) { it.copy(routineName = to) }
        }
        p.rename("Hill"); q.rename("Lake")
        p.sync(); q.sync()
        val asked = q.questions().single()
        assertTrue(asked.canKeepBoth)
        runBlocking { q.choices().keepBoth(asked.part, asked.id) }
        q.sync()
        assertEquals("[O6]", setOf("Hill", "Lake"), runBlocking { q.cardio.currentState() }.logs.flatMap { it.sessions }.map { it.routineName }.toSet())
        assertEquals("[O6] both with their route", 2, q.detail().count { " gps " in it })
        assertAllThere("[O6]", s, q)
    }

    /**
     * Two phones edit, delete, lose the connection and restart in any order. Afterwards every value
     * either of them ever typed is in the record or in a kept version, unless someone who had it on
     * their screen typed another over it.
     */
    @Test fun random_histories_lose_nothing() {
        val runs = System.getenv("ERV_HISTORIES")?.toInt() ?: 10_000
        val each = 25
        val seed = 20_241_227
        each(0 until runs / each) { n -> histories(Random(seed + n), "seed ${seed + n}", each) }
    }

    /** [count] histories side by side: each is one record's, on the same two phones. */
    private fun histories(random: Random, name: String, count: Int) {
        val s = server()
        val phones = listOf(phone(s), phone(s))
        try {
            phones.forEach { it.sync() }
            var typed = 0
            /** What was typed and that nobody has typed over since. */
            class Typed(val phone: Int, val record: String, val field: String, val value: String)
            val live = LinkedHashMap<String, Typed>()
            val log = ArrayList<String>()
            fun type(phone: Int, record: String, field: String): String = "v${typed++}".also { live[it] = Typed(phone, record, field, it) }

            repeat(count * 4) {
                val at = random.nextInt(2)
                val p = phones[at]
                val id = "r${random.nextInt(count)}"
                val now = p.routine(id)
                when (random.nextInt(10)) {
                    in 0..4 -> if (now == null) {
                        log += "$at makes $id"
                        p.save(WeightRoutine(id, type(at, id, "name"), listOf(type(at, id, "exercises")), type(at, id, "notes")))
                    } else {
                        val field = listOf("name", "exercises", "notes").random(random)
                        val over = when (field) { "name" -> now.name; "exercises" -> now.exerciseIds.single(); else -> now.notes }
                        live.entries.removeAll { it.value.record == id && it.value.value == over }
                        val v = type(at, id, field)
                        log += "$at sets $field of $id from $over to $v"
                        p.save(when (field) { "name" -> now.copy(name = v); "exercises" -> now.copy(exerciseIds = listOf(v)); else -> now.copy(notes = v) })
                    }
                    5 -> if (now != null) {
                        log += "$at deletes $id"
                        // What the person saw when they deleted it is gone because they said so.
                        val seen = listOfNotNull(now.name, now.notes) + now.exerciseIds
                        live.entries.removeAll { it.value.record == id && it.value.value in seen }
                        runBlocking { p.weights.deleteRoutine(id) }
                    }
                    6 -> { log += "$at restarts"; p.restart() }
                    else -> {
                        val cut = p.net.count + random.nextInt(12)
                        val fault = Fault.values().random(random)
                        val never = random.nextInt(3) == 0
                        p.net.fault = { i, _, _ -> if (!never && i == cut) fault else null }
                        log += "$at syncs" + if (never) "" else ", $fault at ${cut - p.net.count}"
                        p.sync()
                        // Now and then the person decides.
                        if (random.nextInt(3) == 0) for (q in p.questions()) {
                            val choice = random.nextInt(3)
                            log += "$at answers ${q.kind} of ${q.id} with $choice"
                            runBlocking { if (choice == 0) p.choices().keepMine(q.part, q.id) else if (choice == 1 || !q.canKeepBoth) p.choices().keepTheirs(q.part, q.id) else p.choices().keepBoth(q.part, q.id) }
                        }
                    }
                }
            }
            for (p in phones) p.net.fault = { _, _, _ -> null }
            repeat(3) { phones.forEach { p -> assertTrue(p.sync()) } }
            val everything = phones.joinToString("\n") { p ->
                p.db.sql.query("SELECT json || COALESCE(server_json, '') FROM records WHERE type = 'weight_routine'") { it.text(0)!! }.joinToString("\n") + "\n" + runBlocking { p.choices().kept() }.joinToString("\n") { it.json }
            }
            val lost = live.values.filter { !Regex("\"${it.value}\"").containsMatchIn(everything) }
            assertEquals("[O6] $name lost ${lost.map { "${it.value} (${it.field} of ${it.record}, typed on ${it.phone})" }}\n${lost.firstOrNull()?.let { l -> log.filter { l.record in it.split(' ', ',') || "syncs" in it || "restarts" in it }.joinToString("\n") }}\n", 0, lost.size)
            // Both phones and the server say the same about everything nobody has to decide.
            val open = phones.flatMap { it.questions() }.map { it.id }.toSet() + phones.flatMap { p -> p.db.sql.query("SELECT app_id FROM records WHERE state = 'deleted_there'") { it.text(0)!! } }
            val (a, b) = phones.map { p -> p.texts().filter { it.split(' ')[1] !in open } }
            val odd = ((a - b.toSet()) + (b - a.toSet())).map { it.split(' ')[1] }.toSet()
            val rows = phones.map { p -> p.db.sql.query("SELECT app_id, state, ask, server_id, server_version, note, base_json, sent_json, server_json FROM records WHERE type = 'weight_routine'") { r -> (0..8).map { r.text(it) } }.filter { it[0] in odd } }
            assertLines("[O6] $name $odd\n${rows.joinToString("\n")}\n${if (odd.isEmpty()) "" else s.rows("weight_routines", odd.first())}\n${log.filter { l -> odd.any { it in l.split(' ', ',') } || "syncs" in l || "restarts" in l }.joinToString("\n")}\n", a, b)
            assertEquals("[O4] $name", emptyList<String>(), phones.flatMap { it.waiting() }.filter { w -> open.none { it in w } })
        } finally {
            phones.forEach(::closeNow)
            closeNow(s)
        }
    }
}

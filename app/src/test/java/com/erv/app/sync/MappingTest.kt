package com.erv.app.sync

import com.erv.app.local.*
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** INVARIANTS H10: what an entry becomes is the same in the app, on the server and in the web app. */
class MappingTest {
    private fun root() = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "shared/test-cases").isDirectory }
    private val cases = Json.parseToJsonElement(File(root(), "shared/test-cases/entries.json").readText()).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
    private fun JsonObject.type() = getValue("type").jsonPrimitive.content
    private fun JsonObject.entry() = getValue("entry").jsonObject

    @Test fun bodies_match_the_shared_file() {
        assertTrue(cases.size >= 34)
        for (c in cases) assertEquals("[H10] ${c.type()}", c.getValue("body"), Mapping.bodyOf(c.type(), c.entry()))
        assertEquals("[H10]", Mapping.PLURAL.keys, cases.map { it.type() }.toSet())
        assertEquals("[H10]", Mapping.PLURAL.keys, Mapping.pairs.keys)
    }

    @Test fun every_type_comes_back_as_it_was() {
        for (c in cases.filter { it["sample"] == null }) {
            val fields = Mapping.pairs.getValue(c.type()).map { it.field }.toSet()
            val (own, kept) = Mapping.bodyOf(c.type(), c.entry()).entries.partition { it.key in fields }
            val back = Mapping.entryOf(c.type(), "x-1", JsonObject(own.associate { it.toPair() }), JsonObject(kept.associate { it.toPair() }))
            assertTrue("[H5] ${c.type()}: $back", Mapping.same(c.entry(), back))
        }
    }

    @get:org.junit.Rule val tmp = org.junit.rules.TemporaryFolder()

    /** A record from the server, put in the app's own list and read from there, is the same record. */
    @Test fun a_record_keeps_its_content_on_the_phone() {
        val files = tmp.newFolder()
        com.erv.app.server.ServerGoldenExportTest().stores(files)
        val db = LocalDb(TestSql(File(files, "t.db")), DetailFiles(File(files, "details")), now = { 1_720_000_000 })
        Move(db, OldStores(files), ErvData.storeNames.toList()).run(1_720_000_000)
        val rows = db.sql.query("SELECT type, part, app_id, date, map_key, json FROM records") { it.text(0)!! to Placed(it.text(1)!!, it.text(2)!!, it.text(3), it.text(4), it.text(5)!!) }
        assertTrue("${rows.size}", rows.size > 30)
        val wrong = ArrayList<String>()
        for ((type, at) in rows) {
            val body = Shaper.bodyOf(type, at)
            val sent = Shaper.contentOf(type, JsonObject(body.filterKeys { k -> k in fieldsOf(type) } + ("extensions" to JsonObject(body.filterKeys { k -> k !in fieldsOf(type) }))))
            val back = try {
                Shaper.place(type, at.id, sent, null, { RunInfo("orbit-day", "W-0001", null) }, { _, _ -> false })
            } catch (e: Exception) { wrong += "$type can't be read: $e"; continue }
            val again = Shaper.bodyOf(type, back)
            for (k in body.keys + again.keys) if (k !in Shaper.STAMPS && !Mapping.same(k, body[k], again[k])) wrong += "$type $k: ${body[k]} became ${again[k]}"
            if (at.part != Shaper.LATEST_REVIEW && !at.part.endsWith("checklistCompletion") && (at.part != back.part || at.date != back.date || at.mapKey != back.mapKey)) wrong += "$type moved from $at to $back"
            if (back.part !in Shaper.HIDDEN && Shapes.byName[back.part]?.type != type) wrong += "$type has no place: ${back.part}"
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    private fun fieldsOf(type: String) = Mapping.pairs.getValue(type).map { it.field }.toSet() + setOf("run_id", "run_segment_id", "run_item_id", "unified_session_id", "unified_block_id")
}

package com.erv.app.sync

import com.erv.app.local.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/** Stretches and activities changed in the web app, and records in words. */
internal class CatalogsTest : SyncTestBase() {
    private val plank = """{"id":"made-up-stretch","name":"Made Up Stretch","category":"hips","defaultHoldSeconds":40,"procedure":"Lean."}"""

    private fun TestPhone.catalog(): JsonObject? = db.sql.query("SELECT value FROM settings WHERE store = 'erv_relay_catalogs'") { it.text(0)!! }.singleOrNull()?.let(Shaper::parse)
    private fun TestPhone.stretches() = catalog()?.obj("stretch")?.list("stretches").orEmpty().associate { it.str("id") to it.str("name") }

    @Test fun a_catalog_from_a_relay_goes_to_the_server_once() {
        val s = server()
        val p = phone(s)
        val value = """{"stretch":{"schemaVersion":1,"stretches":[$plank]}}"""
        p.db.sql.exec("INSERT INTO settings (store, key, kind, value) VALUES ('erv_relay_catalogs', 'relay_catalogs_json', 'string', ?)", value)
        runBlocking { p.stores.sync { db, touched -> Catalogs.take(Rows(db, touched, p.clock), CATALOG) } }
        assertTrue(p.sync())
        assertEquals(1, s.count(listOf("stretch"))["stretch"])
        // Changed in the web app, and seen by the app.
        val http = s.signIn()
        val there = runBlocking { http.send("GET", "/households/home/stretches") as JsonObject }.list("stretches").single()
        runBlocking { http.send("PATCH", "/households/home/stretches/${there.str("id")}", obj("name" to "Renamed", "expected_version" to there["version"])) }
        assertTrue(p.sync())
        runBlocking { p.stores.sync { db, touched -> Catalogs.show(Rows(db, touched, p.clock)) } }
        assertEquals(mapOf<String?, String?>("made-up-stretch" to "Renamed"), p.stretches())
        assertEquals(1, s.count(listOf("stretch"))["stretch"])
    }

    @Test fun the_counts_to_compare_are_the_same() {
        val s = server(golden = true)
        val p = phone(s, golden = true)
        assertTrue(p.sync())
        val there = s.count(Mapping.PLURAL.keys).filterValues { it > 0 }.mapValues { it.value.toLong() }
        val here = p.db.counts()
        assertEquals(there.toSortedMap(), here.toSortedMap())
    }

    @Test fun a_database_from_the_last_version_opens() {
        val sql = TestSql(java.io.File(tmp.root, "v1.db"))
        LocalDb.SCHEMA.forEach { sql.exec(it) }
        sql.exec("PRAGMA user_version = 1")
        val json = """{"id":"w1","workoutLink":{"sessionId":"run-1"},"entries":[]}"""
        sql.exec("INSERT INTO records (part, app_id, type, date, position, json, state, changed_at) VALUES ('erv_weight_training/weight_training_state/logs.workouts', 'w1', 'weight_workout', '2024-05-01', 0, ?, 'phone_only', 5)", json)
        val db = LocalDb(sql, DetailFiles(java.io.File(tmp.root, "v1details")))
        assertEquals(listOf("w1 $json phone_only run-1 0"), sql.query("SELECT app_id || ' ' || json || ' ' || state || ' ' || run_id || ' ' || ask FROM records") { it.text(0)!! })
        assertEquals(LocalDb.VERSION, sql.query("PRAGMA user_version") { it.long(0)!! }.single())
        assertEquals(mapOf("weight_workout" to 1L, "workout_run" to 1L), db.counts())
        sql.close()
    }

    @Test fun records_in_words() {
        val w = Words(mapOf("lift-a" to "Bench Press"), pounds = true, zone = ZoneOffset.UTC)
        val body = Shaper.parse("""{"date":"2024-07-01","routine_name":"Orbit","started_utc":"2024-07-01T15:04:05.000Z","entries":[{"exerciseId":"lift-a","sets":[{"reps":5,"weightKg":61.2349696},{"reps":0,"durationSeconds":30}]}]}""")
        assertEquals("Strength workout, Jul 1, 2024: Orbit", w.title("weight_workout", body))
        assertEquals("Bench Press: 5 × 135 lb, 30 s", w.value("entries", body["entries"]))
        assertEquals("Jul 1, 2024, 3:04 PM", w.value("started_utc", body["started_utc"]))
        assertEquals("Duration (minutes)", w.field("duration_minutes"))
        assertEquals("Red nir", w.value("device_type", JsonPrimitive("RED_NIR")))
        assertEquals("Form: Powder, Unit: mg", w.value("dosage_plan", Shaper.parse("""{"form":"POWDER","servingSize":"","amount":null,"unit":"MG"}""")))
        assertEquals("what a person typed stays as it is", "PUSH", w.value("notes", JsonPrimitive("PUSH")))
        assertEquals("Nothing", w.value("notes", JsonPrimitive("")))
        for ((type, _) in Mapping.PLURAL) assertFalse(type, '_' in Words.type(type))
        for ((_, pairs) in Mapping.pairs) for (f in pairs) assertFalse(f.field, w.field(f.field).let { '_' in it || it.isBlank() })
    }
}

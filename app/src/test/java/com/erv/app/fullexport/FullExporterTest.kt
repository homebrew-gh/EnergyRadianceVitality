package com.erv.app.fullexport

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/** All data here is made up. */
class FullExporterTest {
    @get:Rule val tmp = TemporaryFolder()

    private val nsecHex = "0f".repeat(32)
    private lateinit var data: File
    private lateinit var filesDir: File
    private var secure: () -> SecureSettings = {
        SecureSettings(mapOf("pubkey" to "ab".repeat(32), "relay_urls" to setOf("wss://relay.example")), listOf("nsec"), listOf(nsecHex))
    }

    private val source = object : FullExportSource {
        override val app = ExportAppInfo("com.erv.app", "2026.01.01", 2026010100)
        override val filesDir get() = this@FullExporterTest.filesDir
        override val sharedPrefsDir get() = File(data, "shared_prefs")
        override val databasesDir get() = File(data, "databases")
        override fun sharedPreferences(name: String): Map<String, Any?> = mapOf("stretch_builtin_offered_revision" to 4)
        override fun secureSettings() = secure()
    }

    // Odd spacing, number spelling, an unknown field and a duplicate-looking float must all survive.
    private val cardio = """{"logs":[{"date":"2026-01-02","sessions":[{"id":"c1","futureField":{"x":1.50},
        "gpsTrack":{"points":[{"lat":10.0,"lon":20.000000000000001,"epochSeconds":1},{"lat":10.1,"lon":20.1,"epochSeconds":2}]},
        "heartRate":{"samples":[{"epochSeconds":1,"bpm":100},{"epochSeconds":2,"bpm":101},{"epochSeconds":3,"bpm":102}]}},{"id":"c2"}]},
        {"date":"2024-05-06","sessions":[{"id":"c3","gpsTrack":{"points":[]}}]}],"routines":[{"id":"r"}]}"""
    private val photo1 = byteArrayOf(-1, -40, 1, 2, 3)
    private val body = """{"logs":[{"date":"2026-01-02","weightKg":80,"photos":[{"id":"p1"}]}]}"""

    @Before
    fun setUp() {
        data = tmp.newFolder("data")
        filesDir = File(data, "files").apply { mkdirs() }
        File(data, "shared_prefs").mkdirs()
        writeDataStore(filesDir, "erv_cardio", stringPreferencesKey("cardio_state") to cardio)
        writeDataStore(
            filesDir, "erv_weight_training",
            stringPreferencesKey("weight_training_state") to
                """{"exercises":[{"id":"e"}],"logs":[{"date":"2026-01-01","workouts":[{"id":"w","heartRate":{"samples":[{"bpm":1}]}}]}]}""",
            stringPreferencesKey("weight_training_state__unreadable_100") to "{broken",
        )
        writeDataStore(filesDir, "erv_body_tracker", stringPreferencesKey("body_tracker_state") to body)
        writeDataStore(
            filesDir, "erv_prefs",
            stringPreferencesKey("theme_mode") to "DARK", booleanPreferencesKey("gym_membership") to true,
            stringPreferencesKey("live_weight_workout_draft_json_v1") to """{"startedAtEpochSeconds":5}""",
            stringPreferencesKey("standard_results_json_v1") to """{"results":[{"id":"1","date":"2025-03-04"}]}""",
        )
        File(filesDir, "cardio_live_gps.csv").writeText("epoch=5\n10.0,20.0,6,\n10.1,20.1,7,3.5\n")
        File(filesDir, "body_tracker_photos").mkdirs()
        File(filesDir, "body_tracker_photos/p1.jpg").writeBytes(photo1)
    }

    private class Zip(val entries: Map<String, ByteArray>, val bytes: ByteArray, val summary: FullExportSummary) {
        val manifest = Json.parseToJsonElement(entries.getValue("manifest.json").toString(Charsets.UTF_8)).jsonObject
        fun text(name: String) = entries.getValue(name).toString(Charsets.UTF_8)
        val problems get() = manifest["problems"]!!.jsonArray.map { it.jsonPrimitive.content }
        fun count(type: String) = manifest["counts"]!!.jsonObject[type]!!.jsonObject["count"]!!.jsonPrimitive.long
    }

    private fun export(): Zip {
        val out = ByteArrayOutputStream()
        val summary = FullExporter(source, nowEpochSeconds = { 1_800_000_000 }).export(out)
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { z ->
            generateSequence { z.nextEntry }.forEach { assertNull("duplicate ${it.name}", entries.put(it.name, z.readBytes())) }
        }
        return Zip(entries, out.toByteArray(), summary)
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Test
    fun stored_json_is_copied_byte_for_byte() {
        val z = export()
        assertEquals(cardio, z.text("stores/erv_cardio/cardio_state.json"))
        assertEquals("{broken", z.text("stores/erv_weight_training/weight_training_state__unreadable_100.json"))
        val values = Json.parseToJsonElement(z.text("stores/erv_prefs/values.json")).jsonObject
        assertEquals("""{"type":"string","value":"DARK"}""", values["theme_mode"].toString())
        assertEquals("""{"type":"boolean","value":true}""", values["gym_membership"].toString())
        assertEquals(
            """{"type":"string","file":"stores/erv_prefs/standard_results_json_v1.json"}""",
            values["standard_results_json_v1"].toString(),
        )
    }

    @Test
    fun manifest_has_counts_dates_and_totals() {
        val z = export()
        assertEquals(3, z.count("cardio_sessions"))
        assertEquals(1, z.count("weight_workouts"))
        assertEquals(1, z.count("standard_results"))
        val c = z.manifest["counts"]!!.jsonObject["cardio_sessions"]!!.jsonObject
        assertEquals("2024-05-06", c["first_day"]!!.jsonPrimitive.content)
        assertEquals("2026-01-02", c["last_day"]!!.jsonPrimitive.content)
        assertEquals("""{"tracks":1,"points":2,"live_points":2}""", z.manifest["gps"].toString())
        val hr = z.manifest["heart_rate"]!!.jsonObject
        assertEquals(2, hr["records_with_samples"]!!.jsonPrimitive.int)
        assertEquals(4, hr["samples"]!!.jsonPrimitive.int)
        assertEquals(1, z.manifest["unreadable_copies"]!!.jsonArray.size)
        assertEquals(emptyList<String>(), z.problems)
        assertTrue(z.manifest["complete"]!!.jsonPrimitive.boolean)
        assertTrue(z.summary.complete)
        assertEquals(3L, z.summary.counts["cardio_sessions"])
        assertEquals("manifest.json", z.entries.keys.last())
    }

    @Test
    fun workout_in_progress_is_included_and_flagged() {
        val z = export()
        assertEquals("""{"startedAtEpochSeconds":5}""", z.text("stores/erv_prefs/live_weight_workout_draft_json_v1.json"))
        assertTrue("app/cardio_live_gps.csv" in z.entries)
        assertTrue(z.summary.warnings.any { "in progress" in it })
    }

    @Test
    fun every_entry_is_listed_with_its_hash() {
        val z = export()
        val listed = z.manifest["entries"]!!.jsonArray.associate {
            it.jsonObject["path"]!!.jsonPrimitive.content to it.jsonObject["sha256"]!!.jsonPrimitive.content
        }
        assertEquals((z.entries - "manifest.json").mapValues { sha(it.value) }, listed)
    }

    @Test
    fun photos_are_files_named_by_hash() {
        val z = export()
        assertArrayEquals(photo1, z.entries["files/${sha(photo1)}"])
        val p = z.manifest["photos"]!!.jsonObject
        assertEquals("p1", p["items"]!!.jsonArray.single().jsonObject["photo_id"]!!.jsonPrimitive.content)
    }

    @Test
    fun a_missing_or_unlinked_photo_is_reported() {
        val dir = File(filesDir, "body_tracker_photos")
        File(dir, "p1.jpg").delete()
        File(dir, "orphan.jpg").writeBytes(byteArrayOf(9))
        val z = export()
        assertFalse(z.summary.complete)
        assertTrue(z.problems.any { "p1" in it && "missing" in it })
        assertArrayEquals(byteArrayOf(9), z.entries["files/${sha(byteArrayOf(9))}"])
        assertEquals(1, z.manifest["photos"]!!.jsonObject["not_in_any_log"]!!.jsonPrimitive.int)
    }

    @Test
    fun an_unreadable_photo_is_reported_and_the_rest_still_exports() {
        // A directory where the file should be fails to open on every system, even for root.
        File(filesDir, "body_tracker_photos/p1.jpg").delete()
        File(filesDir, "body_tracker_photos/p1.jpg").mkdirs()
        val z = export()
        assertFalse(z.summary.complete)
        assertTrue(z.problems.any { "p1" in it })
        assertEquals(cardio, z.text("stores/erv_cardio/cardio_state.json"))
    }

    @Test
    fun secrets_never_leave() {
        writeDataStore(
            filesDir, "erv_relay_publish_outbox",
            stringPreferencesKey("outbox_queue_v1") to """[{"dTag":"erv/media/library","p":"{\"keyBase64\":\"c2VjcmV0\"}"},{"p":"$nsecHex"}]""",
        )
        File(filesDir, "media_library_manifest.json").writeText("""{"items":[{"encryption":{"keyBase64":"c2VjcmV0","nonceBase64":"bm9uY2U="}}]}""")
        File(data, "shared_prefs/erv_secure_prefs.xml").writeText("<map>keyset</map>")
        val z = export()
        for ((name, bytes) in z.entries) {
            val t = bytes.toString(Charsets.ISO_8859_1)
            assertFalse(name, nsecHex in t || "c2VjcmV0" in t || "keyset</map>" in t)
        }
        val leftOut = z.manifest["left_out"].toString()
        assertTrue("nsec" in leftOut && "file_encryption_key" in leftOut)
        assertTrue(z.summary.leftOut.any { "nsec" in it })
        assertEquals("wss://relay.example", Json.parseToJsonElement(z.text("stores/erv_secure_prefs/values.json"))
            .jsonObject["relay_urls"]!!.jsonObject["value"]!!.jsonArray.single().jsonPrimitive.content)
        assertTrue(z.summary.complete)
        assertFalse(nsecHex in secure().toString())
    }

    @Test
    fun an_unlisted_store_makes_the_export_incomplete_and_is_not_copied() {
        writeDataStore(filesDir, "erv_brand_new", stringPreferencesKey("x") to "{}")
        File(filesDir, "mystery.bin").writeText("??")
        val z = export()
        assertFalse(z.summary.complete)
        assertTrue(z.problems.any { "erv_brand_new" in it } && z.problems.any { "mystery.bin" in it })
        assertTrue(z.entries.keys.none { "mystery" in it || "brand_new" in it })
    }

    @Test
    fun library_files_do_not_make_it_incomplete() {
        File(filesDir, "profileInstalled").writeText("x")
        File(data, "shared_prefs/com.google.mlkit.internal.xml").writeText("<map/>")
        File(data, "databases").mkdirs()
        File(data, "databases/com.google.android.datatransport.events").writeText("x")
        assertEquals(emptyList<String>(), export().problems)
    }

    @Test
    fun a_damaged_store_is_kept_raw_and_reported() {
        val f = File(filesDir, "datastore/erv_cardio.preferences_pb")
        f.writeBytes(f.readBytes().copyOf(50))
        val z = export()
        assertFalse(z.summary.complete)
        assertArrayEquals(f.readBytes(), z.entries["raw/erv_cardio.preferences_pb"])
        assertTrue(z.problems.any { "erv_cardio" in it })
        assertTrue("stores/erv_weight_training/weight_training_state.json" in z.entries)
    }

    @Test
    fun current_state_that_is_not_json_is_reported() {
        writeDataStore(filesDir, "erv_programs", stringPreferencesKey("programs_library_state") to "{oops")
        val z = export()
        assertFalse(z.summary.complete)
        assertEquals("{oops", z.text("stores/erv_programs/programs_library_state.json"))
    }

    @Test
    fun a_locked_keystore_is_reported_without_its_message() {
        secure = { throw IOException("secret detail") }
        val z = export()
        assertFalse(z.summary.complete)
        assertTrue(z.problems.any { "erv_secure_prefs" in it })
        assertFalse("secret detail" in z.text("manifest.json"))
    }

    @Test
    fun exporting_changes_nothing_on_disk() {
        fun snapshot() = data.walkTopDown().associate { it.path to (if (it.isFile) sha(it.readBytes()) else "dir") to it.lastModified() }
        val before = snapshot()
        export()
        assertEquals(before, snapshot())
    }

    @Test
    fun the_finished_zip_can_be_checked() {
        val good = export().bytes
        assertNull(checkFullExport(ByteArrayInputStream(good)))
        for (cut in listOf(1, 10, 30, good.size / 2)) {
            assertNotNull("cut $cut", checkFullExport(ByteArrayInputStream(good.copyOf(good.size - cut))))
        }
        assertNotNull(checkFullExport(ByteArrayInputStream(ByteArray(0))))
    }

    @Test
    fun a_full_disk_stops_the_export_instead_of_reporting_success() {
        val full = object : java.io.OutputStream() {
            var left = 300
            override fun write(b: Int) { if (left-- <= 0) throw IOException("No space left") }
        }
        assertThrows(ExportWriteException::class.java) { FullExporter(source).export(full) }
    }

    /** 160 MB of history through a 48 MB heap: only passes when nothing is held in memory whole. */
    @Test
    fun a_long_history_streams_in_a_small_heap() {
        val dir = tmp.newFolder("big")
        val p = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/java").path, "-Xmx48m", "-cp", System.getProperty("java.class.path"),
            "com.erv.app.fullexport.BigExportMain", dir.path,
        ).redirectErrorStream(true).redirectOutput(File(dir, "log.txt")).start()
        assertTrue("timed out", p.waitFor(100, TimeUnit.SECONDS))
        assertEquals(File(dir, "log.txt").readText(), 0, p.exitValue())
    }
}

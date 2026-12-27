package com.erv.app.local

import androidx.datastore.preferences.core.Preferences
import com.erv.app.fullexport.*
import com.erv.app.hr.HeartRateRecording
import com.erv.app.server.ServerGoldenExportTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

/**
 * "Export everything" after the move. The file it makes of the made-up phone is checked in for the
 * server's import tests (`server/tests/golden/phone_moved.zip`), as `ServerGoldenExportTest` does.
 */
class MovedExportTest {
    @get:Rule val tmp = TemporaryFolder()

    private val names = ErvData.storeNames
    private lateinit var data: File
    private val files get() = File(data, "files")
    private val nsec = "0f".repeat(32)

    private fun open(): LocalDb {
        File(data, "databases").mkdirs()
        return LocalDb(TestSql(File(data, "databases/erv_local.db")), DetailFiles(File(files, "details")), now = { 1_720_000_000 })
    }

    private fun export(db: LocalDb?): Pair<FullExportSummary, Map<String, String>> {
        val source = object : FullExportSource {
            override val app = ExportAppInfo("com.erv.app", "test", 1)
            override val filesDir = files
            override val sharedPrefsDir = File(data, "shared_prefs")
            override val databasesDir = File(data, "databases")
            override fun sharedPreferences(name: String): Map<String, Any?> = mapOf("stretch_builtin_offered_revision" to 4)
            override fun secureSettings() = SecureSettings(mapOf("pubkey" to "ab".repeat(32)), listOf("nsec"), listOf(nsec))
            override val database = db?.let { MovedData(it, names, it::load) }
        }
        val out = ByteArrayOutputStream()
        val summary = FullExporter(source, nowEpochSeconds = { 1_720_000_000 }).export(out)
        bytes = out.toByteArray()
        assertEquals(null, checkFullExport(ByteArrayInputStream(bytes)))
        return summary to entries(bytes)
    }
    private lateinit var bytes: ByteArray

    private fun entries(zip: ByteArray): Map<String, String> = linkedMapOf<String, String>().also { out ->
        ZipInputStream(ByteArrayInputStream(zip)).use { z -> generateSequence { z.nextEntry }.forEach { out[it.name] = z.readBytes().toString(Charsets.ISO_8859_1) } }
    }

    private fun movedPhone(): LocalDb {
        data = tmp.newFolder()
        files.mkdirs()
        ServerGoldenExportTest().stores(files)
        return open().also { Move(it, OldStores(files), names.toList()).run(1_720_000_000); File(files, "erv_local_moved").createNewFile() }
    }

    @Test
    fun export_reads_the_new_database_and_the_old_stores() {
        val db = movedPhone()
        val (before, old) = export(null)
        val (after, new) = export(db)
        assertTrue(after.problems.toString(), after.complete)
        assertEquals(before.counts, after.counts)
        // The same files in the same places; the order of a day's fields may differ in one of them.
        val same = old.keys.filter { it != "manifest.json" && !it.startsWith("stores/erv_heat_cold/") }
        assertTrue("${same.size}", same.size > 25)
        for (name in same) assertEquals(name, old[name], new[name])
        // And everything as it was before the update.
        for (name in old.keys.filter { n -> names.any { n.startsWith("stores/$it/") } }) {
            assertEquals(name, old[name]?.replace("\"stores/", "\"before_update/stores/"), new["before_update/$name"])
        }

        val golden = File(generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }.first { File(it, "shared/test-cases").isDirectory }, "server/tests/golden/phone_moved.zip")
        if (System.getenv("ERV_WRITE_SHARED") != null) golden.writeBytes(bytes)
        assertTrue("run with ERV_WRITE_SHARED=1 to make it", golden.exists())
        assertEquals("server/tests/golden/phone_moved.zip is out of date", new, entries(golden.readBytes()))
    }

    @Test
    fun a_workout_in_progress_and_deletions_are_in_the_export() {
        val db = movedPhone()
        db.putLive(LocalDb.CARDIO_TIMER, "cardio_timer", """{"session":{}}""")
        val log = DbLiveLog(db)
        log.begin("gps", "77"); log.add("gps", "-30.5,-120.25,78,"); log.add("gps", "-30.6,-120.25,79,3.0")
        log.begin(HeartRateRecording.SECTION, "cardio:77"); log.add(HeartRateRecording.SECTION, "78,101")
        log.flush()
        val key = db.load("erv_weight_training").asMap().keys.first { it.name == "weight_training_state" }
        @Suppress("UNCHECKED_CAST")
        val text = db.load("erv_weight_training")[key as Preferences.Key<String>]!!
        val was = db.load("erv_weight_training")
        val next = was.toMutablePreferences().also { it[key] = text.replace(Regex("""\{"date":"2024-05-03".*?\]\}(?=\])"""), """{"date":"2024-05-03","workouts":[]}""") }
        assertFalse(text == next[key])
        db.sql.transaction { db.save("erv_weight_training", was, next) }
        val (summary, zip) = export(db)
        assertTrue(summary.problems.toString(), summary.complete)
        assertEquals("epoch=77\n-30.5,-120.25,78,\n-30.6,-120.25,79,3.0\n", zip["app/cardio_live_gps.csv"])
        assertEquals("workout=cardio:77\n78,101\n", zip["app/live_heart_rate.csv"])
        assertEquals("""{"session":{}}""", zip["app/cardio_live_session.json"])
        assertTrue(zip.getValue("app/deleted_records.json"), "\"lift-2\"" in zip.getValue("app/deleted_records.json"))
        assertTrue(summary.warnings.toString(), summary.warnings.any { "in progress" in it })
        assertTrue("\"live_points\": 2" in zip.getValue("manifest.json"))
        assertEquals(1L, summary.counts["cardio_session_in_progress"])
    }

    /** With a server, some of it is only there, and some versions were put aside. */
    @Test
    fun the_export_of_a_connected_phone_says_what_is_only_on_the_server() {
        val db = movedPhone()
        db.sql.exec("INSERT INTO kept_versions (type, app_id, part, json, side, why, at) VALUES ('goal', 'g', 'erv_prefs/goals_json_v1', '{\"id\":\"g\",\"title\":\"Old\"}', 'server', 'not_chosen', 5)")
        val d = db.allDetails().first { it.role != LocalDb.PHOTO }
        db.sql.exec("UPDATE details SET on_phone = 0 WHERE content_sha256 = ?", d.hash)
        db.details.file(d.hash).delete()
        val (summary, zip) = export(db)
        assertTrue(summary.problems.toString(), summary.complete)
        assertTrue(summary.warnings.toString(), summary.warnings.any { "only on your server" in it })
        assertTrue("Old" in zip.getValue("app/kept_versions.json"))
    }

    @Test
    fun a_secret_is_scrubbed_from_the_new_database_and_the_old_copy() {
        val db = movedPhone()
        val key = androidx.datastore.preferences.core.stringPreferencesKey("note")
        val was = db.load("erv_prefs")
        db.sql.transaction { db.save("erv_prefs", was, was.toMutablePreferences().also { it[key] = "key $nsec end" }) }
        val (_, zip) = export(db)
        assertTrue(zip.values.none { nsec in it })
        assertTrue("[REDACTED]" in zip.getValue("stores/erv_prefs/values.json"))
    }

    @Test
    fun what_is_missing_or_unknown_is_a_problem() {
        val db = movedPhone()
        val gps = db.allDetails().first { it.role == "gps" }
        db.details.file(gps.hash).delete()
        File(data, "databases/erv_local.db.damaged-5").writeText("x")
        val (summary, _) = export(db)
        assertFalse(summary.complete)
        assertTrue(summary.problems.toString(), summary.problems.any { "gps of one record is missing" in it })
        assertTrue(summary.problems.toString(), summary.problems.any { "damaged-5" in it })
        // A damaged old copy is only a warning: the data is in the database.
        File(files, "datastore/erv_fasting.preferences_pb").writeBytes(byteArrayOf(0x0A, 5, 1, 2))
        assertTrue(export(db).first.warnings.any { "erv_fasting" in it })
    }
}

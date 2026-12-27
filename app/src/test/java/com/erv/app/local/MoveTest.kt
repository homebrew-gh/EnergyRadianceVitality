package com.erv.app.local

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.erv.app.fullexport.writeDataStore
import com.erv.app.server.ServerGoldenExportTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** INVARIANTS O10: the move happens in place. All data here is made up. */
class MoveTest {
    @get:Rule val tmp = TemporaryFolder()

    private val names = listOf(
        "erv_prefs", "erv_weight_training", "erv_cardio", "erv_workouts", "erv_programs", "erv_unified_routines", "erv_stretching",
        "erv_heat_cold", "erv_light_therapy", "erv_supplements", "erv_fasting", "erv_body_tracker", "erv_routine_reminders",
    )

    private fun oldPhone(): File = tmp.newFolder().also { files ->
        ServerGoldenExportTest().stores(files)
        File(files, "body_tracker_photos/in-no-log.jpg").writeBytes(ByteArray(300_000) { (it * 7).toByte() })
        writeDataStore(
            files, "erv_cardio",
            stringPreferencesKey("cardio_state__unreadable_1700000000") to """{"logs":"broken"}""",
            stringPreferencesKey("cardio_state") to cardio(files),
        )
        writeDataStore(files, "erv_prefs", booleanPreferencesKey("x_flag") to false, stringSetPreferencesKey("x_set") to setOf("a,b", "c\"d"))
    }

    /** The made-up sessions, plus a day out of order, an empty day, a long one and fields this version doesn't know. */
    private fun cardio(files: File): String {
        val stored = OldStores(files).read("erv_cardio")[stringPreferencesKey("cardio_state")]!!
        val beats = (0 until 20_000).joinToString(",") { """{"epochSeconds":${1_600_000_000 + it},"bpm":${90 + it % 70}}""" }
        val more = """{"date":"2023-01-05","sessions":[]},{"date":"2023-01-02","note":"new","sessions":[{"id":"long","unknown":[1.0,"é"],"heartRate":{"avgBpm":99,"samples":[$beats]},"gpsTrack":{"points":[{"lat":1.10,"lon":2e1,"epochSeconds":5,"hdop":0.8}],"source":"x"}}]}"""
        return stored.replace(""""logs":[""", """"logs":[$more,""")
    }

    private fun db(dir: File, before: (String) -> Unit = {}) = TestSql(File(dir, "new.db")).let { sql ->
        LocalDb(sql, DetailFiles(File(dir, "details"))).also { sql.beforeWrite = before }
    }
    private fun move(db: LocalDb, files: File) = Move(db, OldStores(files), names)
    private fun hashes(files: File) = files.walkTopDown().filter { it.isFile }.associate { it.relativeTo(files).path to (sha256(it.readBytes()) to it.lastModified()) }

    @Test
    fun old_stores_move_whole() {
        val files = oldPhone()
        val before = hashes(files)
        val db = db(tmp.newFolder())
        move(db, files).run(5)
        assertTrue(move(db, files).isDone())
        val old = OldStores(files)
        for (name in names - "erv_cardio" - "erv_heat_cold") assertEquals(name, old.read(name).asMap(), db.load(name).asMap())
        val key = stringPreferencesKey("cardio_state")
        val a = Splitter.split(Shapes.byPlace.getValue("erv_cardio/cardio_state"), old.read("erv_cardio")[key]!!)!!
        val b = Splitter.split(Shapes.byPlace.getValue("erv_cardio/cardio_state"), db.load("erv_cardio")[key]!!)!!
        assertEquals(a.items.map { it.id to a.raw(it) }.toMap(), b.items.map { it.id to b.raw(it) }.toMap())
        assertTrue(b.rest, """"note":"new"""" in b.rest && "2023-01-05" in b.rest)
        assertEquals("""{"logs":"broken"}""", db.load("erv_cardio")[stringPreferencesKey("cardio_state__unreadable_1700000000")])
        // Photos, also the one in no log.
        val photos = db.photos()
        assertEquals(setOf("photo-1", "in-no-log"), photos.keys)
        for ((id, hash) in photos) {
            assertTrue(File(files, "body_tracker_photos/$id.jpg").readBytes().contentEquals(db.details.file(hash).readBytes()))
        }
        val counts = db.fact("moved_counts")!!
        assertTrue(counts, """"hr_samples":20075""" in counts && """"gps_points":51""" in counts && """"photo_files":2""" in counts && """"cardio_sessions":3""" in counts)
        assertEquals("old stores", before, hashes(files))
    }

    @Test
    fun old_stores_untouched() {
        val files = oldPhone()
        val before = hashes(files)
        val db = db(tmp.newFolder())
        move(db, files).run(5)
        // Used afterwards, too.
        val key = stringPreferencesKey("cardio_state")
        val was = db.load("erv_cardio")
        db.sql.transaction { db.save("erv_cardio", was, was.toMutablePreferences().also { it[key] = """{"logs":[]}""" }) }
        db.deletePhoto("photo-1")
        db.sweepFiles()
        assertEquals(before, hashes(files))
    }

    @Test
    fun release_is_an_update() {
        val root = generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }.first { File(it, "prepare-zapstore-release.sh").isFile }
        val gradle = File(root, "app/build.gradle.kts").readText()
        assertTrue("applicationId = \"com.erv.app\"" in gradle)
        assertFalse("applicationIdSuffix" in gradle)
        // The version code is the date, so a later release is always higher.
        assertTrue("releaseDate.format(DateTimeFormatter.BASIC_ISO_DATE).toInt() * 100 + releaseSequence" in gradle)
        // The built file is checked for its package, key and version before it is called ready.
        val script = File(root, "prepare-zapstore-release.sh").readText()
        assertTrue(script.indexOf("scripts/check-release-apk.sh") in script.indexOf("./gradlew assembleRelease") until script.indexOf("Release artifacts ready"))
        val check = File(root, "scripts/check-release-apk.sh").readText()
        assertTrue("package=\"com.erv.app\"" in check && Regex("certificate=\"[0-9a-f]{64}\"").containsMatchIn(check))
    }

    @Test
    fun kill_at_every_step_of_the_move() {
        val files = oldPhone()
        val before = hashes(files)
        var steps = 0
        move(db(tmp.newFolder()) { steps++ }, files).run(5)
        assertTrue("$steps", steps > 60)
        for (n in (0 until steps).filter { it < 12 || it % 7 == 0 || it > steps - 6 }) {
            val dir = tmp.newFolder()
            var at = 0
            val first = db(dir) { if (at++ == n) throw Killed() }
            try { move(first, files).run(5); fail("step $n") } catch (_: Killed) { }
            first.sql.close()
            val second = db(dir)
            assertFalse("step $n", move(second, files).isDone())
            assertEquals("step $n", emptyMap<String, Long>(), second.counts())
            move(second, files).run(6)
            assertEquals(OldStores(files).read("erv_prefs").asMap(), second.load("erv_prefs").asMap())
            assertEquals(3L, second.counts()["cardio_session"])
            // Nothing is left behind by the first try.
            assertEquals(second.allDetails().map { it.hash }.toSet(), second.details.dir.list()!!.toSet())
            second.sql.close()
        }
        assertEquals(before, hashes(files))
    }

    @Test
    fun failed_move_keeps_old_app_working() {
        // A damaged store, and a copy that comes out different.
        val damaged = oldPhone()
        File(damaged, "datastore/erv_fasting.preferences_pb").writeBytes(byteArrayOf(0x0A, 5, 1, 2))
        val changed = oldPhone()
        for ((files, before) in listOf(damaged to { _: LocalDb, _: String -> }, changed to { db: LocalDb, sql: String ->
            if ("moved_counts" !in sql && "INTO details" in sql) db.details.dir.listFiles()!!.forEach { it.writeBytes(byteArrayOf(1)) }
        })) {
            val hashes = hashes(files)
            lateinit var db: LocalDb
            db = db(tmp.newFolder()) { before(db, it) }
            try { move(db, files).run(5); fail() } catch (_: Exception) { }
            assertFalse(move(db, files).isDone())
            assertEquals(emptyMap<String, Long>(), db.counts())
            assertEquals(hashes, hashes(files))
        }
    }

    @Test
    fun an_empty_phone_moves_too() {
        val db = db(tmp.newFolder())
        move(db, tmp.newFolder()).run(5)
        assertTrue(move(db, tmp.newFolder()).isDone())
        assertEquals(emptyMap<String, Long>(), db.counts())
    }

    @Test
    fun nothing_moves_during_a_workout() {
        assertFalse(OldStores(oldPhone()).workoutInProgress())
        val timer = oldPhone().also { File(it, "cardio_live_session.json").writeText("{}") }
        assertTrue(OldStores(timer).workoutInProgress())
        val lift = tmp.newFolder().also { writeDataStore(it, "erv_prefs", stringPreferencesKey("live_weight_workout_draft_json_v1") to "{}") }
        assertTrue(OldStores(lift).workoutInProgress())
        fun run(active: String) = tmp.newFolder().also {
            writeDataStore(it, "erv_workouts", stringPreferencesKey("workout_library_state") to """{"workouts":[],"activeRun":$active}""")
        }
        assertTrue(OldStores(run("""{"startedAtEpochSeconds":5}""")).workoutInProgress())
        assertFalse(OldStores(run("""{"startedAtEpochSeconds":null}""")).workoutInProgress())
        assertFalse(OldStores(run("null")).workoutInProgress())
    }
}

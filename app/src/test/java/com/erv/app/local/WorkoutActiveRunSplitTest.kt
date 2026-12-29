package com.erv.app.local

import android.content.Context
import android.content.ContextWrapper
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.erv.app.fullexport.writeDataStore
import com.erv.app.weighttraining.WeightSet
import com.erv.app.workouts.Workout
import com.erv.app.workouts.WorkoutActiveRun
import com.erv.app.workouts.WorkoutItem
import com.erv.app.workouts.WorkoutLibraryState
import com.erv.app.workouts.WorkoutRepository
import com.erv.app.workouts.WorkoutSegment
import com.erv.app.workouts.WorkoutSegmentKind
import com.erv.app.workouts.WorkoutSessionEvent
import com.erv.app.workouts.WorkoutWeightPrescription
import com.erv.app.workouts.standaloneRun
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WorkoutActiveRunSplitTest {
    @get:Rule val tmp = TemporaryFolder()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
        prettyPrint = false
    }

    private val stateKey = stringPreferencesKey("workout_library_state")
    private val activeRunKey = stringPreferencesKey("workout_active_run_state")

    private class TestEnv(
        val context: Context,
        val sql: TestSql,
        val db: LocalDb,
        val stores: LocalStores,
        val repository: WorkoutRepository,
        val written: MutableList<String>,
    ) : AutoCloseable {
        override fun close() {
            ErvData.clearInTest(context)
            sql.close()
        }
    }

    private fun openEnv(): TestEnv {
        val dir = tmp.newFolder()
        val written = ArrayList<String>()
        val sql = TestSql(File(dir, "erv_local.db"))
        val db = LocalDb(sql, DetailFiles(File(dir, "details")), now = { 1_720_000_000L })
        sql.beforeWrite = { written += it }
        val stores = LocalStores(db, io = Dispatchers.Unconfined)
        val context: Context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = dir
        }
        ErvData.useInTest(context, stores)
        return TestEnv(context, sql, db, stores, WorkoutRepository(context), written)
    }

    private fun sampleWorkout(id: String, name: String = "Workout $id"): Workout = Workout(
        id = id,
        name = name,
        segments = listOf(
            WorkoutSegment(
                id = "seg-$id",
                kind = WorkoutSegmentKind.STRAIGHT_SETS,
                items = listOf(
                    WorkoutItem.Weight(
                        id = "item-$id",
                        exerciseId = "bench",
                        prescription = WorkoutWeightPrescription(
                            setCount = 3,
                            targetReps = 8,
                            restBetweenSetsSeconds = 90,
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun rawSetting(db: LocalDb, key: String): String? =
        db.sql.query(
            "SELECT value FROM settings WHERE store = 'erv_workouts' AND key = ?",
            key,
        ) { it.text(0)!! }.singleOrNull()

    @Test
    fun mid_workout_mutations_skip_records_table_and_library_key() = runBlocking {
        openEnv().use { env ->
            val workouts = (1..15).map { sampleWorkout("w$it") }
            env.repository.replaceAll(WorkoutLibraryState(workouts = workouts))
            env.repository.beginRun("w1")
            env.repository.startSession("w1")

            val libraryBefore = rawSetting(env.db, "workout_library_state")
            val activeRunBefore = rawSetting(env.db, "workout_active_run_state")
            assertNotNull(libraryBefore)
            assertNotNull(activeRunBefore)
            assertTrue(libraryBefore!!.contains("\"activeRun\":null"))

            env.written.clear()
            env.repository.applySessionEvent(WorkoutSessionEvent.SetLogged(WeightSet(reps = 8, weightKg = 80.0)))
            env.repository.adjustSessionCountdown(30)
            env.repository.markSessionLap()
            env.repository.setSessionStepPaused(true)
            env.repository.setSessionStepPaused(false)

            assertTrue(
                "Expected no SQL writes to records, got: ${env.written}",
                env.written.none { "records" in it },
            )
            assertEquals(libraryBefore, rawSetting(env.db, "workout_library_state"))
            assertNotEquals(activeRunBefore, rawSetting(env.db, "workout_active_run_state"))

            val state = env.repository.currentState()
            assertEquals(15, state.workouts.size)
            assertEquals("w1", state.activeRun?.workoutId)
            assertEquals(1, state.activeRun?.session?.records?.size)
        }
    }

    @Test
    fun legacy_embedded_active_run_reads_and_migrates_on_first_write() = runBlocking {
        openEnv().use { env ->
            val w = sampleWorkout("legacy-1")
            val legacyRun = WorkoutActiveRun(
                workoutId = w.id,
                workoutSnapshot = w,
                startedAtEpochSeconds = 1_720_000_000L,
            ).let {
                env.repository.replaceAll(WorkoutLibraryState(workouts = listOf(w)))
                env.repository.beginRun(w.id)
                env.repository.startSession(w.id)
                env.repository.currentState().activeRun!!
            }

            // Overwrite storage with the legacy single-key format.
            val legacyJson = json.encodeToString(
                WorkoutLibraryState.serializer(),
                WorkoutLibraryState(workouts = listOf(w), activeRun = legacyRun),
            )
            env.stores.store("erv_workouts").updateData { prefs ->
                prefs.toMutablePreferences().apply {
                    this[stateKey] = legacyJson
                    remove(activeRunKey)
                }.toPreferences()
            }
            val freshRepo = WorkoutRepository(env.context)

            assertNull(rawSetting(env.db, "workout_active_run_state"))
            assertEquals(legacyRun, freshRepo.currentState().activeRun)

            // First active-run write migrates activeRun out of workout_library_state.
            freshRepo.applySessionEvent(WorkoutSessionEvent.SetLogged(WeightSet(reps = 8, weightKg = 60.0)))
            val migratedLibrary = rawSetting(env.db, "workout_library_state")
            val migratedRun = rawSetting(env.db, "workout_active_run_state")
            assertNotNull(migratedLibrary)
            assertNotNull(migratedRun)
            assertTrue(migratedLibrary!!.contains("\"activeRun\":null"))

            // Subsequent active-run writes leave workout_library_state and records untouched.
            env.written.clear()
            freshRepo.adjustSessionCountdown(30)
            assertTrue(env.written.none { "records" in it })
            assertEquals(migratedLibrary, rawSetting(env.db, "workout_library_state"))
            assertNotEquals(migratedRun, rawSetting(env.db, "workout_active_run_state"))
        }
    }

    @Test
    fun drop_finished_samples_respects_split_active_run_key() = runBlocking {
        openEnv().use { env ->
            val w = sampleWorkout("w-live")
            env.repository.replaceAll(WorkoutLibraryState(workouts = listOf(w)))
            env.repository.beginRun(w.id)
            env.db.putLive("session-1", "workout", "{}")
            env.db.addSample("session-1", 1L, """{"bpm":120}""")

            env.db.dropFinishedSamples()
            assertNotNull(env.db.live("session-1"))
            assertEquals(1, env.db.samples("session-1").size)

            env.repository.clearActiveRun()
            assertNull(rawSetting(env.db, "workout_active_run_state"))
            env.db.dropFinishedSamples()
            assertNull(env.db.live("session-1"))
            assertTrue(env.db.samples("session-1").isEmpty())
        }
    }

    @Test
    fun old_stores_workout_in_progress_checks_split_and_legacy_keys() {
        fun split(runJson: String) = tmp.newFolder().also {
            writeDataStore(
                it,
                "erv_workouts",
                stateKey to """{"workouts":[],"activeRun":null}""",
                activeRunKey to runJson,
            )
        }
        assertTrue(OldStores(split("""{"startedAtEpochSeconds":5}""")).workoutInProgress())
        assertFalse(OldStores(split("""{"startedAtEpochSeconds":null}""")).workoutInProgress())

        fun legacy(activeJson: String) = tmp.newFolder().also {
            writeDataStore(
                it,
                "erv_workouts",
                stateKey to """{"workouts":[],"activeRun":$activeJson}""",
            )
        }
        assertTrue(OldStores(legacy("""{"startedAtEpochSeconds":5}""")).workoutInProgress())
        assertFalse(OldStores(legacy("null")).workoutInProgress())
    }

    @Test
    fun delete_workout_and_clear_all_manage_split_active_run_key() = runBlocking {
        openEnv().use { env ->
            val w1 = sampleWorkout("w1")
            val w2 = sampleWorkout("w2")
            env.repository.replaceAll(WorkoutLibraryState(workouts = listOf(w1, w2)))
            env.repository.beginRun("w1")

            env.repository.deleteWorkout("w2")
            assertEquals("w1", env.repository.currentState().activeRun?.workoutId)
            assertNotNull(rawSetting(env.db, "workout_active_run_state"))

            env.repository.deleteWorkout("w1")
            assertNull(env.repository.currentState().activeRun)
            assertNull(rawSetting(env.db, "workout_active_run_state"))

            val standalone = standaloneRun(sampleWorkout("standalone-1"), null, null)
            assertTrue(env.repository.startStandaloneRun(standalone))
            env.repository.clearAllData()
            assertTrue(env.repository.currentState().workouts.isEmpty())
            assertNull(env.repository.currentState().activeRun)
            assertNull(rawSetting(env.db, "workout_active_run_state"))
        }
    }
}

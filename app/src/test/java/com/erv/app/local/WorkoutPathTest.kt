package com.erv.app.local

import android.content.Context
import android.content.ContextWrapper
import com.erv.app.cardio.*
import com.erv.app.data.UserPreferences
import com.erv.app.server.ServerGoldenExportTest
import com.erv.app.weighttraining.*
import com.erv.app.workouts.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.time.LocalDate

/** INVARIANTS O1, O2 and O8 on the app's own repositories, over real SQLite. */
class WorkoutPathTest {
    @get:Rule val tmp = TemporaryFolder()

    private inner class Phone(name: String) {
        val files = File(tmp.root, name).apply { mkdirs() }
        val context: Context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
        }
        var writes = 0
        var stopAt = -1
        lateinit var sql: TestSql
        lateinit var stores: LocalStores
        lateinit var workouts: WorkoutRepository
        lateinit var weights: WeightRepository
        lateinit var cardio: CardioRepository
        lateinit var prefs: UserPreferences
        init { start() }

        /** The app starts, with nothing but what is on disk. */
        fun start() {
            stopAt = -1
            sql = TestSql(File(files, "p.db"))
            val db = LocalDb(sql, DetailFiles(File(files, "details")))
            db.sweepFiles()
            db.dropFinishedSamples()
            sql.beforeWrite = { if (stopAt >= 0 && writes == stopAt) throw Killed(); writes++ }
            stores = LocalStores(db)
            ErvData.useInTest(context, stores)
            prefs = UserPreferences(context)
            workouts = WorkoutRepository(context)
            weights = WeightRepository(context)
            cardio = CardioRepository(context, prefs)
        }
    }

    private val lifts = listOf("a", "b").map { WeightExercise("lift-$it", "Lift $it", "chest", WeightPushPull.PUSH, WeightEquipment.BARBELL) }

    private suspend fun Phone.begin(): String {
        val workout = standaloneWorkout(WeightRoutine("orbit", "Orbit", lifts.map { it.id }), { id -> lifts.firstOrNull { it.id == id } })
        assertTrue(workouts.startStandaloneRun(standaloneRun(workout, null, null)))
        return workout.id
    }

    /** What the session screen does after each step. */
    private suspend fun Phone.logFinished() = ErvData.atomically(context) {
        val run = workouts.currentState().activeRun!!
        for (section in run.sessionLiftSectionsToLog(run.sessionPlan())) {
            val session = run.weightSessionFor(section)
            weights.addWorkout(LocalDate.of(2024, 5, 1), session)
            workouts.recordSessionLiftLog(section, "2024-05-01", session.id)
        }
    }

    private fun nextEvent(run: WorkoutActiveRun): WorkoutSessionEvent? {
        val plan = run.sessionPlan()
        if (run.isSessionComplete(plan)) return null
        // A quick start then waits for more exercises until Finish is tapped.
        return when (plan.steps.getOrNull(run.session!!.stepIndex)) {
            null -> return null
            is WorkoutSessionStep.LiftSet -> WorkoutSessionEvent.SetLogged(WeightSet(5, 50.0 + run.session!!.stepIndex))
            else -> WorkoutSessionEvent.StepDone
        }
    }

    private suspend fun Phone.finishAll() {
        while (true) {
            val event = nextEvent(workouts.currentState().activeRun!!) ?: break
            workouts.applySessionEvent(event)
            logFinished()
        }
        workouts.endRunEarly()
        logFinished()
    }

    private suspend fun Phone.loggedSets() = weights.currentState().logs.flatMap { it.workouts }.map { w -> w.entries.map { it.sets.map { s -> s.weightKg } } }

    @Test
    fun kill_at_every_step_of_a_workout() {
        val whole = Phone("whole")
        val expected = runBlocking { whole.begin(); whole.writes = 0; whole.finishAll(); whole.loggedSets() }
        assertTrue("$expected", expected.flatten().flatten().size >= 4)
        val steps = whole.writes
        assertTrue("$steps", steps > 10)
        for (n in 0 until steps) {
            val phone = Phone("kill$n")
            runBlocking { phone.begin() }
            phone.writes = 0; phone.stopAt = n
            try { runBlocking { phone.finishAll() }; error("not stopped at $n") } catch (_: Killed) { }
            phone.start()
            runBlocking {
                assertNotNull("step $n: the workout is open", phone.workouts.currentState().activeRun)
                phone.logFinished()
                phone.finishAll()
                assertEquals("step $n: nothing lost or doubled", expected, phone.loggedSets())
            }
        }
    }

    @Test
    fun app_works_without_server() {
        // Any connection at all fails this test.
        val tried = ArrayList<String>()
        val before = ProxySelector.getDefault()
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI): List<Proxy> { tried += uri.toString(); return listOf(Proxy.NO_PROXY) }
            override fun connectFailed(uri: URI?, sa: SocketAddress?, e: java.io.IOException?) = Unit
        })
        try {
            val phone = Phone("alone")
            runBlocking {
                phone.begin()
                withTimeout(20_000) { phone.finishAll() }
                phone.workouts.clearActiveRun()
                phone.cardio.addSession(LocalDate.of(2024, 5, 1), CardioSession(id = "c", activity = CardioActivitySnapshot(builtin = CardioBuiltinActivity.RUN, displayLabel = "Run"), durationMinutes = 5, loggedAtEpochSeconds = 9))
            }
            phone.start()
            runBlocking {
                assertNull(phone.workouts.currentState().activeRun)
                assertEquals(1, phone.weights.currentState().logs.sumOf { it.workouts.size })
                assertEquals("c", phone.cardio.currentState().logs.single().sessions.single().id)
            }
            assertEquals(emptyList<String>(), tried)
        } finally {
            ProxySelector.setDefault(before)
        }
    }

    /** Everything a workout is recorded and saved through, with nothing that can reach a network. */
    @Test
    fun workout_path_makes_no_network_call() {
        val root = listOf(File("src/main/java/com/erv/app"), File("app/src/main/java/com/erv/app")).first { it.isDirectory }
        val path = root.resolve("local").listFiles()!!.toList() + listOf(
            "workouts/WorkoutRepository.kt", "workouts/WorkoutSessionEngine.kt", "workouts/WorkoutSessionRun.kt", "workouts/WorkoutSessionGps.kt",
            "hr/HeartRateRecording.kt", "hr/HeartRateBleViewModel.kt", "cardio/CardioLiveSessionStore.kt", "cardio/CardioGpsRecordingHub.kt",
            "cardio/CardioGpsForegroundService.kt", "ui/cardio/CardioLiveWorkoutViewModel.kt", "ui/weighttraining/WeightLiveWorkoutViewModel.kt",
            "ui/workouts/SaveFinishedWorkout.kt", "data/UserPreferences.kt",
        ).map(root::resolve)
        val network = Regex("""okhttp|java\.net\.|HttpURLConnection|RelayPool|RelayPublishOutbox|TrainingDayLogRelaySync|Blossom\w*Client""")
        for (file in path) {
            val uses = file.readLines().filter { line -> !line.trim().startsWith("*") && !line.trim().startsWith("//") && network.containsMatchIn(line) }
            assertEquals(file.name, emptyList<String>(), uses)
        }
        // The two log books tell relays, but only from the background, after the save.
        for (name in listOf("weighttraining/WeightRepository.kt", "cardio/CardioRepository.kt")) {
            val text = root.resolve(name).readText()
            val body = text.substringAfter("private fun syncDayLogToRelay(").substringBefore("\n    }\n")
            assertTrue(name, body.substringAfter(") {").trim().let { "relaySyncScope.launch {" in it && it.indexOf("relaySyncScope.launch") < it.indexOf("queueDayLogForRelay") })
            assertEquals(name, 1, Regex("queueDayLogForRelay").findAll(text).count())
        }
    }

    @Test
    fun workout_steps_not_slowed_by_stalled_sync() = runBlocking {
        val phone = Phone("stalled")
        phone.begin()
        // Something that reads everything and then never gets an answer, as a server that hangs.
        val never = CompletableDeferred<Unit>()
        val sync = launch(Dispatchers.IO) {
            phone.weights.state.collect { never.await() }
        }
        val another = launch(Dispatchers.IO) { phone.workouts.currentState(); never.await() }
        delay(50)
        val started = System.nanoTime()
        withTimeout(20_000) { phone.finishAll() }
        val slowest = (System.nanoTime() - started) / 1_000_000
        assertTrue("$slowest ms", slowest < 15_000)
        sync.cancel(); another.cancel()
    }

    /** The same with the real sync, against a server that takes the request and never answers. */
    @Test
    fun workout_steps_not_slowed_by_a_stalled_server() = runBlocking {
        val phone = Phone("stalled-server")
        phone.begin()
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val never = object : com.erv.app.sync.Net {
            suspend fun hang(): Nothing { asked.incrementAndGet(); CompletableDeferred<Nothing>().await() }
            override suspend fun send(method: String, path: String, body: kotlinx.serialization.json.JsonElement?) = hang()
            override suspend fun upload(path: String, bytes: ByteArray) = hang()
            override suspend fun download(path: String) = hang()
        }
        phone.stores.sync { db, _ -> db.setFact("sync_owner", "someone") }
        val catalog = object : com.erv.app.sync.Engine.Catalog { override fun has(type: String, id: String) = false; override fun builtIn(type: String, id: String): String? = null }
        val sync = launch(Dispatchers.IO) { com.erv.app.sync.Engine(phone.stores, never, "someone", "home", catalog).round() }
        withTimeout(10_000) { while (asked.get() == 0) delay(10) }
        val started = System.nanoTime()
        withTimeout(20_000) { phone.finishAll() }
        val slowest = (System.nanoTime() - started) / 1_000_000
        assertTrue("[O1] $slowest ms", slowest < 15_000)
        assertTrue("[O1] the sync ended, so nothing was tested", sync.isActive)
        sync.cancel()
    }
}

package com.erv.app.sync

import com.erv.app.cardio.*
import com.erv.app.local.*
import com.erv.app.server.ServerGoldenExportTest
import com.erv.app.weighttraining.*
import com.erv.app.workouts.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.time.LocalDate
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** A real server, the phone's real storage and sync code, and made-up data. */
internal abstract class SyncTestBase {
    @get:Rule val tmp = TemporaryFolder()
    private val open = java.util.Collections.synchronizedList(ArrayList<AutoCloseable>())
    protected fun closeNow(resource: AutoCloseable) { open.remove(resource); resource.close() }
    @After fun closeAll() = open.toList().asReversed().forEach { it.close() }

    protected fun server(golden: Boolean = false, key: String = "ab".repeat(32)) = TestServer(golden, key).also { open += it }
    protected fun me(net: Net) = runBlocking { (net.send("GET", "/me/profile") as JsonObject).str("id")!! }
    private fun folder() = synchronized(tmp) { tmp.newFolder() }

    /** A phone signed in to [server]. [golden]: with the data of the golden export, moved to the database. */
    protected fun phone(server: TestServer, golden: Boolean = false): TestPhone {
        val net = server.signIn()
        val phone = TestPhone(folder(), net, me(net)).also { open += it }
        if (golden) {
            val files = folder()
            ServerGoldenExportTest().stores(files)
            Move(phone.db, OldStores(files), ErvData.storeNames.toList()).run(1_720_000_000)
        }
        return phone
    }

    /** How many live records of each type the server has. */
    protected fun onServer(server: TestServer): Map<String, Int> = server.count(Mapping.PLURAL.keys)

    /** The server holds exactly one copy of every record of [p], the same as here, with every point and sample. */
    protected fun assertAllThere(rule: String, server: TestServer, p: TestPhone) {
        assertEquals("$rule left to send", emptyList<String>(), p.waiting())
        val here = p.db.sql.query("SELECT type, count(*) FROM records WHERE state NOT IN ('copy', 'built_in', 'deleted_here') GROUP BY type") { it.text(0)!! to it.long(1)!!.toInt() }.toMap()
        assertEquals("$rule one of each", here.toSortedMap(), onServer(server).filterValues { it > 0 }.toSortedMap())
        val other = phone(server)
        other.clock = p.clock
        assertTrue(other.sync())
        assertLines("$rule the same", p.texts(), other.texts())
        assertLines("$rule every point and sample", p.detail(), other.detail())
    }

    /** Says only which lines differ. */
    protected fun assertLines(about: String, expected: List<String>, was: List<String>) =
        assertEquals(about, (expected - was.toSet()).joinToString("\n"), (was - expected.toSet()).joinToString("\n"))

    protected fun each(of: Iterable<Int>, run: (Int) -> Unit) {
        val pool = Executors.newFixedThreadPool(6)
        try { pool.invokeAll(of.map { n -> Callable { run(n) } }).forEach { try { it.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause!! } } } finally { pool.shutdown() }
    }

    // --- a workout: 20 sets, then a run with GPS, with heart rate throughout ---

    protected val lifts = (1..4).map { WeightExercise("lift-$it", "Lift $it", "chest", WeightPushPull.PUSH, WeightEquipment.BARBELL) }
    private val t0 = 1_719_990_000L
    private fun heart(n: Int) = CardioHrScaffolding(avgBpm = 130, maxBpm = 150, minBpm = 100, samples = (0 until n).map { CardioHrSample(t0 + it, 100 + it % 50) })

    /** Records it as the app does. [between] runs after each step, as sync does in the background. */
    protected fun TestPhone.workout(between: (Int) -> Unit = {}) = runBlocking {
        val workout = standaloneWorkout(WeightRoutine("orbit", "Orbit", lifts.map { it.id }), { id -> lifts.firstOrNull { it.id == id } }, { 5 }, t0)
        assertTrue(workouts.startStandaloneRun(standaloneRun(workout, null, null)))
        var step = 0
        suspend fun log() = ErvData.atomically(context) {
            val run = workouts.currentState().activeRun!!
            for (section in run.sessionLiftSectionsToLog(run.sessionPlan())) {
                val s = run.weightSessionFor(section)
                weights.addWorkout(LocalDate.of(2024, 7, 3), s.copy(workoutLink = s.workoutLink?.copy(sessionHeartRate = heart(1800)), heartRate = heart(900)))
                workouts.recordSessionLiftLog(section, "2024-07-03", s.id)
            }
        }
        while (true) {
            val run = workouts.currentState().activeRun!!
            val plan = run.sessionPlan()
            if (run.isSessionComplete(plan)) break
            workouts.applySessionEvent(when (plan.steps.getOrNull(run.session!!.stepIndex)) {
                null -> break
                is WorkoutSessionStep.LiftSet -> WorkoutSessionEvent.SetLogged(WeightSet(5, 50.0 + run.session!!.stepIndex))
                else -> WorkoutSessionEvent.StepDone
            })
            log()
            between(step++)
        }
        workouts.endRunEarly(); log()
        val link = weights.currentState().logs.flatMap { it.workouts }.last().workoutLink!!
        cardio.addSession(LocalDate.of(2024, 7, 3), CardioSession(
            id = "run-of-$step", activity = CardioActivitySnapshot(builtin = CardioBuiltinActivity.RUN, displayLabel = "Run"), durationMinutes = 15, source = CardioSessionSource.DURATION_TIMER,
            startEpochSeconds = t0 + 900, endEpochSeconds = t0 + 1800, loggedAtEpochSeconds = t0 + 1800, heartRate = heart(1800),
            gpsTrack = CardioGpsTrack((0 until 900).map { CardioGpsPoint(-30.5 + it * 2.1e-5, -120.25 + it * 1.3e-5, t0 + 900 + it, 3.5) }), workoutLink = link.copy(itemId = "leg"),
        ))
        between(step)
        workouts.clearActiveRun()
        val sets = weights.currentState().logs.flatMap { it.workouts }.last().entries.sumOf { it.sets.size }
        assertTrue("$sets sets", sets >= 20)
    }
}

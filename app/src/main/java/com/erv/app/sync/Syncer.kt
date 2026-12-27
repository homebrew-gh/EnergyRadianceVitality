package com.erv.app.sync

import com.erv.app.local.LocalDb
import com.erv.app.local.LocalStores
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate

internal data class SyncState(
    val busy: Boolean = false,
    val step: Engine.Step? = null,
    val done: Int = 0,
    val of: Int = 0,
    /** Why the last try didn't get through. Null when it did. */
    val problem: String? = null,
    /** When everything last went through, in seconds. */
    val syncedAt: Long = 0,
    val counts: Tally = Tally(),
    /** Records the server had lost and got back from this phone. */
    val sentBack: Int = 0,
)

/** What is left to do, read from the phone's database. */
internal data class Tally(
    val waiting: Int = 0, val questions: Int = 0, val deletedThere: Int = 0, val refused: Int = 0, val recordings: Int = 0, val firstDone: Boolean = false,
) {
    val everythingThere get() = firstDone && waiting == 0 && questions == 0 && deletedThere == 0 && refused == 0 && recordings == 0
}

/** Keeps the phone and the server in step (SCHEMA §9.3): one round at a time, and never in the way of saving. */
internal class Syncer(
    private val session: Session,
    private val stores: suspend () -> LocalStores?,
    private val catalog: Engine.Catalog,
    private val scope: CoroutineScope,
    /** Ask for a try in this many seconds, even if the app is closed by then. */
    private val later: (Long) -> Unit = {},
    /** After a round, for what keeps a copy of its own. */
    private val shown: suspend () -> Unit = {},
    private val today: () -> LocalDate = LocalDate::now,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    private val net: (Http) -> Net = { it },
) {
    private val _state = MutableStateFlow(SyncState())
    val state: StateFlow<SyncState> = _state

    private val one = Mutex()
    @Volatile private var again = false
    private var failures = 0
    private var ticking: Job? = null
    private var soon: Job? = null

    /** Something was saved: send it shortly, together with what is saved right after it. */
    @Synchronized fun changed() {
        if (soon?.isActive == true) return
        // The app may be gone before it is sent.
        if (session.account.value.let { it.signedIn && it.connected }) later(60)
        soon = scope.launch { delay(SOON_MS); soon = null; run() }
    }

    fun request() { scope.launch { run() } }

    /** While the app is on screen, changes made elsewhere turn up without asking. */
    @Synchronized fun visible(yes: Boolean) {
        ticking?.cancel()
        ticking = if (yes) scope.launch { while (true) { run(); delay(EVERY_MS) } } else null
    }

    suspend fun recount() { stores()?.let { s -> val t = tally(s); _state.update { it.copy(counts = t) } } }

    /** True when everything got through, or there is nobody to send it to. */
    suspend fun run(): Boolean {
        // A change made during a round is taken by one right after it.
        again = true
        if (!one.tryLock()) return true
        try {
            var fine = true
            while (again && fine) { again = false; fine = round() }
            return fine
        } finally {
            one.unlock()
        }
    }

    /** Does [work] while no round is going on. */
    suspend fun <R> still(work: suspend () -> R): R = one.withLock { work() }

    private suspend fun round(): Boolean {
        val stores = stores() ?: return true
        val problem = try {
            if (!session.ready(stores)) { recount(); return true }
            val account = session.account.value
            val http = session.net() ?: return true
            _state.update { it.copy(busy = true) }
            val engine = engine(stores, http, account)
            val out = engine.round()
            if (out.resent > 0) _state.update { it.copy(sentBack = it.sentBack + out.resent) }
            shown()
            // Once a day is enough to make room.
            val day = today().toString()
            if (stores.sync { db, _ -> db.fact(DROPPED_ON) } != day) { engine.dropOld(); stores.sync { db, _ -> db.setFact(DROPPED_ON, day) } }
            if (out.failed > 0) "Your server had a problem with ${out.failed} of your records. ERV tries again later." else null
        } catch (e: Unreachable) {
            e.explain()
        } catch (e: ApiError) {
            if (e.status == 401) { session.expired(); "Your sign-in has ended. Sign in again to go on. Everything is still on this phone." } else "Your server had a problem (${e.text.ifEmpty { e.status.toString() }}). ERV tries again later."
        } catch (e: SignInProblem) {
            e.message
        }
        val tally = tally(stores)
        if (tally.everythingThere) stores.sync { db, _ -> if (db.fact(Engine.ALL_THERE) == null) db.setFact(Engine.ALL_THERE, now().toString()) }
        _state.update { it.copy(busy = false, step = null, done = 0, of = 0, problem = problem, syncedAt = if (problem == null) now() else it.syncedAt, counts = tally) }
        if (problem == null) failures = 0
        // It never gives up while something is waiting; it only asks less often, up to once an hour.
        else if (session.account.value.signedIn && (tally.waiting > 0 || tally.recordings > 0 || !tally.firstDone)) later(wait(failures++))
        return problem == null
    }

    private fun engine(stores: LocalStores, http: Http, account: Account) =
        Engine(stores, net(http), account.userId, account.household, catalog, today, now) { step, done, of -> _state.update { it.copy(step = step, done = done, of = of) } }

    /** Loads one workout's recordings to look at. False when that isn't possible now. */
    suspend fun load(part: String, id: String): Boolean {
        val stores = stores() ?: return false
        if (!session.ready(stores)) return false
        return try { engine(stores, session.net() ?: return false, session.account.value).load(part, id) } catch (e: Unreachable) { false } catch (e: ApiError) { false }
    }

    /** What the server has of each type now, to compare. */
    suspend fun onServer(): Map<String, Long>? = try {
        session.net()?.let { http -> (net(http).send("GET", "/households/${session.account.value.household}/sync/counts") as JsonObject).obj("counts")?.let { c -> c.keys.associateWith { k -> c.long(k) ?: 0 } } }
    } catch (e: Unreachable) { null } catch (e: ApiError) { null }

    fun choices(stores: LocalStores) = Choices(stores, session.account.value.userId, catalog, now)

    companion object {
        const val EVERY_MS = 60_000L
        const val SOON_MS = 2_000L
        const val DROPPED_ON = "sync_dropped_on"

        fun wait(failures: Int): Long = minOf(3600L, 30L shl minOf(failures, 7))

        suspend fun tally(stores: LocalStores): Tally = stores.sync { db, _ ->
            fun n(where: String) = db.sql.query("SELECT count(*) FROM records WHERE $where") { it.long(0)!!.toInt() }.single()
            Tally(
                waiting = n("(state = '${LocalDb.DELETED}' AND server_id IS NOT NULL AND note IS NULL) OR state IN ('${LocalDb.CHANGED}', '${LocalDb.PHONE_ONLY}')"),
                questions = n("state = '${LocalDb.NEEDS_CHOICE}' OR note = '${Apply.GONE_HERE}'"),
                deletedThere = n("state = '${LocalDb.DELETED_THERE}'"),
                refused = n("state = '${LocalDb.REFUSED}'"),
                recordings = db.sql.query("SELECT count(*) FROM details d JOIN records r ON r.part = d.part AND r.app_id = d.app_id WHERE d.on_phone = 1 AND d.confirmed_at IS NULL AND d.part <> '${Rows.KEPT}' AND r.state = '${LocalDb.SAME}'") { it.long(0)!!.toInt() }.single() +
                    // Photos are filed by themselves, and wait for the day that shows them.
                    db.sql.query("SELECT count(*) FROM details WHERE part = '${LocalDb.PHOTO_PART}' AND on_phone = 1 AND confirmed_at IS NULL") { it.long(0)!!.toInt() }.single(),
                firstDone = db.fact(Engine.FIRST_DONE) != null,
            )
        }
    }
}

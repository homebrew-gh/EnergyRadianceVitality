package com.erv.app.local

import android.content.Context
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import com.erv.app.sync.ServerSync
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.Instant
import kotlin.properties.ReadOnlyProperty

// The stores ERV used before it had a database. They are written only while the move to the
// database hasn't happened, and are left as they are after it (SCHEMA §10).
private val Context.oldPrefs by preferencesDataStore(name = "erv_prefs")
private val Context.oldWeight by preferencesDataStore(name = "erv_weight_training")
private val Context.oldCardio by preferencesDataStore(name = "erv_cardio")
private val Context.oldWorkouts by preferencesDataStore(name = "erv_workouts")
private val Context.oldPrograms by preferencesDataStore(name = "erv_programs")
private val Context.oldUnified by preferencesDataStore(name = "erv_unified_routines")
private val Context.oldStretching by preferencesDataStore(name = "erv_stretching")
private val Context.oldHeatCold by preferencesDataStore(name = "erv_heat_cold")
private val Context.oldLight by preferencesDataStore(name = "erv_light_therapy")
private val Context.oldSupplements by preferencesDataStore(name = "erv_supplements")
private val Context.oldFasting by preferencesDataStore(name = "erv_fasting")
private val Context.oldBody by preferencesDataStore(name = "erv_body_tracker")
private val Context.oldReminders by preferencesDataStore(name = "erv_routine_reminders")

private val oldStores: Map<String, (Context) -> DataStore<Preferences>> = linkedMapOf(
    "erv_prefs" to { c -> c.oldPrefs },
    "erv_weight_training" to { c -> c.oldWeight },
    "erv_cardio" to { c -> c.oldCardio },
    "erv_workouts" to { c -> c.oldWorkouts },
    "erv_programs" to { c -> c.oldPrograms },
    "erv_unified_routines" to { c -> c.oldUnified },
    "erv_stretching" to { c -> c.oldStretching },
    "erv_heat_cold" to { c -> c.oldHeatCold },
    "erv_light_therapy" to { c -> c.oldLight },
    "erv_supplements" to { c -> c.oldSupplements },
    "erv_fasting" to { c -> c.oldFasting },
    "erv_body_tracker" to { c -> c.oldBody },
    "erv_routine_reminders" to { c -> c.oldReminders },
)

/** Where the app keeps [name]: the database, or the old store while the move hasn't happened. */
fun ervDataStore(name: String): ReadOnlyProperty<Context, DataStore<Preferences>> {
    require(name in oldStores)
    return ReadOnlyProperty { context, _ ->
        val app = context.applicationContext
        object : DataStore<Preferences> {
            override val data: Flow<Preferences> = flow { emitAll(ErvData.place(app).store(name).data) }
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                ErvData.place(app).store(name).updateData(transform)
        }
    }
}

/** Opens the phone's data, moving it into the database first when that hasn't happened. */
object ErvData {
    sealed interface Status {
        /** [step] is the store being moved; null before anything is known. */
        data class Preparing(val step: String?) : Status
        /** [notice]: something the person should know. The app works. */
        data class Ready(val notice: String?) : Status
        /** The database is there but can't be opened now. Nothing is shown rather than old data. */
        data object CannotOpen : Status
    }

    /** Where the data is. [stores] is null while the app still runs on the old stores. */
    class Place internal constructor(private val context: Context, val stores: LocalStores?) {
        val liveLog: DbLiveLog? = stores?.let { DbLiveLog(it.db) }
        val photos = BodyPhotos(OldStores(context.filesDir).photosDir, stores)

        internal fun store(name: String): DataStore<Preferences> = stores?.store(name) ?: oldStores.getValue(name)(context)
    }

    /** The stores that live in the database. */
    val storeNames: Set<String> get() = oldStores.keys

    private const val TAG = "ErvData"
    private const val DB_NAME = "erv_local.db"

    private val _status = MutableStateFlow<Status>(Status.Preparing(null))
    val status: StateFlow<Status> = _status.asStateFlow()

    /** True once a save failed because the phone is full; cleared when the person has seen it. */
    private val _full = MutableStateFlow(false)
    val storageFull: StateFlow<Boolean> = _full.asStateFlow()
    fun storageFullSeen() { _full.value = false }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var place = CompletableDeferred<Place>()
    private var started = false

    /** Begins opening the data. Safe to call again; after [Status.CannotOpen] it tries once more. */
    @Synchronized
    fun open(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        scope.launch { decide(app) }
    }

    /** Puts the app on [stores], or on the old stores, without opening anything. Tests only. */
    internal fun useInTest(context: Context, stores: LocalStores?) {
        started = true
        place = CompletableDeferred(Place(context, stores))
        synchronized(inTest) { inTest[context] = Place(context, stores) }
    }
    /** Removes a test context registered by [useInTest] so closed phones do not accumulate in memory. */
    internal fun clearInTest(context: Context) {
        synchronized(inTest) { inTest.remove(context) }
    }
    /** Several made-up phones at once. Empty in the app. */
    private val inTest = java.util.IdentityHashMap<Context, Place>()

    suspend fun place(context: Context): Place {
        synchronized(inTest) { inTest[context] }?.let { return it }
        open(context)
        return place.await()
    }

    /** For callbacks that can't wait. The first screen waits for [status], so this returns at once. */
    fun placeNow(context: Context): Place = runBlocking { place(context) }

    /** Saves everything done in [block] in one step (see [LocalStores.atomically]). */
    suspend fun <R> atomically(context: Context, block: suspend () -> R): R =
        place(context).stores?.atomically(block) ?: block()

    /** The counts of what was moved, as `name` to number; null when nothing was. */
    suspend fun movedCounts(context: Context): String? = place(context).stores?.db?.fact("moved_counts")

    /** Whether the stores from before the database are still on the phone, unused. */
    suspend fun keepsOldCopy(context: Context): Boolean {
        val files = context.applicationContext.filesDir
        return place(context).stores != null && oldStoreFiles(files).any { it.isFile }
    }

    /** Deletes only the stores from before the database, once the person's server has everything. */
    suspend fun removeOldFiles(context: Context) {
        if (place(context).stores == null) return
        val files = context.applicationContext.filesDir
        oldStoreFiles(files).forEach { it.delete() }
        OldStores(files).photosDir.deleteRecursively()
        File(files, "cardio_live_gps.csv").delete()
    }

    private fun oldStoreFiles(files: File) = oldStores.keys.map { File(files, "datastore/$it.preferences_pb") }

    /**
     * Deletes the stores from before the database, for a person who deletes everything. Only when the
     * app doesn't use them any more.
     */
    suspend fun removeOldCopy(context: Context) {
        val stores = place(context).stores ?: return
        val files = context.applicationContext.filesDir
        oldStoreFiles(files).forEach { it.delete() }
        OldStores(files).photosDir.deleteRecursively()
        File(files, "cardio_live_gps.csv").delete()
        stores.write { it.forgetDeleted() }
    }

    /** To be called before everything is deleted, which [removeOldCopy] ends. */
    suspend fun startClearing(context: Context) { place(context).stores?.write { it.startClearing() } }

    private fun decide(app: Context) {
        val file = app.getDatabasePath(DB_NAME)
        val mark = File(app.filesDir, "erv_local_moved")
        var notice: String? = null
        try {
            // Before anything can be sent anywhere: whether the person's data belongs on their own server now.
            ServerSync.opening(app)
            var db = try {
                openDb(app, file)
            } catch (e: SQLiteDatabaseCorruptException) {
                val aside = setAside(file)
                if (mark.exists()) {
                    notice = "ERV's database was damaged. It was kept as $aside, and ERV went back to the copy from " +
                        "before the update. What you logged since the update is only in the damaged file. Please don't remove the app."
                }
                openDb(app, file)
            }
            val old = OldStores(app.filesDir)
            val move = Move(db, old, oldStores.keys.toList()) { _status.value = Status.Preparing(it) }
            if (!move.isDone()) {
                if (mark.exists() && notice == null) {
                    notice = "ERV's database was missing. ERV went back to the copy from before the update."
                }
                if (old.workoutInProgress()) {
                    db.sql.close()
                    return ready(Place(app, null), "Your data moves to ERV's new database the next time you open ERV after this workout.")
                }
                try {
                    move.run(System.currentTimeMillis() / 1000)
                } catch (e: Throwable) {
                    Log.e(TAG, "The move to the database failed (${e.javaClass.simpleName})")
                    db.sql.close()
                    val why = when {
                        e is MoveException -> e.message
                        AndroidSql.isFull(e) -> "there isn't enough free space on the phone"
                        e is OutOfMemoryError -> "the phone ran out of memory"
                        else -> e.javaClass.simpleName
                    }
                    return ready(Place(app, null), "ERV couldn't move your data to its new database ($why). Nothing was changed, and ERV works as before. It tries again the next time it starts.")
                }
            } else {
                db.sweepFiles()
                db.dropFinishedSamples()
                db.finishClearing()
            }
            if (!mark.exists()) mark.createNewFile()
            ServerSync.opened(db)
            val stores = LocalStores(db, isFull = AndroidSql::isFull, onFull = { _full.value = true })
            stores.onSaved = { ServerSync.of(app).syncer.changed() }
            ready(Place(app, stores), notice)
        } catch (e: Throwable) {
            Log.e(TAG, "The database could not be opened (${e.javaClass.simpleName})")
            // Never the old stores here: they may be out of date, and writing to them would split the data.
            synchronized(this) { started = false }
            _status.value = Status.CannotOpen
        }
    }

    private fun ready(at: Place, notice: String?) {
        place.complete(at)
        _status.value = Status.Ready(notice)
    }

    private fun openDb(app: Context, file: File): LocalDb {
        val sql = AndroidSql(file)
        try {
            val check = sql.query("PRAGMA quick_check(1)") { it.text(0) }.firstOrNull()
            if (check != "ok") throw SQLiteDatabaseCorruptException("quick_check")
            return LocalDb(sql, DetailFiles(File(app.filesDir, "details")))
        } catch (e: Throwable) {
            sql.close()
            throw e
        }
    }

    /** Renames a damaged database, so that it is never lost. Returns its new name. */
    private fun setAside(file: File): String {
        val name = "${file.name}.damaged-${Instant.now().epochSecond}"
        for (end in listOf("", "-wal", "-shm")) {
            val part = File(file.path + end)
            if (part.exists() && !part.renameTo(File(file.parentFile, name + end))) throw java.io.IOException("could not set the damaged database aside")
        }
        return name
    }
}

package com.erv.app.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * The change could not be written, because the phone is full. It is a cancellation so that whatever
 * was saving stops right there, quietly: nothing is cleared, and a workout in progress stays open.
 * The person is told through [LocalStores.onFull].
 */
class StorageFullException(cause: Throwable) : CancellationException("the phone's storage is full") {
    init { initCause(cause) }
}

/** The app's stores on top of [db]. Each looks like the DataStore it replaces. */
class LocalStores(
    val db: LocalDb,
    private val isFull: (Throwable) -> Boolean = { false },
    private val onFull: () -> Unit = {},
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Called after each change the app saved, for sync to send it. Never waited for. */
    @Volatile var onSaved: () -> Unit = {}

    private val loaded = HashMap<String, MutableStateFlow<Preferences>>()
    private val loading = Mutex()
    private val writing = Mutex()

    /** Changes made together. They reach the database in one transaction, and the screens after it. */
    private class Together(val owner: LocalStores) : AbstractCoroutineContextElement(Together) {
        val changed = LinkedHashMap<String, Preferences>()
        val also = ArrayList<(LocalDb) -> Unit>()
        companion object : CoroutineContext.Key<Together>
    }

    private suspend fun together(): Together? = currentCoroutineContext()[Together]?.takeIf { it.owner === this }

    private suspend fun stored(name: String): MutableStateFlow<Preferences> {
        synchronized(loaded) { loaded[name] }?.let { return it }
        return loading.withLock {
            synchronized(loaded) { loaded[name] } ?: withContext(io) { MutableStateFlow(db.load(name)) }
                .also { synchronized(loaded) { loaded[name] = it } }
        }
    }

    /**
     * Everything saved inside [block], in whichever store, is saved in one step: stopped at any
     * moment, the phone holds all of it or none.
     */
    suspend fun <R> atomically(block: suspend () -> R): R {
        if (together() != null) return block()
        return writing.withLock {
            val all = Together(this)
            val result = withContext(all) { block() }
            commit(all)
            result
        }
    }

    /** Something to write in the same step as the stores. */
    suspend fun write(change: (LocalDb) -> Unit) = atomically { together()!!.also += change }

    private suspend fun commit(all: Together) {
        val changes = all.changed.map { (name, new) -> Triple(name, stored(name), new) }.filter { (_, was, new) -> was.value != new }
        if (changes.isEmpty() && all.also.isEmpty()) return
        withContext(NonCancellable + io) {
            try {
                db.sql.transaction {
                    for ((name, was, new) in changes) db.save(name, was.value, new)
                    all.also.forEach { it(db) }
                }
            } catch (e: Exception) {
                if (!isFull(e)) throw e
                onFull()
                throw StorageFullException(e)
            }
            for ((_, was, new) in changes) was.value = new
        }
        onSaved()
    }

    /** What sync changed, so the screens can be shown it. */
    class Touched {
        internal val records = HashSet<Pair<String, String>>()
        internal val stores = HashSet<String>()
        internal fun record(part: String, id: String) {
            if (part in Shapes.byName) { records += part to id; stores += part.substringBefore('/') }
        }
        internal fun store(name: String) { stores += name }
    }

    /**
     * One step of sync, written in one transaction and then shown. It waits for a save that is under
     * way and a save waits for it, so [change] does no network request and never takes long.
     */
    internal suspend fun <R> sync(change: (LocalDb, Touched) -> R): R = writing.withLock { loading.withLock { synced(change) } }

    private suspend fun <R> synced(change: (LocalDb, Touched) -> R): R =
        withContext(NonCancellable + io) {
            val touched = Touched()
            val result = try {
                db.sql.transaction { change(db, touched) }
            } catch (e: Exception) {
                if (!isFull(e)) throw e
                onFull()
                throw StorageFullException(e)
            }
            for (name in touched.stores) {
                val shown = synchronized(loaded) { loaded[name] } ?: continue
                shown.value = db.load(name, shown.value, touched.records)
            }
            result
        }

    fun store(name: String): DataStore<Preferences> = object : DataStore<Preferences> {
        override val data: Flow<Preferences> = flow {
            val now = together()?.changed?.get(name)
            if (now != null) emit(now) else emitAll(stored(name))
        }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = atomically {
            val all = together()!!
            val old = all.changed[name] ?: stored(name).value
            val new = withContext(io) { transform(old) }.toPreferences()
            all.changed[name] = new
            new
        }
    }
}

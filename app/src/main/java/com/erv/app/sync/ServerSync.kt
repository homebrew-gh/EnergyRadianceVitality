package com.erv.app.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.erv.app.local.ErvData
import com.erv.app.local.LocalDb
import com.erv.app.local.LocalStores
import com.erv.app.nostr.CatalogStore
import com.erv.app.nostr.CatalogSync
import com.erv.app.nostr.CardioCatalogActivity
import com.erv.app.nostr.PrivateRelays
import com.erv.app.stretching.StretchCatalogEntry
import com.erv.app.stretching.StretchCatalogLoader
import com.erv.app.weighttraining.WeightExercise
import com.erv.app.weighttraining.defaultCatalogExercises
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.TimeUnit

/** The sign-in, encrypted with a key that never leaves this phone. */
private class EncryptedShelf(context: Context) : Shelf {
    private val prefs: SharedPreferences? = open(context) ?: run {
        // The phone lost the key. Signing in again is all it takes: the data isn't here.
        File(context.applicationInfo.dataDir, "shared_prefs/$NAME.xml").delete()
        open(context)
    }

    private fun open(context: Context): SharedPreferences? = runCatching {
        EncryptedSharedPreferences.create(
            NAME, MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC), context,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV, EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        ).also { it.getString(KEY, null) }
    }.onFailure { Log.w("ErvServer", "The saved sign-in can't be read: ${it.javaClass.simpleName}") }.getOrNull()

    override fun read(): String? = prefs?.getString(KEY, null)
    override fun write(value: String) { prefs?.edit()?.putString(KEY, value)?.commit() }

    private companion object { const val NAME = "erv_server_account"; const val KEY = "account" }
}

/** The exercises, stretches and activities the app comes with. */
internal class AppCatalog(private val stretches: () -> List<StretchCatalogEntry>) : Engine.Catalog {
    private val json = Json { encodeDefaults = true }
    private val all: Map<String, Map<String, String>> by lazy {
        mapOf(
            "exercise" to defaultCatalogExercises().associate { it.id to json.encodeToString(WeightExercise.serializer(), it) },
            "stretch" to stretches().associate { it.id to json.encodeToString(StretchCatalogEntry.serializer(), it) },
            "cardio_activity" to CatalogSync.bundledCardioCatalogPayload().activities.associate { it.id to json.encodeToString(CardioCatalogActivity.serializer(), it) },
        )
    }
    override fun has(type: String, id: String) = all[type]?.containsKey(id) == true
    override fun builtIn(type: String, id: String) = all[type]?.get(id)
}

/** The app's one connection to the person's server. */
internal object ServerSync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    class Parts(val session: Session, val syncer: Syncer, val catalog: Engine.Catalog)

    @Volatile private var parts: Parts? = null

    private val _connected = MutableStateFlow(false)
    /** Whether this phone's data has a server. True also while signed out or away from it. */
    val connected: StateFlow<Boolean> = _connected

    fun of(context: Context): Parts = parts ?: synchronized(this) {
        parts ?: run {
            val app = context.applicationContext
            val catalog = AppCatalog { StretchCatalogLoader.load(app) }
            val session = Session(EncryptedShelf(app), catalog)
            Parts(
                session, Syncer(
                    session, { ErvData.place(app).stores }, catalog, scope,
                    later = { seconds -> SendLater.ask(app, seconds) }, shown = { CatalogStore.get(app).hydrateFromDisk() },
                ), catalog,
            ).also { parts = it }
        }
    }

    /** The phone's data is being opened, and nothing uses it yet. */
    fun opening(app: Context) { if (of(app).session.account.value.connected) nothingToRelays() }
    fun opened(db: LocalDb) { if (db.fact(Session.OWNER) != null) nothingToRelays() }

    private fun nothingToRelays() {
        PrivateRelays.off = true
        _connected.value = true
    }

    /** While the app is on screen, a connection that comes back is used at once. */
    private var watching: ConnectivityManager.NetworkCallback? = null

    @Synchronized private fun watch(context: Context, yes: Boolean) {
        val networks = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return
        if (yes == (watching != null)) return
        if (yes) {
            val syncer = of(context).syncer
            val callback = object : ConnectivityManager.NetworkCallback() {
                private var lost = networks.activeNetwork == null
                override fun onLost(network: Network) { lost = true }
                override fun onAvailable(network: Network) { if (lost) { lost = false; syncer.changed() } }
            }
            runCatching { networks.registerDefaultNetworkCallback(callback) }.onSuccess { watching = callback }
        } else {
            watching?.let { runCatching { networks.unregisterNetworkCallback(it) } }
            watching = null
        }
    }

    fun visible(context: Context, yes: Boolean) {
        of(context).syncer.visible(yes)
        watch(context, yes)
        // Whatever is left when the app is put away is sent without it.
        if (!yes && _connected.value) scope.launch {
            of(context).syncer.recount()
            if (of(context).syncer.state.value.counts.waiting > 0) SendLater.ask(context.applicationContext, 0)
        }
    }

    /** The person said yes to connecting. */
    suspend fun connect(context: Context) {
        val stores = stores(context)
        // Off first: from here on nothing private may go to a relay.
        PrivateRelays.off = true
        try {
            of(context).session.connect(stores)
        } catch (e: Exception) {
            PrivateRelays.off = _connected.value
            throw e
        }
        _connected.value = true
        of(context).syncer.request()
    }

    /** Everything on this phone is about to be deleted. The server keeps what it has, and is told nothing. */
    suspend fun forget(context: Context) {
        val stores = ErvData.place(context).stores ?: return
        if (!_connected.value) return
        // Not in the middle of a round, which would bring back what it was just fetching.
        of(context).syncer.still { of(context).session.forget(stores) }
        _connected.value = false
        PrivateRelays.off = false
    }

    suspend fun stores(context: Context): LocalStores = ErvData.place(context).stores ?: throw SignInProblem("ERV is still on its old storage. Finish your workout, close ERV and open it again first.")
}

/** Sends what is waiting once there is a network, even if the app is closed or the phone was restarted. */
internal class SendLater(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val name = inputData.getString(NAME)
        running = name
        try {
            // When it doesn't get through, the syncer asks for the next try itself.
            ServerSync.of(applicationContext).syncer.run()
        } finally {
            running = null
        }
        return Result.success()
    }

    companion object {
        private const val NAME = "name"
        @Volatile private var running: String? = null

        /** The latest ask replaces the one before it, but never the one that is at work. */
        fun ask(context: Context, seconds: Long) {
            val name = if (running == "erv_send_later") "erv_send_later_2" else "erv_send_later"
            val work = OneTimeWorkRequestBuilder<SendLater>().setInitialDelay(seconds, TimeUnit.SECONDS).setInputData(workDataOf(NAME to name))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(context).enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, work)
        }
    }
}

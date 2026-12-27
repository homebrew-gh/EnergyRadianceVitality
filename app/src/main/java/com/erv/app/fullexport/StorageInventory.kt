package com.erv.app.fullexport

enum class StoreKind { DATASTORE, SHARED_PREFERENCES, ENCRYPTED_PREFERENCES, FILE, DIRECTORY, CACHE_DIRECTORY, DATABASE }

/** One place the app keeps data. [note] says what it holds or, when it isn't exported, why not. */
data class AppStore(
    val kind: StoreKind,
    val name: String,
    val exported: Boolean,
    val note: String,
)

/**
 * Every place ERV stores data, and whether "Export everything" takes it. `StorageInventoryTest`
 * reads the source and fails when a store is missing here, so add new stores to this list.
 */
object StorageInventory {
    val stores: List<AppStore> = listOf(
        dataStore("erv_prefs", "Settings, goals, equipment, training profile, standards, coach reviews, saved sensors and the live weight workout"),
        dataStore("erv_weight_training", "Exercises, weight routines and weight workouts with heart rate"),
        dataStore("erv_cardio", "Cardio routines, quick launches and sessions with GPS routes and heart rate"),
        dataStore("erv_workouts", "Workout library, delete markers and the workout being run"),
        dataStore("erv_programs", "Programs, the active plan and completion history"),
        dataStore("erv_unified_routines", "Old Unified Workouts: routines, sessions and any active run"),
        dataStore("erv_stretching", "Stretch routines and sessions"),
        dataStore("erv_heat_cold", "Sauna and cold plunge sessions"),
        dataStore("erv_light_therapy", "Light therapy devices, routines and sessions"),
        dataStore("erv_supplements", "Supplements, routines and intake"),
        dataStore("erv_fasting", "Current fast, fasting history, schedule and delete markers"),
        dataStore("erv_body_tracker", "Body weight, measurements, notes and photo links"),
        dataStore("erv_routine_reminders", "Reminder schedules"),
        dataStore("erv_relay_catalogs", "Exercise, stretch and cardio catalogs last read from relays"),
        dataStore("erv_relay_publish_outbox", "Records still waiting to be sent to relays"),
        dataStore("erv_relay_outbox_status_v1", "When relay uploads last worked or failed"),
        dataStore("erv_relay_payload_digests_v1", "Hashes of what relays already have"),
        AppStore(StoreKind.SHARED_PREFERENCES, "erv_catalog_sync", true, "Which built-in stretch catalog was last offered"),
        AppStore(StoreKind.ENCRYPTED_PREFERENCES, "erv_secure_prefs", true, "Public key, sign-in method and relay list. The private key (nsec) is left out"),
        AppStore(StoreKind.ENCRYPTED_PREFERENCES, "erv_server_account", false, "Your server's address and this phone's sign-in to it. Signing in again is all it takes"),
        AppStore(StoreKind.FILE, "cardio_live_session.json", true, "The cardio session being recorded"),
        AppStore(StoreKind.FILE, "cardio_live_gps.csv", true, "GPS points of the cardio session being recorded"),
        AppStore(StoreKind.FILE, "media_library_manifest.json", true, "List of files backed up to Blossom, without their encryption keys"),
        AppStore(StoreKind.DIRECTORY, "body_tracker_photos", true, "Body photos"),
        AppStore(StoreKind.DATABASE, "erv_local.db", true, "The phone's database: everything above, a workout in progress and what was deleted"),
        AppStore(StoreKind.DIRECTORY, "details", true, "GPS routes, heart rate and body photos of the records in the database, filed by content"),
        AppStore(StoreKind.FILE, "erv_local_moved", false, "An empty file that says the data has moved to the database"),
        AppStore(StoreKind.CACHE_DIRECTORY, "bubble_icons", false, "Notification icons the app draws again when needed"),
        AppStore(StoreKind.CACHE_DIRECTORY, "share", false, "Temporary copies of files that were shared"),
    )

    fun find(kind: StoreKind, name: String): AppStore? = stores.firstOrNull { it.kind == kind && it.name == name }

    /** Files Android libraries create beside the app's own. They hold nothing the person entered. */
    private val libraryFiles = listOf(
        Regex("""profileInstalled|profileinstaller_.*"""),
        Regex("""com\.google\.(mlkit|android|firebase)\..*"""),
        Regex("""WebViewChromiumPrefs\.xml"""),
        Regex("""PersistedInstallation.*\.json"""),
    )

    fun isLibraryFile(name: String): Boolean = libraryFiles.any { it.matches(name) }

    private fun dataStore(name: String, note: String) = AppStore(StoreKind.DATASTORE, name, true, note)
}

package com.erv.app.fullexport

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import java.io.File

/** Writes `<filesDir>/datastore/<name>.preferences_pb` with the real DataStore library. */
fun writeDataStore(filesDir: File, name: String, vararg values: Preferences.Pair<*>): File {
    val file = File(filesDir, "datastore/$name.preferences_pb").apply { parentFile!!.mkdirs() }
    runBlocking {
        val job = Job()
        PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
            .edit { prefs -> prefs.putAll(*values) }
        job.cancelAndJoin()
    }
    return file
}

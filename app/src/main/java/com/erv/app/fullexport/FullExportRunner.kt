package com.erv.app.fullexport

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import com.erv.app.local.ErvData
import com.erv.app.nostr.KeyManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private class AndroidFullExportSource(private val context: Context, private val keyManager: KeyManager) : FullExportSource {
    override val app: ExportAppInfo
        get() {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            @Suppress("DEPRECATION")
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
            return ExportAppInfo(context.packageName, info.versionName.orEmpty(), code)
        }
    override val filesDir: File get() = context.filesDir
    override val sharedPrefsDir: File get() = File(context.applicationInfo.dataDir, "shared_prefs")
    override val databasesDir: File get() = File(context.applicationInfo.dataDir, "databases")
    override fun sharedPreferences(name: String): Map<String, Any?> =
        context.getSharedPreferences(name, Context.MODE_PRIVATE).all
    override fun secureSettings(): SecureSettings = keyManager.settingsForFullExport()
    override val database: MovedData? = runBlocking { ErvData.place(context) }.stores?.let { stores ->
        MovedData(stores.db, ErvData.storeNames) { name -> runBlocking { stores.store(name).data.first() } }
    }
}

sealed class FullExportState {
    data object Idle : FullExportState()
    data class Running(val step: String) : FullExportState()
    /** [fileProblem] is set when reading the saved file back did not match what was written. */
    data class Done(val summary: FullExportSummary, val fileProblem: String?) : FullExportState()
    data class Failed(val reason: String) : FullExportState()
}

/** Runs one export at a time, outside any screen, so leaving Settings doesn't cut a file short. */
object FullExportRunner {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<FullExportState>(FullExportState.Idle)
    val state: StateFlow<FullExportState> = _state.asStateFlow()
    private var job: Job? = null

    fun fileName(nowEpochSeconds: Long = System.currentTimeMillis() / 1000): String =
        "erv-phone-export-" + DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
            .format(Instant.ofEpochSecond(nowEpochSeconds)) + ".zip"

    fun start(context: Context, keyManager: KeyManager, uri: Uri) {
        if (_state.value is FullExportState.Running) return
        val app = context.applicationContext
        _state.value = FullExportState.Running("Starting")
        job = scope.launch {
            _state.value = try {
                val exporter = FullExporter(AndroidFullExportSource(app, keyManager)) { step ->
                    ensureActive()
                    _state.value = FullExportState.Running(step)
                }
                val summary = (app.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("no stream"))
                    .use { exporter.export(it) }
                _state.value = FullExportState.Running("Checking the saved file")
                val problem = app.contentResolver.openInputStream(uri)?.use(::checkFullExport)
                    ?: if (canRead(app, uri)) null else "the file could not be opened again"
                FullExportState.Done(summary, problem)
            } catch (e: Throwable) {
                // A half-written zip must not look like an export.
                runCatching { DocumentsContract.deleteDocument(app.contentResolver, uri) }
                when (e) {
                    is CancellationException -> FullExportState.Idle
                    is ExportWriteException -> FullExportState.Failed("The file could not be written. Check the free space and try again.")
                    else -> FullExportState.Failed("The export stopped (${e.javaClass.simpleName}). Nothing on the phone changed.")
                }
            }
        }
    }

    private fun canRead(context: Context, uri: Uri): Boolean =
        runCatching { context.contentResolver.openInputStream(uri)?.use { it.read() >= 0 } == true }.getOrDefault(false)

    fun cancel() {
        job?.cancel()
    }

    fun dismiss() {
        if (_state.value !is FullExportState.Running) _state.value = FullExportState.Idle
    }
}

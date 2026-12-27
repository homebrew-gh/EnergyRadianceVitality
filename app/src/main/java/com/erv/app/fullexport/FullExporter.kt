package com.erv.app.fullexport

import androidx.datastore.preferences.core.Preferences
import com.erv.app.cardio.GPS_LIVE_LOG
import com.erv.app.data.UNREADABLE_STATE_BACKUP_SUFFIX
import com.erv.app.hr.HeartRateRecording
import com.erv.app.local.LocalDb
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.SequenceInputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Settings from the encrypted store. [secrets] is only used to scrub other data and is never written. */
class SecureSettings(val values: Map<String, Any?>, val leftOutKeys: List<String>, val secrets: List<String>) {
    override fun toString(): String = "SecureSettings(${values.keys}, left out $leftOutKeys)"
}

data class ExportAppInfo(val packageName: String, val versionName: String, val versionCode: Long)

/** What the exporter reads. It only ever reads. */
interface FullExportSource {
    val app: ExportAppInfo
    val filesDir: File
    val sharedPrefsDir: File
    val databasesDir: File
    fun sharedPreferences(name: String): Map<String, Any?>
    fun secureSettings(): SecureSettings

    /** The phone's database, once the data has moved there; the stores it came from are then the old copy. */
    val database: MovedData? get() = null
}

/** [stores] are the names of the stores that moved, and [read] gives one of them as it is now. */
class MovedData(val db: LocalDb, val stores: Set<String>, val read: (String) -> Preferences)

data class FullExportSummary(
    val complete: Boolean,
    val problems: List<String>,
    val warnings: List<String>,
    val counts: Map<String, Long>,
    val leftOut: List<String>,
)

/** The zip could not be written (storage full, file gone). The export stops; nothing is reported as exported. */
class ExportWriteException(cause: IOException) : IOException("could not write the export file", cause)

/**
 * Writes everything the app stores to one zip, streaming. The format is in `docs/EXPORT_FORMAT.md`.
 * What can't be read is listed in the manifest and marks the export incomplete; the rest is still
 * written. Contents never go to the log or into a problem message.
 */
class FullExporter(
    private val source: FullExportSource,
    private val nowEpochSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
    /** Told what is being read. Throwing from it (cancellation) stops the export. */
    private val onProgress: (String) -> Unit = {},
) {
    fun export(out: OutputStream): FullExportSummary = Run(out).run()

    private inner class Run(out: OutputStream) {
        private val zip = ZipOutputStream(WriteGuard(out))
        private val problems = mutableListOf<String>()
        private val warnings = mutableListOf<String>()
        private val counts = sortedMapOf<String, Long>()
        private val spans = mutableMapOf<String, DateSpan>()
        private val photoIds = linkedSetOf<String>()
        private val entries = mutableListOf<JsonObject>()
        private val storeReports = mutableListOf<JsonObject>()
        private val unreadable = mutableListOf<JsonObject>()
        private val redactions = sortedMapOf<String, MutableMap<String, Int>>()
        private val leftOut = mutableListOf<Pair<String, String>>()
        private var secrets = emptyList<String>()
        private var publicKey: String? = null
        private var livePoints = 0L
        private var photoReport: JsonObject = buildJsonObject { }
        private val database = source.database
        private val writtenFiles = mutableSetOf<String>()

        /** Set while the stores from before the database are copied. They are not counted, and what is wrong with them is a warning. */
        private var oldCopy = false
        private val wrong get() = if (oldCopy) warnings else problems
        private val folder get() = if (oldCopy) "before_update/" else ""

        fun run(): FullExportSummary {
            ExportMetrics.byKey.values.flatten().forEach {
                if (it is JsonMetric.Count) counts.putIfAbsent(it.name, 0)
                if (it is JsonMetric.NonEmpty) counts.putIfAbsent(it.name, 0)
            }
            // First, so every later value can be scrubbed of the private key.
            exportSecureSettings()
            for (store in StorageInventory.stores) {
                if (!store.exported) { leftOut += store.name to store.note; continue }
                onProgress(store.note)
                when (store.kind) {
                    StoreKind.DATASTORE ->
                        if (database != null && store.name in database.stores) exportMovedStore(store, database) else exportDataStore(store)
                    StoreKind.SHARED_PREFERENCES -> exportSharedPreferences(store)
                    StoreKind.FILE -> { exportAppFile(store, store.name); exportAppFile(store, store.name + ".tmp") }
                    StoreKind.DIRECTORY -> if (store.name == PHOTOS) exportPhotos(store)
                    StoreKind.DATABASE -> if (database != null) exportRestOfDatabase(store, database) else report(store, "not on this phone")
                    StoreKind.ENCRYPTED_PREFERENCES, StoreKind.CACHE_DIRECTORY -> Unit
                }
            }
            if (database != null) exportOldCopy(database)
            findUnlistedFiles()
            noteWorkoutInProgress()
            for ((kind, places) in redactions) {
                leftOut += "$kind (${places.values.sum()} replaced with [REDACTED] in ${places.keys.joinToString()})" to
                    REDACTION_REASONS.getValue(kind)
            }
            onProgress("Manifest")
            writeManifest()
            zip.finish()
            zip.flush()
            return FullExportSummary(problems.isEmpty(), problems, warnings, counts, leftOut.map { "${it.first}: ${it.second}" })
        }

        // --- stores ---

        private fun exportMovedStore(store: AppStore, from: MovedData) {
            attempt(store.name) {
                val values = sortedMapOf<String, JsonElement>()
                for ((k, value) in from.read(store.name).asMap()) {
                    val key = k.name
                    values[key] = if (value is String) {
                        val bytes = value.toByteArray()
                        exportString(store.name, key, bytes.size.toLong(), bytes.inputStream())
                    } else {
                        typed(value, "${store.name}/$key")
                    }
                }
                writeJson("stores/${store.name}/values.json", JsonObject(values))
                report(store, "exported", values.size)
            }
        }

        /** What the database holds beside the stores: a workout in progress, and what was deleted since it was made. */
        private fun exportRestOfDatabase(store: AppStore, from: MovedData) {
            val ok = attempt(store.name) {
                val db = from.db
                db.live(LocalDb.CARDIO_TIMER)?.let { text ->
                    writeText("app/cardio_live_session.json", "cardio_live_session.json", text.byteInputStream(), ExportMetrics.byKey.getValue("cardio_live_session.json"))
                }
                for (id in listOf(GPS_LIVE_LOG, HeartRateRecording.SECTION, HeartRateRecording.WHOLE_RUN)) {
                    val key = db.live(id) ?: continue
                    val lines = db.samples(id)
                    if (id == GPS_LIVE_LOG) livePoints += lines.size
                    val head = if (id == GPS_LIVE_LOG) "epoch=$key" else "workout=$key"
                    val text = (listOf(head) + lines).joinToString("\n", postfix = "\n")
                    val name = if (id == GPS_LIVE_LOG) "cardio_live_gps.csv" else "live_$id.csv"
                    writeText("app/$name", id, text.byteInputStream()) { _, _, _ -> }
                }
                val deleted = db.deletedHere()
                if (deleted.isNotEmpty()) {
                    writeJson("app/deleted_records.json", buildJsonObject {
                        put("deleted", buildJsonArray {
                            for ((part, id, at) in deleted) add(buildJsonObject { put("list", part); put("id", id); put("deleted_at", at) })
                        })
                    })
                }
                val kept = db.keptVersions()
                if (kept.isNotEmpty()) writeJson("app/kept_versions.json", buildJsonObject { put("kept", JsonArray(kept)) })
                val away = db.allDetails().count { !it.onPhone }
                if (away > 0) warnings += "$away older route, heart rate or photo files are only on your server, not in this export"
                for (d in db.allDetails()) {
                    if (d.onPhone && d.role != LocalDb.PHOTO && !db.details.has(d.hash)) {
                        problems += "${d.part.substringBefore('/')}: the ${d.role.replace('_', ' ')} of one record is missing from the phone"
                    }
                }
            }
            report(store, if (ok) "exported" else "failed")
        }

        /** The stores as they were when the data moved, kept until the person's own server has everything. */
        private fun exportOldCopy(from: MovedData) {
            onProgress("The copy from before the update")
            oldCopy = true
            for (store in StorageInventory.stores) if (store.kind == StoreKind.DATASTORE && store.name in from.stores) exportDataStore(store)
            for (file in File(source.filesDir, PHOTOS).listFiles().orEmpty().filter { it.isFile }.sortedBy { it.name }) {
                attempt("old copy of body photo ${file.name}") {
                    val hash = FileInputStream(file).use { sha256(it) }
                    if (writtenFiles.add(hash)) FileInputStream(file).use { input -> writeEntry("before_update/files/$hash") { input.copyTo(it, BUFFER) } }
                }
            }
            oldCopy = false
        }

        private fun exportDataStore(store: AppStore) {
            val file = File(source.filesDir, "datastore/${store.name}.preferences_pb")
            if (!file.exists()) return report(store, "not on this phone")
            attempt(store.name) {
                // DataStore replaces its file in one step, so an open stream keeps reading one version of it.
                FileInputStream(file).use { input ->
                    val readable = attempt(store.name) { readPreferencesFile(input.buffered(BUFFER), SkipAll) }
                    input.channel.position(0)
                    if (!readable) {
                        writeText("${folder}raw/${file.name}", store.name, input)
                        return@use report(store, "damaged, raw copy kept")
                    }
                    val values = sortedMapOf<String, JsonElement>()
                    readPreferencesFile(input.buffered(BUFFER), object : PreferencesFileVisitor {
                        override fun scalar(key: String, value: Any) { values[key] = typed(value, "${store.name}/$key") }
                        override fun string(key: String, byteCount: Long, content: InputStream) {
                            values[key] = exportString(store.name, key, byteCount, content)
                        }
                    })
                    writeJson("${folder}stores/${store.name}/values.json", JsonObject(values))
                    report(store, "exported", values.size)
                }
            }
        }

        /** Long text and JSON get their own entry, byte for byte; short text goes in values.json. */
        private fun exportString(store: String, key: String, byteCount: Long, content: InputStream): JsonElement {
            val origin = "$store/$key"
            val head = content.readUpTo(MAX_INLINE + 1)
            val first = head.firstOrNull { it.toInt() !in WHITESPACE }?.toInt()?.toChar()
            val isCopy = UNREADABLE_STATE_BACKUP_SUFFIX in key
            val looksJson = first == '{' || first == '['
            val metrics = ExportMetrics.byKey[origin]
            val ownFile = isCopy || looksJson || head.size > MAX_INLINE || (metrics != null && first != null)
            if (!ownFile) return typed(head.toString(Charsets.UTF_8), origin)

            val extension = if (looksJson || isCopy || metrics != null) "json" else "txt"
            val path = "${folder}stores/$store/${fileName(key)}.$extension"
            val scan = writeText(path, origin, SequenceInputStream(ByteArrayInputStream(head), content), if (oldCopy) emptyList() else metrics.orEmpty())
            if (oldCopy) {
                // Counted and checked where the data is now.
            } else if (isCopy) {
                unreadable += buildJsonObject {
                    put("store", store)
                    put("key", key)
                    put("path", path)
                    put("bytes", byteCount)
                    put("valid_json", scan.valid)
                }
            } else if (!scan.valid && (metrics != null || "json" in key || "state" in key)) {
                problems += "$origin: the stored text is not valid JSON. It was exported as it is, but could not be counted."
            }
            return buildJsonObject {
                put("type", "string")
                put("file", path)
            }
        }

        private fun exportSharedPreferences(store: AppStore) {
            attempt(store.name) {
                val values = source.sharedPreferences(store.name)
                writeValues(store.name, values)
                report(store, "exported", values.size)
            }
        }

        private fun exportSecureSettings() {
            val store = StorageInventory.stores.single { it.kind == StoreKind.ENCRYPTED_PREFERENCES && it.exported }
            onProgress(store.note)
            leftOut += "${store.name}/nsec" to "Your private key never leaves the phone"
            attempt(store.name) {
                val settings = source.secureSettings()
                secrets = settings.secrets
                publicKey = settings.values["pubkey"] as? String
                (settings.leftOutKeys - "nsec").forEach { leftOut += "${store.name}/$it" to "Not known to be safe to export" }
                writeValues(store.name, settings.values)
                report(store, "exported", settings.values.size)
            }
        }

        private fun writeValues(store: String, values: Map<String, Any?>) = writeJson(
            "stores/$store/values.json",
            JsonObject(values.filterValues { it != null }.toSortedMap().mapValues { (k, v) -> typed(v!!, "$store/$k") }),
        )

        private fun exportAppFile(store: AppStore, name: String) {
            val file = File(source.filesDir, name)
            if (!file.exists()) {
                if (name == store.name) report(store, "not on this phone")
                return
            }
            val ok = attempt(name) {
                FileInputStream(file).use { input ->
                    // The GPS file can grow while a session records; take what is there now.
                    val content = input.buffered(BUFFER).limited(file.length())
                    if (name.endsWith(".csv")) {
                        var lines = 0L
                        writeText("app/$name", name, content) { b, off, len ->
                            for (i in off until off + len) if (b[i] == '\n'.code.toByte()) lines++
                        }
                        livePoints += (lines - 1).coerceAtLeast(0)
                    } else {
                        val scan = writeText("app/$name", name, content, ExportMetrics.byKey[name].orEmpty())
                        if (!scan.valid && name == store.name) {
                            problems += "$name: the file is not valid JSON. It was exported as it is, but could not be counted."
                        }
                    }
                }
            }
            if (name == store.name) report(store, if (ok) "exported" else "failed")
        }

        private fun exportPhotos(store: AppStore) {
            val dir = File(source.filesDir, store.name)
            val files: List<Pair<String, File>>? = if (database != null) {
                database.db.photos().map { (id, hash) -> "$id.jpg" to database.db.details.file(hash) }
            } else {
                (if (dir.exists()) dir.listFiles() else emptyArray())?.map { it.name to it }
            }
            if (files == null) problems += "${store.name}: the folder could not be read"
            val items = mutableListOf<JsonObject>()
            val seen = mutableSetOf<String>()
            var bytes = 0L
            for ((n, entry) in files.orEmpty().sortedBy { it.first }.withIndex()) {
                val (fileName, file) = entry
                onProgress("Body photo ${n + 1} of ${files!!.size}")
                val id = fileName.removeSuffix(".jpg")
                seen += id
                attempt("body photo $id") {
                    // Hash first: it proves the file is readable before anything goes in the zip.
                    val hash = FileInputStream(file).use { sha256(it) }
                    if (file.length() == 0L) throw IOException("the file is empty")
                    val path = "files/$hash"
                    if (writtenFiles.add(hash)) {
                        val copied = FileInputStream(file).use { input -> writeEntry(path) { input.copyTo(it, BUFFER) } }
                        if (copied != hash) throw IOException("the file changed while it was read")
                    }
                    bytes += file.length()
                    items += buildJsonObject {
                        put("photo_id", id)
                        put("file_name", fileName)
                        put("path", path)
                        put("sha256", hash)
                        put("bytes", file.length())
                        put("in_a_log", id in photoIds)
                    }
                }
            }
            val missing = photoIds - seen
            missing.forEach { problems += "body photo $it: a body tracker day links to it, but the file is missing from the phone" }
            photoReport = buildJsonObject {
                put("linked_from_logs", photoIds.size)
                put("exported", items.size)
                put("bytes", bytes)
                put("missing", buildJsonArray { missing.forEach { add(JsonPrimitive(it)) } })
                put("not_in_any_log", items.count { it["in_a_log"] == JsonPrimitive(false) })
                put("items", JsonArray(items))
            }
            report(store, "exported", items.size)
        }

        /** Anything on disk that the inventory doesn't know is named, never copied: it could hold a secret. */
        private fun findUnlistedFiles() {
            fun check(dir: File, where: String, known: (String) -> Boolean) {
                if (!dir.exists()) return
                val names = dir.list()
                if (names == null) { problems += "$where: the folder could not be listed"; return }
                for (name in names.sorted()) {
                    when {
                        known(name) -> Unit
                        StorageInventory.isLibraryFile(name) ->
                            leftOut += "$where/$name" to "Created by an Android library, not by ERV"
                        else -> problems += "$where/$name (${File(dir, name).length()} bytes): " +
                            "not on the export's list of stores, so it was not copied"
                    }
                }
            }
            fun listed(kind: StoreKind, name: String) = StorageInventory.find(kind, name) != null
            check(source.filesDir, "files") {
                it == "datastore" || listed(StoreKind.DIRECTORY, it) || listed(StoreKind.FILE, it.removeSuffix(".tmp"))
            }
            check(File(source.filesDir, "datastore"), "datastore") {
                listed(StoreKind.DATASTORE, it.removeSuffix(".tmp").removeSuffix(".preferences_pb"))
            }
            check(source.sharedPrefsDir, "shared_prefs") {
                val name = it.removeSuffix(".bak").removeSuffix(".xml")
                listed(StoreKind.SHARED_PREFERENCES, name) || listed(StoreKind.ENCRYPTED_PREFERENCES, name)
            }
            check(source.databasesDir, "databases") { name ->
                // A damaged database that was set aside is told of, below.
                StorageInventory.stores.any { it.kind == StoreKind.DATABASE && (name == it.name || name in DATABASE_SIDE_FILES.map { end -> it.name + end }) }
            }
        }

        private fun noteWorkoutInProgress() {
            if (livePoints == 0L && ExportMetrics.workoutsInProgress.all { (counts[it] ?: 0) == 0L }) return
            if (database != null) {
                warnings += "A workout is in progress. What is saved so far is included. Finish it and export again to get everything."
                return
            }
            leftOut += "heart rate of the workout in progress" to "Kept only in memory until the workout is finished"
            warnings += "A workout is in progress. What is saved so far is included, but its heart rate stays in memory " +
                "until you finish. Finish it and export again to get everything."
        }

        // --- manifest ---

        private fun writeManifest() {
            val manifest = buildJsonObject {
                put("format", 1)
                put("kind", "erv-android-export")
                put("exported_at", Instant.ofEpochSecond(nowEpochSeconds()).toString())
                putJsonObject("app") {
                    put("package", source.app.packageName)
                    put("version_name", source.app.versionName)
                    put("version_code", source.app.versionCode)
                }
                put("pubkey", publicKey)
                put("complete", problems.isEmpty())
                put("problems", strings(problems))
                put("warnings", strings(warnings))
                put("counts", buildJsonObject {
                    for ((name, count) in counts) {
                        if (name in ExportMetrics.totals) continue
                        putJsonObject(name) {
                            put("count", count)
                            spans[name]?.let { put("first_day", it.first); put("last_day", it.last) }
                        }
                    }
                })
                putJsonObject("gps") {
                    put("tracks", counts[ExportMetrics.GPS_TRACKS])
                    put("points", counts[ExportMetrics.GPS_POINTS])
                    put("live_points", livePoints)
                }
                putJsonObject("heart_rate") {
                    put("records_with_samples", counts[ExportMetrics.HR_RECORDS])
                    put("samples", counts[ExportMetrics.HR_SAMPLES])
                    put("whole_workout_copies", counts[ExportMetrics.HR_WORKOUT_COPIES])
                    put("whole_workout_samples", counts[ExportMetrics.HR_WORKOUT_SAMPLES])
                }
                put("photos", photoReport)
                put("unreadable_copies", JsonArray(unreadable))
                put("stores", JsonArray(storeReports))
                put("left_out", buildJsonArray {
                    leftOut.forEach { (what, why) -> add(buildJsonObject { put("what", what); put("reason", why) }) }
                })
                put("entries", JsonArray(entries.toList()))
            }
            writeEntry("manifest.json") { it.write(PRETTY.encodeToString(JsonObject.serializer(), manifest).toByteArray()) }
        }

        private fun strings(items: List<String>) = JsonArray(items.map(::JsonPrimitive))

        private fun report(store: AppStore, status: String, values: Int? = null) {
            storeReports += buildJsonObject {
                put("name", if (oldCopy) "${store.name} (before the update)" else store.name)
                put("kind", store.kind.name.lowercase())
                put("status", status)
                put("holds", store.note)
                if (values != null) put("values", values)
            }
        }

        // --- writing ---

        /** Runs [block]; a read failure becomes a problem. Failures to write the zip still stop the export. */
        private fun attempt(what: String, block: () -> Unit): Boolean = try {
            block()
            true
        } catch (e: ExportWriteException) {
            throw e
        } catch (e: PreferencesFileException) {
            wrong += "$what: ${e.message}"
            false
        } catch (e: Exception) {
            if (e is java.util.concurrent.CancellationException || e is InterruptedException) throw e
            // Only the kind of error: a message from elsewhere could quote what was being read.
            wrong += "$what: could not be read (${e.javaClass.simpleName})"
            false
        }

        private fun typed(value: Any, origin: String): JsonObject = buildJsonObject {
            when (value) {
                is Boolean -> { put("type", "boolean"); put("value", value) }
                is Int -> { put("type", "int"); put("value", value) }
                is Long -> { put("type", "long"); put("value", value) }
                is Float -> { put("type", "float"); put("value", value.toString()) }
                is Double -> { put("type", "double"); put("value", value.toString()) }
                is Set<*> -> {
                    put("type", "string_set")
                    put("value", strings(value.map { scrub(it.toString(), origin) }.sorted()))
                }
                else -> { put("type", "string"); put("value", scrub(value.toString(), origin)) }
            }
        }

        private fun scrub(text: String, origin: String): String {
            val sink = ByteArrayOutputStream()
            scrubbing(sink, origin) { it.write(text.toByteArray()) }
            return sink.toString("UTF-8")
        }

        private fun scrubbing(out: OutputStream, origin: String, write: (OutputStream) -> Unit) {
            val scrubber = SecretRedactingOutputStream(out, secrets)
            write(scrubber)
            scrubber.finish()
            for ((kind, n) in scrubber.redactions) redactions.getOrPut(kind) { sortedMapOf() }.merge(origin, n, Int::plus)
        }

        private fun writeText(path: String, origin: String, content: InputStream, metrics: List<JsonMetric> = emptyList()): JsonScanResult {
            val scanner = JsonStreamScanner(metrics)
            writeText(path, origin, content, scanner::write)
            val result = scanner.finish()
            for ((name, n) in result.counts) counts.merge(name, n, Long::plus)
            for ((name, s) in result.spans) {
                spans.merge(name, s) { a, b -> DateSpan(minOf(a.first, b.first), maxOf(a.last, b.last)) }
            }
            photoIds += result.collected[ExportMetrics.PHOTO_IDS].orEmpty()
            return result
        }

        private fun writeText(path: String, origin: String, content: InputStream, watch: (ByteArray, Int, Int) -> Unit) {
            writeEntry(path) { entry ->
                scrubbing(Tee(entry, watch), origin) { content.copyTo(it, BUFFER) }
            }
        }

        private fun writeJson(path: String, json: JsonObject) {
            writeEntry(path) { it.write(PRETTY.encodeToString(JsonObject.serializer(), json).toByteArray()) }
        }

        /** Returns the SHA-256 of what was written. The entry is listed even when [write] fails part way. */
        private fun writeEntry(path: String, write: (OutputStream) -> Unit): String {
            zip.putNextEntry(ZipEntry(path))
            val digest = MessageDigest.getInstance("SHA-256")
            var size = 0L
            var hash = ""
            try {
                write(Tee(zip) { b, off, len -> digest.update(b, off, len); size += len })
            } finally {
                zip.closeEntry()
                hash = digest.digest().toHex()
                entries += buildJsonObject {
                    put("path", path)
                    put("bytes", size)
                    put("sha256", hash)
                }
            }
            return hash
        }
    }

    private object SkipAll : PreferencesFileVisitor {
        override fun scalar(key: String, value: Any) = Unit
        override fun string(key: String, byteCount: Long, content: InputStream) = Unit
    }

    private companion object {
        const val MAX_INLINE = 4096
        const val PHOTOS = "body_tracker_photos"
        val DATABASE_SIDE_FILES = listOf("-wal", "-shm", "-journal")
        val WHITESPACE = setOf(0x20, 0x09, 0x0A, 0x0D)
        val PRETTY = Json { prettyPrint = true }
        val REDACTION_REASONS = mapOf(
            "nostr_secret_key" to "A private key is a secret",
            "file_encryption_key" to "Key of an encrypted Blossom file. The relay export holds those files already decrypted",
            "url_password" to "A password inside a web address",
        )

        fun fileName(key: String): String = buildString {
            for (b in key.toByteArray()) {
                val c = b.toInt().toChar()
                if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "_-.") append(c) else append("%%%02X".format(b))
            }
        }
    }
}

/**
 * Reads a finished zip back and checks every entry against the manifest. Returns null when the zip
 * is whole, otherwise what is wrong with it.
 */
fun checkFullExport(input: InputStream): String? {
    val tail = TailInputStream(input)
    val found = HashMap<String, String>()
    var manifest: String? = null
    try {
        ZipInputStream(tail).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == "manifest.json") manifest = zip.readBytes().toString(Charsets.UTF_8)
                else found[entry.name] = sha256(zip)
            }
            val rest = ByteArray(BUFFER)
            while (tail.read(rest) >= 0) { /* read on to the end record */ }
        }
        val text = manifest ?: return "the file ends before its manifest"
        if (!tail.endsWithZipRecord()) return "the end of the file is missing"
        val expected = Json.parseToJsonElement(text).jsonObject.getValue("entries").jsonArray.associate {
            it.jsonObject.getValue("path").jsonPrimitive.content to it.jsonObject.getValue("sha256").jsonPrimitive.content
        }
        return if (expected == found) null else "some entries don't match the manifest"
    } catch (e: Exception) {
        if (e is java.util.concurrent.CancellationException) throw e
        return "the file could not be read back (${e.javaClass.simpleName})"
    }
}

private const val BUFFER = 64 * 1024

private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

private fun sha256(input: InputStream): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buf = ByteArray(BUFFER)
    while (true) {
        val n = input.read(buf)
        if (n < 0) return digest.digest().toHex()
        digest.update(buf, 0, n)
    }
}

private fun InputStream.readUpTo(max: Int): ByteArray {
    val buf = ByteArray(max)
    var n = 0
    while (n < max) {
        val r = read(buf, n, max - n)
        if (r < 0) break
        n += r
    }
    return buf.copyOf(n)
}

private fun InputStream.limited(max: Long): InputStream {
    val inner = this
    return object : InputStream() {
        var left = max
        override fun read(): Int = if (left <= 0) -1 else inner.read().also { if (it >= 0) left-- }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            return inner.read(b, off, minOf(len.toLong(), left).toInt()).also { if (it > 0) left -= it }
        }
    }
}

private class Tee(private val out: OutputStream, private val watch: (ByteArray, Int, Int) -> Unit) : OutputStream() {
    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
    override fun write(b: ByteArray, off: Int, len: Int) {
        out.write(b, off, len)
        watch(b, off, len)
    }
    override fun flush() = out.flush()
}

/** Marks failures of the destination, so they are never mistaken for a store that can't be read. */
private class WriteGuard(private val out: OutputStream) : OutputStream() {
    override fun write(b: Int) = guard { out.write(b) }
    override fun write(b: ByteArray, off: Int, len: Int) = guard { out.write(b, off, len) }
    override fun flush() = guard { out.flush() }
    private inline fun guard(block: () -> Unit) = try {
        block()
    } catch (e: IOException) {
        throw ExportWriteException(e)
    }
}

/** Remembers the last bytes read: a whole zip ends with its 22-byte end record. */
private class TailInputStream(private val input: InputStream) : InputStream() {
    private var tail = ByteArray(0)
    override fun read(): Int = input.read().also { if (it >= 0) keep(byteArrayOf(it.toByte()), 0, 1) }
    override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len).also { if (it > 0) keep(b, off, it) }
    override fun close() = input.close()
    private fun keep(b: ByteArray, off: Int, n: Int) {
        val from = maxOf(off, off + n - END_RECORD)
        val joined = tail + b.copyOfRange(from, off + n)
        tail = joined.copyOfRange(maxOf(0, joined.size - END_RECORD), joined.size)
    }
    fun endsWithZipRecord() = tail.size == END_RECORD && tail[0] == 0x50.toByte() && tail[1] == 0x4B.toByte() &&
        tail[2] == 5.toByte() && tail[3] == 6.toByte()
    private companion object { const val END_RECORD = 22 }
}

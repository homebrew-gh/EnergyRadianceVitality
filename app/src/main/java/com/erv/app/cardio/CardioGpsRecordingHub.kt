package com.erv.app.cardio

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.erv.app.local.ErvData
import com.erv.app.local.LiveLog
import java.io.File
import java.util.concurrent.Executors

/** The live log of the route being recorded. */
const val GPS_LIVE_LOG = "gps"

/**
 * Buffer for the active cardio GPS session. The foreground service appends points;
 * the UI observes [pointsFlow] for live distance; the screen layer calls [snapshotAndClear] on stop.
 *
 * Points are also saved as they come, tagged with the timer's start epoch, so a run whose app was
 * killed keeps the route recorded before the kill ([beginSession] reloads it). They go to the
 * database, or to a file while the phone's data hasn't moved there yet.
 */
object CardioGpsRecordingHub {

    private const val TAG = "CardioGpsRecordingHub"
    private const val FILE_NAME = "cardio_live_gps.csv"
    private const val HEADER_PREFIX = "epoch="

    private val lock = Any()
    private val points = mutableListOf<CardioGpsPoint>()
    private val _pointsFlow = MutableStateFlow<List<CardioGpsPoint>>(emptyList())
    private val io = Executors.newSingleThreadExecutor()

    /** While the timer is paused, fixes are dropped so a pause adds no route or distance. */
    @Volatile
    var paused: Boolean = false

    /** Start epoch of the timer these points belong to; [Long.MIN_VALUE] when none. */
    private var sessionEpoch: Long = Long.MIN_VALUE
    private var file: File? = null
    private var log: LiveLog? = null

    /** What was last taken to be saved, and for which timer. */
    private var taken: Pair<Long, List<CardioGpsPoint>>? = null

    val pointsFlow: StateFlow<List<CardioGpsPoint>> = _pointsFlow.asStateFlow()

    private fun fileFor(context: Context) = File(context.applicationContext.filesDir, FILE_NAME)

    /**
     * Ties the buffer to the timer that started at [startEpoch]. The same timer keeps its points;
     * after a restart they are read back from the file; a new timer starts empty.
     */
    fun beginSession(context: Context, startEpoch: Long) {
        synchronized(lock) {
            if (startEpoch >= 0L && startEpoch == sessionEpoch) return
            points.clear()
            val live = liveLog(context)
            if (live != null) {
                if (startEpoch < 0L) {
                    sessionEpoch = Long.MIN_VALUE
                    log = null
                    live.drop(GPS_LIVE_LOG)
                } else {
                    val saved = live.read(GPS_LIVE_LOG, startEpoch.toString())
                    if (saved != null) points.addAll(decodePoints(saved)) else live.begin(GPS_LIVE_LOG, startEpoch.toString())
                    sessionEpoch = startEpoch
                    log = live
                }
                _pointsFlow.value = points.toList()
                return
            }
            val f = fileFor(context)
            if (startEpoch < 0L) {
                sessionEpoch = Long.MIN_VALUE
                file = null
                io.execute { f.delete() }
            } else {
                val restored = runCatching { readSavedPoints(f, startEpoch) }.getOrNull()
                if (restored != null) {
                    points.addAll(restored)
                } else {
                    io.execute {
                        try {
                            f.writeText("$HEADER_PREFIX$startEpoch\n")
                        } catch (e: Exception) {
                            Log.w(TAG, "Could not start GPS file", e)
                        }
                    }
                }
                sessionEpoch = startEpoch
                file = f
            }
            _pointsFlow.value = points.toList()
        }
    }

    private fun liveLog(context: Context): LiveLog? = ErvData.placeNow(context).liveLog

    /** True when a route is saved for the timer that started at [startEpoch]. */
    fun hasSavedSession(context: Context, startEpoch: Long): Boolean =
        liveLog(context)?.let { it.key(GPS_LIVE_LOG) == startEpoch.toString() } ?: runCatching { readHeaderEpoch(fileFor(context)) == startEpoch }.getOrDefault(false)

    fun clear() {
        synchronized(lock) {
            points.clear()
            taken = null
            _pointsFlow.value = emptyList()
            log?.drop(GPS_LIVE_LOG)
            forgetFileLocked()
        }
    }

    fun lastOrNull(): CardioGpsPoint? = synchronized(lock) { points.lastOrNull() }

    fun append(point: CardioGpsPoint) {
        if (paused) return
        synchronized(lock) {
            points.add(point)
            _pointsFlow.value = points.toList()
            log?.add(GPS_LIVE_LOG, encodePoint(point).trimEnd())
            val f = file ?: return
            val line = encodePoint(point)
            io.execute {
                try {
                    f.appendText(line)
                } catch (e: Exception) {
                    Log.w(TAG, "Could not save GPS point", e)
                }
            }
        }
    }

    /** The timer key these points belong to, or [Long.MIN_VALUE] when none. */
    fun sessionKey(): Long = synchronized(lock) { sessionEpoch }

    /**
     * Takes and clears the points recorded for [startEpoch], from memory or, after the app was
     * killed, from the file. Empty when nothing was recorded for it; other timers' points stay.
     */
    fun takeSession(context: Context, startEpoch: Long): List<CardioGpsPoint> {
        synchronized(lock) {
            if (startEpoch == sessionEpoch) return snapshotAndClear()
        }
        liveLog(context)?.let { live ->
            return decodePoints(live.read(GPS_LIVE_LOG, startEpoch.toString()) ?: return emptyList())
        }
        val f = fileFor(context)
        val saved = runCatching { readSavedPoints(f, startEpoch) }.getOrNull() ?: return emptyList()
        io.execute { if (runCatching { readHeaderEpoch(f) }.getOrNull() == startEpoch) f.delete() }
        return saved
    }

    /**
     * What is saved in the database stays there until the workout is in the log book, or another
     * recording begins: if the app is stopped in between, the workout is still open and finds it.
     */
    fun snapshotAndClear(): List<CardioGpsPoint> {
        synchronized(lock) {
            val copy = points.toList()
            taken = sessionEpoch to copy
            points.clear()
            _pointsFlow.value = emptyList()
            forgetFileLocked()
            return copy
        }
    }

    /** What was taken last could not be saved: the next take returns it again. */
    fun giveBack() {
        synchronized(lock) {
            val (epoch, route) = taken ?: return
            taken = null
            if (sessionEpoch != Long.MIN_VALUE || route.isEmpty()) return
            sessionEpoch = epoch
            points.addAll(route)
            _pointsFlow.value = points.toList()
        }
    }

    private fun forgetFileLocked() {
        val f = file
        log = null
        sessionEpoch = Long.MIN_VALUE
        file = null
        if (f != null) io.execute { f.delete() }
    }

    private fun readHeaderEpoch(f: File): Long? {
        if (!f.isFile) return null
        val first = f.bufferedReader().use { it.readLine() } ?: return null
        return first.removePrefix(HEADER_PREFIX).takeIf { first.startsWith(HEADER_PREFIX) }?.toLongOrNull()
    }

    /** Points saved for [startEpoch], or null when the file is missing or for another timer. */
    private fun readSavedPoints(f: File, startEpoch: Long): List<CardioGpsPoint>? {
        if (readHeaderEpoch(f) != startEpoch) return null
        return decodePoints(f.readLines().drop(1))
    }

    /** One line per point: lat,lon,epochSeconds,altitude (altitude blank when unknown). */
    internal fun encodePoint(p: CardioGpsPoint): String =
        "${p.lat},${p.lon},${p.epochSeconds},${p.altitudeMeters ?: ""}\n"

    /** Skips lines it can't read (a half-written last line after a kill). */
    internal fun decodePoints(lines: List<String>): List<CardioGpsPoint> = lines.mapNotNull { line ->
        val parts = line.split(',')
        if (parts.size != 4) return@mapNotNull null
        val lat = parts[0].toDoubleOrNull() ?: return@mapNotNull null
        val lon = parts[1].toDoubleOrNull() ?: return@mapNotNull null
        val epoch = parts[2].toLongOrNull() ?: return@mapNotNull null
        CardioGpsPoint(lat = lat, lon = lon, epochSeconds = epoch, altitudeMeters = parts[3].toDoubleOrNull())
    }
}

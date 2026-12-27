package com.erv.app.hr

import com.erv.app.cardio.CardioHrSample
import com.erv.app.cardio.CardioHrScaffolding
import com.erv.app.local.LiveLog

/**
 * Heart rate of one workout, or of one section of it, as it comes in. Samples also go to a [LiveLog],
 * so that a workout whose app was stopped goes on with the ones it had. Main thread only.
 */
class HeartRateRecording(private val id: String, private val log: () -> LiveLog?) {
    private val samples = ArrayList<CardioHrSample>()
    private var taken: List<CardioHrSample>? = null

    /** The workout these samples belong to; null when none. */
    var key: String? = null
        private set
    var recording = false
        private set

    /** Records for [key]. The same workout goes on with what it has, also after the app was stopped. */
    fun begin(key: String) {
        if (key == this.key) return
        this.key = key
        samples.clear()
        taken = null
        recording = true
        val log = log() ?: return
        val saved = log.read(id, key)
        if (saved == null) log.begin(id, key) else samples += saved.mapNotNull(::decode)
    }

    /** Starts from zero within the same workout: its next cardio part. */
    fun restart() {
        samples.clear()
        taken = null
        recording = true
        log()?.begin(id, key ?: "")
    }

    fun add(epochSeconds: Long, bpm: Int) {
        if (!recording) return
        samples += CardioHrSample(epochSeconds, bpm)
        log()?.add(id, "$epochSeconds,$bpm")
    }

    /** Ends the recording and drops it. */
    fun discard() {
        key = null
        recording = false
        samples.clear()
        taken = null
        log()?.drop(id)
    }

    /**
     * Ends the recording and returns it, to be saved with the workout. The copy on disk stays until
     * the workout is saved, and [giveBack] undoes this when it couldn't be.
     */
    fun take(): CardioHrScaffolding? {
        recording = false
        val all = samples.toList()
        samples.clear()
        taken = all
        if (all.isEmpty()) return null
        return CardioHrScaffolding(
            avgBpm = (all.sumOf { it.bpm.toLong() } / all.size).toInt(),
            minBpm = all.minOf { it.bpm },
            maxBpm = all.maxOf { it.bpm },
            samples = all,
        )
    }

    fun giveBack() {
        val all = taken ?: return
        taken = null
        samples.addAll(0, all)
        recording = true
    }

    private fun decode(line: String): CardioHrSample? {
        val parts = line.split(',')
        return CardioHrSample(parts.getOrNull(0)?.toLongOrNull() ?: return null, parts.getOrNull(1)?.toIntOrNull() ?: return null)
    }

    companion object {
        /** The workout or its current section. */
        const val SECTION = "heart_rate"
        /** All sections of a composed workout. */
        const val WHOLE_RUN = "run_heart_rate"
    }
}

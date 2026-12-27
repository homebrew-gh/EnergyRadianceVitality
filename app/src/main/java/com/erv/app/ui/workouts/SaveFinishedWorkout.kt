package com.erv.app.ui.workouts

import android.content.Context
import com.erv.app.cardio.CardioGpsRecordingHub
import com.erv.app.cardio.GPS_LIVE_LOG
import com.erv.app.hr.HeartRateBleViewModel
import com.erv.app.hr.HeartRateRecording
import com.erv.app.local.ErvData
import com.erv.app.local.LocalDb

/**
 * Saves a finished workout, or a finished part of one, in one step: everything [save] stores, with
 * what the workout in progress kept ([ended]) removed. Stopped at any moment, the workout is either
 * in the log book or still open. If saving fails, the heart rate and route that were taken for it
 * go back to the open workout, and [giveBack] does the same for other sensors.
 *
 * What follows a save (clearing the screen, telling relays) belongs after this returns.
 */
suspend fun <R> saveFinishedWorkout(
    context: Context,
    heartRate: HeartRateBleViewModel,
    ended: Set<String>,
    giveBack: () -> Unit = {},
    save: suspend () -> R,
): R = try {
    val stores = ErvData.place(context).stores
    ErvData.atomically(context) {
        val result = save()
        stores?.write { db -> ended.forEach(db::deleteLive) }
        result
    }
} catch (e: Throwable) {
    heartRate.giveBack()
    CardioGpsRecordingHub.giveBack()
    giveBack()
    throw e
}

/** What a finished cardio timer leaves behind. */
val CARDIO_TIMER_LIVE = setOf(LocalDb.CARDIO_TIMER, GPS_LIVE_LOG, HeartRateRecording.SECTION)

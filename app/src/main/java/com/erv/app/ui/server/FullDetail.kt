package com.erv.app.ui.server

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.erv.app.cardio.CardioGpsPoint
import com.erv.app.cardio.CardioGpsTrack
import com.erv.app.cardio.CardioHrSample
import com.erv.app.cardio.CardioHrScaffolding
import com.erv.app.cardio.CardioSession
import com.erv.app.local.ErvData
import com.erv.app.local.Shapes
import com.erv.app.sync.Previews
import com.erv.app.sync.ServerSync
import com.erv.app.weighttraining.WeightWorkoutSession

/** An old workout as it is shown while its recordings are only on the server. [note] is null when nothing is missing. */
class Shown<T>(val session: T, val note: String?)

/** Fetches what is missing. The list the session came from then has it, and this returns to doing nothing. */
@Composable
private fun missing(type: String, id: String, complete: Boolean): Pair<Previews.Preview?, String?> {
    val context = LocalContext.current
    var preview by remember(id) { mutableStateOf<Previews.Preview?>(null) }
    var note by remember(id) { mutableStateOf<String?>(null) }
    LaunchedEffect(id, complete) {
        // The recordings can arrive with a round while the short version is on screen.
        if (complete) return@LaunchedEffect run { preview = null; note = null }
        val stores = ErvData.place(context).stores ?: return@LaunchedEffect
        val part = Shapes.byName.values.first { it.type == type }.name
        val p = Previews.of(stores, part, id) ?: return@LaunchedEffect run { preview = null; note = null }
        preview = p
        note = "Loading the full route and heart rate from your server…"
        note = if (ServerSync.of(context).syncer.load(part, id)) null else "Full detail is on your server. This is a short version of it. Open the workout again when you're connected."
        if (note == null) preview = null
    }
    return preview to note
}

private fun CardioHrScaffolding.with(p: Previews.Preview) = if (samples.isEmpty()) copy(samples = p.heartRate.map { (t, bpm) -> CardioHrSample(t, bpm) }) else this

@Composable
fun shownCardio(session: CardioSession): Shown<CardioSession> {
    val (p, note) = missing("cardio_session", session.id, complete = session.gpsTrack?.points?.isNotEmpty() == true && session.heartRate?.samples?.isNotEmpty() == true)
    if (p == null) return Shown(session, note)
    return Shown(
        session.copy(
            gpsTrack = session.gpsTrack?.takeIf { it.points.isNotEmpty() } ?: p.route.takeIf { it.isNotEmpty() }?.let { r -> CardioGpsTrack(r.map { (lat, lon) -> CardioGpsPoint(lat, lon, 0) }) },
            heartRate = (session.heartRate ?: CardioHrScaffolding().takeIf { p.heartRate.isNotEmpty() })?.with(p),
        ),
        note,
    )
}

@Composable
fun shownWeight(session: WeightWorkoutSession): Shown<WeightWorkoutSession> {
    val (p, note) = missing("weight_workout", session.id, complete = session.heartRate?.samples?.isNotEmpty() == true)
    return if (p == null) Shown(session, note) else Shown(session.copy(heartRate = (session.heartRate ?: CardioHrScaffolding().takeIf { p.heartRate.isNotEmpty() })?.with(p)), note)
}

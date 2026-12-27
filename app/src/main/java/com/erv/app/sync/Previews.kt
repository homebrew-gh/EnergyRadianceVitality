package com.erv.app.sync

import com.erv.app.local.LocalStores
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/** What a workout shows while its recordings are only on the server (SCHEMA §9.5): at most 200 points of each. */
internal object Previews {
    /** [route]: latitude and longitude. [heartRate]: time in epoch seconds, and beats per minute. */
    class Preview(val onServer: Boolean, val route: List<Pair<Double, Double>>, val heartRate: List<Pair<Long, Int>>)

    /** Null when nothing is missing on the phone. */
    suspend fun of(stores: LocalStores, part: String, id: String): Preview? = stores.sync { db, touched ->
        val missing = db.details(part).filter { it.id == id && !it.onPhone }.ifEmpty { return@sync null }
        val row = Rows(db, touched, 0).get(part, id) ?: return@sync null
        fun points(role: String) = missing.firstOrNull { it.role == role }?.let { d -> row.files.firstOrNull { it.hash == d.hash }?.preview }.orEmpty()
            .mapNotNull { p -> (p as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }?.takeIf { it.size >= 2 } }
        Preview(row.serverId != null, points("gps").map { it[0] to it[1] }, points("heart_rate").map { it[0].toLong() to it[1].toInt() })
    }
}

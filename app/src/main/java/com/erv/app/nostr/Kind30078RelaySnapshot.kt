package com.erv.app.nostr

import com.erv.app.cardio.CardioDayLog
import com.erv.app.programs.PROGRAMS_MASTER_D_TAG
import com.erv.app.weighttraining.WeightDayLog
import com.erv.app.workouts.WORKOUTS_LIBRARY_D_TAG
import com.erv.app.workouts.WORKOUTS_LIBRARY_WORKOUT_PREFIX
import android.util.Log
import com.erv.app.workouts.WorkoutSync
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

internal const val ERV_SYNC_LOG_TAG = "ErvRelaySync"

private const val KIND_30078_FETCH_LIMIT = 2500
private const val KIND_30078_TAG_FETCH_LIMIT = 20
private const val KIND_30078_FILTER_BATCH_SIZE = 6
private const val KIND_30078_LOOKBACK_SECONDS = 400L * 86_400

/** Day logs and other writes the other phone cares about. One replaceable event per tag. */
internal const val KIND_30078_RECENT_LOOKBACK_SECONDS = 21L * 86_400
private const val KIND_30078_RECENT_LIMIT = 1500

/**
 * Single-tag masters that must not be dropped when day-log events fill the relay window.
 * Includes the shared exercise catalogs: if an `erv/catalog/…` tag is missing from a fetch the phone
 * falls back to the bundled catalog and may re-bootstrap the relay copy, so they need the same
 * targeted `#d` query as the routine/planner masters.
 */
private val PRIORITY_KIND_30078_MASTER_D_TAGS = listOf(
    WORKOUTS_LIBRARY_D_TAG,
    PROGRAMS_MASTER_D_TAG,
    "erv/weight/routines",
    "erv/stretching/routines",
    "erv/cardio/routines",
    "erv/equipment",
    "erv/training-profile",
    CoachReviewSync.D_TAG,
    StandardsSync.RESULTS_D_TAG,
    StandardsSync.CUSTOM_D_TAG,
    MEDIA_LIBRARY_D_TAG,
    WEIGHT_CATALOG_D_TAG,
    STRETCH_CATALOG_D_TAG,
    CARDIO_CATALOG_D_TAG,
    "erv/light/list",
    "erv/supplements/list",
    "erv/body_tracker/settings",
    "erv/fasting/state",
)

/**
 * Result of one relay pull.
 *
 * [mastersFetchComplete] is true when every relay that was connected while the targeted
 * master/catalog `#d` query ran answered it with `EOSE`. Only then can "tag absent from
 * [latestByTag]" be read as "the relays do not have it" rather than "the fetch timed out".
 */
data class Kind30078Snapshot(
    val latestByTag: Map<String, NostrEvent>,
    val broadFetchComplete: Boolean,
    val mastersFetchComplete: Boolean,
)

private class CollectedEvents(
    val events: List<NostrEvent>,
    /** Relay URLs that sent `EOSE` for this subscription before the timeout. */
    val eoseRelays: Set<String>,
    /** Relay URLs connected when the subscription was sent. */
    val connectedRelays: Set<String>,
) {
    val complete: Boolean
        get() = connectedRelays.isNotEmpty() && eoseRelays.containsAll(connectedRelays)
}

/**
 * Fetches the latest kind-30078 event per d-tag for one author.
 *
 * Uses a broad subscription plus targeted `#d` fetches for workout/planner masters and per-workout
 * shards so web-published libraries are not lost behind thousands of training day logs.
 */
suspend fun fetchLatestKind30078ByDTag(
    relayPool: RelayPool,
    pubkeyHex: String,
    timeoutMs: Long = 8000,
    limit: Int = KIND_30078_FETCH_LIMIT,
    signer: EventSigner? = null,
): Map<String, NostrEvent> =
    fetchLatestKind30078Snapshot(relayPool, pubkeyHex, timeoutMs, limit, signer).latestByTag

/**
 * Same as [fetchLatestKind30078ByDTag] but also reports whether the relays finished answering.
 *
 * Recent day logs (about three weeks) are collected first and passed to [onRecentReady] so the UI
 * can show a workout or supplement logged on another device before the long history query returns.
 * [includeBroadHistory] is false for the foreground poll, which only needs that recent window.
 */
suspend fun fetchLatestKind30078Snapshot(
    relayPool: RelayPool,
    pubkeyHex: String,
    timeoutMs: Long = 8000,
    limit: Int = KIND_30078_FETCH_LIMIT,
    signer: EventSigner? = null,
    includeBroadHistory: Boolean = true,
    onRecentReady: (suspend (Map<String, NostrEvent>) -> Unit)? = null,
): Kind30078Snapshot = coroutineScope {
    val startedAtMs = System.currentTimeMillis()
    val recent = collectKind30078Events(
        relayPool = relayPool,
        pubkeyHex = pubkeyHex,
        subscriptionId = "erv-kind30078-recent-${System.currentTimeMillis()}",
        timeoutMs = timeoutMs.coerceAtMost(8_000L),
        filters = arrayOf(
            NostrFilter(
                kinds = listOf(30078),
                authors = listOf(pubkeyHex),
                since = recentFetchSinceEpochSeconds(),
                limit = KIND_30078_RECENT_LIMIT,
            ),
        ),
    )
    var merged = pickLatestDecryptableByDTag(recent.events, signer)
    Log.i(
        ERV_SYNC_LOG_TAG,
        "fetch: pubkey=${pubkeyHex.take(8)}… relayStates=${relayPool.relayStates.value} " +
            "recentEvents=${recent.events.size} recentTags=${merged.size} signer=${signer != null} " +
            "recentEose=${recent.eoseRelays.size}/${recent.connectedRelays.size} " +
            "recentElapsedMs=${System.currentTimeMillis() - startedAtMs}",
    )
    if (merged.isNotEmpty()) {
        onRecentReady?.invoke(merged)
    }
    if (!includeBroadHistory) {
        return@coroutineScope Kind30078Snapshot(
            latestByTag = merged,
            broadFetchComplete = false,
            mastersFetchComplete = false,
        )
    }

    val since = fetchSinceEpochSeconds()
    val broad = collectKind30078Events(
        relayPool = relayPool,
        pubkeyHex = pubkeyHex,
        subscriptionId = "erv-kind30078-broad-${System.currentTimeMillis()}",
        timeoutMs = timeoutMs,
        filters = arrayOf(
            NostrFilter(
                kinds = listOf(30078),
                authors = listOf(pubkeyHex),
                since = since,
                limit = limit,
            ),
        ),
    )
    val broadEvents = broad.events
    merged = mergeLatestByDTag(merged, pickLatestDecryptableByDTag(broadEvents, signer))
    Log.i(
        ERV_SYNC_LOG_TAG,
        "fetch: broadEvents=${broadEvents.size} afterBroadTags=${merged.size} " +
            "broadEose=${broad.eoseRelays.size}/${broad.connectedRelays.size} " +
            "elapsedMs=${System.currentTimeMillis() - startedAtMs}",
    )

    val masters = collectKind30078Events(
        relayPool = relayPool,
        pubkeyHex = pubkeyHex,
        subscriptionId = "erv-kind30078-masters-${System.currentTimeMillis()}",
        timeoutMs = timeoutMs / 2,
        filters = PRIORITY_KIND_30078_MASTER_D_TAGS.map { dTag ->
            NostrFilter(
                kinds = listOf(30078),
                authors = listOf(pubkeyHex),
                dTags = listOf(dTag),
                since = since,
                limit = KIND_30078_TAG_FETCH_LIMIT,
            )
        }.toTypedArray(),
    )
    val masterSupplement = masters.events
    merged = mergeLatestByDTag(merged, pickLatestDecryptableByDTag(masterSupplement, signer))
    Log.i(
        ERV_SYNC_LOG_TAG,
        "fetch: masterSupplementEvents=${masterSupplement.size} afterMasterTags=${merged.size} " +
            "hasWorkoutLibraryTag=${merged.containsKey(WORKOUTS_LIBRARY_D_TAG)} " +
            "mastersEose=${masters.eoseRelays.size}/${masters.connectedRelays.size}",
    )

    if (signer != null) {
        merged = mergeLatestByDTag(
            merged,
            fetchWorkoutLibraryShardTags(relayPool, pubkeyHex, merged, signer, since, timeoutMs),
        )
    }

    val workoutShardTags = merged.keys.count {
        it.startsWith(WORKOUTS_LIBRARY_WORKOUT_PREFIX) && !it.contains("/segment/")
    }
    Log.i(
        ERV_SYNC_LOG_TAG,
        "fetch: finalTags=${merged.size} workoutHeadShardTags=$workoutShardTags " +
            "allErvWorkoutTags=${merged.keys.filter { it.startsWith("erv/workouts") }}",
    )

    Kind30078Snapshot(
        latestByTag = merged,
        broadFetchComplete = broad.complete,
        mastersFetchComplete = masters.complete,
    )
}

private suspend fun fetchWorkoutLibraryShardTags(
    relayPool: RelayPool,
    pubkeyHex: String,
    merged: Map<String, NostrEvent>,
    signer: EventSigner,
    since: Long,
    timeoutMs: Long,
): Map<String, NostrEvent> {
    val libraryPlain = merged[WORKOUTS_LIBRARY_D_TAG]
        ?.decryptKind30078PayloadOrNull(signer)
        .orEmpty()
    val indexIds = WorkoutSync.workoutIdsFromLibraryMasterPlaintext(libraryPlain)

    val prefixIds = merged.keys
        .filter { it.startsWith(WORKOUTS_LIBRARY_WORKOUT_PREFIX) && !it.contains("/segment/") }
        .map { it.removePrefix(WORKOUTS_LIBRARY_WORKOUT_PREFIX) }

    val workoutIds = (indexIds + prefixIds).distinct()
    Log.i(
        ERV_SYNC_LOG_TAG,
        "shardFetch: libraryPlainLen=${libraryPlain.length} indexIds=${indexIds.size} " +
            "prefixIds=${prefixIds.size} workoutIdsToFetch=${workoutIds.size}",
    )
    if (workoutIds.isEmpty()) return emptyMap()

    val headTags = workoutIds.map { "$WORKOUTS_LIBRARY_WORKOUT_PREFIX$it" }
    val headEvents = collectKind30078EventsForDTags(
        relayPool = relayPool,
        pubkeyHex = pubkeyHex,
        subscriptionPrefix = "erv-kind30078-workouts",
        timeoutMs = timeoutMs,
        since = since,
        dTags = headTags,
    )
    val headByTag = pickLatestDecryptableByDTag(headEvents, signer)
    Log.i(
        ERV_SYNC_LOG_TAG,
        "shardFetch: requestedHeads=${headTags.size} headEventsReceived=${headEvents.size} " +
            "headDecryptedTags=${headByTag.size}",
    )

    val segmentTags = buildList {
        for ((dTag, event) in headByTag) {
            val plain = event.decryptKind30078PayloadOrNull(signer) ?: continue
            val segmentIds = WorkoutSync.segmentShardIdsFromWorkoutHeadPlaintext(plain)
            val workoutId = dTag.removePrefix(WORKOUTS_LIBRARY_WORKOUT_PREFIX)
            for (segmentId in segmentIds) {
                add("$WORKOUTS_LIBRARY_WORKOUT_PREFIX$workoutId/segment/$segmentId")
            }
        }
    }.distinct()

    if (segmentTags.isEmpty()) return headByTag

    val segmentEvents = collectKind30078EventsForDTags(
        relayPool = relayPool,
        pubkeyHex = pubkeyHex,
        subscriptionPrefix = "erv-kind30078-workout-segments",
        timeoutMs = timeoutMs,
        since = since,
        dTags = segmentTags,
    )
    return mergeLatestByDTag(headByTag, pickLatestDecryptableByDTag(segmentEvents, signer))
}

/** Latest decryptable event for each requested tag; [complete] when every batch got `EOSE`. */
data class Kind30078TagFetch(
    val latestByTag: Map<String, NostrEvent>,
    val complete: Boolean,
)

/**
 * Targeted `#d` lookup with no `since` bound, so an old day log outside the broad window is found.
 * Used to tell "relay does not have this tag" apart from "the broad fetch did not return it".
 */
suspend fun fetchLatestKind30078ForDTags(
    relayPool: RelayPool,
    pubkeyHex: String,
    dTags: List<String>,
    signer: EventSigner,
    timeoutMs: Long = 8000,
): Kind30078TagFetch {
    if (dTags.isEmpty()) return Kind30078TagFetch(emptyMap(), complete = true)
    val batches = dTags.distinct().chunked(KIND_30078_FILTER_BATCH_SIZE)
    val perBatchTimeout = (timeoutMs / batches.size).coerceIn(1_500L, timeoutMs)
    val events = mutableListOf<NostrEvent>()
    var complete = true
    for ((batchIndex, batch) in batches.withIndex()) {
        val collected = collectKind30078Events(
            relayPool = relayPool,
            pubkeyHex = pubkeyHex,
            subscriptionId = "erv-kind30078-verify-$batchIndex-${System.currentTimeMillis()}",
            timeoutMs = perBatchTimeout,
            filters = batch.map { dTag ->
                NostrFilter(
                    kinds = listOf(30078),
                    authors = listOf(pubkeyHex),
                    dTags = listOf(dTag),
                    limit = KIND_30078_TAG_FETCH_LIMIT,
                )
            }.toTypedArray(),
        )
        events += collected.events
        if (!collected.complete) complete = false
    }
    return Kind30078TagFetch(pickLatestDecryptableByDTag(events, signer), complete)
}

private suspend fun collectKind30078EventsForDTags(
    relayPool: RelayPool,
    pubkeyHex: String,
    subscriptionPrefix: String,
    timeoutMs: Long,
    since: Long,
    dTags: List<String>,
): List<NostrEvent> {
    if (dTags.isEmpty()) return emptyList()
    val perBatchTimeout = (timeoutMs / dTags.chunked(KIND_30078_FILTER_BATCH_SIZE).size.coerceAtLeast(1))
        .coerceIn(1_500L, timeoutMs)
    return dTags.chunked(KIND_30078_FILTER_BATCH_SIZE).flatMapIndexed { batchIndex, batch ->
        collectKind30078Events(
            relayPool = relayPool,
            pubkeyHex = pubkeyHex,
            subscriptionId = "$subscriptionPrefix-$batchIndex-${System.currentTimeMillis()}",
            timeoutMs = perBatchTimeout,
            filters = batch.map { dTag ->
                NostrFilter(
                    kinds = listOf(30078),
                    authors = listOf(pubkeyHex),
                    dTags = listOf(dTag),
                    since = since,
                    limit = KIND_30078_TAG_FETCH_LIMIT,
                )
            }.toTypedArray(),
        ).events
    }
}

private suspend fun collectKind30078Events(
    relayPool: RelayPool,
    pubkeyHex: String,
    subscriptionId: String,
    timeoutMs: Long,
    filters: Array<NostrFilter>,
): CollectedEvents = coroutineScope {
    if (PrivateRelays.off) return@coroutineScope CollectedEvents(emptyList(), emptySet(), relayPool.connectedRelayUrls())
    val events = mutableListOf<NostrEvent>()
    val eoseRelays = mutableSetOf<String>()
    // relayPool.inbound is a hot SharedFlow with replay = 0. Start collecting and wait until this
    // collector is registered (onSubscription) BEFORE sending the REQ, otherwise events that stream
    // back immediately are emitted into the void and lost.
    // Frames are ordered per relay, so when EOSE is observed every stored event before it is already
    // in [events]. Waiting the full timeout after that only adds delay on a home relay.
    val collecting = CompletableDeferred<Unit>()
    val storedEventsDone = CompletableDeferred<Unit>()
    val job = launch {
        relayPool.inbound
            .onSubscription { collecting.complete(Unit) }
            .collect { frame ->
                when (frame) {
                    is PoolInbound.Event -> {
                        if (frame.subscriptionId == subscriptionId && frame.event.kind == 30078) {
                            events.add(frame.event)
                        }
                    }
                    is PoolInbound.EndOfStoredEvents -> {
                        if (frame.subscriptionId != subscriptionId) return@collect
                        eoseRelays.add(frame.relayUrl)
                        if (
                            !storedEventsDone.isCompleted &&
                            allConnectedRelaysReachedEose(relayPool.connectedRelayUrls(), eoseRelays)
                        ) {
                            storedEventsDone.complete(Unit)
                        }
                    }
                }
            }
    }
    collecting.await()
    val connectedRelays = relayPool.connectedRelayUrls()
    relayPool.subscribe(subscriptionId, *filters)
    if (allConnectedRelaysReachedEose(connectedRelays, eoseRelays) && !storedEventsDone.isCompleted) {
        storedEventsDone.complete(Unit)
    }
    withTimeoutOrNull(timeoutMs) { storedEventsDone.await() }
    job.cancel()
    job.join()
    relayPool.unsubscribe(subscriptionId)
    CollectedEvents(events.toList(), eoseRelays.toSet(), connectedRelays)
}

internal fun recentFetchSinceEpochSeconds(
    nowEpochSeconds: Long = System.currentTimeMillis() / 1000,
): Long = (nowEpochSeconds - KIND_30078_RECENT_LOOKBACK_SECONDS).coerceAtLeast(0)

/** True when every relay that was connected for this REQ has sent EOSE. An empty set is not done. */
internal fun allConnectedRelaysReachedEose(
    connectedRelays: Set<String>,
    eoseRelays: Set<String>,
): Boolean = connectedRelays.isNotEmpty() && eoseRelays.containsAll(connectedRelays)

private fun fetchSinceEpochSeconds(): Long {
    val now = System.currentTimeMillis() / 1000
    return (now - KIND_30078_LOOKBACK_SECONDS).coerceAtLeast(0)
}

internal suspend fun pickLatestDecryptableByDTag(
    events: List<NostrEvent>,
    signer: EventSigner?,
): Map<String, NostrEvent> {
    val grouped = events
        .sortedBy { it.createdAt }
        .groupBy { it.dTagOrNull() ?: "unknown" }

    return grouped.mapNotNull { (dTag, items) ->
        if (dTag == "unknown") return@mapNotNull null
        if (signer != null) {
            val picked = items.asReversed().firstOrNull { ev ->
                ev.decryptKind30078TrainingDayPayloadOrNull(signer, dTag) != null
            } ?: return@mapNotNull null
            dTag to picked
        } else {
            dTag to items.last()
        }
    }.toMap()
}

private fun mergeLatestByDTag(
    base: Map<String, NostrEvent>,
    supplement: Map<String, NostrEvent>,
): Map<String, NostrEvent> {
    if (supplement.isEmpty()) return base
    val merged = base.toMutableMap()
    for ((dTag, event) in supplement) {
        val existing = merged[dTag]
        if (existing == null || event.createdAt >= existing.createdAt) {
            merged[dTag] = event
        }
    }
    return merged
}

suspend fun NostrEvent.decryptKind30078PayloadOrNull(signer: EventSigner): String? {
    if (content.isBlank()) return null
    return try {
        val plain = signer.decryptFromSelf(content)
        plain.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }
}

/** Decrypt and accept only when payload has sessions/workouts (skip cleared day logs on relay). */
suspend fun NostrEvent.decryptKind30078TrainingDayPayloadOrNull(
    signer: EventSigner,
    dTag: String,
): String? {
    val plain = decryptKind30078PayloadOrNull(signer) ?: return null
    return plain.takeIf { trainingDayLogHasContent(dTag, plain) }
}

private val trainingDayLogJson = Json { ignoreUnknownKeys = true }

internal fun trainingDayLogHasContent(dTag: String, plain: String): Boolean {
    if (!isTrainingDayLogDTag(dTag)) return true
    return try {
        when {
            dTag.startsWith("erv/weight/") ->
                trainingDayLogJson.decodeFromString(WeightDayLog.serializer(), plain).workouts.isNotEmpty()
            else ->
                trainingDayLogJson.decodeFromString(CardioDayLog.serializer(), plain).sessions.isNotEmpty()
        }
    } catch (_: Exception) {
        false
    }
}

/** Whether a local outbox plaintext should be uploaded and counted in relay coverage. */
internal fun localKind30078PayloadHasRelayContent(dTag: String, plain: String): Boolean =
    trainingDayLogHasContent(dTag, plain)

internal fun isTrainingDayLogDTag(dTag: String): Boolean {
    if (dTag == "erv/weight/exercises" || dTag == "erv/weight/routines") return false
    if (dTag == "erv/cardio/routines") return false
    val isoDate = Regex("""^\d{4}-\d{2}-\d{2}$""")
    val splitSession = Regex("""^\d{4}-\d{2}-\d{2}/session/.+""")
    if (dTag.startsWith("erv/weight/")) {
        val suffix = dTag.removePrefix("erv/weight/")
        return isoDate.matches(suffix) || splitSession.matches(suffix)
    }
    if (dTag.startsWith("erv/cardio/")) {
        val suffix = dTag.removePrefix("erv/cardio/")
        return isoDate.matches(suffix) || splitSession.matches(suffix)
    }
    return false
}

fun NostrEvent.dTagOrNull(): String? =
    tags.firstOrNull { it.size >= 2 && it[0] == "d" }?.getOrNull(1)

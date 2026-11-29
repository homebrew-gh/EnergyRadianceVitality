package com.erv.app.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Latest AI coach review, published by the web companion as kind 30078 with `d` tag
 * **erv/coach/review** (replaceable). Android only reads it. Field names match
 * `apps/web/web/src/lib/coachReviewSync.ts`; unknown fields are ignored.
 */
@Serializable
data class CoachReviewSyncPayload(
    val ervCoachReviewVersion: Int = 1,
    val generatedAtEpochSeconds: Long = 0L,
    val periodLabel: String = "",
    val periodStart: String? = null,
    val periodEnd: String = "",
    val weightUnit: String = "lb",
    val model: String = "",
    val promptVersion: String = "",
    val review: CoachReview = CoachReview(),
    val liftTargets: List<CoachLiftTarget> = emptyList(),
    /** "weekly" for the Monday to Sunday update the web writes on its own; "review" for a manual run. */
    val kind: String = "review",
    /** Monday of the reviewed week, for weekly updates only. */
    val weekStart: String? = null,
)

val CoachReviewSyncPayload.isWeekly: Boolean
    get() = kind == "weekly" && !weekStart.isNullOrBlank()

/** Weekly coach updates kept on the phone, newest week first. */
@Serializable
data class CoachWeeklyArchive(
    val updates: List<CoachReviewSyncPayload> = emptyList(),
)

/** How many weekly updates the phone keeps. */
const val COACH_WEEKLY_ARCHIVE_MAX = 104

@Serializable
data class CoachReview(
    val headline: String = "",
    val status: CoachStatus = CoachStatus(),
    val lifts: List<CoachLift> = emptyList(),
    val nextWeek: List<CoachAction> = emptyList(),
    val wins: List<String> = emptyList(),
    val watchOuts: List<CoachWatchOut> = emptyList(),
    val bodyWeight: String? = null,
    val confidence: String = "medium",
    val missingData: String? = null,
)

@Serializable
data class CoachStatus(
    val consistency: String = "unknown",
    val progress: String = "unknown",
    val recovery: String = "unknown",
)

@Serializable
data class CoachLift(
    val name: String = "",
    val trend: String = "flat",
    val next: String = "",
    val why: String = "",
)

@Serializable
data class CoachAction(
    val action: String = "",
    val why: String = "",
)

@Serializable
data class CoachWatchOut(
    val text: String = "",
    val evidence: String = "",
)

@Serializable
data class CoachLiftTarget(
    val exerciseId: String = "",
    val name: String = "",
    val trend: String = "flat",
    val next: String = "",
    val why: String = "",
)

/** A review older than this is shown as stale and stops adding coach lines to workouts. */
const val COACH_REVIEW_STALE_DAYS = 10L

private val coachReviewJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

fun decodeCoachReview(raw: String?): CoachReviewSyncPayload? {
    if (raw.isNullOrBlank()) return null
    return try {
        coachReviewJson.decodeFromString(CoachReviewSyncPayload.serializer(), raw)
            .takeIf { it.review.headline.isNotBlank() }
    } catch (_: Exception) {
        null
    }
}

fun encodeCoachReview(payload: CoachReviewSyncPayload): String =
    coachReviewJson.encodeToString(CoachReviewSyncPayload.serializer(), payload)

fun CoachReviewSyncPayload.ageDays(nowEpochSeconds: Long): Long =
    ((nowEpochSeconds - generatedAtEpochSeconds).coerceAtLeast(0L)) / 86_400L

fun CoachReviewSyncPayload.isStale(nowEpochSeconds: Long): Boolean =
    ageDays(nowEpochSeconds) > COACH_REVIEW_STALE_DAYS

/** "Coach: 185 × 8, 8, 8 lb" for [exerciseId], or null when the review has no target for it. */
fun CoachReviewSyncPayload.coachLineFor(exerciseId: String, nowEpochSeconds: Long): String? {
    if (isStale(nowEpochSeconds)) return null
    val target = liftTargets.firstOrNull { it.exerciseId == exerciseId } ?: return null
    val next = target.next.trim().ifEmpty { return null }
    val unit = weightUnit.trim()
    val withUnit = if (unit.isEmpty() || next.contains(unit, ignoreCase = true) || !next.any { it.isDigit() }) {
        next
    } else {
        "$next $unit"
    }
    return "Coach: $withUnit"
}

/** Plain label for a status value: "on_track" reads "On track". */
fun coachStatusLabel(value: String): String = when (value) {
    "on_track" -> "On track"
    "ok" -> "OK"
    else -> value.replace('_', ' ').replaceFirstChar { it.uppercase() }
}

fun decodeCoachWeeklyArchive(raw: String?): CoachWeeklyArchive {
    if (raw.isNullOrBlank()) return CoachWeeklyArchive()
    return try {
        coachReviewJson.decodeFromString(CoachWeeklyArchive.serializer(), raw)
    } catch (_: Exception) {
        CoachWeeklyArchive()
    }
}

fun encodeCoachWeeklyArchive(archive: CoachWeeklyArchive): String =
    coachReviewJson.encodeToString(CoachWeeklyArchive.serializer(), archive)

/**
 * Adds [incoming] weekly updates to [current]: one entry per week, the newer write wins, newest week
 * first, capped at [COACH_WEEKLY_ARCHIVE_MAX]. Non-weekly or empty reviews are ignored.
 */
fun mergeCoachWeeklyUpdates(
    current: List<CoachReviewSyncPayload>,
    incoming: List<CoachReviewSyncPayload>,
): List<CoachReviewSyncPayload> {
    val byWeek = LinkedHashMap<String, CoachReviewSyncPayload>()
    for (update in current + incoming) {
        if (!update.isWeekly || update.review.headline.isBlank()) continue
        val week = update.weekStart!!
        val existing = byWeek[week]
        if (existing == null || update.generatedAtEpochSeconds >= existing.generatedAtEpochSeconds) {
            byWeek[week] = update
        }
    }
    return byWeek.values
        .sortedByDescending { it.weekStart }
        .take(COACH_WEEKLY_ARCHIVE_MAX)
}

/** "Nov 16 to Nov 22" for a weekly update, or its period label otherwise. */
fun CoachReviewSyncPayload.weekLabel(): String {
    val start = weekStart?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
        ?: return periodLabel
    val end = start.plusDays(6)
    val fmt = java.time.format.DateTimeFormatter.ofPattern("MMM d", java.util.Locale.US)
    return "${start.format(fmt)} to ${end.format(fmt)}"
}

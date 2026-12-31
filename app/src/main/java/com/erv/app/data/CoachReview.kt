package com.erv.app.data

import com.erv.app.weighttraining.poundsToKg
import java.util.Locale
import kotlinx.serialization.EncodeDefault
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
data class CoachStructuredTarget(
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val weight: Double? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val sets: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val reps: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val repRangeMin: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val repRangeMax: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val perSetReps: List<Int>? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val rir: Double? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val durationSeconds: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val action: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val workoutName: String? = null,
)

@Serializable
data class CoachLift(
    val name: String = "",
    val trend: String = "flat",
    val next: String = "",
    val why: String = "",
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val target: CoachStructuredTarget? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val guardrailNote: String? = null,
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
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val target: CoachStructuredTarget? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val guardrailNote: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val basedOnSessionDate: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val hasNewData: Boolean? = null,
)

/** Parsed and unit-normalized (kg) coach prescription ready for workout application. */
data class ResolvedCoachTarget(
    val weightKg: Double? = null,
    val targetReps: Int? = null,
    val repRangeMin: Int? = null,
    val repRangeMax: Int? = null,
    val setCount: Int? = null,
    val perSetReps: List<Int>? = null,
    val targetRir: Double? = null,
    val durationSeconds: Int? = null,
    val action: String? = null,
    val workoutName: String? = null,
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

fun coachTargetActionLabel(action: String?): String? = when (action?.trim()?.lowercase(Locale.US)) {
    "progress" -> "Progress"
    "add_reps" -> "Add Reps"
    "hold" -> "Hold"
    "deload" -> "Deload"
    else -> null
}

private val COACH_PARENS_REGEX = Regex("""\([^)]*\)""")
private val COACH_NON_ALNUM_REGEX = Regex("""[^a-z0-9]+""")

/** Normalizes lift/workout names to match web `normalizeLiftKey`. */
fun normalizeCoachLiftKey(name: String): String =
    name.lowercase(Locale.US)
        .replace(COACH_PARENS_REGEX, " ")
        .replace(COACH_NON_ALNUM_REGEX, " ")
        .trim()

fun coachWorkoutNamesMatch(a: String?, b: String?): Boolean {
    val ta = a?.trim().orEmpty()
    val tb = b?.trim().orEmpty()
    if (ta.isEmpty() || tb.isEmpty()) return false
    if (ta.equals(tb, ignoreCase = true)) return true
    val na = normalizeCoachLiftKey(ta)
    return na.isNotEmpty() && na == normalizeCoachLiftKey(tb)
}

private val COACH_TRAILING_PARENS = Regex("""\s*\([^)]*\)\s*$""")
private val COACH_TRAILING_RPE = Regex(""",?\s*(?:@|at)?\s*rpe\s*\d+(?:\.\d+)?(?:\s*-\s*\d+(?:\.\d+)?)?\s*$""", RegexOption.IGNORE_CASE)
private val COACH_TRAILING_RIR = Regex(""",?\s*(?:@|at)?\s*~?\d+(?:\.\d+)?\s*rir\s*$""", RegexOption.IGNORE_CASE)
private val COACH_LEADING_ADVISORY = Regex(
    """^(?:hold|stay at|keep|try|target:?|drop(?:\s+to(?:\s+about)?)?|reset(?:\s+to(?:\s+about)?)?|add\s+\d+(?:\.\d+)?\s*(?:lb|lbs|kg)?\s*:?)\s+""",
    RegexOption.IGNORE_CASE,
)
private val COACH_BW_ONLY = Regex("""^(?:bw|body\s*weight)$""", RegexOption.IGNORE_CASE)
private val COACH_WEIGHT_SIDE = Regex("""^(\d+(?:\.\d+)?)\s*(lb|lbs|kg)?$""", RegexOption.IGNORE_CASE)
private val COACH_TIMED_SETS_FIRST = Regex("""^(\d+)\s*x\s*(\d+)\s*(?:s|sec|secs|seconds?)(?:\s+hold)?$""", RegexOption.IGNORE_CASE)
private val COACH_TIMED_ONLY = Regex("""^(\d+)\s*(?:s|sec|secs|seconds?)(?:\s+hold)?$""", RegexOption.IGNORE_CASE)
private val COACH_SETS_FIRST_AT = Regex("""^(\d+)\s*x\s*(\d+)(?:\s*-\s*(\d+))?\s*(?:reps?)?\s*(?:@|at)\s*(.+)$""", RegexOption.IGNORE_CASE)
private val COACH_SETS_FIRST_BW = Regex("""^(\d+)\s*x\s*(\d+)(?:\s*-\s*(\d+))?\s*(?:reps?)?\s*(?:bw|body\s*weight)$""", RegexOption.IGNORE_CASE)
private val COACH_WEIGHT_X_REST = Regex("""^(.+?)\s*x\s*(.+)$""", RegexOption.IGNORE_CASE)
private val COACH_TRAILING_UNIT = Regex("""^(.*?)\s*(lb|lbs|kg)$""", RegexOption.IGNORE_CASE)
private val COACH_HAS_UNIT = Regex("""(?:lb|lbs|kg)$""", RegexOption.IGNORE_CASE)
private val COACH_REPS_BY_SETS = Regex("""^(\d+)\s*x\s*(\d+)\s*sets?$""", RegexOption.IGNORE_CASE)
private val COACH_SETS_REPS = Regex("""^(\d+)\s*x\s*(\d+)(?:\s*-\s*(\d+))?""", RegexOption.IGNORE_CASE)
private val COACH_REP_LIST = Regex("""^\d+(?:\s*,\s*\d+)+""")
private val COACH_LEADING_INT = Regex("""^\d+""")
private val COACH_SINGLE_REP_OR_RANGE = Regex("""^(\d+)(?:\s*-\s*(\d+))?""")

private fun parseCoachWeightSide(raw: String, fallbackUnit: String): Pair<Boolean, Double?> {
    val trimmed = raw.trim()
    if (COACH_BW_ONLY.matches(trimmed)) return true to null
    val match = COACH_WEIGHT_SIDE.matchEntire(trimmed) ?: return false to null
    val num = match.groupValues[1].toDoubleOrNull() ?: return false to null
    if (!num.isFinite() || num <= 0.0) return false to null
    val parsedUnit = match.groupValues[2].ifEmpty { fallbackUnit }.lowercase(Locale.US)
    val kg = if (parsedUnit == "kg") num else poundsToKg(num)
    return true to kg
}

fun structuredTargetToResolved(
    target: CoachStructuredTarget,
    reviewWeightUnit: String,
): ResolvedCoachTarget? {
    val isKg = reviewWeightUnit.trim().equals("kg", ignoreCase = true)
    val weightKg = target.weight?.takeIf { it.isFinite() && it > 0.0 }?.let { if (isKg) it else poundsToKg(it) }
    val perSetReps = target.perSetReps?.filter { it > 0 }?.takeIf { it.isNotEmpty() }
    val setCount = target.sets?.takeIf { it > 0 } ?: perSetReps?.size
    val targetReps = target.reps?.takeIf { it > 0 } ?: perSetReps?.firstOrNull()
    val rawMin = target.repRangeMin?.takeIf { it > 0 }
    val rawMax = target.repRangeMax?.takeIf { it > 0 }
    val repRangeMin = if (rawMin != null && rawMax != null && rawMax >= rawMin) rawMin else null
    val repRangeMax = if (repRangeMin != null) rawMax else null
    val targetRir = target.rir?.takeIf { it.isFinite() && it in 0.0..5.0 }
    val durationSeconds = target.durationSeconds?.takeIf { it > 0 }

    if (
        weightKg == null &&
        targetReps == null &&
        setCount == null &&
        durationSeconds == null &&
        repRangeMin == null
    ) {
        return null
    }
    return ResolvedCoachTarget(
        weightKg = weightKg,
        targetReps = targetReps,
        repRangeMin = repRangeMin,
        repRangeMax = repRangeMax,
        setCount = setCount,
        perSetReps = perSetReps,
        targetRir = targetRir,
        durationSeconds = durationSeconds,
        action = target.action?.trim()?.takeIf { it.isNotEmpty() },
        workoutName = target.workoutName?.trim()?.takeIf { it.isNotEmpty() },
    )
}

/**
 * Parses coach prescription strings like `"185 × 8, 8, 8"`, `"80 kg x 4x5"`,
 * `"3 × 8–10 @ 185 lb"`, `"Hold 185 lb × 8, 8, 8"`, `"185 × 9, 8, 8"`,
 * `"Bodyweight × 12, 12, 12"`, or `"3 × 45s hold"` into a [ResolvedCoachTarget].
 */
fun parseCoachTargetPrescription(
    next: String,
    reviewWeightUnit: String,
): ResolvedCoachTarget? {
    val fallbackUnit = if (reviewWeightUnit.trim().equals("kg", ignoreCase = true)) "kg" else "lb"
    var cleaned = next.trim()
        .replace('×', 'x')
        .replace('✕', 'x')
        .replace('–', '-')
        .replace('—', '-')
    if (cleaned.isEmpty()) return null

    cleaned = cleaned.replace(COACH_TRAILING_PARENS, "").trim()
    cleaned = cleaned.replace(COACH_TRAILING_RPE, "").trim()
    cleaned = cleaned.replace(COACH_TRAILING_RIR, "").trim()
    cleaned = cleaned.replace(COACH_LEADING_ADVISORY, "").trim()
    if (cleaned.isEmpty()) return null

    // Timed hold formats: "3 x 45s", "3 x 45s hold", "45s hold", "45 sec"
    COACH_TIMED_SETS_FIRST.matchEntire(cleaned)?.let { m ->
        val s = m.groupValues[1].toIntOrNull() ?: 0
        val sec = m.groupValues[2].toIntOrNull() ?: 0
        if (s > 0 && sec > 0) {
            return ResolvedCoachTarget(setCount = s, durationSeconds = sec)
        }
    }
    COACH_TIMED_ONLY.matchEntire(cleaned)?.let { m ->
        val sec = m.groupValues[1].toIntOrNull() ?: 0
        if (sec > 0) {
            return ResolvedCoachTarget(durationSeconds = sec)
        }
    }

    // Sets-first format: "3 x 8 @ 185 lb", "3 x 8-10 @ 185 lb", "4x5 at 80 kg", "3 x 12 @ bodyweight"
    COACH_SETS_FIRST_AT.matchEntire(cleaned)?.let { m ->
        val s = m.groupValues[1].toIntOrNull() ?: 0
        val r1 = m.groupValues[2].toIntOrNull() ?: 0
        val r2 = m.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull()
        val (ok, weightKg) = parseCoachWeightSide(m.groupValues[4], fallbackUnit)
        if (!ok || s <= 0 || r1 <= 0) return null
        val hasRange = r2 != null && r2 >= r1
        return ResolvedCoachTarget(
            weightKg = weightKg,
            setCount = s,
            targetReps = r1,
            repRangeMin = if (hasRange) r1 else null,
            repRangeMax = if (hasRange) r2 else null,
        )
    }

    // Sets-first bodyweight format: "3 x 12 bodyweight", "3 x 8-10 bw"
    COACH_SETS_FIRST_BW.matchEntire(cleaned)?.let { m ->
        val s = m.groupValues[1].toIntOrNull() ?: 0
        val r1 = m.groupValues[2].toIntOrNull() ?: 0
        val r2 = m.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull()
        if (s <= 0 || r1 <= 0) return null
        val hasRange = r2 != null && r2 >= r1
        return ResolvedCoachTarget(
            weightKg = null,
            setCount = s,
            targetReps = r1,
            repRangeMin = if (hasRange) r1 else null,
            repRangeMax = if (hasRange) r2 else null,
        )
    }

    val sep = COACH_WEIGHT_X_REST.matchEntire(cleaned) ?: return null
    val left = sep.groupValues[1].trim()
    var right = sep.groupValues[2].trim()
    var effectiveUnit = fallbackUnit

    // Capture trailing unit after rep list, e.g. "185 x 8, 8, 8 lb" or "80 x 8, 8, 8 kg".
    val trailingUnit = COACH_TRAILING_UNIT.matchEntire(right)
    if (trailingUnit != null && trailingUnit.groupValues[1].trim().isNotEmpty()) {
        right = trailingUnit.groupValues[1].trim()
        if (!COACH_HAS_UNIT.containsMatchIn(left)) {
            effectiveUnit = if (trailingUnit.groupValues[2].equals("kg", ignoreCase = true)) "kg" else "lb"
        }
    }

    val (ok, weightKg) = parseCoachWeightSide(left, effectiveUnit)
    if (!ok) return null

    var setCount: Int? = null
    var targetReps: Int? = null
    var repRangeMin: Int? = null
    var repRangeMax: Int? = null
    var perSetReps: List<Int>? = null

    val repsBySets = COACH_REPS_BY_SETS.matchEntire(right)
    val setsReps = if (repsBySets == null) COACH_SETS_REPS.find(right) else null
    when {
        repsBySets != null -> {
            val r = repsBySets.groupValues[1].toIntOrNull() ?: 0
            val s = repsBySets.groupValues[2].toIntOrNull() ?: 0
            if (r > 0) targetReps = r
            if (s > 0) setCount = s
        }
        setsReps != null && setsReps.range.first == 0 -> {
            val s = setsReps.groupValues[1].toIntOrNull() ?: 0
            val r1 = setsReps.groupValues[2].toIntOrNull() ?: 0
            val r2 = setsReps.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull()
            if (s > 0) setCount = s
            if (r1 > 0) {
                targetReps = r1
                if (r2 != null && r2 >= r1) {
                    repRangeMin = r1
                    repRangeMax = r2
                }
            }
        }
        COACH_REP_LIST.containsMatchIn(right) && COACH_REP_LIST.find(right)?.range?.first == 0 -> {
            // Format: "8, 8, 8" or "9, 8, 8" (do not manufacture a rep range from per-set drop-off)
            val repList = right.split(",")
                .mapNotNull { part -> COACH_LEADING_INT.find(part.trim())?.value?.toIntOrNull() }
                .filter { it > 0 }
            if (repList.isNotEmpty()) {
                setCount = repList.size
                targetReps = repList.first()
                perSetReps = repList
            }
        }
        else -> {
            val single = COACH_SINGLE_REP_OR_RANGE.find(right)
            if (single != null && single.range.first == 0) {
                val r1 = single.groupValues[1].toIntOrNull() ?: 0
                val r2 = single.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull()
                if (r1 > 0) {
                    targetReps = r1
                    if (r2 != null && r2 >= r1) {
                        repRangeMin = r1
                        repRangeMax = r2
                    }
                }
            }
        }
    }

    if (weightKg == null && targetReps == null && setCount == null) return null
    return ResolvedCoachTarget(
        weightKg = weightKg,
        targetReps = targetReps,
        repRangeMin = repRangeMin,
        repRangeMax = repRangeMax,
        setCount = setCount,
        perSetReps = perSetReps,
    )
}

/** Prefers structured target metadata; falls back to parsing the display text `next`. */
fun resolveCoachTarget(
    liftTarget: CoachLiftTarget,
    reviewWeightUnit: String,
): ResolvedCoachTarget? {
    liftTarget.target?.let { structured ->
        structuredTargetToResolved(structured, reviewWeightUnit)?.let { return it }
    }
    return parseCoachTargetPrescription(liftTarget.next, reviewWeightUnit)
}

/** Formats `"Coach: 185 × 8, 8, 8 lb"`, appending [reviewWeightUnit] only when missing. */
fun formatCoachLiftTargetLine(target: CoachLiftTarget, reviewWeightUnit: String): String? {
    val next = target.next.trim().ifEmpty { return null }
    val unit = reviewWeightUnit.trim()
    val withUnit = if (unit.isEmpty() || next.contains(unit, ignoreCase = true) || !next.any { it.isDigit() }) {
        next
    } else {
        "$next $unit"
    }
    return "Coach: $withUnit"
}

/** "Coach: 185 × 8, 8, 8 lb" for [exerciseId], or null when the review has no target for it. */
fun CoachReviewSyncPayload.coachLineFor(exerciseId: String, nowEpochSeconds: Long): String? {
    if (isStale(nowEpochSeconds)) return null
    val target = liftTargets.firstOrNull { it.exerciseId == exerciseId } ?: return null
    return formatCoachLiftTargetLine(target, weightUnit)
}

/** Returns whichever review (latest manual or newest weekly update) was generated most recently. */
fun newestCoachReview(
    latest: CoachReviewSyncPayload?,
    weeklyUpdates: List<CoachReviewSyncPayload>,
): CoachReviewSyncPayload? =
    (listOfNotNull(latest) + weeklyUpdates).maxByOrNull { it.generatedAtEpochSeconds }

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
    val fmt = java.time.format.DateTimeFormatter.ofPattern("MMM d", Locale.US)
    return "${start.format(fmt)} to ${end.format(fmt)}"
}

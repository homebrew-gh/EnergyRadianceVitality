package com.erv.app.ui.standards

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.erv.app.bodytracker.BodyTrackerLibraryState
import com.erv.app.bodytracker.BodyTrackerRepository
import com.erv.app.cardio.CardioLibraryState
import com.erv.app.cardio.CardioRepository
import com.erv.app.data.BodyWeightUnit
import com.erv.app.data.TrainingProfileNostrPayload
import com.erv.app.data.UserPreferences
import com.erv.app.standards.BuiltInStandards
import com.erv.app.standards.CustomStandardsPayload
import com.erv.app.standards.StandardEventResult
import com.erv.app.standards.StandardResult
import com.erv.app.standards.StandardResultsPayload
import com.erv.app.standards.StandardTier
import com.erv.app.standards.buildStandardInputs
import com.erv.app.standards.evaluateStandard
import com.erv.app.standards.followedStandards
import com.erv.app.standards.formatStandardGap
import com.erv.app.standards.formatStandardTargets
import com.erv.app.standards.formatStandardValue
import com.erv.app.standards.standardMissingLabel
import com.erv.app.standards.standardTierLabel
import com.erv.app.ui.theme.ervTopAppBarColors
import com.erv.app.weighttraining.WeightLibraryState
import com.erv.app.weighttraining.WeightRepository
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

private val monthDay = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

private fun prettyDate(iso: String?): String? =
    iso?.let { runCatching { LocalDate.parse(it).format(monthDay) }.getOrNull() }

@Composable
private fun tierColor(tier: StandardTier?): Color = when (tier) {
    StandardTier.ELITE -> MaterialTheme.colorScheme.primary
    StandardTier.STRONG -> MaterialTheme.colorScheme.tertiary
    StandardTier.BASE -> MaterialTheme.colorScheme.secondary
    null -> MaterialTheme.colorScheme.outline
}

@Composable
private fun TierBadge(tier: StandardTier?) {
    Surface(
        shape = RoundedCornerShape(50),
        color = tierColor(tier).copy(alpha = 0.16f),
    ) {
        Text(
            standardTierLabel(tier),
            style = MaterialTheme.typography.labelMedium,
            color = tierColor(tier),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
        )
    }
}

/** One bar per event, as tall as its score (Base, Strong, Elite at a third, two thirds, full). */
@Composable
private fun EventBars(result: StandardResult) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .semantics { contentDescription = "Score per event" },
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        result.events.forEach { e ->
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(4.dp)),
                contentAlignment = Alignment.BottomCenter,
            ) {
                val fraction = (e.score / 3.0).toFloat().coerceIn(0f, 1f)
                if (e.value != null && fraction > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(fraction.coerceAtLeast(0.06f))
                            .background(tierColor(e.tier), RoundedCornerShape(4.dp)),
                    )
                }
            }
        }
    }
}

private fun tierSummary(result: StandardResult): String {
    val notScored = result.events.size - result.scoredCount
    val belowBase = result.scoredCount - result.tierCounts.values.sum()
    return (
        listOf(StandardTier.ELITE, StandardTier.STRONG, StandardTier.BASE)
            .filter { (result.tierCounts[it] ?: 0) > 0 }
            .map { "${result.tierCounts[it]} ${it.label}" } +
            listOfNotNull(
                "$belowBase Below Base".takeIf { belowBase > 0 },
                "$notScored not scored yet".takeIf { notScored > 0 },
            )
        ).joinToString(" · ")
}

/** The scored event closest to its next tier, as a "next step" line. */
private fun nextStep(result: StandardResult, metric: Boolean, latestBodyWeightKg: Double?): String? {
    val closest = result.events
        .filter { it.value != null && it.nextTier != null && it.gapToNext != null }
        .minByOrNull { e ->
            val target = e.tiers[e.nextTier!!]
            if (target == 0.0) Double.MAX_VALUE else e.gapToNext!! / kotlin.math.abs(target)
        } ?: return null
    val gap = formatStandardGap(closest, metric, latestBodyWeightKg) ?: return null
    return "Closest: ${closest.event.name}, $gap"
}

@Composable
private fun EventRow(e: StandardEventResult, metric: Boolean, latestBodyWeightKg: Double?) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(e.event.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            if (e.value != null) {
                Text(
                    listOfNotNull(
                        formatStandardValue(e.event, e.value, metric),
                        e.source?.label,
                        prettyDate(e.date),
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                )
                formatStandardGap(e, metric, latestBodyWeightKg)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                e.note?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                standardMissingLabel(e)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                Text(
                    formatStandardTargets(e, metric),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (e.value != null) TierBadge(e.tier)
    }
}

/** Everything the standards page and the Launch Pad tile need, scored from the phone's own data. */
data class StandardsSnapshot(
    val results: List<StandardResult>,
    val metric: Boolean,
    val latestBodyWeightKg: Double?,
)

@Composable
fun rememberStandardsSnapshot(
    profile: TrainingProfileNostrPayload,
    resultsPayload: StandardResultsPayload,
    customPayload: CustomStandardsPayload,
    weightState: WeightLibraryState,
    cardioState: CardioLibraryState,
    bodyTrackerState: BodyTrackerLibraryState,
    fallbackBodyWeightKg: Double?,
    loadUnit: BodyWeightUnit,
): StandardsSnapshot {
    val context = LocalContext.current
    val builtIns = remember { BuiltInStandards.all(context) }
    val followed = remember(profile, customPayload, builtIns) {
        followedStandards(profile, builtIns, customPayload.standards)
    }
    val results = remember(followed, weightState, cardioState, bodyTrackerState, profile, resultsPayload, fallbackBodyWeightKg) {
        val inputs = buildStandardInputs(
            weightState,
            cardioState,
            bodyTrackerState,
            profile,
            resultsPayload.results,
            fallbackBodyWeightKg = fallbackBodyWeightKg,
        )
        followed.map { evaluateStandard(it, inputs) }
    }
    val latestBodyWeightKg = remember(bodyTrackerState, profile, fallbackBodyWeightKg) {
        bodyTrackerState.logs.filter { (it.weightKg ?: 0.0) > 0 }.maxByOrNull { it.date }?.weightKg
            ?: profile.bodyWeightKg?.takeIf { it > 0 }
            ?: fallbackBodyWeightKg?.takeIf { it > 0 }
    }
    return StandardsSnapshot(results, loadUnit == BodyWeightUnit.KG, latestBodyWeightKg)
}

/** Launch Pad tile subtitle: the main standard and its overall tier. */
fun standardsLaunchPadSubtitle(main: StandardResult?): String = when {
    main == null -> "Pick a standard on the web"
    main.scoredCount == 0 -> "${main.standard.name} · not scored yet"
    else -> "${main.standard.name} · ${standardTierLabel(main.overallTier)}"
}

/**
 * Spider chart: one spoke per event, rings at Base, Strong and Elite, and your score on each
 * spoke. Needs 3 events or more to read as a shape.
 */
@Composable
internal fun StandardsRadar(result: StandardResult, modifier: Modifier = Modifier) {
    val textMeasurer = rememberTextMeasurer()
    val ringColor = MaterialTheme.colorScheme.outlineVariant
    val scoreColor = MaterialTheme.colorScheme.primary
    val nameColor = MaterialTheme.colorScheme.onSurface
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val surface = MaterialTheme.colorScheme.surface
    val tierColors = StandardTier.entries.associateWith { tierColor(it) }
    val missingColor = tierColor(null)
    val nameStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold, color = nameColor)
    val tierStyle = MaterialTheme.typography.labelSmall
    val ringLabelStyle = MaterialTheme.typography.labelSmall.copy(color = mutedColor, fontSize = 10.sp)
    val events = result.events
    val scored = events.any { it.value != null }
    val description = buildString {
        append("${result.standard.name} radar chart. ")
        append(events.joinToString(". ") { e -> "${e.event.name}: ${if (e.value == null) "not scored" else standardTierLabel(e.tier)}" })
    }
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1.05f)
            .semantics { contentDescription = description },
    ) {
        val n = events.size
        if (n < 3) return@Canvas
        val labelWidth = 88.dp.toPx()
        val labelHeight = 34.dp.toPx()
        val gap = 6.dp.toPx()
        val radius = minOf(size.width / 2f - labelWidth - gap, size.height / 2f - labelHeight - gap)
            .coerceAtLeast(24.dp.toPx())
        val ring = radius / 3f
        val center = Offset(size.width / 2f, size.height / 2f)
        fun angle(i: Int) = -PI / 2 + i * 2 * PI / n
        fun point(i: Int, level: Double): Offset = Offset(
            center.x + (cos(angle(i)) * level * ring).toFloat(),
            center.y + (sin(angle(i)) * level * ring).toFloat(),
        )
        fun polygon(levelOf: (Int) -> Double): Path = Path().apply {
            for (i in 0 until n) {
                val p = point(i, levelOf(i))
                if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
            }
            close()
        }
        for (level in 1..3) {
            drawPath(
                polygon { level.toDouble() },
                color = ringColor,
                style = Stroke(width = if (level == 1) 1.5.dp.toPx() else 1.dp.toPx()),
            )
        }
        val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
        for (i in 0 until n) {
            drawLine(ringColor, center, point(i, 3.0), strokeWidth = 1.dp.toPx(), pathEffect = dash)
        }
        if (scored) {
            val shape = polygon { i -> max(0.05, events[i].score) }
            drawPath(shape, color = scoreColor.copy(alpha = 0.18f))
            drawPath(shape, color = scoreColor, style = Stroke(width = 2.dp.toPx(), join = StrokeJoin.Round))
            events.forEachIndexed { i, e ->
                if (e.value == null) return@forEachIndexed
                val c = e.tier?.let { tierColors[it] } ?: missingColor
                val p = point(i, e.score)
                drawCircle(surface, radius = 5.5.dp.toPx(), center = p)
                drawCircle(c, radius = 4.dp.toPx(), center = p)
            }
        }
        listOf("Base", "Strong", "Elite").forEachIndexed { i, label ->
            val layout = textMeasurer.measure(label, ringLabelStyle)
            drawText(layout, topLeft = Offset(center.x + 4.dp.toPx(), center.y - (i + 1) * ring + 1.dp.toPx()))
        }
        events.forEachIndexed { i, e ->
            val text = buildAnnotatedString {
                append(e.event.name)
                append("\n")
                withStyle(
                    SpanStyle(
                        color = if (e.value == null) mutedColor else e.tier?.let { tierColors[it] } ?: missingColor,
                        fontSize = tierStyle.fontSize,
                        fontWeight = FontWeight.Normal,
                    ),
                ) {
                    append(if (e.value == null) "—" else standardTierLabel(e.tier))
                }
            }
            val c = cos(angle(i))
            val sn = sin(angle(i))
            val align = when {
                c > 0.3 -> TextAlign.Start
                c < -0.3 -> TextAlign.End
                else -> TextAlign.Center
            }
            val layout = textMeasurer.measure(
                text,
                style = nameStyle.copy(textAlign = align),
                constraints = Constraints(maxWidth = labelWidth.roundToInt()),
                maxLines = 3,
            )
            val anchor = point(i, 3.0)
            val w = layout.size.width.toFloat()
            val h = layout.size.height.toFloat()
            val x = when (align) {
                TextAlign.Start -> anchor.x + gap
                TextAlign.End -> anchor.x - gap - w
                else -> anchor.x - w / 2f
            }
            val y = when {
                sn < -0.5 -> anchor.y - gap - h
                sn > 0.5 -> anchor.y + gap
                else -> anchor.y - h / 2f
            }
            drawText(
                layout,
                topLeft = Offset(
                    x.coerceIn(0f, (size.width - w).coerceAtLeast(0f)),
                    y.coerceIn(0f, (size.height - h).coerceAtLeast(0f)),
                ),
            )
        }
    }
}

/** The Fitness Standards page: radar for the chosen standard, then every event. Choosing standards and logging results stays on the web. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StandardsScreen(
    userPreferences: UserPreferences,
    weightRepository: WeightRepository,
    cardioRepository: CardioRepository,
    bodyTrackerRepository: BodyTrackerRepository,
    onBack: () -> Unit,
) {
    val profile by userPreferences.trainingProfile.collectAsState(initial = TrainingProfileNostrPayload())
    val resultsPayload by userPreferences.standardResults.collectAsState(initial = StandardResultsPayload())
    val customPayload by userPreferences.customStandards.collectAsState(initial = CustomStandardsPayload())
    val weightState by weightRepository.state.collectAsState(initial = WeightLibraryState())
    val cardioState by cardioRepository.state.collectAsState(initial = CardioLibraryState())
    val bodyState by bodyTrackerRepository.state.collectAsState(initial = BodyTrackerLibraryState())
    val fallbackKg by userPreferences.fallbackBodyWeightKg.collectAsState(initial = null)
    val loadUnit by userPreferences.weightTrainingLoadUnit.collectAsState(initial = BodyWeightUnit.LB)
    val snapshot = rememberStandardsSnapshot(
        profile, resultsPayload, customPayload, weightState, cardioState, bodyState, fallbackKg, loadUnit,
    )
    val results = snapshot.results
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = results.firstOrNull { it.standard.id == selectedId } ?: results.firstOrNull()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Fitness Standards") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = ervTopAppBarColors(),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (results.size > 1) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    results.forEach { r ->
                        FilterChip(
                            selected = r.standard.id == selected?.standard?.id,
                            onClick = { selectedId = r.standard.id },
                            label = { Text(r.standard.name) },
                        )
                    }
                }
            }
            if (selected == null) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "You don't follow a standard yet. Pick one on the web companion's Progress page, and it syncs here.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            } else {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                selected.standard.name,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f).padding(end = 8.dp),
                            )
                            if (selected.scoredCount > 0) TierBadge(selected.overallTier)
                        }
                        if (selected.events.size >= 3) {
                            StandardsRadar(selected)
                        } else {
                            EventBars(selected)
                        }
                        Text(
                            tierSummary(selected),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        nextStep(selected, snapshot.metric, snapshot.latestBodyWeightKg)?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        selected.events.forEachIndexed { i, e ->
                            if (i > 0) HorizontalDivider()
                            EventRow(e, snapshot.metric, snapshot.latestBodyWeightKg)
                        }
                    }
                }
                Text(
                    "Overall is the lowest tier across scored events. Est. means estimated from your lift records or the average pace of a longer session.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                "Choose standards, build your own and log test results on the web companion's Progress page.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

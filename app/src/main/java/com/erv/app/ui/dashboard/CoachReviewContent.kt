package com.erv.app.ui.dashboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.erv.app.data.CoachReviewSyncPayload
import com.erv.app.data.ageDays
import com.erv.app.data.coachStatusLabel
import com.erv.app.data.coachTargetActionLabel
import com.erv.app.data.isWeekly
import com.erv.app.ui.components.FormSectionLabel

/** The coach review body, shown in the coach updates sheet. */
@Composable
internal fun CoachReviewContent(payload: CoachReviewSyncPayload, nowEpochSeconds: Long) {
    val review = payload.review
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            listOfNotNull(
                payload.periodLabel.takeIf { it.isNotBlank() },
                reviewAgeText(payload, nowEpochSeconds),
                "Confidence ${review.confidence}",
            ).joinToString(" · "),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(review.headline, style = MaterialTheme.typography.titleMedium)

        if (review.lifts.isNotEmpty()) {
            FormSectionLabel("Next session")
            review.lifts.forEach { lift ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(lift.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                            lift.target?.workoutName?.takeIf { it.isNotBlank() }?.let { scopedWorkout ->
                                Text(
                                    scopedWorkout,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        val statusText = listOfNotNull(
                            coachTargetActionLabel(lift.target?.action),
                            coachStatusLabel(lift.trend),
                        ).joinToString(" · ")
                        Text(statusText, color = statusColor(lift.trend))
                    }
                    Text(lift.next, style = MaterialTheme.typography.bodyLarge)
                    if (lift.why.isNotBlank()) {
                        Text(
                            lift.why,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    lift.guardrailNote?.takeIf { it.isNotBlank() }?.let { note ->
                        Text(
                            note,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                }
                HorizontalDivider()
            }
        }

        if (review.nextWeek.isNotEmpty()) {
            FormSectionLabel("Next week")
            review.nextWeek.forEachIndexed { index, item ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "${index + 1}",
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Column {
                        Text(item.action, style = MaterialTheme.typography.bodyMedium)
                        if (item.why.isNotBlank()) {
                            Text(
                                item.why,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        review.bodyWeight?.takeIf { it.isNotBlank() }?.let {
            FormSectionLabel("Body weight")
            Text(it, style = MaterialTheme.typography.bodyMedium)
        }

        if (review.wins.isNotEmpty()) {
            FormSectionLabel("What went well")
            review.wins.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
        }

        if (review.watchOuts.isNotEmpty()) {
            FormSectionLabel("Watch-outs")
            review.watchOuts.forEach { item ->
                val evidence = item.evidence.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                Text("• ${item.text}$evidence", style = MaterialTheme.typography.bodyMedium)
            }
        }

        review.missingData?.takeIf { it.isNotBlank() }?.let {
            Text(
                "Missing data: $it",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Text(
            if (payload.isWeekly) {
                "Weekly update written on the web companion with ${payload.model.ifBlank { "the AI coach" }}."
            } else {
                "Made on the web companion with ${payload.model.ifBlank { "the AI coach" }}. Run a new review there after more sessions."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal fun reviewAgeText(payload: CoachReviewSyncPayload, nowEpochSeconds: Long): String =
    when (val days = payload.ageDays(nowEpochSeconds)) {
        0L -> "Today"
        1L -> "Yesterday"
        else -> "$days days ago"
    }

@Composable
private fun statusColor(value: String): Color = when (value) {
    "up", "improving", "on_track", "ok", "ahead" -> MaterialTheme.colorScheme.primary
    "down", "slipping", "behind" -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

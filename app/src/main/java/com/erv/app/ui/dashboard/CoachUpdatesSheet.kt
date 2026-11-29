package com.erv.app.ui.dashboard

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.erv.app.data.CoachReviewSyncPayload
import com.erv.app.data.isWeekly
import com.erv.app.data.weekLabel
import com.erv.app.ui.components.FormSectionLabel

/**
 * Opened from the coach icon at the top of Home: the newest coach update, then every weekly update
 * the phone has kept. Tapping a past week shows it in place of the newest one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CoachUpdatesSheet(
    latest: CoachReviewSyncPayload?,
    weeklyUpdates: List<CoachReviewSyncPayload>,
    nowEpochSeconds: Long,
    onDismiss: () -> Unit,
) {
    val newest = remember(latest, weeklyUpdates) {
        (listOfNotNull(latest) + weeklyUpdates).maxByOrNull { it.generatedAtEpochSeconds }
    }
    var selected by remember(newest) { mutableStateOf(newest) }
    val scrollState = rememberScrollState()
    LaunchedEffect(selected) { scrollState.animateScrollTo(0) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val shown = selected
            Text(
                if (shown != null && shown.isWeekly) "Week of ${shown.weekLabel()}" else "Coach",
                style = MaterialTheme.typography.titleLarge,
            )
            if (shown == null) {
                Text(
                    "No coach updates yet. With the AI coach on, the web companion writes one each week, " +
                        "the first time you open it after the week ends.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                CoachReviewContent(shown, nowEpochSeconds)
            }

            if (weeklyUpdates.isNotEmpty()) {
                HorizontalDivider()
                FormSectionLabel("Weekly updates")
                weeklyUpdates.forEach { update ->
                    val isSelected = update === shown
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selected = update }
                            .padding(vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                update.weekLabel(),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                            if (isSelected) {
                                Text(
                                    "Showing",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        Text(
                            update.review.headline,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                Text("Close")
            }
        }
    }
}

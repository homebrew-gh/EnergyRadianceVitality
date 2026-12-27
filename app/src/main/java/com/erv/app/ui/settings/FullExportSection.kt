package com.erv.app.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.erv.app.fullexport.FullExportRunner
import com.erv.app.fullexport.FullExportState
import com.erv.app.nostr.KeyManager
import com.erv.app.ui.components.FormSectionLabel

internal fun countLabel(name: String): String = when (name) {
    "gps_tracks" -> "GPS routes"
    "gps_points" -> "GPS points"
    "hr_records" -> "Workouts with full heart rate"
    "hr_samples" -> "Heart rate samples"
    "hr_whole_workout_copies" -> "Whole-workout heart rate copies"
    "hr_whole_workout_samples" -> "Samples in those copies"
    else -> name.replace('_', ' ').replaceFirstChar(Char::uppercase)
}

/** "Export everything": one zip with all the app stores, for moving to ERV's own server. */
@Composable
fun FullExportSection(keyManager: KeyManager) {
    val context = LocalContext.current
    val state by FullExportRunner.state.collectAsState()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) FullExportRunner.start(context, keyManager, uri)
    }
    val small = MaterialTheme.typography.bodySmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    ImportSectionTitle("Export everything", first = true)
    Text(
        "One zip with all the data ERV keeps on this phone: every workout with full GPS routes and heart rate, body " +
            "photos, fasting, reminders, the workout library and your settings. It only reads. Nothing on the phone or " +
            "your relays changes.",
        style = small,
        color = muted,
        modifier = Modifier.padding(bottom = 8.dp),
    )
    Text(
        "This file is private health data and is not encrypted. It shows where you have been and includes your body " +
            "photos. Save it somewhere only you can open. Your private key (nsec) is never included.",
        style = small,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.padding(bottom = 10.dp),
    )

    when (val s = state) {
        is FullExportState.Running -> {
            val view = LocalView.current
            DisposableEffect(view) {
                view.keepScreenOn = true
                onDispose { view.keepScreenOn = false }
            }
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(s.step, style = small, color = muted, modifier = Modifier.padding(vertical = 8.dp))
            Text("Keep ERV open until this finishes.", style = small, color = muted)
            TextButton(onClick = FullExportRunner::cancel) { Text("Cancel") }
        }
        else -> Button(onClick = { launcher.launch(FullExportRunner.fileName()) }, modifier = Modifier.fillMaxWidth()) {
            Text("Export everything")
        }
    }

    when (val s = state) {
        is FullExportState.Failed -> ResultCard("Export Failed", isError = true, lines = listOf(s.reason))
        is FullExportState.Done -> {
            val whole = s.summary.complete && s.fileProblem == null
            ResultCard(
                title = if (whole) "Export Complete" else "Export Incomplete",
                isError = !whole,
                lines = listOfNotNull(
                    s.fileProblem?.let { "Don't rely on this file: $it. Export again." },
                    if (whole) "Everything was read, and the saved file was checked." else null,
                ) + s.summary.warnings + s.summary.problems,
            ) {
                FormSectionLabel("What is in the file", modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
                s.summary.counts.filterValues { it > 0 }.forEach { (name, n) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(countLabel(name), style = small)
                        Text("%,d".format(n), style = small)
                    }
                }
                FormSectionLabel("Left out", modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
                s.summary.leftOut.forEach { Text(it, style = small, color = muted) }
            }
        }
        else -> Unit
    }
}

@Composable
private fun ResultCard(
    title: String,
    isError: Boolean,
    lines: List<String>,
    details: @Composable () -> Unit = {},
) {
    Card(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Column(Modifier.padding(14.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
            lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp)) }
            details()
            OutlinedButton(onClick = FullExportRunner::dismiss, modifier = Modifier.padding(top = 10.dp)) { Text("Close") }
        }
    }
}

package com.erv.app.ui.local

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.erv.app.local.ErvData
import kotlinx.coroutines.delay

/** Shows [content] once the phone's data is open, and what there is to know about it. */
@Composable
fun DataGate(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val status by ErvData.status.collectAsState()
    LaunchedEffect(Unit) { ErvData.open(context) }
    when (val now = status) {
        is ErvData.Status.Preparing -> Preparing(moving = now.step != null)
        ErvData.Status.CannotOpen -> Message("ERV Can't Open Your Data") {
            Text(
                "Your data is still on this phone. Please don't remove the app or clear its storage. " +
                    "Free some space or restart the phone, and try again.",
                textAlign = TextAlign.Center,
            )
            Button(onClick = { ErvData.open(context) }) { Text("Try again") }
        }
        is ErvData.Status.Ready -> {
            content()
            now.notice?.let { Notice("About Your Data", it) }
            val full by ErvData.storageFull.collectAsState()
            if (full) {
                AlertDialog(
                    onDismissRequest = ErvData::storageFullSeen,
                    title = { Text("Phone Storage Is Full") },
                    text = { Text("Your last change could not be saved. A workout in progress stays open. Free some space on the phone and try again.") },
                    confirmButton = { TextButton(onClick = ErvData::storageFullSeen) { Text("OK") } },
                )
            }
        }
    }
}

@Composable
private fun Notice(title: String, text: String) {
    var seen by rememberSaveable(text) { mutableStateOf(false) }
    if (seen) return
    AlertDialog(
        onDismissRequest = { seen = true },
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = { seen = true }) { Text("OK") } },
    )
}

@Composable
private fun Preparing(moving: Boolean) {
    // Opening the data takes a moment; only a longer wait needs words.
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(400); slow = true }
    if (!slow) return
    Message(if (moving) "Moving Your Data" else "Opening Your Data") {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        if (moving) {
            Text(
                "ERV is moving your data to its new database on this phone. This happens once. The old copy is kept.",
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun Message(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        content()
    }
}

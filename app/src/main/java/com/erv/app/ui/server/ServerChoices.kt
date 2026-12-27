package com.erv.app.ui.server

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.erv.app.data.BodyWeightUnit
import com.erv.app.sync.Choices
import com.erv.app.sync.ServerSync
import com.erv.app.sync.Shaper
import com.erv.app.sync.Words
import com.erv.app.ui.components.FormSectionLabelSmall
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Loads a list with [load], shows it, and loads it again after each choice. */
@Composable
private fun <T> Choosing(unit: BodyWeightUnit, load: suspend (Choices) -> List<T>, empty: String, content: @Composable (List<T>, Words, act: (suspend (Choices) -> Unit) -> Unit) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var turn by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf<Pair<List<T>, Words>?>(null) }
    val syncer = remember { ServerSync.of(context).syncer }
    LaunchedEffect(turn) {
        val choices = syncer.choices(ServerSync.stores(context))
        shown = load(choices) to Words(choices.names(), unit == BodyWeightUnit.LB)
    }
    val (list, words) = shown ?: return
    if (list.isEmpty()) return Small(empty)
    content(list, words) { work ->
        if (!busy) {
            busy = true
            scope.launch {
                try { work(syncer.choices(ServerSync.stores(context))) } finally { busy = false; turn++ }
                syncer.recount()
                syncer.request()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChoicesPage(unit: BodyWeightUnit) = Choosing(unit, { it.questions() }, "Nothing needs your choice.") { list, words, act ->
    Small("These records were changed on this phone and on your server. Both versions are safe. Whichever you don't choose goes to Kept Versions.")
    for (q in list) Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(words.title(q.type, q.mine ?: q.theirs ?: JsonObject(emptyMap())), style = MaterialTheme.typography.titleSmall)
            when (q.kind) {
                Choices.Kind.CHANGED_BOTH -> {
                    for (key in q.differs) {
                        FormSectionLabelSmall(words.field(key))
                        Side("This phone", words.value(key, q.mine?.get(key)))
                        Side("Server", words.value(key, q.theirs?.get(key)))
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { act { it.keepMine(q.part, q.id) } }) { Text("Keep this phone's") }
                        OutlinedButton(onClick = { act { it.keepTheirs(q.part, q.id) } }) { Text("Keep the server's") }
                        if (q.canKeepBoth) TextButton(onClick = { act { it.keepBoth(q.part, q.id) } }) { Text("Keep both") }
                    }
                }
                Choices.Kind.GONE_THERE -> {
                    Text("You changed this on the phone. It was deleted on your server.", style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { act { it.keepMine(q.part, q.id) } }) { Text("Keep it") }
                        OutlinedButton(onClick = { act { it.keepTheirs(q.part, q.id) } }) { Text("Delete it here too") }
                    }
                }
                Choices.Kind.GONE_HERE -> {
                    Text("You deleted this on the phone. It was changed on your server.", style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { act { it.keepTheirs(q.part, q.id) } }) { Text("Keep it") }
                        OutlinedButton(onClick = { act { it.keepMine(q.part, q.id) } }) { Text("Delete it on the server too") }
                    }
                }
            }
        }
    }
}

@Composable
private fun Side(name: String, value: String) = Column {
    Small(name)
    Text(value, style = MaterialTheme.typography.bodyMedium)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DeletedPage(unit: BodyWeightUnit) = Choosing(unit, { it.deletedThere() }, "Nothing here was deleted on the server.") { list, words, act ->
    Small("These are on this phone, but were deleted on your server before you connected. They are not sent again unless you say so.")
    if (list.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { act { c -> list.forEach { (at, _) -> c.sendAgain(at.part, at.id) } } }) { Text("Send all again") }
        TextButton(onClick = { act { c -> list.forEach { (at, _) -> c.agreeDeleted(at.part, at.id) } } }) { Text("Delete all here too") }
    }
    for ((at, type) in list) Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(words.title(type, remember(at) { Shaper.bodyOf(type, at) }), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { act { it.sendAgain(at.part, at.id) } }) { Text("Send it again") }
                OutlinedButton(onClick = { act { it.agreeDeleted(at.part, at.id) } }) { Text("Delete it here too") }
            }
        }
    }
    Small("What you delete here stays in Kept Versions for a year.")
}

@Composable
internal fun RefusedPage(unit: BodyWeightUnit) = Choosing(unit, { it.refused() }, "Your server has accepted everything.") { list, words, act ->
    Small("Your server didn't accept these. They are safe on this phone, and everything else keeps syncing. Change the record, or try again after updating ERV on your server.")
    Button(onClick = { act { it.tryAgain() } }) { Text("Try all again") }
    for ((at, type, why) in list) Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(words.title(type, remember(at) { Shaper.bodyOf(type, at) }), style = MaterialTheme.typography.titleSmall)
            Small("The server said: ${why ?: "no reason"}", error = true)
        }
    }
}

@Composable
internal fun KeptPage(unit: BodyWeightUnit) = Choosing(unit, { it.kept() }, "No versions are kept. When ERV replaces or deletes something because of your server, what was there before is kept here for a year.") { list, words, act ->
    Small("What was there before something was replaced or deleted. Each is kept for a year.")
    for (k in list) Card(Modifier.fillMaxWidth()) {
        var open by remember(k.id) { mutableStateOf(false) }
        val body = remember(k.id) {
            if (k.type == Choices.SETTING) JsonObject(mapOf("value" to Json.parseToJsonElement(k.json)))
            else runCatching { Shaper.bodyOf(k.type, com.erv.app.sync.Placed(k.part, k.appId, k.date, null, k.json)) }.getOrDefault(Shaper.parse(k.json))
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(if (k.type == Choices.SETTING) "Setting: ${words.field(k.appId)}" else words.title(k.type, body), style = MaterialTheme.typography.titleSmall)
            val whose = if (k.side == "server") "The server's version" else "This phone's version"
            val why = when (k.why) {
                "deleted_there" -> "it was deleted on the server"
                "deleted_here" -> "it was deleted on this phone"
                "not_chosen" -> "the other one was chosen"
                "written_over" -> "you saved a change here soon after it came in"
                "put_back" -> "another version was put back"
                else -> "a newer one replaced it"
            }
            Small("$whose, kept ${words.moment(k.at)} because $why.")
            if (open) for ((key, v) in body) if (key !in Shaper.STAMPS && key !in Shaper.IMPORTERS_OWN) Text("${words.field(key)}: ${words.value(key, v)}", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { open = !open }) { Text(if (open) "Hide" else "Show") }
                TextButton(onClick = { act { it.putBack(k.id) } }) { Text("Put it back") }
            }
        }
    }
}

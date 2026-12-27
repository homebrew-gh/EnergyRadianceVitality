package com.erv.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.erv.app.local.ErvData
import com.erv.app.ui.components.FormSectionLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** What moved to the phone's database, with the counts to compare with an export made before. */
@Composable
fun PhoneDatabaseSection() {
    val context = LocalContext.current
    val moved by produceState<Map<String, Long>?>(null) {
        value = withContext(Dispatchers.IO) {
            ErvData.movedCounts(context)?.let { text -> Json.parseToJsonElement(text).jsonObject.mapValues { it.value.jsonPrimitive.long } }
        }
    }
    val counts = moved?.filterValues { it > 0 }.orEmpty()
    if (counts.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FormSectionLabel("Phone database")
        Text(
            "Your data moved to ERV's new database on this phone, and every record was checked. The copy from before " +
                "the update is kept. Compare these counts with the ones in the export you made before updating.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = { open = !open }) { Text(if (open) "Hide counts" else "Show counts") }
        if (open) {
            for ((name, count) in counts) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(countLabel(name), style = MaterialTheme.typography.bodySmall)
                    Text("%,d".format(count), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

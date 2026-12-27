package com.erv.app.ui.server

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.erv.app.sync.ServerSync

/** What to say when records need the person, or the sign-in has ended. Being away from the server is normal and says nothing. */
@Composable
fun serverNeedsYou(): String? {
    val context = LocalContext.current
    val parts = remember { ServerSync.of(context) }
    val account by parts.session.account.collectAsState()
    val state by parts.syncer.state.collectAsState()
    val need = state.counts.questions + state.counts.deletedThere + state.counts.refused
    return when {
        !account.connected -> null
        !account.signedIn -> "Signed out of your server. New workouts wait on this phone."
        need > 0 -> if (need == 1) "1 record needs you to choose." else "%,d records need you to choose.".format(need)
        else -> null
    }
}

@Composable
fun ServerStrip(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val text = serverNeedsYou() ?: return
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().background(colors.secondaryContainer).then(modifier).padding(horizontal = 16.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = colors.onSecondaryContainer)
        TextButton(onClick = onOpen) { Text("Review") }
    }
}

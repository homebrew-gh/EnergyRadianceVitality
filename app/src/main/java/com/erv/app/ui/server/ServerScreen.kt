package com.erv.app.ui.server

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.erv.app.data.BodyWeightUnit
import com.erv.app.local.ErvData
import com.erv.app.nostr.EventSigner
import com.erv.app.nostr.RemoteSigner
import com.erv.app.nostr.RemoteSignerException
import com.erv.app.sync.Account
import com.erv.app.sync.ApiError
import com.erv.app.sync.Engine
import com.erv.app.sync.ServerSync
import com.erv.app.sync.Session
import com.erv.app.sync.SignInProblem
import com.erv.app.sync.SyncState
import com.erv.app.sync.Unreachable
import com.erv.app.sync.Words
import com.erv.app.sync.explain
import com.erv.app.ui.components.FieldLabel
import com.erv.app.ui.components.FormSectionLabel
import com.erv.app.ui.theme.ervTopAppBarColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class Page(val title: String) {
    HOME("Your Server"), CHOICES("Needs Your Choice"), DELETED("Deleted On The Server"), REFUSED("Not Accepted"), KEPT("Kept Versions"), COUNTS("Compare Counts"),
}

/** The phone's connection to the person's own server: connecting, how it stands, and what needs them. */
@Composable
fun ServerScreen(signer: EventSigner?, weightUnit: BodyWeightUnit, onRequestNostrLogin: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val parts = remember { ServerSync.of(context) }
    val account by parts.session.account.collectAsState()
    val state by parts.syncer.state.collectAsState()
    val scope = rememberCoroutineScope()
    var page by rememberSaveable { mutableStateOf(Page.HOME) }
    val up = { if (page == Page.HOME) onBack() else page = Page.HOME }
    BackHandler(enabled = page != Page.HOME) { page = Page.HOME }
    LaunchedEffect(Unit) { parts.syncer.recount() }

    Shell(page.title, up) {
        when (page) {
            Page.HOME -> if (account.connected && account.signedIn) Connected(account, state) { page = it } else NotConnected(account, state, signer, onRequestNostrLogin)
            Page.CHOICES -> ChoicesPage(weightUnit)
            Page.DELETED -> DeletedPage(weightUnit)
            Page.REFUSED -> RefusedPage(weightUnit)
            Page.KEPT -> KeptPage(weightUnit)
            Page.COUNTS -> CountsPage()
        }
        if (page != Page.HOME) LaunchedEffect(page) { scope.launch { parts.syncer.recount() } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Shell(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                colors = ervTopAppBarColors(),
                title = { Text(title) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        },
    ) { inner ->
        Column(
            Modifier.fillMaxSize().padding(inner).imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

@Composable
internal fun Small(text: String, error: Boolean = false) = Text(
    text, style = MaterialTheme.typography.bodySmall, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
)

// --- before it is connected ---

@Composable
private fun NotConnected(account: Account, sync: SyncState, signer: EventSigner?, onRequestNostrLogin: () -> Unit) {
    val context = LocalContext.current
    val parts = remember { ServerSync.of(context) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var untrusted by remember { mutableStateOf(false) }
    var approve by remember { mutableStateOf<String?>(null) }
    var askAddress by rememberSaveable { mutableStateOf(account.address.isEmpty()) }

    fun run(work: suspend () -> Unit) {
        if (busy) return
        busy = true; problem = null; untrusted = false; approve = null
        scope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Unreachable) {
                problem = e.explain(); untrusted = e.reason == Unreachable.Reason.UNTRUSTED_CERTIFICATE
            } catch (e: SignInProblem) {
                problem = e.message
            } catch (e: RemoteSignerException) {
                problem = e.message
            } catch (e: ApiError) {
                problem = "Your server had a problem (${e.text.ifEmpty { e.status.toString() }}). Try again."
            } catch (e: Exception) {
                // The signer app was closed, or said no.
                problem = "That didn't work${e.message?.let { " ($it)" } ?: ""}. Try again."
            } finally {
                busy = false
            }
        }
    }

    when {
        askAddress -> Address(account.address, busy) { typed -> run { parts.session.useAddress(typed); askAddress = false } }
        !account.signedIn -> {
            if (account.connected) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Text(
                        "You are signed out. Everything is still on this phone, and ERV keeps working. Sign in as ${account.name} to send what's new.",
                        Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            SignIn(
                account, busy, hasSigner = signer != null, onRequestNostrLogin = onRequestNostrLogin,
                withKey = { run { parts.session.signInWithNostr(ServerSync.stores(context), signer!!); parts.syncer.request() } },
                withLink = { link -> run { RemoteSigner.use(link, { approve = it }) { parts.session.signInWithNostr(ServerSync.stores(context), it) }; parts.syncer.request() } },
                withPassword = { name, password -> run { parts.session.signInWithPassword(ServerSync.stores(context), name, password); parts.syncer.request() } },
                changeAddress = { problem = null; askAddress = true },
            )
        }
        else -> Offer(account, busy, connect = { run { ServerSync.connect(context) } }, notNow = { run { parts.session.signOut() } }, failed = { e, t -> problem = e; untrusted = t })
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    approve?.let { page ->
        // The page comes from the signer: only a web page may be opened.
        if (page.startsWith("https://")) OutlinedButton(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page))) } }) { Text("Approve in your signer") }
    }
    problem?.let { Small(it, error = true) }
    if (untrusted) CertificateSteps()
    if (problem == null && account.connected) sync.problem?.let { Small(it) }
}

@Composable
private fun Address(now: String, busy: Boolean, use: (String) -> Unit) {
    var typed by rememberSaveable { mutableStateOf(now) }
    Text("ERV can keep your data on your own server. Your phone still has its own copy and works without a connection.", style = MaterialTheme.typography.bodyMedium)
    OutlinedTextField(
        typed, { typed = it }, Modifier.fillMaxWidth(), label = { FieldLabel("Server address") }, placeholder = { Text("https://your-server.local:12345") },
        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrect = false),
    )
    Small("In StartOS, open ERV and copy one of its addresses that starts with https://")
    Button(onClick = { use(typed) }, enabled = !busy && typed.isNotBlank()) { Text("Continue") }
}

@Composable
private fun CertificateSteps() {
    val context = LocalContext.current
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Trust Your Server's Certificate", style = MaterialTheme.typography.titleMedium)
            Text(
                "1. Get your server's Root CA file onto this phone. StartOS offers it for download on its own page, and Start9's guide shows where.\n" +
                    "2. Open Android's settings and search for \"CA certificate\".\n" +
                    "3. Tap Install a certificate, then CA certificate, then Install anyway, and pick the file.\n" +
                    "4. Come back here and tap Continue again.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Small("Android will warn that the certificate's owner could watch your traffic. The owner here is your own server.")
            OutlinedButton(onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) } }) { Text("Open Android's security settings") }
        }
    }
}

@Composable
private fun SignIn(
    account: Account, busy: Boolean, hasSigner: Boolean, onRequestNostrLogin: () -> Unit, withKey: () -> Unit, withLink: (String) -> Unit, withPassword: (String, String) -> Unit, changeAddress: () -> Unit,
) {
    Small("Server: ${account.address}")
    FormSectionLabel("Sign in with Nostr")
    if (hasSigner) {
        Button(onClick = withKey, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Use the key ERV already has") }
        Small("If your key is in Amber, Amber asks you to approve the sign-in.")
    } else {
        OutlinedButton(onClick = onRequestNostrLogin, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Add your key or Amber first") }
    }
    var link by remember { mutableStateOf("") }
    OutlinedTextField(link, { link = it }, Modifier.fillMaxWidth(), label = { FieldLabel("Signer link") }, placeholder = { Text("bunker://…") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrect = false))
    OutlinedButton(onClick = { withLink(link) }, enabled = !busy && link.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("Use the signer link") }
    FormSectionLabel("Sign in with a password")
    var name by rememberSaveable { mutableStateOf(account.username) }
    // Never saved, not even for a turn of the phone.
    var password by remember { mutableStateOf("") }
    OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { FieldLabel("Username") }, singleLine = true, keyboardOptions = KeyboardOptions(autoCorrect = false))
    OutlinedTextField(
        password, { password = it }, Modifier.fillMaxWidth(), label = { FieldLabel("Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrect = false),
    )
    OutlinedButton(onClick = { withPassword(name, password) }, enabled = !busy && name.isNotBlank() && password.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { Text("Sign in with the password") }
    TextButton(onClick = changeAddress, enabled = !busy) { Text("Use another address") }
}

/** Whose account, and what is on each side, before anything is sent. */
@Composable
private fun Offer(account: Account, busy: Boolean, connect: () -> Unit, notNow: () -> Unit, failed: (String, Boolean) -> Unit) {
    val context = LocalContext.current
    val offer by produceState<Session.Offer?>(null, account.userId) {
        try {
            value = ServerSync.of(context).session.offer(ServerSync.stores(context))
        } catch (e: Unreachable) { failed(e.explain(), false) } catch (e: ApiError) { failed("Your server had a problem (${e.status}). Go back and try again.", false) } catch (e: SignInProblem) { failed(e.message.orEmpty(), false) }
    }
    Text("Connect To ${account.name}'s Account?", style = MaterialTheme.typography.titleLarge)
    val o = offer ?: return Small("Looking at what is on your server…")
    if (o.newServer) Text(
        "This server is new to this phone, but the account has the same key as yours. Your phone's data is compared with it as if for the first time.",
        style = MaterialTheme.typography.bodyMedium,
    )
    val there = o.onServer.values.sum()
    Text(
        if (there == 0L) "Your server has no records yet. Everything on this phone is copied to it."
        else "Records that are on both are matched, so nothing is there twice. What only one side has is copied to the other. If the two differ, ERV asks you.",
        style = MaterialTheme.typography.bodyMedium,
    )
    Counts(o.onPhone, o.onServer)
    Text("From then on your private data no longer goes to your relays. Sharing a workout publicly still works. Nothing already on your relays is deleted.", style = MaterialTheme.typography.bodyMedium)
    Button(onClick = connect, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Connect") }
    TextButton(onClick = notNow, enabled = !busy) { Text("Not now") }
}

// --- connected ---

@Composable
private fun ColumnScope.Connected(account: Account, state: SyncState, open: (Page) -> Unit) {
    val context = LocalContext.current
    val parts = remember { ServerSync.of(context) }
    val scope = rememberCoroutineScope()
    val c = state.counts
    fun n(n: Int, one: String, many: String = one + "s") = if (n == 1) "1 $one" else "%,d $many".format(n)

    val good = state.problem == null && c.everythingThere && !state.busy
    Card(colors = CardDefaults.cardColors(containerColor = if (good) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                when {
                    state.busy && !c.firstDone -> "Connecting For The First Time"
                    good -> "Everything Is On Your Server"
                    state.busy -> "Syncing"
                    c.questions + c.deletedThere + c.refused > 0 && state.problem == null -> "Some Records Need You"
                    state.problem != null -> "Waiting For Your Server"
                    else -> "Not Everything Is Sent Yet"
                },
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            )
            if (state.busy) {
                val step = when (state.step) {
                    Engine.Step.LOOKING -> "Comparing records"
                    Engine.Step.FETCHING -> "Fetching what's new"
                    Engine.Step.SENDING -> "Sending records"
                    Engine.Step.DETAIL -> "Copying routes, heart rate and photos"
                    null -> "Working"
                }
                Text(step + if (state.of > 0) ": %,d of %,d".format(state.done, state.of) else "", style = MaterialTheme.typography.bodyMedium)
                if (state.of > 0) LinearProgressIndicator({ state.done / state.of.toFloat() }, Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
                if (!c.firstDone) Text("You can keep using ERV, or close it. It goes on by itself.", style = MaterialTheme.typography.bodySmall)
            }
            state.problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            if (good) Text("Every record, route, heart rate recording and photo on this phone is confirmed there.", style = MaterialTheme.typography.bodyMedium)
            if (c.waiting > 0) Text("${n(c.waiting, "change")} waiting to be sent. They are safe on this phone.", style = MaterialTheme.typography.bodyMedium)
            if (c.recordings > 0) Text("${n(c.recordings, "recording")} or photos waiting to be sent.", style = MaterialTheme.typography.bodyMedium)
            if (state.syncedAt > 0) Text("Last synced ${Words(emptyMap(), true).moment(state.syncedAt)}", style = MaterialTheme.typography.bodySmall)
        }
    }
    if (state.sentBack > 0) Small("Your server had lost ${n(state.sentBack, "record")}, for example after a restored backup. This phone sent them back.")
    if (c.questions > 0) Button(onClick = { open(Page.CHOICES) }, modifier = Modifier.fillMaxWidth()) { Text("${n(c.questions, "record")} ${if (c.questions == 1) "needs" else "need"} your choice") }
    if (c.deletedThere > 0) Button(onClick = { open(Page.DELETED) }, modifier = Modifier.fillMaxWidth()) { Text("${n(c.deletedThere, "record")} deleted on the server") }
    if (c.refused > 0) Button(onClick = { open(Page.REFUSED) }, modifier = Modifier.fillMaxWidth()) { Text("${n(c.refused, "record")} not accepted") }
    OutlinedButton(onClick = { parts.syncer.request() }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Sync now") }

    FormSectionLabel("Details")
    Small("Signed in as ${account.name}, ${account.householdTitle.ifEmpty { account.household }}\n${account.address}")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { open(Page.COUNTS) }) { Text("Compare counts") }
        TextButton(onClick = { open(Page.KEPT) }) { Text("Kept versions") }
    }
    Small("This phone keeps every workout, with full routes and heart rate for the last 12 months. Older detail stays on your server and loads when you open the workout.")

    OldCopy()

    var leaving by remember { mutableStateOf(false) }
    TextButton(onClick = { leaving = true }) { Text("Sign out of your server") }
    if (leaving) AlertDialog(
        onDismissRequest = { leaving = false },
        title = { Text("Sign out of your server?") },
        text = { Text((if (c.waiting > 0) "${n(c.waiting, "change")} not sent yet. " else "") + "Your data stays on this phone and on your server. New workouts wait on this phone until you sign in again. They don't go to your relays.") },
        confirmButton = { TextButton(onClick = { leaving = false; scope.launch { parts.session.signOut() } }) { Text("Sign out") } },
        dismissButton = { TextButton(onClick = { leaving = false }) { Text("Cancel") } },
    )
}

/** The stores from before the update: offered for removal a month after the server had everything. */
@Composable
private fun OldCopy() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var gone by remember { mutableStateOf(false) }
    val offer by produceState(false, gone) {
        val parts = ServerSync.of(context)
        val since = ErvData.place(context).stores?.sync { db, _ -> db.fact(Engine.ALL_THERE) }?.toLongOrNull()
        value = since != null && System.currentTimeMillis() / 1000 - since > 30 * 86_400L && parts.syncer.state.value.counts.everythingThere && ErvData.keepsOldCopy(context)
    }
    if (!offer) return
    var asking by remember { mutableStateOf(false) }
    FormSectionLabel("Old copy")
    Small("The copy of your data from before the update is still on this phone. Your server has had everything for over a month, so you no longer need it.")
    OutlinedButton(onClick = { asking = true }) { Text("Remove the old copy") }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text("Remove the old copy?") },
        text = { Text("Only the unused copy from before the update is removed. Your workouts stay on this phone and on your server. This can't be undone.") },
        confirmButton = {
            TextButton(onClick = {
                asking = false
                scope.launch {
                    // Checked with the server once more, right before.
                    val s = ServerSync.of(context).syncer
                    if (s.run() && s.state.value.let { it.problem == null && it.counts.everythingThere }) ErvData.removeOldFiles(context)
                    gone = true
                }
            }) { Text("Remove") }
        },
        dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } },
    )
}

@Composable
private fun CountsPage() {
    val context = LocalContext.current
    val both by produceState<Pair<Map<String, Long>, Map<String, Long>?>?>(null) {
        val parts = ServerSync.of(context)
        value = ServerSync.stores(context).sync { db, _ -> db.counts() } to parts.syncer.onServer()
    }
    val (phone, server) = both ?: return Small("Counting…")
    if (server == null) Small("Your server can't be reached, so only this phone's counts are shown.", error = true)
    Small("Exercises the app comes with, and workouts that came in from your old unified workouts, can be on one side only.")
    Counts(phone, server)
}

@Composable
private fun Counts(phone: Map<String, Long>, server: Map<String, Long>?) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Line("", "Phone", "Server", bold = true)
        for (type in (phone.keys + server?.keys.orEmpty()).sortedBy { Words.type(it) }) {
            val (p, s) = (phone[type] ?: 0) to server?.get(type)
            if (p > 0 || (s ?: 0) > 0) Line(Words.type(type), "%,d".format(p), if (server == null) "?" else "%,d".format(s ?: 0))
        }
    }
}

@Composable
private fun Line(name: String, phone: String, server: String, bold: Boolean = false) {
    val style = MaterialTheme.typography.bodySmall.let { if (bold) it.copy(fontWeight = FontWeight.SemiBold) else it }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(2f), style = style)
        Text(phone, Modifier.weight(1f), style = style, textAlign = androidx.compose.ui.text.style.TextAlign.End)
        Text(server, Modifier.weight(1f), style = style, textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
}

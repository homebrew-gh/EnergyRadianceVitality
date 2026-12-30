package com.erv.app.ui.server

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
import androidx.compose.ui.unit.dp
import com.erv.app.data.BodyWeightUnit
import com.erv.app.local.ErvData
import com.erv.app.nostr.AmberLauncherHost
import com.erv.app.nostr.EventSigner
import com.erv.app.sync.Account
import com.erv.app.sync.ApiError
import com.erv.app.sync.Engine
import com.erv.app.sync.ServerAddressParseResult
import com.erv.app.sync.ServerSync
import com.erv.app.sync.Session
import com.erv.app.sync.SignInProblem
import com.erv.app.sync.SyncState
import com.erv.app.sync.Unreachable
import com.erv.app.sync.Words
import com.erv.app.sync.explain
import com.erv.app.ui.components.FormSectionLabel
import com.erv.app.ui.theme.ervTopAppBarColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class Page(val title: String) {
    HOME("Your Server"), CHOICES("Needs Your Choice"), DELETED("Deleted On The Server"), REFUSED("Not Accepted"), KEPT("Kept Versions"), COUNTS("Compare Counts"),
}

/** The phone's connection to the person's own server: connecting, how it stands, and what needs them. */
@Composable
fun ServerScreen(
    signer: EventSigner?,
    amberHost: AmberLauncherHost? = null,
    weightUnit: BodyWeightUnit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val parts = remember { ServerSync.of(context) }
    val account by parts.session.account.collectAsState()
    val state by parts.syncer.state.collectAsState()
    val scope = rememberCoroutineScope()
    var page by rememberSaveable { mutableStateOf(Page.HOME) }
    var scanning by rememberSaveable { mutableStateOf(false) }
    var changingAddress by rememberSaveable { mutableStateOf(false) }
    var pendingScanResult by remember { mutableStateOf<ServerAddressParseResult?>(null) }
    var openManual by remember { mutableStateOf(false) }

    val cancelChangeAddress = {
        parts.session.clearPendingAddress()
        changingAddress = false
    }
    val up = {
        when {
            scanning -> scanning = false
            changingAddress -> cancelChangeAddress()
            page != Page.HOME -> page = Page.HOME
            else -> onBack()
        }
    }
    BackHandler(enabled = scanning || changingAddress || page != Page.HOME) { up() }
    LaunchedEffect(Unit) { parts.syncer.recount() }

    if (scanning) {
        ServerQrScannerScreen(
            onResult = { result ->
                pendingScanResult = result
                scanning = false
            },
            onTypeInstead = {
                openManual = true
                scanning = false
            },
            onClose = { scanning = false },
        )
        return
    }

    Shell(page.title, up) {
        when (page) {
            Page.HOME -> when {
                changingAddress -> ServerConnectFlow(
                    account = account,
                    signer = signer,
                    amberHost = amberHost,
                    resumeSavedAddress = false,
                    forceFindServer = true,
                    onSignedIn = { _, _ -> changingAddress = false },
                    onShowScanner = { scanning = true },
                    pendingScanResult = pendingScanResult,
                    onConsumeScanResult = { pendingScanResult = null },
                    onOpenManualFromDenied = openManual,
                    onConsumeOpenManual = { openManual = false },
                    onCancelFindServer = cancelChangeAddress,
                )
                account.connected && account.signedIn -> Connected(
                    account = account,
                    state = state,
                    open = { page = it },
                    onChangeAddress = { changingAddress = true },
                )
                else -> NotConnected(
                    account = account,
                    sync = state,
                    signer = signer,
                    amberHost = amberHost,
                    onShowScanner = { scanning = true },
                    pendingScanResult = pendingScanResult,
                    onConsumeScanResult = { pendingScanResult = null },
                    onOpenManualFromDenied = openManual,
                    onConsumeOpenManual = { openManual = false },
                )
            }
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
private fun NotConnected(
    account: Account,
    sync: SyncState,
    signer: EventSigner?,
    amberHost: AmberLauncherHost?,
    onShowScanner: () -> Unit,
    pendingScanResult: ServerAddressParseResult?,
    onConsumeScanResult: () -> Unit,
    onOpenManualFromDenied: Boolean,
    onConsumeOpenManual: () -> Unit,
) {
    val context = LocalContext.current
    val parts = remember { ServerSync.of(context) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    if (account.signedIn && !account.connected) {
        Offer(
            account = account,
            busy = busy,
            connect = {
                if (busy) return@Offer
                busy = true
                problem = null
                scope.launch {
                    try {
                        ServerSync.connect(context)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Unreachable) {
                        problem = e.explain()
                    } catch (e: SignInProblem) {
                        problem = e.message
                    } catch (e: ApiError) {
                        problem = "Your server had a problem (${e.text.ifEmpty { e.status.toString() }}). Try again."
                    } catch (e: Exception) {
                        problem = "That didn't work${e.message?.let { " ($it)" } ?: ""}. Try again."
                    } finally {
                        busy = false
                    }
                }
            },
            notNow = { scope.launch { parts.session.signOut() } },
            failed = { msg, _ -> problem = msg },
        )
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        problem?.let { Small(it, error = true) }
    } else {
        ServerConnectFlow(
            account = account,
            signer = signer,
            amberHost = amberHost,
            resumeSavedAddress = true,
            onShowScanner = onShowScanner,
            pendingScanResult = pendingScanResult,
            onConsumeScanResult = onConsumeScanResult,
            onOpenManualFromDenied = onOpenManualFromDenied,
            onConsumeOpenManual = onConsumeOpenManual,
        )
        if (account.connected) sync.problem?.let { Small(it) }
    }
}

/** Whose account, and what is on each side, before anything is sent. */
@Composable
internal fun Offer(account: Account, busy: Boolean, connect: () -> Unit, notNow: () -> Unit, failed: (String, Boolean) -> Unit) {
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
private fun ColumnScope.Connected(account: Account, state: SyncState, open: (Page) -> Unit, onChangeAddress: () -> Unit) {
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
    OutlinedButton(onClick = onChangeAddress, modifier = Modifier.fillMaxWidth()) {
        Text("Change server address")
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

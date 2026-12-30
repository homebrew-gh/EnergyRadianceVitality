package com.erv.app.ui.onboarding

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.erv.app.R
import com.erv.app.nostr.AmberLauncherHost
import com.erv.app.nostr.EventSigner
import com.erv.app.sync.ServerAddressParseResult
import com.erv.app.sync.ServerSync
import com.erv.app.ui.server.GET_STARTED_GUIDE_URL
import com.erv.app.ui.server.Offer
import com.erv.app.ui.server.ServerConnectFlow
import com.erv.app.ui.server.ServerQrScannerScreen
import kotlinx.coroutines.launch

private enum class OnboardingStage {
    WELCOME,
    SERVER_CONNECT,
    OFFER,
}

/**
 * First-run onboarding matching the shared homebrew flow while keeping ERV's offline-first mode:
 * Welcome -> Find server -> [Certificate if needed] -> Sign in -> [Offer only if local data exists].
 * Never generates, asks for, or displays a Nostr private key.
 */
@Composable
fun ServerOnboardingScreen(
    signer: EventSigner?,
    amberHost: AmberLauncherHost?,
    onUsePhoneOnly: () -> Unit,
    onConnected: (skipQuickSetup: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val parts = remember { ServerSync.of(context) }
    val account by parts.session.account.collectAsState()
    val scope = rememberCoroutineScope()

    var stage by rememberSaveable {
        mutableStateOf(
            when {
                account.signedIn && !account.connected -> OnboardingStage.OFFER
                account.pendingAddress.isNotEmpty() || account.address.isNotEmpty() -> OnboardingStage.SERVER_CONNECT
                else -> OnboardingStage.WELCOME
            },
        )
    }
    var scanning by rememberSaveable { mutableStateOf(false) }
    var pendingScanResult by remember { mutableStateOf<ServerAddressParseResult?>(null) }
    var openManual by remember { mutableStateOf(false) }
    var offerBusy by remember { mutableStateOf(false) }
    var offerProblem by remember { mutableStateOf<String?>(null) }
    var serverHasData by rememberSaveable { mutableStateOf(false) }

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

    Scaffold { padding ->
        when (stage) {
            OnboardingStage.WELCOME -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .verticalScroll(rememberScrollState())
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_sun),
                        contentDescription = null,
                        tint = Color(0xFFFFD600),
                        modifier = Modifier.size(72.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                    Text("ERV", style = MaterialTheme.typography.headlineLarge)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Your workouts, cardio, recovery and health logs, on a server you own.",
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "ERV keeps your records on a server you own, so set that up first.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(40.dp))
                    Button(
                        onClick = { stage = OnboardingStage.SERVER_CONNECT },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("My server is ready")
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GET_STARTED_GUIDE_URL)))
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Show me how")
                    }
                    Spacer(Modifier.height(12.dp))
                    TextButton(
                        onClick = onUsePhoneOnly,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Use on this phone only")
                    }
                }
            }

            OnboardingStage.SERVER_CONNECT -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .imePadding()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp, vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TextButton(
                        onClick = {
                            parts.session.clearPendingAddress()
                            stage = OnboardingStage.WELCOME
                        },
                    ) {
                        Text("Back")
                    }
                    ServerConnectFlow(
                        account = account,
                        signer = signer,
                        amberHost = amberHost,
                        resumeSavedAddress = true,
                        onSignedIn = { autoConnected, hasServerData ->
                            serverHasData = hasServerData
                            if (autoConnected) {
                                onConnected(hasServerData)
                            } else {
                                offerProblem = null
                                stage = OnboardingStage.OFFER
                            }
                        },
                        onShowScanner = { scanning = true },
                        pendingScanResult = pendingScanResult,
                        onConsumeScanResult = { pendingScanResult = null },
                        onOpenManualFromDenied = openManual,
                        onConsumeOpenManual = { openManual = false },
                    )
                }
            }

            OnboardingStage.OFFER -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp, vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Offer(
                        account = account,
                        busy = offerBusy,
                        connect = {
                            if (offerBusy) return@Offer
                            offerBusy = true
                            offerProblem = null
                            scope.launch {
                                try {
                                    ServerSync.connect(context)
                                    onConnected(serverHasData)
                                } catch (e: Exception) {
                                    offerProblem = e.message ?: "Could not connect. Try again."
                                } finally {
                                    offerBusy = false
                                }
                            }
                        },
                        notNow = {
                            scope.launch {
                                parts.session.signOut()
                                stage = OnboardingStage.SERVER_CONNECT
                            }
                        },
                        failed = { msg, _ -> offerProblem = msg },
                    )
                    offerProblem?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

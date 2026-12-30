package com.erv.app.ui.server

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.erv.app.nostr.AmberLauncherHost
import com.erv.app.nostr.AmberSigner
import com.erv.app.nostr.EventSigner
import com.erv.app.nostr.RemoteSigner
import com.erv.app.nostr.RemoteSignerException
import com.erv.app.sync.Account
import com.erv.app.sync.ApiError
import com.erv.app.sync.ServerAddressParseResult
import com.erv.app.sync.ServerAddressParser
import com.erv.app.sync.ServerSetupMessages
import com.erv.app.sync.ServerSync
import com.erv.app.sync.SignInProblem
import com.erv.app.sync.Unreachable
import com.erv.app.sync.explain
import com.erv.app.ui.components.FieldLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal const val GET_STARTED_GUIDE_URL = "https://scrappletown.com/get-started"
internal const val ROOT_CA_GUIDE_URL = "https://scrappletown.com/start9/#root-ca"

/** Sub-step inside the reusable server address -> certificate -> sign-in flow. */
internal enum class ServerConnectStep {
    FIND_SERVER,
    CONFIRM_ADDRESS,
    CERTIFICATE,
    SIGN_IN,
}

/**
 * Shared server-setup state & UI used by both first-run onboarding and Settings → Your Server.
 * Never sends any network request until the person agrees to the parsed address, and never
 * logs or keeps a WireGuard QR payload.
 */
@Composable
internal fun ServerConnectFlow(
    account: Account,
    signer: EventSigner?,
    amberHost: AmberLauncherHost?,
    /** When true, skip straight to certificate (pendingAddress) or sign-in (saved address). */
    resumeSavedAddress: Boolean = true,
    /** Forces the flow to open on the server finder (e.g. "Change server address"). */
    forceFindServer: Boolean = false,
    onSignedIn: (autoConnected: Boolean, serverHasData: Boolean) -> Unit = { _, _ -> },
    onScannerVisibilityChange: (Boolean) -> Unit = {},
    onShowScanner: () -> Unit,
    pendingScanResult: ServerAddressParseResult? = null,
    onConsumeScanResult: () -> Unit = {},
    onOpenManualFromDenied: Boolean = false,
    onConsumeOpenManual: () -> Unit = {},
    onCancelFindServer: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val parts = remember { ServerSync.of(context) }
    val scope = rememberCoroutineScope()

    var step by rememberSaveable(forceFindServer) {
        mutableStateOf(
            when {
                forceFindServer -> ServerConnectStep.FIND_SERVER
                resumeSavedAddress && account.pendingAddress.isNotEmpty() -> ServerConnectStep.CERTIFICATE
                resumeSavedAddress && account.address.isNotEmpty() && !account.signedIn -> ServerConnectStep.SIGN_IN
                else -> ServerConnectStep.FIND_SERVER
            },
        )
    }
    var candidateOrigin by rememberSaveable {
        mutableStateOf(account.pendingAddress.ifEmpty { account.address })
    }
    var showTypeField by rememberSaveable { mutableStateOf(false) }
    var typedAddress by rememberSaveable { mutableStateOf(account.address) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var approveUrl by remember { mutableStateOf<String?>(null) }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            problem = null
            onScannerVisibilityChange(true)
            onShowScanner()
        } else {
            showTypeField = true
            problem = "Camera permission was denied. Type your server address instead."
        }
    }

    LaunchedEffect(onOpenManualFromDenied) {
        if (onOpenManualFromDenied) {
            showTypeField = true
            onConsumeOpenManual()
        }
    }

    LaunchedEffect(pendingScanResult) {
        if (pendingScanResult != null) {
            when (pendingScanResult) {
                is ServerAddressParseResult.Valid -> {
                    candidateOrigin = pendingScanResult.origin
                    problem = null
                    step = ServerConnectStep.CONFIRM_ADDRESS
                }
                ServerAddressParseResult.WireGuardCode -> {
                    problem = ServerSetupMessages.WIREGUARD_CODE
                    step = ServerConnectStep.FIND_SERVER
                }
                ServerAddressParseResult.NotAnAddress -> {
                    problem = ServerSetupMessages.NOT_AN_ADDRESS
                    step = ServerConnectStep.FIND_SERVER
                }
            }
            onConsumeScanResult()
        }
    }

    fun runAsync(work: suspend () -> Unit) {
        if (busy) return
        busy = true
        problem = null
        approveUrl = null
        scope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Unreachable) {
                if (e.reason == Unreachable.Reason.UNTRUSTED_CERTIFICATE) {
                    problem = e.explain()
                    step = ServerConnectStep.CERTIFICATE
                } else {
                    problem = e.explain()
                }
            } catch (e: SignInProblem) {
                problem = e.message
            } catch (e: RemoteSignerException) {
                problem = e.message
            } catch (e: ApiError) {
                problem = "Your server had a problem (${e.text.ifEmpty { e.status.toString() }}). Try again."
            } catch (e: Exception) {
                problem = "That didn't work${e.message?.let { " ($it)" } ?: ""}. Try again."
            } finally {
                busy = false
            }
        }
    }

    fun tryConnectOrigin(origin: String) {
        parts.session.setPendingAddress(origin)
        candidateOrigin = origin
        runAsync {
            try {
                parts.session.useAddress(origin)
                step = ServerConnectStep.SIGN_IN
            } catch (e: Unreachable) {
                if (e.reason != Unreachable.Reason.UNTRUSTED_CERTIFICATE) {
                    parts.session.clearPendingAddress()
                }
                throw e
            } catch (e: Exception) {
                parts.session.clearPendingAddress()
                throw e
            }
        }
    }

    suspend fun finishSignInAfterAuth() {
        val stores = ServerSync.stores(context)
        val currentAccount = parts.session.account.value
        if (currentAccount.connected) {
            parts.syncer.request()
            onSignedIn(true, true)
            return
        }
        val hasLocal = parts.session.hasLocalRecords(stores)
        val offer = parts.session.offer(stores)
        val serverHasData = offer.onServer.values.sum() > 0L
        if (!hasLocal && !offer.newServer) {
            ServerSync.connect(context)
            onSignedIn(true, serverHasData)
        } else {
            onSignedIn(false, serverHasData)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (step) {
            ServerConnectStep.FIND_SERVER -> {
                Text("Find your server", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "In StartOS, open ERV, choose Interfaces and click QR next to the address.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = {
                        val granted = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.CAMERA,
                        ) == PackageManager.PERMISSION_GRANTED
                        if (granted) {
                            problem = null
                            onScannerVisibilityChange(true)
                            onShowScanner()
                        } else {
                            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Scan the code")
                }
                if (!showTypeField) {
                    OutlinedButton(
                        onClick = {
                            problem = null
                            showTypeField = true
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Type the address instead")
                    }
                } else {
                    OutlinedTextField(
                        value = typedAddress,
                        onValueChange = {
                            typedAddress = it
                            problem = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { FieldLabel("Server address") },
                        placeholder = { Text("https://your-server.local:12345") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            autoCorrectEnabled = false,
                        ),
                    )
                    Button(
                        onClick = {
                            when (val parsed = ServerAddressParser.parseTypedAddress(typedAddress)) {
                                is ServerAddressParseResult.Valid -> {
                                    candidateOrigin = parsed.origin
                                    problem = null
                                    step = ServerConnectStep.CONFIRM_ADDRESS
                                }
                                ServerAddressParseResult.WireGuardCode -> {
                                    typedAddress = ""
                                    problem = ServerSetupMessages.WIREGUARD_CODE
                                }
                                ServerAddressParseResult.NotAnAddress -> {
                                    problem = ServerSetupMessages.NOT_AN_ADDRESS
                                }
                            }
                        },
                        enabled = !busy && typedAddress.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Continue")
                    }
                }
                if (onCancelFindServer != null) {
                    TextButton(onClick = onCancelFindServer, enabled = !busy) {
                        Text("Cancel")
                    }
                }
            }

            ServerConnectStep.CONFIRM_ADDRESS -> {
                Text("Connect to $candidateOrigin?", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "ERV will check that this address belongs to your ERV server before asking you to sign in.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = { tryConnectOrigin(candidateOrigin) },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Connect")
                }
                OutlinedButton(
                    onClick = {
                        problem = null
                        step = ServerConnectStep.FIND_SERVER
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Use a different address")
                }
            }

            ServerConnectStep.CERTIFICATE -> {
                val target = candidateOrigin.ifEmpty { account.pendingAddress.ifEmpty { account.address } }
                Text("Trust your server's certificate", style = MaterialTheme.typography.headlineSmall)
                Small(ServerSetupMessages.UNTRUSTED_CERTIFICATE)
                if (target.isNotEmpty()) Small("Server: $target")
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "1. Download your server's Root CA file onto this phone from StartOS.\n" +
                                "2. Open Android's settings and search for \"CA certificate\".\n" +
                                "3. Tap Install a certificate, then CA certificate, then Install anyway, and pick the file.\n" +
                                "4. Return here and tap Try again.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Small("Android will warn that the certificate's owner could watch your traffic. The owner here is your own server.")
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ROOT_CA_GUIDE_URL)))
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Open phone certificate guide")
                        }
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Open Android's security settings")
                        }
                    }
                }
                Button(
                    onClick = { tryConnectOrigin(target) },
                    enabled = !busy && target.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Try again")
                }
                TextButton(
                    onClick = {
                        parts.session.clearPendingAddress()
                        problem = null
                        step = ServerConnectStep.FIND_SERVER
                    },
                    enabled = !busy,
                ) {
                    Text("Use a different address")
                }
            }

            ServerConnectStep.SIGN_IN -> {
                if (account.connected) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "You are signed out. Everything is still on this phone, and ERV keeps working. Sign in as ${account.name} to sync what's new.",
                            Modifier.padding(16.dp),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                Text("Sign in", style = MaterialTheme.typography.headlineSmall)
                Small("Server: ${account.address}")
                Text(
                    "Use the username and password you saved when you set up ERV.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                var username by rememberSaveable { mutableStateOf(account.username) }
                // Never persist password across configuration changes.
                var password by remember { mutableStateOf("") }
                var nostrExpanded by rememberSaveable { mutableStateOf(false) }
                var signerLink by remember { mutableStateOf("") }
                val amberAvailable = remember { AmberSigner.isAvailable(context) && amberHost != null }

                OutlinedTextField(
                    value = username,
                    onValueChange = {
                        username = it
                        problem = null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentType = ContentType.Username },
                    label = { FieldLabel("Username") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        problem = null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentType = ContentType.Password },
                    label = { FieldLabel("Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false,
                    ),
                )
                Button(
                    onClick = {
                        runAsync {
                            parts.session.signInWithPassword(ServerSync.stores(context), username, password)
                            finishSignInAfterAuth()
                        }
                    },
                    enabled = !busy && username.isNotBlank() && password.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Sign in")
                }

                TextButton(
                    onClick = { nostrExpanded = !nostrExpanded },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (nostrExpanded) "Hide Nostr sign-in" else "Use a Nostr key instead")
                }

                if (nostrExpanded) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (amberAvailable && amberHost != null) {
                                OutlinedButton(
                                    onClick = {
                                        runAsync {
                                            val (pubkey, pkg) = AmberSigner.getPublicKey(amberHost)
                                            val ephemeral = AmberSigner(pubkey, amberHost, context.contentResolver, pkg)
                                            parts.session.signInWithNostr(ServerSync.stores(context), ephemeral)
                                            finishSignInAfterAuth()
                                        }
                                    },
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Sign in with Amber")
                                }
                            }
                            if (signer != null) {
                                OutlinedButton(
                                    onClick = {
                                        runAsync {
                                            parts.session.signInWithNostr(ServerSync.stores(context), signer)
                                            finishSignInAfterAuth()
                                        }
                                    },
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Use the key ERV already has")
                                }
                            }
                            OutlinedTextField(
                                value = signerLink,
                                onValueChange = {
                                    signerLink = it
                                    problem = null
                                },
                                modifier = Modifier.fillMaxWidth(),
                                label = { FieldLabel("Signer link") },
                                placeholder = { Text("bunker://…") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Uri,
                                    autoCorrectEnabled = false,
                                ),
                            )
                            OutlinedButton(
                                onClick = {
                                    runAsync {
                                        RemoteSigner.use(signerLink, { approveUrl = it }) { remote ->
                                            parts.session.signInWithNostr(ServerSync.stores(context), remote)
                                        }
                                        finishSignInAfterAuth()
                                    }
                                },
                                enabled = !busy && signerLink.isNotBlank(),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Use signer link")
                            }
                        }
                    }
                }

                TextButton(
                    onClick = {
                        parts.session.clearPendingAddress()
                        problem = null
                        step = ServerConnectStep.FIND_SERVER
                    },
                    enabled = !busy,
                ) {
                    Text("Use another address")
                }
            }
        }

        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        approveUrl?.let { page ->
            if (page.startsWith("https://")) {
                OutlinedButton(
                    onClick = {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page))) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Approve in your signer")
                }
            }
        }
        problem?.let {
            if (step != ServerConnectStep.CERTIFICATE || it != ServerSetupMessages.UNTRUSTED_CERTIFICATE) {
                Small(it, error = true)
            }
        }
    }
}

package com.erv.app

import android.os.Bundle
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.erv.app.ui.components.FieldLabel
import com.erv.app.data.ThemeMode
import com.erv.app.data.UserPreferences
import com.erv.app.data.WorkoutMediaUploadBackend
import com.erv.app.nostr.*
import com.erv.app.data.isWeekly
import com.erv.app.cardio.CardioRepository
import com.erv.app.fasting.FastingConstants
import com.erv.app.fasting.FastingRepository
import com.erv.app.fasting.logDate
import com.erv.app.heatcold.HeatColdRepository
import com.erv.app.programs.ProgramRepository
import com.erv.app.programs.ProgramSync
import com.erv.app.bodytracker.BodyTrackerRepository
import com.erv.app.bodytracker.BodyTrackerSync
import com.erv.app.stretching.StretchingRepository
import com.erv.app.stretching.StretchingSync
import com.erv.app.heatcold.HeatColdSync
import com.erv.app.cardio.CardioSync
import com.erv.app.cardio.CardioLiveWorkoutConstants
import com.erv.app.cardio.isTimerRunning
import com.erv.app.cardio.timerStartEpochSeconds
import com.erv.app.weighttraining.WeightLiveWorkoutConstants
import com.erv.app.weighttraining.WeightRepository
import com.erv.app.weighttraining.WeightSync
import com.erv.app.unifiedroutines.UnifiedRoutineRepository
import com.erv.app.workouts.WorkoutSessionForegroundService
import com.erv.app.workouts.WorkoutRepository
import com.erv.app.workouts.WorkoutSync
import com.erv.app.lighttherapy.LightSync
import com.erv.app.lighttherapy.LightTherapyRepository
import com.erv.app.supplements.SupplementRepository
import com.erv.app.supplements.SupplementSync
import com.erv.app.reminders.RoutineReminderRepository
import com.erv.app.reminders.RoutineReminderScheduler
import com.erv.app.ui.navigation.ErvNavHost
import com.erv.app.ui.navigation.Routes
import com.erv.app.sync.ServerSync
import com.erv.app.ui.navigation.LocalRelayDataSyncInProgress
import com.erv.app.ui.dashboard.DashboardViewModel
import com.erv.app.ui.weighttraining.WeightLiveWorkoutViewModel
import com.erv.app.ui.cardio.CardioLiveWorkoutViewModel
import com.erv.app.ui.workouts.WorkoutSummaryViewModel
import com.erv.app.cycling.Concept2Pm5BleViewModel
import com.erv.app.cycling.CyclingCscBleViewModel
import com.erv.app.cycling.FtmsBleViewModel
import com.erv.app.hr.HeartRateBleViewModel
import com.erv.app.cycling.LocalConcept2Pm
import com.erv.app.cycling.LocalCyclingCsc
import com.erv.app.cycling.LocalFtms
import com.erv.app.hr.LocalHeartRateBle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.erv.app.ui.onboarding.FirstRunSetupScreen
import com.erv.app.ui.onboarding.RelaySetupScreen
import com.erv.app.ui.onboarding.shouldShowFirstRunSetup
import com.erv.app.ui.theme.ErvTheme
import androidx.core.content.ContextCompat
import com.erv.app.ui.cardio.CardioFileImportDialog
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Minimum spacing between full history pulls (startup, resume after a while, relay reconnect).
 * Permission dialogs can pause/resume the activity; this keeps those from re-downloading the
 * whole relay window.
 */
private const val RELAY_DATA_SYNC_MIN_INTERVAL_MS = 15_000L

/** Recent-window pulls are small. Resume and the foreground poll use a shorter gap. */
private const val RELAY_DATA_RECENT_MIN_INTERVAL_MS = 5_000L

/**
 * Backup for the live subscription: while the app is on screen, pull the last few weeks at this
 * interval in case the relay dropped the subscription without closing the socket.
 */
private const val RELAY_DATA_RECENT_POLL_MS = 120_000L

/**
 * One pull runs at a time. A resume or poll that arrives mid-fetch is remembered and run once
 * more afterwards, so a workout published while the first snapshot was in flight is not dropped.
 */
private class RelaySyncCoordinator {
    var inProgress: Boolean = false
    var rerunFull: Boolean = false
    var rerunRecent: Boolean = false
}

class MainActivity : AppCompatActivity() {

    private lateinit var amberHost: AmberLauncherHost
    private lateinit var keyManager: KeyManager
    private val pendingReminderRoutineId = MutableStateFlow<String?>(null)
    private val navigateToWeightLiveWorkout = MutableStateFlow(false)
    private val navigateToCardioLiveWorkout = MutableStateFlow(false)
    private val navigateToFasting = MutableStateFlow(false)
    private val navigateToWorkoutRun = MutableStateFlow<String?>(null)
    /** A GPX, TCX or FIT file opened with or shared to ERV, waiting for the import dialog. */
    private val pendingCardioImport = MutableStateFlow<android.net.Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        amberHost = AmberLauncherHost(this)
        keyManager = KeyManager(this)
        handleReminderIntent(intent)
        handleCardioImportIntent(intent)
        if (intent.getBooleanExtra(WeightLiveWorkoutConstants.EXTRA_OPEN_WEIGHT_LIVE, false)) {
            navigateToWeightLiveWorkout.value = true
        }
        if (intent.getBooleanExtra(CardioLiveWorkoutConstants.EXTRA_OPEN_CARDIO_LIVE, false)) {
            navigateToCardioLiveWorkout.value = true
        }
        if (intent.getBooleanExtra(FastingConstants.EXTRA_OPEN_FASTING, false)) {
            navigateToFasting.value = true
        }
        intent.getStringExtra(WorkoutSessionForegroundService.EXTRA_OPEN_WORKOUT_RUN_ID)?.let { workoutId ->
            navigateToWorkoutRun.value = workoutId
        }
        if (intent.getBooleanExtra(com.erv.app.ui.stretching.GuidedStretchService.EXTRA_OPEN_GUIDED_STRETCH, false)) {
            com.erv.app.ui.stretching.GuidedStretchController.requestOpen()
        }
        if (intent.getBooleanExtra(com.erv.app.ui.wellness.WellnessTimerService.EXTRA_OPEN_WELLNESS_TIMER, false)) {
            com.erv.app.ui.wellness.WellnessTimerController.requestOpen()
        }

        com.erv.app.local.ErvData.open(this)
        setContent {
            val userPreferences = remember { UserPreferences(this@MainActivity) }
            val themeMode by userPreferences.themeMode.collectAsState(initial = ThemeMode.SYSTEM)

            ErvTheme(
                darkTheme = when (themeMode) {
                    ThemeMode.LIGHT -> false
                    ThemeMode.DARK -> true
                    ThemeMode.SYSTEM -> androidx.compose.foundation.isSystemInDarkTheme()
                }
            ) {
                Surface(modifier = Modifier.fillMaxSize()) {
                  com.erv.app.ui.local.DataGate {
                    ErvApp(
                        keyManager = keyManager,
                        amberHost = amberHost,
                        userPreferences = userPreferences,
                        pendingReminderRoutineId = pendingReminderRoutineId,
                        consumePendingReminderRoutineId = { pendingReminderRoutineId.value = null },
                        navigateToWeightLiveWorkout = navigateToWeightLiveWorkout,
                        navigateToCardioLiveWorkout = navigateToCardioLiveWorkout,
                        navigateToFasting = navigateToFasting,
                        navigateToWorkoutRun = navigateToWorkoutRun,
                        pendingCardioImport = pendingCardioImport,
                    )
                  }
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleReminderIntent(intent)
        handleCardioImportIntent(intent)
        if (intent.getBooleanExtra(WeightLiveWorkoutConstants.EXTRA_OPEN_WEIGHT_LIVE, false)) {
            navigateToWeightLiveWorkout.value = true
        }
        if (intent.getBooleanExtra(CardioLiveWorkoutConstants.EXTRA_OPEN_CARDIO_LIVE, false)) {
            navigateToCardioLiveWorkout.value = true
        }
        if (intent.getBooleanExtra(FastingConstants.EXTRA_OPEN_FASTING, false)) {
            navigateToFasting.value = true
        }
        intent.getStringExtra(WorkoutSessionForegroundService.EXTRA_OPEN_WORKOUT_RUN_ID)?.let { workoutId ->
            navigateToWorkoutRun.value = workoutId
        }
        if (intent.getBooleanExtra(com.erv.app.ui.stretching.GuidedStretchService.EXTRA_OPEN_GUIDED_STRETCH, false)) {
            com.erv.app.ui.stretching.GuidedStretchController.requestOpen()
        }
        if (intent.getBooleanExtra(com.erv.app.ui.wellness.WellnessTimerService.EXTRA_OPEN_WELLNESS_TIMER, false)) {
            com.erv.app.ui.wellness.WellnessTimerController.requestOpen()
        }
    }

    private fun handleCardioImportIntent(intent: android.content.Intent?) {
        val uri = when (intent?.action) {
            android.content.Intent.ACTION_VIEW -> intent.data
            android.content.Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM, android.net.Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM)
            }
            else -> null
        }
        if (uri != null) pendingCardioImport.value = uri
    }

    private fun handleReminderIntent(intent: android.content.Intent?) {
        if (intent == null) return
        val fromReminderTap = intent.getBooleanExtra(RoutineReminderScheduler.EXTRA_FROM_REMINDER, false) ||
            intent.action == RoutineReminderScheduler.ACTION_ROUTINE_REMINDER
        if (!fromReminderTap) return
        pendingReminderRoutineId.value = intent.getStringExtra(RoutineReminderScheduler.EXTRA_ROUTINE_ID)
    }
}

private enum class AppState { LoggedOut, Onboarding, Ready }

@Composable
private fun ErvApp(
    keyManager: KeyManager,
    amberHost: AmberLauncherHost,
    userPreferences: UserPreferences,
    pendingReminderRoutineId: StateFlow<String?>,
    consumePendingReminderRoutineId: () -> Unit,
    navigateToWeightLiveWorkout: MutableStateFlow<Boolean>,
    navigateToCardioLiveWorkout: MutableStateFlow<Boolean>,
    navigateToFasting: MutableStateFlow<Boolean>,
    navigateToWorkoutRun: MutableStateFlow<String?>,
    pendingCardioImport: MutableStateFlow<android.net.Uri?>,
) {
    val context = LocalContext.current
    var appState by remember {
        mutableStateOf(if (keyManager.isLoggedIn) AppState.Ready else AppState.LoggedOut)
    }
    LaunchedEffect(Unit) {
        if (!keyManager.isLoggedIn && userPreferences.useAppWithoutNostrAccount.first()) {
            appState = AppState.Ready
        }
    }
    var onboardingLoading by remember { mutableStateOf(false) }
    var firstRunSetupRequired by remember { mutableStateOf<Boolean?>(null) }

    fun resolveSigner(): EventSigner? {
        return keyManager.createLocalSigner()
            ?: (if (keyManager.loginMethod == KeyManager.LOGIN_AMBER && keyManager.publicKeyHex != null && keyManager.amberPackageName != null)
                AmberSigner(keyManager.publicKeyHex!!, amberHost, context.contentResolver, keyManager.amberPackageName!!)
            else null)
    }
    var onboardingPool by remember { mutableStateOf<RelayPool?>(null) }
    val trustSelfSignedLanTls by userPreferences.trustSelfSignedLanTls.collectAsState(initial = false)
    DisposableEffect(onboardingPool) {
        val pool = onboardingPool
        onDispose { pool?.disconnect() }
    }

    val scope = rememberCoroutineScope()

    fun recreateOnboardingPool(signer: EventSigner, trustTls: Boolean) {
        onboardingPool?.disconnect()
        val pool = RelayPool(signer, RelayOkHttpClient.create(trustTls), trustTls)
        pool.setRelays(keyManager.relayUrlsForPool())
        onboardingPool = pool
    }

    LaunchedEffect(Unit) {
        userPreferences.ensureMediaKeysSplitV1()
        userPreferences.ensureBleSavedDevicesMigration()
        userPreferences.ensureCardioDistanceDefaultMiles()
    }
    LaunchedEffect(appState) {
        firstRunSetupRequired = if (appState == AppState.Ready) {
            withContext(Dispatchers.IO) {
                shouldShowFirstRunSetup(context.applicationContext, userPreferences)
            }
        } else {
            null
        }
    }

    when (appState) {
        AppState.LoggedOut -> LoginScreen(
            keyManager = keyManager,
            amberHost = amberHost,
            onContinueWithoutAccount = {
                scope.launch {
                    userPreferences.setUseAppWithoutNostrAccount(true)
                    appState = AppState.Ready
                }
            },
            onLoginSuccess = {
                scope.launch { userPreferences.setUseAppWithoutNostrAccount(false) }
                resolveSigner()?.let { activeSigner ->
                    appState = AppState.Onboarding
                    onboardingLoading = true
                    onboardingPool = null
                    scope.launch {
                        val resolved = runPostLoginSetup(keyManager, activeSigner, userPreferences)
                        if (resolved) {
                            onboardingLoading = false
                            appState = AppState.Ready
                        } else {
                            recreateOnboardingPool(
                                activeSigner,
                                userPreferences.peekTrustSelfSignedLanTls(),
                            )
                            onboardingLoading = false
                        }
                    }
                } ?: run {
                    onboardingLoading = false
                    appState = AppState.LoggedOut
                }
            }
        )
        AppState.Onboarding -> {
            if (onboardingLoading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(16.dp))
                        Text("Setting up your relays…", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            } else {
                RelaySetupScreen(
                    keyManager = keyManager,
                    relayPool = onboardingPool,
                    trustSelfSignedLanTls = trustSelfSignedLanTls,
                    onTrustTlsChange = { enabled ->
                        scope.launch {
                            userPreferences.setTrustSelfSignedLanTls(enabled)
                            resolveSigner()?.let { recreateOnboardingPool(it, enabled) }
                        }
                    },
                    onContinue = {
                        scope.launch {
                            onboardingPool?.let { pool ->
                                pool.setRelays(keyManager.relayUrlsForPool())
                                resolveSigner()?.let { currentSigner ->
                                    RelayConfigImport.fetchAndApply(
                                        keyManager,
                                        currentSigner,
                                        userPreferences,
                                        pool,
                                    )
                                    SettingsSync.saveToNetwork(
                                        context.applicationContext,
                                        pool,
                                        currentSigner,
                                        keyManager,
                                    )
                                }
                            }
                            appState = AppState.Ready
                            onboardingPool = null
                        }
                    }
                )
            }
        }
        AppState.Ready -> when (firstRunSetupRequired) {
            null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            true -> FirstRunSetupScreen(
                userPreferences = userPreferences,
                onDone = { firstRunSetupRequired = false },
            )
            false -> MainAppShell(
                keyManager = keyManager,
                amberHost = amberHost,
                userPreferences = userPreferences,
                pendingReminderRoutineId = pendingReminderRoutineId,
                consumePendingReminderRoutineId = consumePendingReminderRoutineId,
                navigateToWeightLiveWorkout = navigateToWeightLiveWorkout,
                navigateToCardioLiveWorkout = navigateToCardioLiveWorkout,
                navigateToFasting = navigateToFasting,
                navigateToWorkoutRun = navigateToWorkoutRun,
                pendingCardioImport = pendingCardioImport,
                onRequestNostrLogin = {
                    scope.launch {
                        userPreferences.setUseAppWithoutNostrAccount(false)
                        appState = AppState.LoggedOut
                    }
                },
                onLogout = {
                    scope.launch {
                        RelayPayloadDigestStore.get(context.applicationContext).clear()
                        userPreferences.setUseAppWithoutNostrAccount(false)
                        keyManager.logout()
                        appState = AppState.LoggedOut
                    }
                },
                onAllDataDeleted = {
                    appState = AppState.LoggedOut
                },
            )
        }
    }
}

/**
 * After login: when the user already has relays saved, connect and try to import NIP-65,
 * Blossom servers (kind 10063), and encrypted `erv/settings`. Returns true when settings
 * were found (skip relay onboarding), false when the user must add a relay first.
 */
private suspend fun runPostLoginSetup(
    keyManager: KeyManager,
    signer: EventSigner,
    userPreferences: UserPreferences
): Boolean {
    if (keyManager.relayUrlsForPool().isEmpty()) return false

    val trustTls = userPreferences.peekTrustSelfSignedLanTls()
    val pool = RelayPool(signer, RelayOkHttpClient.create(trustTls), trustTls)
    try {
        pool.setRelays(keyManager.relayUrlsForPool())
        return RelayConfigImport.fetchAndApply(keyManager, signer, userPreferences, pool) ==
            RelayConfigImportResult.SETTINGS_APPLIED
    } finally {
        pool.disconnect()
    }
}

// ---------------------------------------------------------------------------
// Main app shell (post-login): NavHost + BottomSheet categories
// ---------------------------------------------------------------------------

@Composable
private fun MainAppShell(
    keyManager: KeyManager,
    amberHost: AmberLauncherHost,
    userPreferences: UserPreferences,
    pendingReminderRoutineId: StateFlow<String?>,
    consumePendingReminderRoutineId: () -> Unit,
    navigateToWeightLiveWorkout: MutableStateFlow<Boolean>,
    navigateToCardioLiveWorkout: MutableStateFlow<Boolean>,
    navigateToFasting: MutableStateFlow<Boolean>,
    navigateToWorkoutRun: MutableStateFlow<String?>,
    pendingCardioImport: MutableStateFlow<android.net.Uri?>,
    onRequestNostrLogin: () -> Unit,
    onLogout: () -> Unit,
    onAllDataDeleted: () -> Unit,
) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val supplementRepository = remember(context) { SupplementRepository(context) }
    val lightTherapyRepository = remember(context) { LightTherapyRepository(context) }
    val cardioRepository = remember(context, userPreferences) { CardioRepository(context, userPreferences) }
    val weightRepository = remember(context) { WeightRepository(context) }
    val heatColdRepository = remember(context) { HeatColdRepository(context) }
    val fastingRepository = remember(context) { FastingRepository(context) }
    val stretchingRepository = remember(context) { StretchingRepository(context) }
    val programRepository = remember(context) { ProgramRepository(context) }
    val unifiedRoutineRepository = remember(context) { UnifiedRoutineRepository(context) }
    val workoutRepository = remember(context) { WorkoutRepository(context) }
    val bodyTrackerRepository = remember(context) { BodyTrackerRepository(context) }
    val reminderRepository = remember(context) { RoutineReminderRepository(context) }
    val signer = remember(keyManager, amberHost) {
        keyManager.createLocalSigner()
            ?: (if (keyManager.loginMethod == KeyManager.LOGIN_AMBER && keyManager.publicKeyHex != null && keyManager.amberPackageName != null)
                AmberSigner(keyManager.publicKeyHex!!, amberHost, context.contentResolver, keyManager.amberPackageName!!)
            else null)
    }
    val trustSelfSignedLanTls by userPreferences.trustSelfSignedLanTls.collectAsState(initial = false)
    val relayPool = remember(signer, trustSelfSignedLanTls) {
        signer?.let { RelayPool(it, RelayOkHttpClient.create(trustSelfSignedLanTls), trustSelfSignedLanTls) }
    }
    // Connected to the person's own server, relays carry only what is shared publicly.
    val onServer by ServerSync.connected.collectAsState()
    val dataSigner = signer.takeUnless { onServer }
    LaunchedEffect(relayPool, dataSigner, keyManager) {
        SessionMediaBackupRuntime.update(relayPool, dataSigner, keyManager)
    }
    DisposableEffect(context) {
        val activity = context as ComponentActivity
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) ServerSync.visible(context, true)
            if (event == Lifecycle.Event.ON_STOP) ServerSync.visible(context, false)
        }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer) }
    }
    var relayUrlsVersion by remember { mutableIntStateOf(0) }
    var relayDataSyncInProgress by remember { mutableStateOf(false) }
    val lastFullRelaySyncAtMs = remember { mutableLongStateOf(0L) }
    val lastRecentRelaySyncAtMs = remember { mutableLongStateOf(0L) }
    val syncCoordinator = remember { RelaySyncCoordinator() }
    val relayApplyMutex = remember { Mutex() }
    // Resume signals trigger an inbound relay pull when the user returns to the app, so activity
    // logged on another device shows up without requiring a full app restart.
    val resumeSignals = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { }
    val mainScope = rememberCoroutineScope()
    val activityForLifecycle = context as ComponentActivity
    val dashboardViewModel = viewModel<DashboardViewModel>(viewModelStoreOwner = activityForLifecycle)
    val workoutState by workoutRepository.state.collectAsState(initial = com.erv.app.workouts.WorkoutLibraryState())
    // However a workout run ends (finished, discarded, removed by a sync), its ongoing notification
    // goes with it, even when the run screen isn't open. Reads the stored state, not the empty
    // placeholder above, so startup never drops the notification of a run that is still going.
    LaunchedEffect(workoutRepository) {
        workoutRepository.state
            .map { it.activeRun == null }
            .distinctUntilChanged()
            .collect { noRun ->
                if (noRun && WorkoutSessionForegroundService.isRunning) {
                    com.erv.app.workouts.WorkoutSessionNotifier.stop(context)
                }
            }
    }

    // Daily fasting schedule: log windows that finished while ERV was closed.
    LaunchedEffect(fastingRepository, relayPool, signer) {
        val added = fastingRepository.autoLogIntermittentWindows()
        if (added.isNotEmpty()) {
            com.erv.app.fasting.publishFastingChange(
                context.applicationContext,
                relayPool,
                signer,
                fastingRepository,
                added.map { it.logDate() },
                keyManager.relayUrlsForKind30078Publish(),
            )
        }
    }

    // Decryption (NIP-44), payload merges, and repository writes are CPU-heavy. Keep them off
    // the main dispatcher so startup / resume sync does not stutter the UI.
    // Serialized: the live subscription and a background pull both read-merge-write repositories.
    // Categories with no tag in [latestByTag] are skipped.
    suspend fun applyKind30078(latestByTag: Map<String, NostrEvent>, sig: EventSigner, appCtx: android.content.Context) {
        if (latestByTag.isEmpty()) return
        fun has(vararg prefixes: String) = latestByTag.keys.any { tag -> prefixes.any { tag.startsWith(it) } }
        relayApplyMutex.withLock {
        withContext(Dispatchers.Default) {
                if (has("erv/supplements/")) SupplementSync.fromLatestByTag(latestByTag, sig).let { remote ->
                    val merged = LibraryStateMerge.mergeSupplement(supplementRepository.currentState(), remote)
                    supplementRepository.replaceAll(merged)
                    RelayPayloadDigestStore.reconcileIdenticalRemoteMerged(
                        appCtx,
                        SupplementSync.fullOutboxEntries(remote),
                        SupplementSync.fullOutboxEntries(merged),
                    )
                }
                if (has("erv/light/")) LightSync.fromLatestByTag(latestByTag, sig).let { remote ->
                    val merged = LibraryStateMerge.mergeLight(lightTherapyRepository.currentState(), remote)
                    lightTherapyRepository.replaceAll(merged)
                    RelayPayloadDigestStore.reconcileIdenticalRemoteMerged(
                        appCtx,
                        LightSync.fullOutboxEntries(remote),
                        LightSync.fullOutboxEntries(merged),
                    )
                }
                if (has("erv/cardio/")) CardioSync.fromLatestByTag(latestByTag, sig).let { remote ->
                    val merged = LibraryStateMerge.mergeCardio(cardioRepository.currentState(), remote)
                    cardioRepository.replaceAll(merged)
                    RelayPayloadDigestStore.reconcileIdenticalRemoteMerged(
                        appCtx,
                        CardioSync.fullOutboxEntries(remote),
                        CardioSync.fullOutboxEntries(merged),
                    )
                }
                if (has("erv/weight/")) WeightSync.fromLatestByTag(latestByTag, sig).let { remote ->
                    val merged = LibraryStateMerge.mergeWeight(weightRepository.currentState(), remote)
                    weightRepository.replaceAll(merged)
                    RelayPayloadDigestStore.reconcileIdenticalRemoteMerged(
                        appCtx,
                        WeightSync.fullOutboxEntries(remote),
                        WeightSync.fullOutboxEntries(merged),
                    )
                }
                if (has("erv/sauna/", "erv/cold/")) HeatColdSync.fromLatestByTag(latestByTag, sig).let { remote ->
                    val merged = LibraryStateMerge.mergeHeatCold(heatColdRepository.currentState(), remote)
                    heatColdRepository.replaceAll(merged)
                    RelayPayloadDigestStore.reconcileIdenticalRemoteMerged(
                        appCtx,
                        HeatColdSync.fullOutboxEntries(remote),
                        HeatColdSync.fullOutboxEntries(merged),
                    )
                }
                if (has("erv/stretching/")) StretchingSync.fromLatestByTag(latestByTag, sig).let { remote ->
                    val merged = LibraryStateMerge.mergeStretch(stretchingRepository.currentState(), remote)
                    stretchingRepository.replaceAll(merged)
                    RelayPayloadDigestStore.reconcileIdenticalRemoteMerged(
                        appCtx,
                        StretchingSync.fullOutboxEntries(remote),
                        StretchingSync.fullOutboxEntries(merged),
                    )
                }
                if (has("erv/programs/")) ProgramSync.fromLatestByTag(latestByTag, sig)?.let { remote ->
                    val merged = LibraryStateMerge.mergePrograms(programRepository.currentState(), remote)
                    programRepository.replaceAll(merged)
                    RelayPayloadDigestStore.reconcileIdenticalRemoteMerged(
                        appCtx,
                        ProgramSync.fullOutboxEntries(remote),
                        ProgramSync.fullOutboxEntries(merged),
                    )
                }
                if (has("erv/workouts/")) WorkoutSync.fromLatestByTag(latestByTag, sig).let { remote ->
                    val merged = workoutRepository.mergeRemote(remote)
                    RelayPayloadDigestStore.reconcileIdenticalRemoteMerged(
                        appCtx,
                        WorkoutSync.fullOutboxEntries(remote),
                        WorkoutSync.fullOutboxEntries(merged),
                    )
                }
                if (has("erv/fasting/")) com.erv.app.fasting.FastingSync.fromLatestByTag(latestByTag, sig).let { remote ->
                    val merged = com.erv.app.fasting.mergeFastingStates(fastingRepository.currentState(), remote)
                    fastingRepository.replaceAll(merged)
                    RelayPayloadDigestStore.reconcileIdenticalRemoteMerged(
                        appCtx,
                        com.erv.app.fasting.FastingSync.fullOutboxEntries(remote),
                        com.erv.app.fasting.FastingSync.fullOutboxEntries(merged),
                    )
                }
                if (has("erv/body_tracker/")) BodyTrackerSync.fromLatestByTag(latestByTag, sig).let { remote ->
                    val merged = LibraryStateMerge.mergeBodyTracker(bodyTrackerRepository.currentState(), remote)
                    bodyTrackerRepository.replaceAll(merged)
                    RelayPayloadDigestStore.reconcileIdenticalRemoteMerged(
                        appCtx,
                        BodyTrackerSync.fullOutboxEntries(remote),
                        BodyTrackerSync.fullOutboxEntries(merged),
                    )
                }
                latestByTag["erv/equipment"]?.let { event ->
                    FitnessEquipmentSync.fromLatestEvent(event, sig)
                }?.let { remote ->
                    val gym = userPreferences.gymMembership.first()
                    val equip = userPreferences.ownedEquipment.first()
                    val packIds = userPreferences.enabledWeightExercisePackIds.first()
                    val merged = LibraryStateMerge.mergeFitnessEquipment(gym, equip, packIds, remote)
                    userPreferences.setGymMembership(merged.gymMembership)
                    userPreferences.setOwnedEquipment(merged.equipment)
                    userPreferences.setEnabledWeightExercisePackIds(
                        merged.enabledWeightExercisePackIds.toSet(),
                    )
                    val remotePair = FitnessEquipmentSync.plaintextFor(
                        remote.gymMembership,
                        remote.equipment,
                        remote.enabledWeightExercisePackIds,
                    )
                    val mergedPair = FitnessEquipmentSync.plaintextFor(
                        merged.gymMembership,
                        merged.equipment,
                        merged.enabledWeightExercisePackIds,
                    )
                    RelayPayloadDigestStore.reconcileIdenticalRemoteMerged(appCtx, listOf(remotePair), listOf(mergedPair))
                }
                latestByTag[CoachReviewSync.D_TAG]?.let { event ->
                    CoachReviewSync.fromLatestEvent(event, sig)
                }?.let { remote ->
                    userPreferences.setCoachReviewIfNewer(remote)
                    if (remote.isWeekly) userPreferences.mergeCoachWeeklyUpdates(listOf(remote))
                }
                latestByTag.filterKeys { CoachReviewSync.isWeeklyTag(it) }.values
                    .mapNotNull { event -> CoachReviewSync.fromLatestEvent(event, sig) }
                    .let { weekly -> userPreferences.mergeCoachWeeklyUpdates(weekly) }
                latestByTag[StandardsSync.RESULTS_D_TAG]?.let { event ->
                    StandardsSync.plaintextOf(event, sig)
                }?.let { raw -> userPreferences.setStandardResultsIfNewer(raw) }
                latestByTag[StandardsSync.CUSTOM_D_TAG]?.let { event ->
                    StandardsSync.plaintextOf(event, sig)
                }?.let { raw -> userPreferences.setCustomStandardsIfNewer(raw) }
                latestByTag[TrainingProfileSync.D_TAG]?.let { event ->
                    TrainingProfileSync.fromLatestEvent(event, sig)
                }?.let { remote ->
                    val local = userPreferences.trainingProfile.first()
                    val merged = LibraryStateMerge.mergeTrainingProfile(local, remote)
                    userPreferences.setTrainingProfile(merged)
                    val remotePair = TrainingProfileSync.plaintextFor(remote)
                    val mergedPair = TrainingProfileSync.plaintextFor(merged)
                    RelayPayloadDigestStore.reconcileIdenticalRemoteMerged(
                        appCtx,
                        listOf(remotePair),
                        listOf(mergedPair),
                    )
                }
        }
        }
    }

    // Pulls kind-30078 payloads from the relays and merges them into local state.
    // [recentOnly] loads the last few weeks (workout / light / supplements logged on the other
    // device). A full pull also backfills older history, but applies the recent window first.
    // [force] bypasses the debounce (startup and the manual pull).
    suspend fun runRelayDataSync(
        pool: RelayPool,
        sig: EventSigner,
        force: Boolean,
        recentOnly: Boolean = false,
    ) {
        synchronized(syncCoordinator) {
            if (syncCoordinator.inProgress) {
                if (recentOnly) syncCoordinator.rerunRecent = true else syncCoordinator.rerunFull = true
                return
            }
            val now = System.currentTimeMillis()
            if (!force && recentOnly &&
                now - lastRecentRelaySyncAtMs.longValue < RELAY_DATA_RECENT_MIN_INTERVAL_MS
            ) {
                return
            }
            if (!force && !recentOnly &&
                now - lastFullRelaySyncAtMs.longValue < RELAY_DATA_SYNC_MIN_INTERVAL_MS
            ) {
                return
            }
            syncCoordinator.inProgress = true
        }
        var modeRecent = recentOnly
        try {
            while (true) {
                relayDataSyncInProgress = !modeRecent
                val pubkey = sig.publicKey
                val appCtx = context.applicationContext
                val timeoutMs = if (modeRecent) 8_000L else 12_000L
                val (snapshot, anyRelayConnected) = withContext(Dispatchers.IO) {
                    val connected = pool.awaitAtLeastOneConnected(timeoutMs = timeoutMs)
                    android.util.Log.i(
                        "ErvRelaySync",
                        "runRelayDataSync: force=$force recentOnly=$modeRecent connected=$connected " +
                            "relayUrls=${keyManager.relayUrlsForKind30078Publish()} " +
                            "relayStates=${pool.relayStates.value}",
                    )
                    if (!connected) {
                        Kind30078Snapshot(
                            latestByTag = emptyMap(),
                            broadFetchComplete = false,
                            mastersFetchComplete = false,
                        ) to false
                    } else {
                        fetchLatestKind30078Snapshot(
                            relayPool = pool,
                            pubkeyHex = pubkey,
                            timeoutMs = timeoutMs,
                            signer = sig,
                            includeBroadHistory = !modeRecent,
                            onRecentReady = if (modeRecent) {
                                null
                            } else {
                                { tags -> applyKind30078(tags, sig, appCtx) }
                            },
                        ) to true
                    }
                }
                val latestByTag = snapshot.latestByTag
                android.util.Log.i(
                    "ErvRelaySync",
                    "runRelayDataSync: latestByTag=${latestByTag.size} tags=${latestByTag.keys} " +
                        "mastersComplete=${snapshot.mastersFetchComplete} " +
                        "broadComplete=${snapshot.broadFetchComplete}",
                )
                if (!modeRecent) {
                    withContext(Dispatchers.IO) {
                        // Only treat "catalog missing" as authoritative when a relay was connected and
                        // finished answering the targeted catalog query; otherwise keep the cached copy
                        // and do not re-bootstrap the relay.
                        CatalogSync.syncCatalogs(
                            appCtx,
                            pool,
                            sig,
                            latestByTag,
                            keyManager.relayUrlsForKind30078Publish(),
                            fetchComplete = anyRelayConnected && snapshot.mastersFetchComplete,
                        )
                    }
                }
                applyKind30078(latestByTag, sig, appCtx)
                if (!anyRelayConnected) {
                    synchronized(syncCoordinator) {
                        syncCoordinator.rerunFull = false
                        syncCoordinator.rerunRecent = false
                    }
                    break
                }
                val finished = System.currentTimeMillis()
                lastRecentRelaySyncAtMs.longValue = finished
                if (!modeRecent) lastFullRelaySyncAtMs.longValue = finished
                val nextRecent = synchronized(syncCoordinator) {
                    val full = syncCoordinator.rerunFull
                    val recent = syncCoordinator.rerunRecent
                    syncCoordinator.rerunFull = false
                    syncCoordinator.rerunRecent = false
                    when {
                        full -> false
                        recent -> true
                        else -> null
                    }
                }
                if (nextRecent == null) break
                modeRecent = nextRecent
            }
        } finally {
            synchronized(syncCoordinator) { syncCoordinator.inProgress = false }
            relayDataSyncInProgress = false
        }
    }

    suspend fun syncOnResumeOrReconnect(pool: RelayPool, sig: EventSigner) {
        val fullDue = System.currentTimeMillis() - lastFullRelaySyncAtMs.longValue >=
            RELAY_DATA_SYNC_MIN_INTERVAL_MS
        runRelayDataSync(pool, sig, force = false, recentOnly = !fullDue)
    }

    DisposableEffect(activityForLifecycle, reminderRepository) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                mainScope.launch { reminderRepository.restoreAllSchedules() }
                resumeSignals.tryEmit(Unit)
            }
        }
        activityForLifecycle.lifecycle.addObserver(observer)
        onDispose { activityForLifecycle.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(relayPool, relayUrlsVersion) {
        relayPool?.setRelays(keyManager.relayUrlsForPool())
    }
    LaunchedEffect(signer, relayUrlsVersion) {
        if (signer != null && keyManager.isLoggedIn) {
            userPreferences.rememberNostrRelayUsage(keyManager.relayUrlsForKind30078Publish())
        }
    }
    // Re-pull when the user returns. A full history pull is debounced; a recent-window pull still
    // runs so a workout or log from the other device shows up after a short app switch.
    LaunchedEffect(relayPool, dataSigner) {
        val pool = relayPool ?: return@LaunchedEffect
        val sig = dataSigner ?: return@LaunchedEffect
        resumeSignals.collect {
            syncOnResumeOrReconnect(pool, sig)
        }
    }
    // Live push: the relay forwards new app data from the web companion or another device over the
    // open websocket. Restarted when relays change so newly added relays get the subscription.
    LaunchedEffect(relayPool, dataSigner, relayUrlsVersion) {
        val pool = relayPool ?: return@LaunchedEffect
        val sig = dataSigner ?: return@LaunchedEffect
        val appCtx = context.applicationContext
        runLiveKind30078Subscription(appCtx, pool, sig.publicKey, sig) { latest ->
            val direct = latest.filterKeys { !liveTagNeedsFullPull(it) }
            applyKind30078(direct, sig, appCtx)
            if (latest.keys.any(::liveTagNeedsFullPull)) {
                runRelayDataSync(pool, sig, force = true)
            }
        }
    }
    LaunchedEffect(relayPool, dataSigner) {
        val pool = relayPool ?: return@LaunchedEffect
        val sig = dataSigner ?: return@LaunchedEffect
        while (true) {
            delay(RELAY_DATA_RECENT_POLL_MS)
            if (activityForLifecycle.lifecycle.currentState < Lifecycle.State.RESUMED) continue
            runRelayDataSync(pool, sig, force = false, recentOnly = true)
        }
    }
    LaunchedEffect(reminderRepository) {
        reminderRepository.restoreAllSchedules()
    }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    DisposableEffect(relayPool) {
        onDispose { relayPool?.disconnect() }
    }

    LaunchedEffect(relayPool, dataSigner, relayUrlsVersion) {
        TrainingDayLogRelaySync.bindRelay(
            relayPool = relayPool,
            signer = dataSigner,
            dataRelayUrls = if (dataSigner != null) keyManager.relayUrlsForKind30078Publish() else emptyList(),
        )
    }
    LaunchedEffect(relayPool, dataSigner, relayUrlsVersion) {
        val pool = relayPool ?: return@LaunchedEffect
        val sig = dataSigner ?: return@LaunchedEffect
        delay(1500)
        runRelayDataSync(pool, sig, force = true)
        // Pull remote library/planner state before uploading queued day logs so a stale local
        // outbox entry cannot overwrite newer web companion publishes on the relay.
        withContext(Dispatchers.IO) {
            TrainingDayLogRelaySync.drainPending(context.applicationContext)
        }
    }
    LaunchedEffect(relayPool, dataSigner, relayUrlsVersion) {
        val pool = relayPool ?: return@LaunchedEffect
        val sig = dataSigner ?: return@LaunchedEffect
        pool.relayStates
            .map { states ->
                keyManager.relayUrlsForKind30078Publish().any { url ->
                    states[url].let { it is ConnectionState.Connected || it is ConnectionState.Authenticated }
                }
            }
            .distinctUntilChanged()
            .collect { anyDataRelayConnected ->
                if (!anyDataRelayConnected) return@collect
                // A data relay just (re)connected: pull down anything logged elsewhere while we
                // were disconnected. A recent full pull is not repeated; the recent window still is.
                syncOnResumeOrReconnect(pool, sig)
                withContext(Dispatchers.IO) {
                    TrainingDayLogRelaySync.drainPending(context.applicationContext)
                }
            }
    }
    // Sends queued uploads at the pace the data relay allows (rate-limit pauses, backoff).
    LaunchedEffect(relayPool, dataSigner, relayUrlsVersion) {
        val pool = relayPool ?: return@LaunchedEffect
        val sig = dataSigner ?: return@LaunchedEffect
        val dataRelayConnected = pool.relayStates
            .map { states ->
                keyManager.relayUrlsForKind30078Publish().any { url ->
                    states[url].let { it is ConnectionState.Connected || it is ConnectionState.Authenticated }
                }
            }
            .distinctUntilChanged()
            .drop(1)
            .filter { it }
            .map { }
        val outbox = RelayPublishOutbox.get(context.applicationContext)
        val queueSizeChanged = outbox.pendingCountFlow().distinctUntilChanged().drop(1).map { }
        withContext(Dispatchers.IO) {
            runRelayOutboxDrainLoop(
                outbox = outbox,
                relayPool = pool,
                signer = sig,
                dataRelayUrls = { keyManager.relayUrlsForKind30078Publish() },
                wakeSignals = merge(resumeSignals, dataRelayConnected, queueSizeChanged),
            )
        }
    }

    Box(Modifier.fillMaxSize()) {
        val trainingRelaySnackbarHostState = remember { SnackbarHostState() }
        LaunchedEffect(Unit) {
            TrainingDayLogRelaySync.userNotices.collect { message ->
                trainingRelaySnackbarHostState.showSnackbar(message)
            }
        }
        val weightLiveWorkoutViewModel =
            viewModel<WeightLiveWorkoutViewModel>(viewModelStoreOwner = activityForLifecycle)
        val cardioLiveWorkoutViewModel =
            viewModel<CardioLiveWorkoutViewModel>(viewModelStoreOwner = activityForLifecycle)
        val workoutSummaryViewModel =
            viewModel<WorkoutSummaryViewModel>(viewModelStoreOwner = activityForLifecycle)
        val heartRateBleViewModel =
            viewModel<HeartRateBleViewModel>(viewModelStoreOwner = activityForLifecycle)
        val cyclingCscBleViewModel =
            viewModel<CyclingCscBleViewModel>(viewModelStoreOwner = activityForLifecycle)
        val concept2BleViewModel =
            viewModel<Concept2Pm5BleViewModel>(viewModelStoreOwner = activityForLifecycle)
        val ftmsBleViewModel =
            viewModel<FtmsBleViewModel>(viewModelStoreOwner = activityForLifecycle)
        val activeWeightWorkout by weightLiveWorkoutViewModel.activeDraft.collectAsState()
        val activeCardioTimer by cardioLiveWorkoutViewModel.activeTimer.collectAsState()
        val cardioTimerRunning = activeCardioTimer?.isTimerRunning() == true
        val activeComposedWorkoutRun = workoutState.activeRun?.startedAtEpochSeconds != null
        val liveWorkoutActive =
            activeWeightWorkout != null || cardioTimerRunning || activeComposedWorkoutRun
        // Which live workout is under way, so sensor totals start from zero once per workout.
        // The last one is kept across the activity being rebuilt (a window resize, split screen):
        // the run is still going then, and its distance, power and heart rate must not reset.
        val liveWorkoutKey = when {
            activeComposedWorkoutRun -> "run:${workoutState.activeRun?.sessionId}"
            activeWeightWorkout != null -> "weight:${activeWeightWorkout?.startedAtEpochSeconds}"
            cardioTimerRunning -> "cardio:${activeCardioTimer?.timerStartEpochSeconds()}"
            else -> null
        }
        var sensorTotalsLiveWorkoutKey by rememberSaveable { mutableStateOf<String?>(null) }
        LaunchedEffect(liveWorkoutKey) {
            val key = liveWorkoutKey ?: return@LaunchedEffect
            heartRateBleViewModel.beginWorkoutRecording(key)
            if (key == sensorTotalsLiveWorkoutKey) return@LaunchedEffect
            sensorTotalsLiveWorkoutKey = key
            cyclingCscBleViewModel.resetWorkoutRecordingOnLiveStart()
            concept2BleViewModel.resetWorkoutRecordingOnLiveStart()
            ftmsBleViewModel.resetWorkoutRecordingOnLiveStart()
        }
        val keepScreenAwakeForLiveWorkout = liveWorkoutActive
        val windowContentView = LocalView.current
        DisposableEffect(keepScreenAwakeForLiveWorkout) {
            if (keepScreenAwakeForLiveWorkout) {
                windowContentView.keepScreenOn = true
            }
            onDispose {
                windowContentView.keepScreenOn = false
            }
        }
        CompositionLocalProvider(
            LocalRelayDataSyncInProgress provides relayDataSyncInProgress,
            LocalHeartRateBle provides heartRateBleViewModel,
            LocalCyclingCsc provides cyclingCscBleViewModel,
            LocalConcept2Pm provides concept2BleViewModel,
            LocalFtms provides ftmsBleViewModel,
            LocalKeyManager provides keyManager,
        ) {
            // A workout file opened with or shared to ERV from another app.
            val cardioImportUri by pendingCardioImport.collectAsState()
            cardioImportUri?.let { uri ->
                CardioFileImportDialog(
                    uri = uri,
                    repository = cardioRepository,
                    userPreferences = userPreferences,
                    onDone = { message ->
                        pendingCardioImport.value = null
                        if (message != null) {
                            android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()
                        }
                    },
                )
            }
            Column(Modifier.fillMaxSize()) {
                val here by navController.currentBackStackEntryAsState()
                // Not over a workout, where nothing may be in the way.
                val strip = !liveWorkoutActive && here?.destination?.route == Routes.DASHBOARD && com.erv.app.ui.server.serverNeedsYou() != null
                if (strip) {
                    com.erv.app.ui.server.ServerStrip(onOpen = { navController.navigate(Routes.SERVER) { launchSingleTop = true } }, modifier = Modifier.statusBarsPadding())
                }
                ErvNavHost(
                    modifier = Modifier.weight(1f).then(if (strip) Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier),
                    navController = navController,
                    keyManager = keyManager,
                    amberHost = amberHost,
                    userPreferences = userPreferences,
                    dashboardViewModel = dashboardViewModel,
                    supplementRepository = supplementRepository,
                    lightTherapyRepository = lightTherapyRepository,
                    cardioRepository = cardioRepository,
                    weightRepository = weightRepository,
                    heatColdRepository = heatColdRepository,
                    fastingRepository = fastingRepository,
                    stretchingRepository = stretchingRepository,
                    programRepository = programRepository,
                    unifiedRoutineRepository = unifiedRoutineRepository,
                    workoutRepository = workoutRepository,
                    bodyTrackerRepository = bodyTrackerRepository,
                    reminderRepository = reminderRepository,
                    weightLiveWorkoutViewModel = weightLiveWorkoutViewModel,
                    cardioLiveWorkoutViewModel = cardioLiveWorkoutViewModel,
                    workoutSummaryViewModel = workoutSummaryViewModel,
                    relayPool = relayPool,
                    signer = signer,
                    pendingReminderRoutineId = pendingReminderRoutineId,
                    consumePendingReminderRoutineId = consumePendingReminderRoutineId,
                    navigateToWeightLiveWorkout = navigateToWeightLiveWorkout,
                    navigateToCardioLiveWorkout = navigateToCardioLiveWorkout,
                    navigateToFasting = navigateToFasting,
                    navigateToWorkoutRun = navigateToWorkoutRun,
                    onRelaysChanged = { relayUrlsVersion++ },
                    onPullRelayData = {
                        val pool = relayPool ?: return@ErvNavHost
                        val sig = signer ?: return@ErvNavHost
                        runRelayDataSync(pool, sig, force = true)
                    },
                    showDeferNostrLoginEntry = !keyManager.isLoggedIn,
                    onRequestNostrLogin = onRequestNostrLogin,
                    onLogout = onLogout,
                    onAllDataDeleted = onAllDataDeleted,
                )
            }
        }
        SnackbarHost(
            hostState = trainingRelaySnackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

// ---------------------------------------------------------------------------
// Login — routes between Welcome, Existing-user sign-in, and New-user backup
// ---------------------------------------------------------------------------

private enum class LoginStep { Welcome, ExistingUser, BackupKey }

@Composable
private fun LoginScreen(
    keyManager: KeyManager,
    amberHost: AmberLauncherHost,
    onContinueWithoutAccount: () -> Unit,
    onLoginSuccess: () -> Unit
) {
    var step by remember { mutableStateOf(LoginStep.Welcome) }
    var generatedNsec by remember { mutableStateOf<String?>(null) }

    when (step) {
        LoginStep.Welcome -> WelcomeScreen(
            onGetStarted = {
                try {
                    generatedNsec = keyManager.generateKeys()
                    step = LoginStep.BackupKey
                } catch (_: Exception) { /* astronomically unlikely */ }
            },
            onExistingAccount = { step = LoginStep.ExistingUser },
            onContinueWithoutAccount = onContinueWithoutAccount
        )
        LoginStep.ExistingUser -> ExistingUserScreen(
            keyManager = keyManager,
            amberHost = amberHost,
            onLoginSuccess = onLoginSuccess,
            onBack = { step = LoginStep.Welcome }
        )
        LoginStep.BackupKey -> BackupKeyScreen(
            nsec = generatedNsec!!,
            onContinue = onLoginSuccess,
            onBack = {
                keyManager.logout()
                generatedNsec = null
                step = LoginStep.Welcome
            }
        )
    }
}

@Composable
private fun WelcomeScreen(
    onGetStarted: () -> Unit,
    onExistingAccount: () -> Unit,
    onContinueWithoutAccount: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_sun),
            contentDescription = null,
            tint = Color(0xFFFFD600),
            modifier = Modifier.size(72.dp)
        )
        Spacer(Modifier.height(16.dp))
        Text("ERV", style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(4.dp))
        Text("Energy Radiance Vitality", style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            "Track your health and wellness.\nYour data stays yours.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(48.dp))

        Button(
            onClick = onGetStarted,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Get started")
        }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = onExistingAccount,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("I already have an account")
        }
        Spacer(Modifier.height(12.dp))
        TextButton(
            onClick = onContinueWithoutAccount,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Use ERV without a NOSTR Identity")
        }
    }
}

@Composable
private fun ExistingUserScreen(
    keyManager: KeyManager,
    amberHost: AmberLauncherHost,
    onLoginSuccess: () -> Unit,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var nsecInput by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val amberAvailable = remember { AmberSigner.isAvailable(context) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Sign in", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            "Enter your private key to access your account.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(24.dp))

        OutlinedTextField(
            value = nsecInput,
            onValueChange = { nsecInput = it; errorMessage = null },
            label = { FieldLabel("Private key (nsec or hex)") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))

        Button(
            onClick = {
                try {
                    keyManager.loginWithNsec(nsecInput.trim())
                    onLoginSuccess()
                } catch (e: Exception) {
                    errorMessage = e.message ?: "Invalid key"
                }
            },
            enabled = nsecInput.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Sign in")
        }

        if (amberAvailable) {
            Spacer(Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(Modifier.height(24.dp))

            Button(
                onClick = {
                    scope.launch {
                        try {
                            val (pubkey, packageName) = AmberSigner.getPublicKey(amberHost)
                            keyManager.loginWithAmber(pubkey, packageName)
                            onLoginSuccess()
                        } catch (e: Exception) {
                            errorMessage = e.message ?: "Connection failed"
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Sign in with Amber")
            }
        }

        errorMessage?.let {
            Spacer(Modifier.height(16.dp))
            Text(it, color = MaterialTheme.colorScheme.error)
        }

        Spacer(Modifier.height(24.dp))
        TextButton(onClick = onBack) {
            Text("Back")
        }
    }
}

@Composable
private fun BackupKeyScreen(
    nsec: String,
    onContinue: () -> Unit,
    onBack: () -> Unit
) {
    val clipboardManager = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    var confirmed by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Save your private key", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            "This is the only way to access your account. " +
                "Write it down or save it in a password manager. " +
                "If you lose it, your data cannot be recovered.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(24.dp))

        ElevatedCard(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    clipboardManager.setText(AnnotatedString(nsec))
                    copied = true
                },
            elevation = CardDefaults.elevatedCardElevation(defaultElevation = 4.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Your private key",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = nsec,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = if (copied) "Copied!" else "Tap to copy",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (copied) MaterialTheme.colorScheme.primary
                           else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(Modifier.height(24.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = confirmed,
                onCheckedChange = { confirmed = it }
            )
            Text(
                text = "I have saved my private key",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.clickable { confirmed = !confirmed }
            )
        }

        Spacer(Modifier.height(16.dp))

        Button(
            onClick = onContinue,
            enabled = confirmed,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Continue")
        }
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onBack) {
            Text("Cancel")
        }
    }
}

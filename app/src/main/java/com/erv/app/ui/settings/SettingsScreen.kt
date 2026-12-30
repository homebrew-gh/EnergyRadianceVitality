@file:OptIn(ExperimentalMaterial3Api::class)
package com.erv.app.ui.settings

import com.erv.app.ui.theme.ervTopAppBarColors
import android.content.Intent
import android.net.Uri
import android.graphics.BitmapFactory
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.SettingsBrightness
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.app.NotificationManagerCompat
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.erv.app.ui.components.FieldLabel
import com.erv.app.ui.components.FormSectionLabel
import com.erv.app.ui.components.RelayDataSocialExplainerCard
import com.erv.app.ui.components.RelayMetadataDisclosureCard
import com.erv.app.ui.components.RelaySelfHostedRecommendation
import com.erv.app.ui.components.SectionHeader
import com.erv.app.ui.components.titleCaseWords
import com.erv.app.R
import com.erv.app.cardio.CardioDistanceUnit
import com.erv.app.data.BodyWeightUnit
import com.erv.app.data.OwnedEquipmentItem
import com.erv.app.data.SavedBluetoothDevice
import com.erv.app.data.SavedBluetoothDeviceKind
import com.erv.app.data.StretchGuidedTtsVoice
import com.erv.app.data.StretchSoundStyle
import com.erv.app.data.StretchGuidanceDetail
import com.erv.app.stretching.StretchCue
import com.erv.app.ui.media.StretchCuePlayer
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.RadioButton
import androidx.compose.ui.semantics.Role
import com.erv.app.data.ThemeMode
import com.erv.app.data.UserPreferences
import com.erv.app.fasting.FastingRepository
import com.erv.app.data.WorkoutMediaUploadBackend
import com.erv.app.data.displayLabel
import com.erv.app.data.displayName
import com.erv.app.datadeletion.DataDeletionManager
import com.erv.app.dataexport.DataExportCategory
import com.erv.app.cycling.Concept2BleConnectionState
import com.erv.app.cycling.CyclingCscBleConnectionState
import com.erv.app.cycling.LocalConcept2Pm
import com.erv.app.cycling.LocalCyclingCsc
import com.erv.app.cycling.FtmsBleConnectionState
import com.erv.app.cycling.LocalFtms
import com.erv.app.ui.cardio.FtmsScanDialog
import com.erv.app.hr.HeartRateBleConnectionState
import com.erv.app.hr.LocalHeartRateBle
import com.erv.app.hr.requiredBlePermissionsForHeartRate
import com.erv.app.nostr.ConnectionState
import com.erv.app.nostr.BlossomEndpoints
import com.erv.app.nostr.CurrentRelayDataCoverage
import com.erv.app.nostr.CurrentRelayDataSync
import com.erv.app.nostr.EventSigner
import com.erv.app.nostr.FitnessEquipmentSync
import com.erv.app.nostr.KeyManager
import com.erv.app.nostr.Nip01Metadata
import com.erv.app.nostr.Nip65
import com.erv.app.nostr.Nip96Uploader
import com.erv.app.nostr.NipB7
import com.erv.app.nostr.ProfileMetadata
import com.erv.app.nostr.RelayConfigImport
import com.erv.app.nostr.RelayConfigImportResult
import com.erv.app.nostr.RelayPool
import com.erv.app.nostr.RelayOutboxStatus
import com.erv.app.nostr.RelayOutboxItemFailure
import com.erv.app.nostr.RelayOutboxStatusStore
import com.erv.app.nostr.OutboxPause
import com.erv.app.nostr.RelayPublishOutbox
import com.erv.app.sync.ServerSync
import com.erv.app.nostr.RelayPublishOutbox.PendingItemStatus
import com.erv.app.nostr.RelayRejectionKind
import com.erv.app.nostr.ResyncPlan
import com.erv.app.nostr.RelayUrls
import com.erv.app.nostr.SettingsSync
import com.erv.app.cardio.CardioRepository
import com.erv.app.bodytracker.BodyTrackerRepository
import com.erv.app.heatcold.HeatColdRepository
import com.erv.app.lighttherapy.LightTherapyRepository
import com.erv.app.reminders.RoutineReminderRepository
import com.erv.app.stretching.StretchingRepository
import com.erv.app.supplements.SupplementRepository
import com.erv.app.programs.ProgramRepository
import com.erv.app.unifiedroutines.UnifiedRoutineRepository
import com.erv.app.weighttraining.WeightRepository
import com.erv.app.workouts.WorkoutRepository
import com.erv.app.ui.navigation.RelayDataSyncTopBarIcon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URL

private const val WSS_PREFIX = "wss://"

private const val ERV_GITHUB_URL = "https://github.com/homebrew-gh/EnergyRadianceVitality"
private const val ERV_CONTACT_EMAIL = "erv_contact@proton.me"
private const val ERV_CONTACT_NOSTR_HANDLE = "homebrew_bitcoiner"

private object SettingsRoutes {
    const val HOME = "settings_home"
    const val APPEARANCE = "settings_appearance"
    const val UNITS = "settings_units"
    const val CARDIO = "settings_cardio"
    const val HEART_RATE_PROGRESS = "settings_heart_rate_progress"
    const val STRENGTH = "settings_strength"
    const val ACCOUNT = "settings_account"
    const val RELAYS = "settings_relays"
    const val EQUIPMENT = "settings_equipment"
    const val TRAINING_PROFILE = "settings_training_profile"
    const val STRETCHING = "settings_stretching"
    const val WELLNESS_TIMERS = "settings_wellness_timers"
    const val SAVED_DEVICES = "settings_saved_devices"
    const val DATA_IMPORT_EXPORT = "settings_data_import_export?category={category}"
    const val DATA_MANAGEMENT = "settings_data_management"
    const val IMPORT_DOC = "settings_import_doc/{docKey}"

    fun importDocRoute(docKey: String) = "settings_import_doc/$docKey"

    fun dataImportExportRoute(category: DataExportCategory? = null): String =
        when (category) {
            null -> "settings_data_import_export"
            else -> "settings_data_import_export?category=${category.name}"
        }
}

@Composable
fun SettingsScreen(
    keyManager: KeyManager,
    userPreferences: UserPreferences,
    weightRepository: WeightRepository,
    cardioRepository: CardioRepository,
    stretchingRepository: StretchingRepository,
    heatColdRepository: HeatColdRepository,
    lightTherapyRepository: LightTherapyRepository,
    supplementRepository: SupplementRepository,
    programRepository: ProgramRepository,
    unifiedRoutineRepository: UnifiedRoutineRepository,
    workoutRepository: WorkoutRepository,
    bodyTrackerRepository: BodyTrackerRepository,
    reminderRepository: RoutineReminderRepository,
    relayPool: RelayPool?,
    signer: EventSigner?,
    onBack: () -> Unit,
    onRelaysChanged: () -> Unit = {},
    /** Full relay pull + merge into local state; resync runs it first so it never uploads stale data. */
    onPullRelayData: suspend () -> Unit = {},
    showDeferNostrLoginEntry: Boolean = false,
    onRequestNostrLogin: () -> Unit = {},
    amberHost: com.erv.app.nostr.AmberLauncherHost? = null,
    onNostrChanged: () -> Unit = {},
    onLogout: () -> Unit,
    onAllDataDeleted: () -> Unit,
    onOpenServer: () -> Unit = {},
) {
    val context = LocalContext.current
    val onServer by ServerSync.connected.collectAsState()
    val pendingRelayUploadCount by remember(context.applicationContext) {
        RelayPublishOutbox.get(context.applicationContext).pendingCountFlow()
    }.collectAsState(initial = 0)
    val relayOutboxPause by remember(context.applicationContext) {
        RelayPublishOutbox.get(context.applicationContext).pauseFlow()
    }.collectAsState(initial = null)
    var nowEpochMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(relayOutboxPause) {
        while (true) {
            nowEpochMs = System.currentTimeMillis()
            val until = relayOutboxPause?.untilEpochMs ?: break
            if (until <= nowEpochMs) break
            kotlinx.coroutines.delay((until - nowEpochMs).coerceIn(1_000L, 15_000L))
        }
    }
    var lastResyncQueuedCount by rememberSaveable { mutableIntStateOf(0) }
    val relayOutboxStatus by remember(context.applicationContext) {
        RelayOutboxStatusStore.get(context.applicationContext).statusFlow()
    }.collectAsState(initial = RelayOutboxStatus())
    val pendingRelayItems by remember(context.applicationContext) {
        RelayPublishOutbox.get(context.applicationContext).pendingItemsFlow()
    }.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    val deletionManager = remember(
        context.applicationContext,
        keyManager,
        userPreferences,
        weightRepository,
        cardioRepository,
        stretchingRepository,
        heatColdRepository,
        lightTherapyRepository,
        supplementRepository,
        programRepository,
        unifiedRoutineRepository,
        bodyTrackerRepository,
        reminderRepository,
    ) {
        DataDeletionManager(
            context = context.applicationContext,
            keyManager = keyManager,
            userPreferences = userPreferences,
            weightRepository = weightRepository,
            cardioRepository = cardioRepository,
            stretchingRepository = stretchingRepository,
            heatColdRepository = heatColdRepository,
            lightTherapyRepository = lightTherapyRepository,
            supplementRepository = supplementRepository,
            programRepository = programRepository,
            unifiedRoutineRepository = unifiedRoutineRepository,
            bodyTrackerRepository = bodyTrackerRepository,
            reminderRepository = reminderRepository,
        )
    }
    val themeMode by userPreferences.themeMode.collectAsState(initial = ThemeMode.SYSTEM)
    val bodyWeightValue by userPreferences.bodyWeightValue.collectAsState(initial = "")
    val bodyWeightUnit by userPreferences.bodyWeightUnit.collectAsState(initial = BodyWeightUnit.LB)
    val cardioDistanceUnit by userPreferences.cardioDistanceUnit.collectAsState(initial = CardioDistanceUnit.MILES)
    val cardioGpsPreferred by userPreferences.cardioGpsRecordingPreferred.collectAsState(initial = true)
    val cardioGpsTrackRetainOnDevice by userPreferences.cardioGpsTrackRetainOnDevice.collectAsState(initial = true)
    val heartRateMaxBpm by userPreferences.heartRateMaxBpm.collectAsState(initial = null)
    val heartRateAgeYears by userPreferences.heartRateAgeYears.collectAsState(initial = null)
    val heartRateRestingBpm by userPreferences.heartRateRestingBpm.collectAsState(initial = null)
    val heartRateZoneMethod by userPreferences.heartRateZoneMethod.collectAsState(
        initial = com.erv.app.hr.HeartRateZoneMethod.PERCENT_MAX_HR,
    )
    val nip96MediaOrigin by userPreferences.nip96MediaServerOrigin.collectAsState(initial = "")
    val blossomPublicSaved by userPreferences.blossomPublicServerOrigin.collectAsState(initial = "")
    val blossomPrivateSaved by userPreferences.blossomPrivateServerOrigin.collectAsState(initial = "")
    val workoutMediaBackend by userPreferences.workoutMediaUploadBackend.collectAsState(
        initial = WorkoutMediaUploadBackend.NIP96
    )
    val attachRouteToNostr by userPreferences.attachRouteImageToWorkoutNostrShare.collectAsState(initial = false)
    val neverPublishNip65RelayList by userPreferences.neverPublishNip65RelayList.collectAsState(initial = true)
    val trustSelfSignedLanTls by userPreferences.trustSelfSignedLanTls.collectAsState(initial = false)
    var nip96Draft by remember { mutableStateOf("") }
    var blossomPublicDraft by remember { mutableStateOf("") }
    var blossomPrivateDraft by remember { mutableStateOf("") }
    LaunchedEffect(nip96MediaOrigin) { nip96Draft = nip96MediaOrigin }
    LaunchedEffect(blossomPublicSaved) { blossomPublicDraft = blossomPublicSaved }
    LaunchedEffect(blossomPrivateSaved) { blossomPrivateDraft = blossomPrivateSaved }
    val weightTrainingLoadUnit by userPreferences.weightTrainingLoadUnit.collectAsState(initial = BodyWeightUnit.LB)
    val temperatureUnit by userPreferences.temperatureUnit.collectAsState(initial = com.erv.app.data.TemperatureUnit.FAHRENHEIT)
    val workoutBubbleEnabled by userPreferences.workoutBubbleEnabled.collectAsState(initial = true)
    val classicWellnessTimer by userPreferences.classicWellnessTimer.collectAsState(initial = false)
    val gymMembership by userPreferences.gymMembership.collectAsState(initial = false)
    val ownedEquipment by userPreferences.ownedEquipment.collectAsState(initial = emptyList())
    val trainingProfile by userPreferences.trainingProfile.collectAsState(initial = com.erv.app.data.TrainingProfileNostrPayload())
    val enabledWeightExercisePackIds by userPreferences.enabledWeightExercisePackIds.collectAsState(initial = emptySet())
    val stretchGuidedTtsVoice by userPreferences.stretchGuidedTtsVoice.collectAsState(
        initial = StretchGuidedTtsVoice.SYSTEM_DEFAULT
    )
    val stretchSoundStyle by userPreferences.stretchSoundStyle.collectAsState(
        initial = StretchSoundStyle.SOFT_CHIME
    )
    val stretchGuidanceDetail by userPreferences.stretchGuidanceDetail.collectAsState(
        initial = StretchGuidanceDetail.FULL
    )

    var relayRevision by remember { mutableIntStateOf(0) }
    val allRelays = remember(relayRevision) { keyManager.allRelayUrls() }
    val dataRelayUrls = remember(allRelays, relayRevision) { allRelays.filter { keyManager.isDataRelay(it) } }
    var snackbarMessage by remember { mutableStateOf<String?>(null) }
    var relayCoverage by remember { mutableStateOf<CurrentRelayDataCoverage?>(null) }
    var relayCoverageLoading by remember { mutableStateOf(false) }
    var relayResyncing by remember { mutableStateOf(false) }

    LaunchedEffect(allRelays, relayPool) {
        relayPool?.setRelays(keyManager.relayUrlsForPool())
    }

    val relayStates by (relayPool?.relayStates ?: snapshotFlow { emptyMap<String, ConnectionState>() })
        .collectAsState(initial = emptyMap())

    var newRelaySuffix by remember { mutableStateOf("") }
    var hasUnsavedChanges by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var relayImporting by remember { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(snackbarMessage) {
        snackbarMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            snackbarMessage = null
        }
    }

    val nestedNav = rememberNavController()
    BackHandler(enabled = true) {
        if (!nestedNav.popBackStack()) {
            onBack()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        NavHost(
            navController = nestedNav,
            startDestination = SettingsRoutes.HOME,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            composable(SettingsRoutes.HOME) {
                SettingsHomeScreen(
                    onBack = onBack,
                    onOpenSection = { nestedNav.navigate(it) },
                    pendingRelayUploadCount = if (onServer) 0 else pendingRelayUploadCount,
                    onServer = onServer,
                    onOpenServer = onOpenServer,
                    showDeferNostrLoginEntry = showDeferNostrLoginEntry,
                    onRequestNostrLogin = onRequestNostrLogin,
                )
            }
            composable(
                route = SettingsRoutes.DATA_IMPORT_EXPORT,
                arguments = listOf(
                    navArgument("category") {
                        type = NavType.StringType
                        defaultValue = ""
                        nullable = true
                    }
                )
            ) { entry ->
                val initialExportCategory = entry.arguments
                    ?.getString("category")
                    ?.takeIf { it.isNotBlank() }
                    ?.let { raw -> DataExportCategory.entries.firstOrNull { it.name == raw } }
                    ?: DataExportCategory.ALL
                SettingsDataImportExportScreen(
                    onBack = { nestedNav.popBackStack() },
                    onOpenDoc = { nestedNav.navigate(SettingsRoutes.importDocRoute(it)) },
                    userPreferences = userPreferences,
                    weightRepository = weightRepository,
                    cardioRepository = cardioRepository,
                    stretchingRepository = stretchingRepository,
                    heatColdRepository = heatColdRepository,
                    lightTherapyRepository = lightTherapyRepository,
                    supplementRepository = supplementRepository,
                    programRepository = programRepository,
                    unifiedRoutineRepository = unifiedRoutineRepository,
                    workoutRepository = workoutRepository,
                    bodyTrackerRepository = bodyTrackerRepository,
                    reminderRepository = reminderRepository,
                    relayPool = relayPool,
                    signer = signer,
                    initialExportCategory = initialExportCategory,
                )
            }
            composable(SettingsRoutes.DATA_MANAGEMENT) {
                SettingsDataManagementScreen(
                    onBack = { nestedNav.popBackStack() },
                    onOpenExport = { category ->
                        nestedNav.navigate(SettingsRoutes.dataImportExportRoute(category))
                    },
                    deletionManager = deletionManager,
                    keyManager = keyManager,
                    userPreferences = userPreferences,
                    relayPool = relayPool,
                    relayStates = relayStates,
                    signer = signer,
                    onRequestNostrLogin = { nestedNav.navigate(SettingsRoutes.ACCOUNT) },
                    onShowMessage = { snackbarMessage = it },
                    onAllDataDeleted = onAllDataDeleted,
                )
            }
            composable(
                route = SettingsRoutes.IMPORT_DOC,
                arguments = listOf(navArgument("docKey") { type = NavType.StringType })
            ) { entry ->
                val docKey = entry.arguments?.getString("docKey").orEmpty()
                SettingsImportDocViewerScreen(
                    docKey = docKey,
                    onBack = { nestedNav.popBackStack() }
                )
            }
            composable(SettingsRoutes.APPEARANCE) {
                SettingsSubScreenScaffold(
                    title = "Appearance",
                    onBack = { nestedNav.popBackStack() }
                ) {
                    ThemeSection(
                        themeMode = themeMode,
                        onThemeChange = { mode -> scope.launch { userPreferences.setThemeMode(mode) } }
                    )
                }
            }
            composable(SettingsRoutes.UNITS) {
                SettingsSubScreenScaffold(
                    title = "Units & Body",
                    onBack = { nestedNav.popBackStack() }
                ) {
                    BodyWeightSection(
                        value = bodyWeightValue,
                        unit = bodyWeightUnit,
                        onSave = { raw, u ->
                            scope.launch {
                                userPreferences.setFallbackBodyWeight(raw, u)
                                snackbarMessage = "Body weight saved"
                            }
                        }
                    )
                    Spacer(Modifier.height(12.dp))
                    CardioDistanceSection(
                        unit = cardioDistanceUnit,
                        onUnitChange = { u -> scope.launch { userPreferences.setCardioDistanceUnit(u) } }
                    )
                    Spacer(Modifier.height(12.dp))
                    WeightTrainingLoadSection(
                        unit = weightTrainingLoadUnit,
                        onUnitChange = { u -> scope.launch { userPreferences.setWeightTrainingLoadUnit(u) } }
                    )
                    Spacer(Modifier.height(12.dp))
                    TemperatureUnitSection(
                        unit = temperatureUnit,
                        onUnitChange = { u -> scope.launch { userPreferences.setTemperatureUnit(u) } }
                    )
                }
            }
            composable(SettingsRoutes.CARDIO) {
                SettingsSubScreenScaffold(
                    title = "Cardio",
                    onBack = { nestedNav.popBackStack() }
                ) {
                    CardioGpsSettingsSection(
                        enabled = cardioGpsPreferred,
                        onChange = { v -> scope.launch { userPreferences.setCardioGpsRecordingPreferred(v) } }
                    )
                    Spacer(Modifier.height(12.dp))
                    CardioGpsRetentionSettingsSection(
                        retainOnDevice = cardioGpsTrackRetainOnDevice,
                        onRetainChange = { v -> scope.launch { userPreferences.setCardioGpsTrackRetainOnDevice(v) } }
                    )
                    Spacer(Modifier.height(12.dp))
                    com.erv.app.hr.HeartRateZoneSettingsSection(
                        maxBpm = heartRateMaxBpm,
                        ageYears = heartRateAgeYears,
                        restingBpm = heartRateRestingBpm,
                        zoneMethod = heartRateZoneMethod,
                        onSave = { max, age, resting, method ->
                            scope.launch {
                                userPreferences.applyHeartRateZoneSettings(max, age, resting, method)
                                snackbarMessage = "Heart rate zones saved"
                            }
                        },
                        onOpenProgress = { nestedNav.navigate(SettingsRoutes.HEART_RATE_PROGRESS) },
                    )
                }
            }
            composable(SettingsRoutes.HEART_RATE_PROGRESS) {
                com.erv.app.hr.HeartRateProgressScreen(
                    userPreferences = userPreferences,
                    cardioRepository = cardioRepository,
                    weightRepository = weightRepository,
                    unifiedRoutineRepository = unifiedRoutineRepository,
                    onBack = { nestedNav.popBackStack() },
                )
            }
            composable(SettingsRoutes.SAVED_DEVICES) {
                SettingsSubScreenScaffold(
                    title = "Saved Devices",
                    onBack = { nestedNav.popBackStack() }
                ) {
                    SavedBluetoothDevicesSection(
                        userPreferences = userPreferences,
                        scope = scope
                    )
                }
            }
            composable(SettingsRoutes.STRENGTH) {
                SettingsSubScreenScaffold(
                    title = "Strength Training",
                    onBack = { nestedNav.popBackStack() }
                ) {
                    LiveWeightWorkoutSettingsSection(
                        workoutBubbleEnabled = workoutBubbleEnabled,
                        notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled(),
                        onBubbleChange = { enabled ->
                            scope.launch { userPreferences.setWorkoutBubbleEnabled(enabled) }
                        }
                    )
                }
            }
            composable(SettingsRoutes.WELLNESS_TIMERS) {
                SettingsSubScreenScaffold(
                    title = "Wellness Timers",
                    onBack = { nestedNav.popBackStack() }
                ) {
                    WellnessTimerSettingsSection(
                        classic = classicWellnessTimer,
                        onClassicChange = { enabled ->
                            scope.launch { userPreferences.setClassicWellnessTimer(enabled) }
                        }
                    )
                }
            }
            composable(SettingsRoutes.STRETCHING) {
                SettingsSubScreenScaffold(
                    title = stringResource(R.string.settings_stretch_guided_voice_hub_title),
                    onBack = { nestedNav.popBackStack() }
                ) {
                    StretchSoundStyleSection(
                        style = stretchSoundStyle,
                        onStyleChange = { st ->
                            scope.launch { userPreferences.setStretchSoundStyle(st) }
                        }
                    )
                    Spacer(Modifier.height(20.dp))
                    StretchGuidanceDetailSection(
                        detail = stretchGuidanceDetail,
                        onDetailChange = { d ->
                            scope.launch { userPreferences.setStretchGuidanceDetail(d) }
                        }
                    )
                    Spacer(Modifier.height(20.dp))
                    StretchGuidedTtsVoiceSection(
                        voice = stretchGuidedTtsVoice,
                        onVoiceChange = { v ->
                            scope.launch { userPreferences.setStretchGuidedTtsVoice(v) }
                        }
                    )
                }
            }
            composable(SettingsRoutes.ACCOUNT) {
                SettingsSubScreenScaffold(
                    title = "Account",
                    onBack = { nestedNav.popBackStack() }
                ) {
                    IdentitySection(
                        keyManager = keyManager,
                        userPreferences = userPreferences,
                        relayPool = relayPool,
                        signer = signer,
                        amberHost = amberHost,
                        scope = scope,
                        onNostrChanged = onNostrChanged,
                        onShowMessage = { snackbarMessage = it },
                        onLogout = onLogout
                    )
                }
            }
            composable(SettingsRoutes.EQUIPMENT) {
                SettingsSubScreenScaffold(
                    title = "Equipment & Gym",
                    onBack = { nestedNav.popBackStack() }
                ) {
                    FitnessEquipmentSettingsContent(
                        gymMembership = gymMembership,
                        ownedEquipment = ownedEquipment,
                        enabledExercisePackIds = enabledWeightExercisePackIds,
                        weightUnit = weightTrainingLoadUnit,
                        onGymMembershipChange = { enabled ->
                            scope.launch {
                                userPreferences.setGymMembership(enabled)
                                syncFitnessEquipmentToNostr(
                                    context.applicationContext,
                                    relayPool,
                                    signer,
                                    keyManager,
                                    enabled,
                                    ownedEquipment,
                                    enabledWeightExercisePackIds,
                                )
                            }
                        },
                        onEquipmentChange = { list ->
                            scope.launch {
                                userPreferences.setOwnedEquipment(list)
                                syncFitnessEquipmentToNostr(
                                    context.applicationContext,
                                    relayPool,
                                    signer,
                                    keyManager,
                                    gymMembership,
                                    list,
                                    enabledWeightExercisePackIds,
                                )
                            }
                        },
                        onExercisePackIdsChange = { ids ->
                            scope.launch {
                                userPreferences.setEnabledWeightExercisePackIds(ids)
                                syncFitnessEquipmentToNostr(
                                    context.applicationContext,
                                    relayPool,
                                    signer,
                                    keyManager,
                                    gymMembership,
                                    ownedEquipment,
                                    ids,
                                )
                            }
                        }
                    )
                }
            }
            composable(SettingsRoutes.TRAINING_PROFILE) {
                SettingsSubScreenScaffold(
                    title = "Training Profile",
                    onBack = { nestedNav.popBackStack() }
                ) {
                    TrainingProfileSettingsSection(profile = trainingProfile)
                }
            }
            composable(SettingsRoutes.RELAYS) {
                LaunchedEffect(relayRevision, dataRelayUrls, signer, trustSelfSignedLanTls) {
                    if (signer == null || !keyManager.isLoggedIn || onServer) {
                        relayCoverage = null
                        relayCoverageLoading = false
                        return@LaunchedEffect
                    }
                    relayCoverageLoading = true
                    try {
                        val localEntries = withContext(Dispatchers.IO) {
                            CurrentRelayDataSync.buildCurrentEntries(
                                userPreferences = userPreferences,
                                weightRepository = weightRepository,
                                cardioRepository = cardioRepository,
                                stretchingRepository = stretchingRepository,
                                heatColdRepository = heatColdRepository,
                                lightTherapyRepository = lightTherapyRepository,
                                supplementRepository = supplementRepository,
                programRepository = programRepository,
                bodyTrackerRepository = bodyTrackerRepository,
                workoutRepository = workoutRepository,
                fastingRepository = FastingRepository(context.applicationContext),
            )
                        }
                        relayCoverage = withContext(Dispatchers.IO) {
                            CurrentRelayDataSync.probeCoverage(
                                signer = signer,
                                dataRelayUrls = dataRelayUrls,
                                localEntries = localEntries,
                                trustSelfSignedLanTls = trustSelfSignedLanTls,
                            )
                        }
                    } catch (_: Exception) {
                        relayCoverage = null
                    } finally {
                        relayCoverageLoading = false
                    }
                }
                SettingsSubScreenScaffold(
                    title = "Relays",
                    onBack = { nestedNav.popBackStack() }
                ) {
                    RelayDataSocialExplainerCard(modifier = Modifier.padding(bottom = 12.dp))
                    RelaySelfHostedRecommendation(modifier = Modifier.padding(bottom = 12.dp))
                    RelayMetadataDisclosureCard(modifier = Modifier.padding(bottom = 12.dp))
                    allRelays.forEach { url ->
                        RelayRow(
                            url = url,
                            connectionState = relayStates[url] ?: ConnectionState.Disconnected,
                            isData = keyManager.isDataRelay(url),
                            isSocial = keyManager.isSocialRelay(url),
                            onToggleData = { enabled ->
                                if (enabled) keyManager.addRelay(url) else keyManager.removeRelay(url)
                                relayRevision++
                                onRelaysChanged()
                                hasUnsavedChanges = true
                            },
                            onToggleSocial = { enabled ->
                                if (enabled) keyManager.addSocialRelay(url) else keyManager.removeSocialRelay(url)
                                relayRevision++
                                onRelaysChanged()
                                hasUnsavedChanges = true
                            },
                            onRemove = {
                                keyManager.removeRelayCompletely(url)
                                relayRevision++
                                onRelaysChanged()
                                hasUnsavedChanges = true
                            }
                        )
                    }
                    if (allRelays.isEmpty()) {
                        Text(
                            stringResource(R.string.settings_relays_empty_helper),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }
                    RelayAddRow(
                        suffix = newRelaySuffix,
                        onSuffixChange = { newRelaySuffix = it },
                        onAdd = {
                            val url = normalizeRelayUrl(newRelaySuffix)
                            if (url != null) {
                                keyManager.addRelay(url)
                                relayRevision++
                                onRelaysChanged()
                                hasUnsavedChanges = true
                                newRelaySuffix = ""
                            }
                        }
                    )
                    OutlinedButton(
                        onClick = {
                            if (relayPool == null || signer == null) return@OutlinedButton
                            scope.launch {
                                relayImporting = true
                                try {
                                    val result = RelayConfigImport.fetchAndApply(
                                        keyManager = keyManager,
                                        signer = signer,
                                        userPreferences = userPreferences,
                                        pool = relayPool,
                                    )
                                    relayRevision++
                                    onRelaysChanged()
                                    snackbarMessage = when (result) {
                                        RelayConfigImportResult.NOT_CONNECTED ->
                                            context.getString(R.string.settings_relays_import_not_connected)
                                        RelayConfigImportResult.SETTINGS_APPLIED ->
                                            context.getString(R.string.settings_relays_import_settings_ok)
                                        RelayConfigImportResult.NOTHING_FOUND ->
                                            context.getString(R.string.settings_relays_import_none)
                                    }
                                } finally {
                                    relayImporting = false
                                }
                            }
                        },
                        enabled = !relayImporting && !saving && signer != null && relayPool != null && allRelays.isNotEmpty(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                    ) {
                        Text(
                            if (relayImporting) {
                                stringResource(R.string.settings_relays_import_loading)
                            } else {
                                stringResource(R.string.settings_relays_import_from_network)
                            },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.settings_relays_social_import_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (hasUnsavedChanges) {
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = {
                                if (relayPool == null || signer == null) return@Button
                                scope.launch {
                                    saving = true
                                    try {
                                        val settingsOk = SettingsSync.saveToNetwork(
                                            context.applicationContext,
                                            relayPool,
                                            signer,
                                            keyManager,
                                        )
                                        val nip65Ok = if (settingsOk) {
                                            Nip65.publishRelayListIfAllowed(
                                                userPreferences,
                                                relayPool,
                                                signer,
                                                keyManager,
                                            )
                                        } else {
                                            false
                                        }
                                        if (settingsOk) {
                                            hasUnsavedChanges = false
                                            snackbarMessage = when {
                                                nip65Ok -> "Settings saved"
                                                else -> context.getString(R.string.settings_relays_save_nip65_failed)
                                            }
                                        } else {
                                            snackbarMessage = "Save failed — check relay connections"
                                        }
                                    } catch (e: Exception) {
                                        snackbarMessage = "Save failed: ${e.message}"
                                    } finally {
                                        saving = false
                                    }
                                }
                            },
                            enabled = !saving,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (saving) "Saving…" else "Save")
                        }
                    }

                    SettingsHubSectionLabel("Options")
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.settings_relays_never_publish_nip65_switch),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = stringResource(R.string.settings_relays_never_publish_nip65_helper),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                        Switch(
                            checked = neverPublishNip65RelayList,
                            onCheckedChange = { v ->
                                scope.launch { userPreferences.setNeverPublishNip65RelayList(v) }
                            }
                        )
                    }
                    if (!neverPublishNip65RelayList) {
                        Text(
                            text = stringResource(R.string.settings_relays_publish_nip65_warning),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(bottom = 12.dp),
                        )
                    }
                    RelaySelfSignedTlsRow(
                        checked = trustSelfSignedLanTls,
                        onCheckedChange = { enabled ->
                            scope.launch { userPreferences.setTrustSelfSignedLanTls(enabled) }
                        },
                        modifier = Modifier.padding(bottom = 12.dp),
                    )

                    if (signer != null && relayPool != null && !onServer) {
                        SettingsHubSectionLabel("Sync")
                        val coverageText = when {
                            relayCoverageLoading -> "Checking coverage on connected data relays…"
                            else -> relayCurrentCoverageText(relayCoverage)
                        }
                        Text(
                            coverageText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp)
                        )
                        if (pendingRelayUploadCount > 0) {
                            Text(
                                relayUploadCurrentStateText(
                                    count = pendingRelayUploadCount,
                                    status = relayOutboxStatus,
                                    items = pendingRelayItems,
                                    dataRelayUrls = dataRelayUrls,
                                    relayStates = relayStates,
                                    pause = relayOutboxPause?.takeIf { it.untilEpochMs > nowEpochMs },
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(bottom = 6.dp)
                            )
                            if (lastResyncQueuedCount > 0) {
                                val uploaded = lastResyncQueuedCount -
                                    pendingRelayUploadCount.coerceAtMost(lastResyncQueuedCount)
                                Text(
                                    "Resync progress: $uploaded of $lastResyncQueuedCount uploaded.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(bottom = 6.dp)
                                )
                            }
                            relayUploadDiagnosticsText(
                                count = pendingRelayUploadCount,
                                status = relayOutboxStatus,
                                dataRelayUrls = dataRelayUrls,
                                relayStates = relayStates,
                            )?.let { detail ->
                                Text(
                                    detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(bottom = 8.dp)
                                )
                            }
                            PendingRelayItemsDebugList(
                                items = pendingRelayItems,
                                failuresByDTag = relayOutboxStatus.failuresByDTag,
                                modifier = Modifier.padding(bottom = 8.dp)
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    relayResyncing = true
                                    relayCoverageLoading = true
                                    try {
                                        onPullRelayData()
                                        val localEntries = withContext(Dispatchers.IO) {
                                            CurrentRelayDataSync.buildCurrentEntries(
                                                userPreferences = userPreferences,
                                                weightRepository = weightRepository,
                                                cardioRepository = cardioRepository,
                                                stretchingRepository = stretchingRepository,
                                                heatColdRepository = heatColdRepository,
                                                lightTherapyRepository = lightTherapyRepository,
                                                supplementRepository = supplementRepository,
                programRepository = programRepository,
                bodyTrackerRepository = bodyTrackerRepository,
                workoutRepository = workoutRepository,
                fastingRepository = FastingRepository(context.applicationContext),
            )
                                        }
                                        val plan = withContext(Dispatchers.IO) {
                                            CurrentRelayDataSync.reconcileAndQueue(
                                                appContext = context.applicationContext,
                                                signer = signer,
                                                dataRelayUrls = dataRelayUrls,
                                                localEntries = localEntries,
                                                trustSelfSignedLanTls = trustSelfSignedLanTls,
                                            )
                                        }
                                        lastResyncQueuedCount = plan.queuedCount
                                        snackbarMessage = resyncPlanMessage(plan)
                                        if (plan.connectedRelayCount > 0) {
                                            relayCoverage = CurrentRelayDataCoverage(
                                                foundPayloadCount = plan.alreadyOnRelayCount,
                                                totalPayloadCount = plan.checkedCount,
                                                connectedRelayCount = plan.connectedRelayCount,
                                                configuredRelayCount = plan.configuredRelayCount,
                                                skippedEmptyLocalTags = plan.skippedEmptyLocalTags,
                                            )
                                        }
                                    } catch (e: Exception) {
                                        snackbarMessage = "Resync failed: ${e.message}"
                                    } finally {
                                        relayCoverageLoading = false
                                        relayResyncing = false
                                    }
                                }
                            },
                            enabled = !relayResyncing && dataRelayUrls.isNotEmpty(),
                            modifier = Modifier.padding(bottom = 12.dp)
                        ) {
                            Text(if (relayResyncing) "Resyncing…" else "Resync current data")
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    CardioNostrRouteShareSection(
                        uploadBackend = workoutMediaBackend,
                        onUploadBackendChange = { b -> scope.launch { userPreferences.setWorkoutMediaUploadBackend(b) } },
                        attachRouteImage = attachRouteToNostr,
                        onAttachChange = { v -> scope.launch { userPreferences.setAttachRouteImageToWorkoutNostrShare(v) } },
                        nip96Draft = nip96Draft,
                        onNip96DraftChange = { nip96Draft = it },
                        onSaveNip96Origin = {
                            scope.launch {
                                val n = Nip96Uploader.normalizeMediaServerOrigin(nip96Draft)
                                userPreferences.setNip96MediaServerOrigin(n)
                                nip96Draft = n
                            }
                        },
                        blossomPublicDraft = blossomPublicDraft,
                        onBlossomPublicDraftChange = { blossomPublicDraft = it },
                        blossomPrivateDraft = blossomPrivateDraft,
                        onBlossomPrivateDraftChange = { blossomPrivateDraft = it },
                        onSaveBlossomServers = {
                            scope.launch {
                                val pub = Nip96Uploader.normalizeMediaServerOrigin(blossomPublicDraft)
                                val priv = BlossomEndpoints.normalizePrivateOrigin(blossomPrivateDraft)
                                userPreferences.setBlossomPublicServerOrigin(pub)
                                userPreferences.setBlossomPrivateServerOrigin(priv)
                                blossomPublicDraft = pub
                                blossomPrivateDraft = priv
                            }
                        },
                        relayPool = relayPool,
                        dataRelayUrls = dataRelayUrls,
                        blossomFetchPubkeyHex = keyManager.publicKeyHex,
                        fetchScope = scope,
                        onUserMessage = { snackbarMessage = it },
                        onApplyFetchedBlossomPublic = { normalized ->
                            blossomPublicDraft = normalized
                            scope.launch { userPreferences.setBlossomPublicServerOrigin(normalized) }
                        },
                        onApplyDataRelayBlossom = { normalized ->
                            blossomPublicDraft = normalized
                            blossomPrivateDraft = normalized
                            scope.launch {
                                userPreferences.setBlossomPublicServerOrigin(normalized)
                                userPreferences.setBlossomPrivateServerOrigin(normalized)
                            }
                        }
                    )
                }
            }
        }
    }
}

private fun relaySettingsSubtitle(count: Int): String {
    return if (count > 0) {
        if (count == 1) {
            "1 queued encrypted upload pending"
        } else {
            "$count queued encrypted uploads pending"
        }
    } else {
        "Nostr relays, sync, and social workout posts"
    }
}

private fun resyncPlanMessage(plan: ResyncPlan): String {
    if (plan.configuredRelayCount == 0) return "Add a data relay to resync."
    if (plan.connectedRelayCount == 0) {
        return "Could not reach a data relay, so nothing was checked or queued. Try again when it is connected."
    }
    if (plan.checkedCount == 0) return "Nothing to resync: no local data with content yet."
    return buildString {
        append("Checked ${plan.checkedCount}: ${plan.alreadyOnRelayCount} already on the relay")
        append(if (plan.queuedCount == 0) ", nothing to upload." else ", ${plan.queuedCount} queued to upload.")
        if (plan.unverifiedCount > 0) {
            append(" ${plan.unverifiedCount} could not be checked because the relay did not finish answering; run Resync again.")
        }
    }
}

private fun formatPauseTime(epochMs: Long): String =
    java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(epochMs))

private fun relayUploadCurrentStateText(
    count: Int,
    status: RelayOutboxStatus,
    items: List<PendingItemStatus>,
    dataRelayUrls: List<String>,
    relayStates: Map<String, ConnectionState>,
    pause: OutboxPause? = null,
): String {
    if (count <= 0) {
        return "Sent: no encrypted activity updates are waiting in the relay outbox."
    }
    if (pause != null) {
        val at = formatPauseTime(pause.untilEpochMs)
        when (pause.kind) {
            RelayRejectionKind.RATE_LIMITED ->
                return "Paused: the data relay is rate limiting uploads. $count waiting; ERV tries again at $at."
            RelayRejectionKind.AUTH ->
                return "Paused: the data relay refused ERV's authentication (${pause.message}). ERV tries again at $at; check the relay URL."
            RelayRejectionKind.RESTRICTED ->
                return "Paused: the data relay refused uploads from this account (${pause.message}). ERV tries again at $at."
            RelayRejectionKind.OFFLINE ->
                return "Queued: no data relay is connected. $count waiting; ERV retries when one reconnects."
            else -> Unit
        }
    }
    val connectedCount = dataRelayUrls.count { url ->
        relayStates[url].let { it is ConnectionState.Connected || it is ConnectionState.Authenticated }
    }
    return when {
        status.lastFailureMessage.isNotBlank() ->
            "Failed: the last upload attempt returned an error. ERV keeps the data queued and retries automatically."
        items.any { it.attempts > 0 } ->
            "Retrying: at least one queued upload already tried once and is waiting for its next attempt."
        connectedCount == 0 ->
            "Queued: uploads are saved locally until one of your data relays reconnects."
        else ->
            "Queued: uploads are saved locally and waiting for a connected data relay to accept them."
    }
}

private fun relayUploadDiagnosticsText(
    count: Int,
    status: RelayOutboxStatus,
    dataRelayUrls: List<String>,
    relayStates: Map<String, ConnectionState>,
): String? {
    if (count <= 0) return null
    if (dataRelayUrls.isEmpty()) {
        return "No data relays are enabled, so queued uploads cannot be sent yet."
    }
    val connectedCount = dataRelayUrls.count { url ->
        relayStates[url].let { it is ConnectionState.Connected || it is ConnectionState.Authenticated }
    }
    if (connectedCount == 0) {
        return "No data relays are connected right now, so uploads remain queued until a relay reconnects."
    }
    if (status.lastFailureMessage.isNotBlank()) {
        return "Last relay upload failure: ${status.lastFailureMessage}. Connected data relays: $connectedCount/${dataRelayUrls.size}."
    }
    return "Connected data relays: $connectedCount/${dataRelayUrls.size}. The app will keep retrying queued uploads."
}

private fun relayCurrentCoverageText(coverage: CurrentRelayDataCoverage?): String {
    coverage ?: return "Coverage will appear after the app can check your current data relays."
    if (coverage.totalPayloadCount == 0) {
        return if (coverage.skippedEmptyLocalTags > 0) {
            "No readable workout day logs to sync (${coverage.skippedEmptyLocalTags} empty local day log(s) skipped)."
        } else {
            "No current encrypted payloads are ready to sync yet."
        }
    }
    if (coverage.configuredRelayCount == 0) {
        return "${coverage.totalPayloadCount}/${coverage.totalPayloadCount} current encrypted payloads are ready locally. Add a data relay to sync them."
    }
    if (coverage.connectedRelayCount == 0) {
        return "No data relays are connected right now, so current payload coverage could not be checked."
    }
    val base =
        "${coverage.foundPayloadCount}/${coverage.totalPayloadCount} current payloads found on connected data relays (${coverage.connectedRelayCount}/${coverage.configuredRelayCount} relays connected)."
    if (coverage.missingTags.isEmpty()) {
        return base
    }
    val sample = coverage.missingTags.take(3).joinToString(", ")
    val extra = if (coverage.missingTags.size > 3) " +${coverage.missingTags.size - 3} more" else ""
    return "$base Missing on relay: $sample$extra."
}

@Composable
private fun PendingRelayItemsDebugList(
    items: List<PendingItemStatus>,
    failuresByDTag: Map<String, RelayOutboxItemFailure>,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val now = System.currentTimeMillis()
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            "Pending relay items:",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        for (item in items.take(8)) {
            Text(
                relayPendingItemText(item, now, failuresByDTag[item.dTag]),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (items.size > 8) {
            Text(
                "Plus ${items.size - 8} more queued item(s).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun relayPendingItemText(
    item: PendingItemStatus,
    nowEpochMs: Long,
    failure: RelayOutboxItemFailure?,
): String {
    val statusLabel = when {
        failure != null -> "failed"
        item.attempts > 0 -> "retrying"
        else -> "queued"
    }
    val retryText = if (item.nextAttemptAtEpochMs <= nowEpochMs) {
        "ready now"
    } else {
        "retries in ${formatRetryDelay(item.nextAttemptAtEpochMs - nowEpochMs)}"
    }
    val failureText = failure?.message?.takeIf { it.isNotBlank() }?.let { " — last failure: $it" }.orEmpty()
    return "${item.dTag} — $statusLabel; attempts ${item.attempts}, $retryText$failureText"
}

private fun formatRetryDelay(ms: Long): String {
    val seconds = (ms / 1000L).coerceAtLeast(1L)
    return when {
        seconds < 60L -> "${seconds}s"
        seconds < 3600L -> "${seconds / 60L}m"
        else -> "${seconds / 3600L}h"
    }
}

@Composable
private fun SettingsHomeScreen(
    onBack: () -> Unit,
    onOpenSection: (String) -> Unit,
    pendingRelayUploadCount: Int,
    onServer: Boolean,
    onOpenServer: () -> Unit,
    showDeferNostrLoginEntry: Boolean,
    onRequestNostrLogin: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                colors = ervTopAppBarColors(),
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    RelayDataSyncTopBarIcon()
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SettingsHubSectionLabel("Personal")
            SettingsHubRow(
                title = "Appearance",
                subtitle = "Light, dark, or system theme",
                icon = Icons.Default.SettingsBrightness,
                onClick = { onOpenSection(SettingsRoutes.APPEARANCE) }
            )
            SettingsHubRow(
                title = "Units & Body",
                subtitle = "Weight, distances, and training loads",
                icon = Icons.Default.Speed,
                onClick = { onOpenSection(SettingsRoutes.UNITS) }
            )
            SettingsHubSectionLabel("Training")
            SettingsHubRow(
                title = "Strength Training",
                subtitle = "Live workouts: ongoing notification, optional bubble",
                icon = Icons.Default.FitnessCenter,
                onClick = { onOpenSection(SettingsRoutes.STRENGTH) }
            )
            SettingsHubRow(
                title = "Cardio",
                subtitle = "GPS tracking, zones, and local route retention",
                icon = Icons.AutoMirrored.Filled.DirectionsRun,
                onClick = { onOpenSection(SettingsRoutes.CARDIO) }
            )
            SettingsHubRow(
                title = stringResource(R.string.settings_stretch_guided_voice_hub_title),
                subtitle = stringResource(R.string.settings_stretch_guided_voice_hub_subtitle),
                icon = Icons.Default.Timer,
                onClick = { onOpenSection(SettingsRoutes.STRETCHING) }
            )
            SettingsHubRow(
                title = "Wellness Timers",
                subtitle = "Sauna, cold plunge and light therapy timers",
                icon = Icons.Default.Timer,
                onClick = { onOpenSection(SettingsRoutes.WELLNESS_TIMERS) }
            )
            SettingsHubSectionLabel("Devices & Equipment")
            SettingsHubRow(
                title = "Saved Devices",
                subtitle = "Remember Bluetooth sensors for faster reconnects",
                icon = Icons.Default.Favorite,
                onClick = { onOpenSection(SettingsRoutes.SAVED_DEVICES) }
            )
            SettingsHubRow(
                title = "Equipment & Gym",
                subtitle = "What you own, gym access, and workout tags",
                icon = Icons.Default.Inventory2,
                onClick = { onOpenSection(SettingsRoutes.EQUIPMENT) }
            )
            SettingsHubRow(
                title = "Training Profile",
                subtitle = "Goals, style, and limits — edit on web companion",
                icon = Icons.Default.FitnessCenter,
                onClick = { onOpenSection(SettingsRoutes.TRAINING_PROFILE) }
            )
            SettingsHubSectionLabel("Account & Data")
            SettingsHubRow(
                title = "Your Server",
                subtitle = if (onServer) "Connected. Sync, choices, and kept versions" else "Keep your data on your own Start9",
                icon = Icons.Default.Dns,
                onClick = onOpenServer
            )
            SettingsHubRow(
                title = "Account",
                subtitle = "Optional Nostr identity for public workout sharing",
                icon = Icons.Default.Person,
                onClick = { onOpenSection(SettingsRoutes.ACCOUNT) }
            )
            SettingsHubRow(
                title = "Relays",
                subtitle = if (onServer) "Only for sharing workouts publicly" else relaySettingsSubtitle(pendingRelayUploadCount),
                icon = Icons.Default.Cloud,
                pendingBadgeCount = pendingRelayUploadCount,
                onClick = { onOpenSection(SettingsRoutes.RELAYS) }
            )
            SettingsHubRow(
                title = "Data Management",
                subtitle = "Export first, delete sections, or wipe this device",
                icon = Icons.Default.Delete,
                onClick = { onOpenSection(SettingsRoutes.DATA_MANAGEMENT) }
            )
            SettingsHubRow(
                title = "Data Interchange + Backup",
                subtitle = "Export everything, interchange files, and ERV backup and restore",
                icon = Icons.Default.Upload,
                onClick = { onOpenSection(SettingsRoutes.dataImportExportRoute()) }
            )
            SettingsHubRow(
                title = "Privacy Policy",
                subtitle = "Local-first limits, signer trust, and where data can live",
                icon = Icons.Default.Description,
                onClick = { onOpenSection(SettingsRoutes.importDocRoute(ImportExportDocAssets.KEY_PRIVACY_POLICY)) }
            )
            SettingsHubRow(
                title = "Android Permissions",
                subtitle = "Why ERV asks for Bluetooth, GPS, camera, and more",
                icon = Icons.Default.Description,
                onClick = { onOpenSection(SettingsRoutes.importDocRoute(ImportExportDocAssets.KEY_PERMISSIONS_GUIDE)) }
            )
            SettingsAboutContactFooter()
        }
    }
}

@Composable
private fun SettingsAboutContactFooter() {
    val context = LocalContext.current
    SettingsHubSectionLabel("About & contact")
    Text(
        text = "Questions, feedback, or bug reports (not for security issues — use SECURITY.md on GitHub).",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 4.dp)
    )
    Text(
        text = "ERV is local first. Android cloud backup and device transfer are disabled for app data, so use ERV export or backup files when you want an off-device copy.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 8.dp)
    )
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(ERV_GITHUB_URL))
            runCatching { context.startActivity(intent) }
        },
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp)
    ) {
        ListItem(
            headlineContent = { Text("GitHub", style = MaterialTheme.typography.titleSmall) },
            supportingContent = {
                Text(
                    "Source code, issues, SECURITY.md",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            leadingContent = {
                Icon(
                    Icons.Default.Code,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            trailingContent = {
                Icon(
                    Icons.AutoMirrored.Filled.NavigateNext,
                    contentDescription = "Open GitHub in browser"
                )
            },
            modifier = Modifier.semantics { contentDescription = "Open GitHub repository" }
        )
    }
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            val intent = Intent(
                Intent.ACTION_SENDTO,
                Uri.parse("mailto:$ERV_CONTACT_EMAIL")
            )
            runCatching { context.startActivity(intent) }
        },
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp)
    ) {
        ListItem(
            headlineContent = { Text("Email", style = MaterialTheme.typography.titleSmall) },
            supportingContent = {
                Text(
                    ERV_CONTACT_EMAIL,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            leadingContent = {
                Icon(
                    Icons.Default.Email,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            trailingContent = {
                Icon(
                    Icons.AutoMirrored.Filled.NavigateNext,
                    contentDescription = "Open email app"
                )
            },
            modifier = Modifier.semantics { contentDescription = "Send email to $ERV_CONTACT_EMAIL" }
        )
    }
    Text(
        text = "Nostr (NIP-17 DM): $ERV_CONTACT_NOSTR_HANDLE",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 4.dp)
    )
}

@Composable
private fun SettingsHubSectionLabel(text: String) {
    Text(
        text.titleCaseWords(),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 12.dp, bottom = 2.dp)
    )
}

@Composable
private fun SettingsSubScreenScaffold(
    title: String,
    onBack: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                colors = ervTopAppBarColors(),
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            content()
        }
    }
}

@Composable
private fun SettingsHubRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit,
    pendingBadgeCount: Int = 0,
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp)
    ) {
        ListItem(
            headlineContent = { Text(title, style = MaterialTheme.typography.titleSmall) },
            supportingContent = {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            leadingContent = {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            trailingContent = {
                BadgedBox(
                    badge = {
                        if (pendingBadgeCount > 0) {
                            Badge(
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                            ) {
                                Text(
                                    if (pendingBadgeCount > 99) "99+" else pendingBadgeCount.toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    },
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.NavigateNext,
                        contentDescription =
                            if (pendingBadgeCount > 0) {
                                "Open Relays, $pendingBadgeCount uploads queued"
                            } else {
                                null
                            },
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
    }
}

private suspend fun syncFitnessEquipmentToNostr(
    appContext: android.content.Context,
    relayPool: RelayPool?,
    signer: EventSigner?,
    keyManager: KeyManager,
    gymMembership: Boolean,
    ownedEquipment: List<OwnedEquipmentItem>,
    enabledWeightExercisePackIds: Set<String>,
) {
    val pool = relayPool ?: return
    val sig = signer ?: return
    FitnessEquipmentSync.saveToNetwork(
        appContext,
        pool,
        sig,
        gymMembership,
        ownedEquipment,
        enabledWeightExercisePackIds.toList(),
        keyManager.relayUrlsForKind30078Publish(),
    )
}

private fun normalizeRelayUrl(input: String): String? {
    return RelayUrls.normalize(input, addDefaultScheme = true)
}

@Composable
private fun SavedBluetoothDevicesSection(
    userPreferences: UserPreferences,
    scope: CoroutineScope,
) {
    val heartRateBle = LocalHeartRateBle.current
    val cyclingCscBle = LocalCyclingCsc.current
    val concept2Ble = LocalConcept2Pm.current
    val savedErgDevices by concept2Ble.savedDevices.collectAsState()
    val preferredErgAddress by concept2Ble.preferredDeviceAddress.collectAsState()
    val activeErgAddress by concept2Ble.activeDeviceAddress.collectAsState()
    val ergConnectionState by concept2Ble.connectionState.collectAsState()
    val ergScanRows by concept2Ble.scanRows.collectAsState()
    val ergStatusMessage by concept2Ble.statusMessage.collectAsState()
    val savedHeartRateDevices by heartRateBle.savedDevices.collectAsState()
    val preferredHeartRateAddress by heartRateBle.preferredDeviceAddress.collectAsState()
    val activeHeartRateAddress by heartRateBle.activeDeviceAddress.collectAsState()
    val heartRateConnectionState by heartRateBle.connectionState.collectAsState()
    val heartRateScanRows by heartRateBle.scanRows.collectAsState()
    val heartRateStatusMessage by heartRateBle.statusMessage.collectAsState()
    val savedCyclingDevices by cyclingCscBle.savedDevices.collectAsState()
    val preferredCyclingAddress by cyclingCscBle.preferredDeviceAddress.collectAsState()
    val activeCyclingAddress by cyclingCscBle.activeDeviceAddress.collectAsState()
    val cyclingConnectionState by cyclingCscBle.connectionState.collectAsState()
    val cyclingScanRows by cyclingCscBle.scanRows.collectAsState()
    val cyclingStatusMessage by cyclingCscBle.statusMessage.collectAsState()
    val cyclingWheelCircumferenceMm by userPreferences.cyclingWheelCircumferenceMm.collectAsState(initial = 2105)
    var wheelCircumferenceDraft by remember(cyclingWheelCircumferenceMm) {
        mutableStateOf(cyclingWheelCircumferenceMm.toString())
    }
    var heartRateScanDialogOpen by remember { mutableStateOf(false) }
    var cyclingScanDialogOpen by remember { mutableStateOf(false) }
    var ergScanDialogOpen by remember { mutableStateOf(false) }
    var pendingHeartRateConnectDevice by remember { mutableStateOf<SavedBluetoothDevice?>(null) }
    var pendingCyclingConnectDevice by remember { mutableStateOf<SavedBluetoothDevice?>(null) }
    var pendingErgConnectDevice by remember { mutableStateOf<SavedBluetoothDevice?>(null) }
    var pendingScanTarget by remember { mutableStateOf<SavedBluetoothDeviceKind?>(null) }

    val requestBlePermissions = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (heartRateBle.hasScanPermission() && heartRateBle.hasConnectPermission()) {
            val heartRateConnect = pendingHeartRateConnectDevice
            val cyclingConnect = pendingCyclingConnectDevice
            val ergConnect = pendingErgConnectDevice
            val scanTarget = pendingScanTarget
            pendingHeartRateConnectDevice = null
            pendingCyclingConnectDevice = null
            pendingErgConnectDevice = null
            pendingScanTarget = null
            when {
                heartRateConnect != null -> heartRateBle.connectToSavedDevice(heartRateConnect)
                cyclingConnect != null -> cyclingCscBle.connectToSavedDevice(cyclingConnect)
                ergConnect != null -> concept2Ble.connectToSavedDevice(ergConnect)
                scanTarget == SavedBluetoothDeviceKind.HEART_RATE_MONITOR -> {
                    cyclingScanDialogOpen = false
                    ergScanDialogOpen = false
                    heartRateScanDialogOpen = true
                    heartRateBle.startScanForSensors()
                }
                scanTarget == SavedBluetoothDeviceKind.CYCLING_SPEED_CADENCE_SENSOR -> {
                    heartRateScanDialogOpen = false
                    ergScanDialogOpen = false
                    cyclingScanDialogOpen = true
                    cyclingCscBle.startScanForSensors()
                }
                scanTarget == SavedBluetoothDeviceKind.CONCEPT2_PM -> {
                    heartRateScanDialogOpen = false
                    cyclingScanDialogOpen = false
                    ergScanDialogOpen = true
                    concept2Ble.startScanForSensors()
                }
            }
        }
    }

    fun startHeartRateScan() {
        pendingHeartRateConnectDevice = null
        pendingCyclingConnectDevice = null
        pendingScanTarget = SavedBluetoothDeviceKind.HEART_RATE_MONITOR
        if (!heartRateBle.hasScanPermission() || !heartRateBle.hasConnectPermission()) {
            requestBlePermissions.launch(requiredBlePermissionsForHeartRate())
        } else {
            cyclingScanDialogOpen = false
            heartRateScanDialogOpen = true
            heartRateBle.startScanForSensors()
        }
    }

    fun startCyclingScan() {
        pendingHeartRateConnectDevice = null
        pendingCyclingConnectDevice = null
        pendingErgConnectDevice = null
        pendingScanTarget = SavedBluetoothDeviceKind.CYCLING_SPEED_CADENCE_SENSOR
        if (!cyclingCscBle.hasScanPermission() || !cyclingCscBle.hasConnectPermission()) {
            requestBlePermissions.launch(requiredBlePermissionsForHeartRate())
        } else {
            heartRateScanDialogOpen = false
            ergScanDialogOpen = false
            cyclingScanDialogOpen = true
            cyclingCscBle.startScanForSensors()
        }
    }

    fun startErgScan() {
        pendingHeartRateConnectDevice = null
        pendingCyclingConnectDevice = null
        pendingErgConnectDevice = null
        pendingScanTarget = SavedBluetoothDeviceKind.CONCEPT2_PM
        if (!concept2Ble.hasScanPermission() || !concept2Ble.hasConnectPermission()) {
            requestBlePermissions.launch(requiredBlePermissionsForHeartRate())
        } else {
            heartRateScanDialogOpen = false
            cyclingScanDialogOpen = false
            ergScanDialogOpen = true
            concept2Ble.startScanForSensors()
        }
    }

    SectionHeader(
        "Saved Bluetooth devices",
        modifier = Modifier.padding(bottom = 8.dp)
    )
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                "ERV remembers sensors you connect so future sessions are faster. The last device you choose becomes the auto-connect device when Bluetooth is on and permission is already granted.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "Compatible smartwatches can connect when they expose the standard BLE heart rate service. Cycling Speed and Cadence (CSC) sensors can feed live bike workouts.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (heartRateStatusMessage != null && savedHeartRateDevices.isEmpty()) {
                Text(
                    heartRateStatusMessage!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (cyclingStatusMessage != null && savedCyclingDevices.isEmpty()) {
                Text(
                    cyclingStatusMessage!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { startHeartRateScan() },
                    modifier = Modifier.weight(1f),
                    enabled = heartRateBle.bleHardwareAvailable
                ) {
                    Text("Scan HR")
                }
                Button(
                    onClick = { startCyclingScan() },
                    modifier = Modifier.weight(1f),
                    enabled = cyclingCscBle.bleHardwareAvailable
                ) {
                    Text("Scan CSC")
                }
            }
            Button(
                onClick = { startErgScan() },
                modifier = Modifier.fillMaxWidth(),
                enabled = concept2Ble.bleHardwareAvailable
            ) {
                Text("Scan Concept2 erg")
            }
            Text(
                "Concept2 monitors (PM5 on BikeErg, RowErg, SkiErg) stream live power, cadence, distance, and pace over their own Bluetooth protocol.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (ergStatusMessage != null && savedErgDevices.isEmpty()) {
                Text(
                    ergStatusMessage!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!heartRateBle.bleHardwareAvailable) {
                Text(
                    "This phone does not report Bluetooth Low Energy support.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }

    Spacer(Modifier.height(12.dp))

    SectionHeader(
        "Cycling wheel circumference",
        modifier = Modifier.padding(bottom = 8.dp)
    )
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                "Used to convert CSC wheel revolutions into bike speed and distance. A common road bike value is around 2105 mm.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = wheelCircumferenceDraft,
                onValueChange = { wheelCircumferenceDraft = it.filter { ch -> ch.isDigit() }.take(4) },
                label = { FieldLabel("Wheel circumference (mm)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = {
                    val mm = wheelCircumferenceDraft.toIntOrNull()?.coerceIn(500, 4000) ?: 2105
                    wheelCircumferenceDraft = mm.toString()
                    scope.launch { userPreferences.setCyclingWheelCircumferenceMm(mm) }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Save wheel size")
            }
        }
    }

    Spacer(Modifier.height(12.dp))

    SectionHeader(
        "Heart rate devices",
        modifier = Modifier.padding(bottom = 8.dp)
    )
    if (savedHeartRateDevices.isEmpty()) {
        ElevatedCard(
            modifier = Modifier.fillMaxWidth(),
            elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
        ) {
            Text(
                "No saved heart rate devices yet. Compatible chest straps and smartwatches that advertise the standard BLE heart rate service will appear here after you connect once.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(12.dp)
            )
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            savedHeartRateDevices.forEach { device ->
                SavedBluetoothDeviceCard(
                    device = device,
                    isPreferred = preferredHeartRateAddress == device.address,
                    isConnected = activeHeartRateAddress == device.address &&
                        heartRateConnectionState == HeartRateBleConnectionState.Connected,
                    isConnecting = activeHeartRateAddress == device.address &&
                        heartRateConnectionState == HeartRateBleConnectionState.Connecting,
                    statusMessage = heartRateStatusMessage,
                    onConnect = {
                        if (!heartRateBle.hasConnectPermission()) {
                            pendingHeartRateConnectDevice = device
                            pendingCyclingConnectDevice = null
                            pendingScanTarget = null
                            requestBlePermissions.launch(requiredBlePermissionsForHeartRate())
                        } else {
                            heartRateBle.connectToSavedDevice(device)
                        }
                    },
                    onDisconnect = { heartRateBle.disconnectUser() },
                    onForget = { heartRateBle.forgetSavedDevice(device.address) }
                )
            }
        }
    }

    Spacer(Modifier.height(12.dp))

    SectionHeader(
        "Cycling speed/cadence sensors",
        modifier = Modifier.padding(bottom = 8.dp)
    )
    if (savedCyclingDevices.isEmpty()) {
        ElevatedCard(
            modifier = Modifier.fillMaxWidth(),
            elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
        ) {
            Text(
                "No saved CSC sensors yet. Connect a standard Cycling Speed and Cadence sensor to use wheel speed, cadence, and sensor distance in cycling live workouts.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(12.dp)
            )
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            savedCyclingDevices.forEach { device ->
                SavedBluetoothDeviceCard(
                    device = device,
                    isPreferred = preferredCyclingAddress == device.address,
                    isConnected = activeCyclingAddress == device.address &&
                        cyclingConnectionState == CyclingCscBleConnectionState.Connected,
                    isConnecting = activeCyclingAddress == device.address &&
                        cyclingConnectionState == CyclingCscBleConnectionState.Connecting,
                    statusMessage = cyclingStatusMessage,
                    onConnect = {
                        if (!cyclingCscBle.hasConnectPermission()) {
                            pendingHeartRateConnectDevice = null
                            pendingCyclingConnectDevice = device
                            pendingScanTarget = null
                            requestBlePermissions.launch(requiredBlePermissionsForHeartRate())
                        } else {
                            cyclingCscBle.connectToSavedDevice(device)
                        }
                    },
                    onDisconnect = { cyclingCscBle.disconnectUser() },
                    onForget = { cyclingCscBle.forgetSavedDevice(device.address) }
                )
            }
        }
    }

    Spacer(Modifier.height(12.dp))

    SectionHeader(
        "Concept2 erg monitors",
        modifier = Modifier.padding(bottom = 8.dp)
    )
    if (savedErgDevices.isEmpty()) {
        ElevatedCard(
            modifier = Modifier.fillMaxWidth(),
            elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
        ) {
            Text(
                "No saved Concept2 monitors yet. Pair your BikeErg / RowErg / SkiErg PM5 once to capture power, cadence, and distance in live cycling workouts.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(12.dp)
            )
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            savedErgDevices.forEach { device ->
                SavedBluetoothDeviceCard(
                    device = device,
                    isPreferred = preferredErgAddress == device.address,
                    isConnected = activeErgAddress == device.address &&
                        ergConnectionState == Concept2BleConnectionState.Connected,
                    isConnecting = activeErgAddress == device.address &&
                        ergConnectionState == Concept2BleConnectionState.Connecting,
                    statusMessage = ergStatusMessage,
                    onConnect = {
                        if (!concept2Ble.hasConnectPermission()) {
                            pendingHeartRateConnectDevice = null
                            pendingCyclingConnectDevice = null
                            pendingErgConnectDevice = device
                            pendingScanTarget = null
                            requestBlePermissions.launch(requiredBlePermissionsForHeartRate())
                        } else {
                            concept2Ble.connectToSavedDevice(device)
                        }
                    },
                    onDisconnect = { concept2Ble.disconnectUser() },
                    onForget = { concept2Ble.forgetSavedDevice(device.address) }
                )
            }
        }
    }

    Spacer(Modifier.height(12.dp))
    FtmsMachinesSettingsSection()

    if (ergScanDialogOpen) {
        AlertDialog(
            onDismissRequest = {
                ergScanDialogOpen = false
                concept2Ble.stopScanInternal()
            },
            title = { Text("Select a Concept2 monitor") },
            text = {
                if (ergScanRows.isEmpty()) {
                    Text("No Concept2 monitors found yet. Wake the PM5 (press a button or start pedaling) so it advertises.")
                } else {
                    Column {
                        ergScanRows.forEachIndexed { index, row ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        ergScanDialogOpen = false
                                        concept2Ble.connectToScannedRow(row)
                                    }
                                    .padding(vertical = 10.dp)
                            ) {
                                Text(
                                    text = row.name?.takeIf { it.isNotBlank() } ?: "Concept2 monitor",
                                    style = MaterialTheme.typography.bodyLarge
                                )
                                Text(
                                    text = row.address,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (index < ergScanRows.lastIndex) {
                                HorizontalDivider()
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        ergScanDialogOpen = false
                        concept2Ble.stopScanInternal()
                    }
                ) { Text("Stop scanning") }
            }
        )
    }

    if (heartRateScanDialogOpen) {
        AlertDialog(
            onDismissRequest = {
                heartRateScanDialogOpen = false
                heartRateBle.stopScanInternal()
            },
            title = { Text(stringResource(R.string.hr_scan_dialog_title)) },
            text = {
                if (heartRateScanRows.isEmpty()) {
                    Text(stringResource(R.string.hr_scan_empty))
                } else {
                    Column {
                        heartRateScanRows.forEachIndexed { index, row ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        heartRateScanDialogOpen = false
                                        heartRateBle.connectToScannedRow(row)
                                    }
                                    .padding(vertical = 10.dp)
                            ) {
                                Text(
                                    text = row.name?.takeIf { it.isNotBlank() }
                                        ?: stringResource(R.string.hr_scan_unknown_name),
                                    style = MaterialTheme.typography.bodyLarge
                                )
                                Text(
                                    text = row.address,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (index < heartRateScanRows.lastIndex) {
                                HorizontalDivider()
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        heartRateScanDialogOpen = false
                        heartRateBle.stopScanInternal()
                    }
                ) { Text(stringResource(R.string.hr_scan_done)) }
            }
        )
    }

    if (cyclingScanDialogOpen) {
        AlertDialog(
            onDismissRequest = {
                cyclingScanDialogOpen = false
                cyclingCscBle.stopScanInternal()
            },
            title = { Text("Select a cycling sensor") },
            text = {
                if (cyclingScanRows.isEmpty()) {
                    Text("No CSC sensors found yet. Wake the sensor and spin the wheel or crank to advertise.")
                } else {
                    Column {
                        cyclingScanRows.forEachIndexed { index, row ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        cyclingScanDialogOpen = false
                                        cyclingCscBle.connectToScannedRow(row)
                                    }
                                    .padding(vertical = 10.dp)
                            ) {
                                Text(
                                    text = row.name?.takeIf { it.isNotBlank() } ?: "Cycling sensor",
                                    style = MaterialTheme.typography.bodyLarge
                                )
                                Text(
                                    text = row.address,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (index < cyclingScanRows.lastIndex) {
                                HorizontalDivider()
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        cyclingScanDialogOpen = false
                        cyclingCscBle.stopScanInternal()
                    }
                ) { Text("Stop scanning") }
            }
        )
    }
}

/** Smart trainers and treadmills on Bluetooth FTMS: scan, connect, forget. */
@Composable
private fun FtmsMachinesSettingsSection() {
    val ftms = LocalFtms.current
    val saved by ftms.savedDevices.collectAsState()
    val preferred by ftms.preferredDeviceAddress.collectAsState()
    val active by ftms.activeDeviceAddress.collectAsState()
    val connection by ftms.connectionState.collectAsState()
    val status by ftms.statusMessage.collectAsState()
    val scanRows by ftms.scanRows.collectAsState()
    var scanOpen by remember { mutableStateOf(false) }
    var pendingConnect by remember { mutableStateOf<SavedBluetoothDevice?>(null) }
    var pendingScan by remember { mutableStateOf(false) }
    val requestPermissions = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val device = pendingConnect
        val scan = pendingScan
        pendingConnect = null
        pendingScan = false
        when {
            device != null && ftms.hasConnectPermission() -> ftms.connectToSavedDevice(device)
            scan && ftms.hasScanPermission() && ftms.hasConnectPermission() -> {
                scanOpen = true
                ftms.startScanForMachines()
            }
        }
    }

    SectionHeader(
        "Smart trainers and treadmills",
        modifier = Modifier.padding(bottom = 8.dp)
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (saved.isEmpty()) {
            ElevatedCard(
                modifier = Modifier.fillMaxWidth(),
                elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
            ) {
                Text(
                    "No saved machines yet. Trainers and treadmills on the Bluetooth FTMS standard (Wahoo, Tacx, Zwift Hub, Elite, most newer treadmills) stream speed, power, cadence, incline and distance into indoor cardio on the workout screen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp)
                )
            }
        } else {
            saved.forEach { device ->
                SavedBluetoothDeviceCard(
                    device = device,
                    isPreferred = preferred == device.address,
                    isConnected = active == device.address && connection == FtmsBleConnectionState.Connected,
                    isConnecting = active == device.address && connection == FtmsBleConnectionState.Connecting,
                    statusMessage = status,
                    onConnect = {
                        if (!ftms.hasConnectPermission()) {
                            pendingConnect = device
                            pendingScan = false
                            requestPermissions.launch(requiredBlePermissionsForHeartRate())
                        } else {
                            ftms.connectToSavedDevice(device)
                        }
                    },
                    onDisconnect = { ftms.disconnectUser() },
                    onForget = { ftms.forgetSavedDevice(device.address) }
                )
            }
        }
        Button(
            onClick = {
                if (!ftms.hasScanPermission() || !ftms.hasConnectPermission()) {
                    pendingConnect = null
                    pendingScan = true
                    requestPermissions.launch(requiredBlePermissionsForHeartRate())
                } else {
                    scanOpen = true
                    ftms.startScanForMachines()
                }
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = ftms.bleHardwareAvailable
        ) {
            Text("Scan trainer or treadmill")
        }
        if (status != null && saved.isEmpty()) {
            Text(
                status!!,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    if (scanOpen) {
        FtmsScanDialog(
            scanRows = scanRows,
            scanning = connection == FtmsBleConnectionState.Scanning,
            onDismiss = {
                scanOpen = false
                ftms.stopScanInternal()
            },
            onSelect = { row ->
                scanOpen = false
                ftms.connectToScannedRow(row)
            },
        )
    }
}

@Composable
private fun SavedBluetoothDeviceCard(
    device: SavedBluetoothDevice,
    isPreferred: Boolean,
    isConnected: Boolean,
    isConnecting: Boolean,
    statusMessage: String?,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onForget: () -> Unit,
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                device.displayName(),
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                device.kind.displayLabel(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                device.address,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (isPreferred) {
                Text(
                    "Auto-connect device",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (isConnected) {
                Text(
                    "Connected now",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            } else if (isConnecting) {
                Text(
                    "Connecting…",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            } else if (isPreferred) {
                Text(
                    "ERV will try this device first next time the app starts.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if ((isConnected || isConnecting) && statusMessage != null) {
                Text(
                    statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (isConnected) {
                    OutlinedButton(
                        onClick = onDisconnect,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Disconnect")
                    }
                } else {
                    Button(
                        onClick = onConnect,
                        modifier = Modifier.weight(1f),
                        enabled = !isConnecting
                    ) {
                        Text(if (isConnecting) "Connecting…" else "Connect")
                    }
                }
                OutlinedButton(
                    onClick = onForget,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Forget")
                }
            }
        }
    }
}

@Composable
@Suppress("unused")
private fun MaxHeartRateZonesSectionLegacy(
    maxBpm: Int?,
    onSave: (Int?) -> Unit
) {
    var draft by remember(maxBpm) { mutableStateOf(maxBpm?.toString().orEmpty()) }
    SectionHeader(
        "Heart rate zones (BLE workouts)",
        modifier = Modifier.padding(bottom = 8.dp)
    )
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Optional max heart rate (90–230 bpm) for Z1–Z5 time charts after cardio or live lifts. Leave blank to assume 175 bpm.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = draft,
                onValueChange = { s -> draft = s.filter { ch -> ch.isDigit() }.take(3) },
                label = { FieldLabel("Max HR (bpm)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val v = draft.trim().toIntOrNull()
                        onSave(v?.takeIf { it in 90..230 })
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Save") }
                OutlinedButton(
                    onClick = {
                        draft = ""
                        onSave(null)
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Clear") }
            }
        }
    }
}

@Composable
private fun BodyWeightSection(
    value: String,
    unit: BodyWeightUnit,
    onSave: (String, BodyWeightUnit) -> Unit
) {
    var draft by remember(value) { mutableStateOf(value) }
    var draftUnit by remember(unit) { mutableStateOf(unit) }
    SectionHeader(
        "Body Weight (Calorie Calc)",
        modifier = Modifier.padding(bottom = 8.dp)
    )
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Optional. Used with MET estimates. Stored on device.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                label = { FieldLabel("Weight") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth()
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = draftUnit == BodyWeightUnit.LB,
                    onClick = { draftUnit = BodyWeightUnit.LB },
                    shape = SegmentedButtonDefaults.itemShape(0, 2)
                ) { Text("lb") }
                SegmentedButton(
                    selected = draftUnit == BodyWeightUnit.KG,
                    onClick = { draftUnit = BodyWeightUnit.KG },
                    shape = SegmentedButtonDefaults.itemShape(1, 2)
                ) { Text("kg") }
            }
            Button(
                onClick = { onSave(draft, draftUnit) },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Save weight") }
        }
    }
}

@Composable
private fun LiveWeightWorkoutSettingsSection(
    workoutBubbleEnabled: Boolean,
    notificationsEnabled: Boolean,
    onBubbleChange: (Boolean) -> Unit
) {
    val context = LocalContext.current
    SectionHeader(
        text = stringResource(R.string.settings_live_weight_workout_title),
        modifier = Modifier.padding(bottom = 8.dp)
    )
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                stringResource(R.string.settings_live_weight_workout_explanation),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            stringResource(R.string.settings_live_weight_workout_bubble_switch),
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            stringResource(R.string.settings_live_weight_workout_bubble_helper),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = workoutBubbleEnabled,
                        onCheckedChange = onBubbleChange
                    )
                }
            } else {
                Text(
                    stringResource(R.string.settings_live_weight_workout_bubble_unavailable),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!notificationsEnabled) {
                Text(
                    stringResource(R.string.settings_live_weight_workout_notifications_denied),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Text(
                    stringResource(R.string.settings_live_weight_system_bubbles_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(
                onClick = {
                    try {
                        context.startActivity(
                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                            }
                        )
                    } catch (_: Exception) {
                        // ignore
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.settings_open_erv_notification_settings))
            }
        }
    }
}

@Composable
private fun WeightTrainingLoadSection(
    unit: BodyWeightUnit,
    onUnitChange: (BodyWeightUnit) -> Unit
) {
    SectionHeader(
        "Weight Training Loads",
        modifier = Modifier.padding(bottom = 8.dp)
    )
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Units when logging sets and entering target loads in workout builders. Stored weights still sync in kg.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = unit == BodyWeightUnit.KG,
                    onClick = { onUnitChange(BodyWeightUnit.KG) },
                    shape = SegmentedButtonDefaults.itemShape(0, 2)
                ) { Text("Kilograms") }
                SegmentedButton(
                    selected = unit == BodyWeightUnit.LB,
                    onClick = { onUnitChange(BodyWeightUnit.LB) },
                    shape = SegmentedButtonDefaults.itemShape(1, 2)
                ) { Text("Pounds") }
            }
        }
    }
}

@Composable
private fun TemperatureUnitSection(
    unit: com.erv.app.data.TemperatureUnit,
    onUnitChange: (com.erv.app.data.TemperatureUnit) -> Unit
) {
    SectionHeader(
        "Temperature",
        modifier = Modifier.padding(bottom = 8.dp)
    )
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Sauna and cold plunge temperatures. Sessions you already logged keep the unit they were saved in.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = unit == com.erv.app.data.TemperatureUnit.FAHRENHEIT,
                    onClick = { onUnitChange(com.erv.app.data.TemperatureUnit.FAHRENHEIT) },
                    shape = SegmentedButtonDefaults.itemShape(0, 2)
                ) { Text("°F") }
                SegmentedButton(
                    selected = unit == com.erv.app.data.TemperatureUnit.CELSIUS,
                    onClick = { onUnitChange(com.erv.app.data.TemperatureUnit.CELSIUS) },
                    shape = SegmentedButtonDefaults.itemShape(1, 2)
                ) { Text("°C") }
            }
        }
    }
}

@Composable
private fun CardioDistanceSection(
    unit: CardioDistanceUnit,
    onUnitChange: (CardioDistanceUnit) -> Unit
) {
    SectionHeader(
        "Cardio Distance & Elevation",
        modifier = Modifier.padding(bottom = 8.dp)
    )
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Summaries, logs, workout forms, pace, and GPS elevation use this choice. Default is miles and feet; pick kilometers and meters if you prefer.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = unit == CardioDistanceUnit.MILES,
                    onClick = { onUnitChange(CardioDistanceUnit.MILES) },
                    shape = SegmentedButtonDefaults.itemShape(0, 2)
                ) { Text("Miles / ft") }
                SegmentedButton(
                    selected = unit == CardioDistanceUnit.KILOMETERS,
                    onClick = { onUnitChange(CardioDistanceUnit.KILOMETERS) },
                    shape = SegmentedButtonDefaults.itemShape(1, 2)
                ) { Text("Kilometers / m") }
            }
        }
    }
}

@Composable
private fun CardioGpsSettingsSection(
    enabled: Boolean,
    onChange: (Boolean) -> Unit
) {
    SectionHeader(
        text = stringResource(R.string.settings_cardio_gps_title),
        modifier = Modifier.padding(bottom = 8.dp)
    )
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SettingsCollapsibleHelp {
                Text(
                    stringResource(R.string.settings_cardio_gps_helper),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.settings_cardio_gps_switch),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                Switch(
                    checked = enabled,
                    onCheckedChange = onChange
                )
            }
        }
    }
}

@Composable
private fun CardioGpsRetentionSettingsSection(
    retainOnDevice: Boolean,
    onRetainChange: (Boolean) -> Unit
) {
    val context = LocalContext.current
    SectionHeader(
        text = stringResource(R.string.settings_cardio_gps_retention_title),
        modifier = Modifier.padding(bottom = 8.dp)
    )
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SettingsCollapsibleHelp {
                Text(
                    stringResource(R.string.settings_cardio_gps_retention_switch_helper),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    stringResource(R.string.settings_cardio_gps_retention_privacy),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FormSectionLabel(
                    text = stringResource(R.string.settings_cardio_gps_retention_storage_title),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    stringResource(R.string.settings_cardio_gps_retention_storage_intro),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    stringResource(R.string.settings_cardio_gps_retention_backup),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.settings_cardio_gps_retention_switch),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                Switch(
                    checked = retainOnDevice,
                    onCheckedChange = onRetainChange
                )
            }
        }
    }
}

@Composable
private fun CardioNostrRouteShareSection(
    uploadBackend: WorkoutMediaUploadBackend,
    onUploadBackendChange: (WorkoutMediaUploadBackend) -> Unit,
    attachRouteImage: Boolean,
    onAttachChange: (Boolean) -> Unit,
    nip96Draft: String,
    onNip96DraftChange: (String) -> Unit,
    onSaveNip96Origin: () -> Unit,
    blossomPublicDraft: String,
    onBlossomPublicDraftChange: (String) -> Unit,
    blossomPrivateDraft: String,
    onBlossomPrivateDraftChange: (String) -> Unit,
    onSaveBlossomServers: () -> Unit,
    relayPool: RelayPool?,
    dataRelayUrls: List<String>,
    blossomFetchPubkeyHex: String?,
    fetchScope: CoroutineScope,
    onUserMessage: (String) -> Unit,
    onApplyFetchedBlossomPublic: (String) -> Unit,
    onApplyDataRelayBlossom: (String) -> Unit
) {
    val context = LocalContext.current
    var fetchingBlossomServers by remember { mutableStateOf(false) }
    var blossomPickList by remember { mutableStateOf<List<String>?>(null) }
    SectionHeader(
        text = stringResource(R.string.settings_cardio_nostr_route_title),
        modifier = Modifier.padding(bottom = 8.dp)
    )
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        stringResource(R.string.settings_cardio_nostr_route_switch),
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        stringResource(R.string.settings_cardio_nostr_route_switch_helper),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = attachRouteImage,
                    onCheckedChange = onAttachChange
                )
            }
            FormSectionLabel(
                text = stringResource(R.string.settings_cardio_nostr_upload_type),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = uploadBackend == WorkoutMediaUploadBackend.NIP96,
                    onClick = { onUploadBackendChange(WorkoutMediaUploadBackend.NIP96) },
                    shape = SegmentedButtonDefaults.itemShape(0, 2)
                ) { Text(stringResource(R.string.settings_cardio_nostr_upload_nip96)) }
                SegmentedButton(
                    selected = uploadBackend == WorkoutMediaUploadBackend.BLOSSOM,
                    onClick = { onUploadBackendChange(WorkoutMediaUploadBackend.BLOSSOM) },
                    shape = SegmentedButtonDefaults.itemShape(1, 2)
                ) { Text(stringResource(R.string.settings_cardio_nostr_upload_blossom)) }
            }
            if (uploadBackend == WorkoutMediaUploadBackend.BLOSSOM) {
                Text(
                    stringResource(R.string.settings_cardio_nostr_fetch_blossom_helper),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = {
                        val derived = dataRelayUrls.firstNotNullOfOrNull(BlossomEndpoints::originFromRelayUrl)
                        if (derived == null) {
                            onUserMessage(context.getString(R.string.settings_cardio_nostr_use_data_relay_blossom_none))
                        } else {
                            onApplyDataRelayBlossom(derived)
                            onUserMessage(context.getString(R.string.settings_cardio_nostr_use_data_relay_blossom_applied))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = dataRelayUrls.isNotEmpty()
                ) {
                    Text(stringResource(R.string.settings_cardio_nostr_use_data_relay_blossom))
                }
                OutlinedButton(
                    onClick = {
                        fetchScope.launch {
                            fetchingBlossomServers = true
                            try {
                                val pk = blossomFetchPubkeyHex
                                if (pk == null) {
                                    onUserMessage(context.getString(R.string.settings_cardio_nostr_fetch_no_pubkey))
                                    return@launch
                                }
                                val pool = relayPool
                                if (pool == null) {
                                    onUserMessage(context.getString(R.string.settings_cardio_nostr_fetch_no_pool))
                                    return@launch
                                }
                                if (!pool.awaitAtLeastOneConnected(12_000)) {
                                    onUserMessage(context.getString(R.string.settings_cardio_nostr_fetch_no_relays))
                                    return@launch
                                }
                                val list = NipB7.fetchBlossomServersFromNetwork(pool, pk)
                                when {
                                    list.isEmpty() ->
                                        onUserMessage(context.getString(R.string.settings_cardio_nostr_fetch_blossom_none))
                                    list.size == 1 -> {
                                        val n = Nip96Uploader.normalizeMediaServerOrigin(list.first())
                                        onApplyFetchedBlossomPublic(n)
                                        onUserMessage(context.getString(R.string.settings_cardio_nostr_fetch_blossom_applied))
                                    }
                                    else -> blossomPickList = list
                                }
                            } finally {
                                fetchingBlossomServers = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !fetchingBlossomServers && relayPool != null && blossomFetchPubkeyHex != null
                ) {
                    Text(
                        if (fetchingBlossomServers) {
                            stringResource(R.string.settings_cardio_nostr_fetch_blossom_loading)
                        } else {
                            stringResource(R.string.settings_cardio_nostr_fetch_blossom)
                        }
                    )
                }
            }
            when (uploadBackend) {
                WorkoutMediaUploadBackend.NIP96 -> {
                    OutlinedTextField(
                        value = nip96Draft,
                        onValueChange = onNip96DraftChange,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.settings_cardio_nostr_server_label_nip96)) },
                        supportingText = {
                            Text(stringResource(R.string.settings_cardio_nostr_server_helper_nip96))
                        },
                        singleLine = true
                    )
                    TextButton(onClick = onSaveNip96Origin) {
                        Text(stringResource(R.string.settings_cardio_nostr_save_nip96_url))
                    }
                }
                WorkoutMediaUploadBackend.BLOSSOM -> {
                    OutlinedTextField(
                        value = blossomPublicDraft,
                        onValueChange = onBlossomPublicDraftChange,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.settings_cardio_nostr_blossom_public_label)) },
                        supportingText = {
                            Text(stringResource(R.string.settings_cardio_nostr_blossom_public_helper))
                        },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = blossomPrivateDraft,
                        onValueChange = onBlossomPrivateDraftChange,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.settings_cardio_nostr_blossom_private_label)) },
                        supportingText = {
                            Text(stringResource(R.string.settings_cardio_nostr_blossom_private_helper))
                        },
                        singleLine = true
                    )
                    TextButton(onClick = onSaveBlossomServers) {
                        Text(stringResource(R.string.settings_cardio_nostr_save_blossom_servers))
                    }
                }
            }
        }
    }
    val blossomPick = blossomPickList
    if (blossomPick != null) {
        AlertDialog(
            onDismissRequest = { blossomPickList = null },
            title = { Text(stringResource(R.string.settings_cardio_nostr_fetch_blossom_pick_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    blossomPick.forEach { url ->
                        TextButton(
                            onClick = {
                                val n = Nip96Uploader.normalizeMediaServerOrigin(url)
                                onApplyFetchedBlossomPublic(n)
                                blossomPickList = null
                                onUserMessage(context.getString(R.string.settings_cardio_nostr_fetch_blossom_applied))
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(url, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { blossomPickList = null }) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        )
    }
}

@Composable
private fun WellnessTimerSettingsSection(
    classic: Boolean,
    onClassicChange: (Boolean) -> Unit
) {
    Text(
        "Sauna, cold plunge and light therapy timers keep running with the screen off, show a " +
            "countdown on the lock screen with Pause and End and Save, and play the stretching " +
            "sound style when they finish.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 12.dp)
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text("Use the classic timer", style = MaterialTheme.typography.bodyLarge)
            Text(
                "The old in-screen timer: it stops if you leave the screen and Cancel saves nothing. " +
                    "Here so you can compare the two; it will be removed later.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = classic, onCheckedChange = onClassicChange)
    }
}

@Composable
private fun StretchSoundStyleSection(
    style: StretchSoundStyle,
    onStyleChange: (StretchSoundStyle) -> Unit
) {
    val context = LocalContext.current
    FormSectionLabel(
        text = "Sound style",
        modifier = Modifier.padding(bottom = 4.dp)
    )
    Text(
        "Plays when a stretch hold starts, a few seconds before it ends, and when it ends. Used by guided " +
            "routines and by stretches inside a workout. Tap a style to hear it.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 8.dp)
    )
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(vertical = 4.dp)) {
            StretchSoundStyle.entries.forEach { option ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = option == style,
                            role = Role.RadioButton,
                            onClick = {
                                onStyleChange(option)
                                previewStretchSoundStyle(context, option)
                            }
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    RadioButton(selected = option == style, onClick = null)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(stretchSoundStyleLabel(option), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stretchSoundStyleDescription(option),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

private fun stretchSoundStyleLabel(style: StretchSoundStyle): String = when (style) {
    StretchSoundStyle.SOFT_CHIME -> "Soft Chime"
    StretchSoundStyle.SINGING_BOWL -> "Singing Bowl"
    StretchSoundStyle.WOOD_BLOCK -> "Wood Block"
    StretchSoundStyle.CLASSIC -> "Classic Beeps"
    StretchSoundStyle.VIBRATE_ONLY -> "Vibrate Only"
}

private fun stretchSoundStyleDescription(style: StretchSoundStyle): String = when (style) {
    StretchSoundStyle.SOFT_CHIME -> "Light bell tones. The default."
    StretchSoundStyle.SINGING_BOWL -> "Low, long tones that fade slowly."
    StretchSoundStyle.WOOD_BLOCK -> "Short, quiet knocks."
    StretchSoundStyle.CLASSIC -> "The original beeps, with a five-second countdown."
    StretchSoundStyle.VIBRATE_ONLY -> "No sound, a gentle buzz."
}

/** Plays a style's start then end cue, so picking one lets you hear it. */
private fun previewStretchSoundStyle(context: android.content.Context, style: StretchSoundStyle) {
    StretchCuePlayer.play(context, style, StretchCue.HOLD_START)
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
        StretchCuePlayer.play(context, style, StretchCue.HOLD_END)
    }, if (style == StretchSoundStyle.SINGING_BOWL) 1_800L else 900L)
}

@Composable
private fun StretchGuidanceDetailSection(
    detail: StretchGuidanceDetail,
    onDetailChange: (StretchGuidanceDetail) -> Unit
) {
    FormSectionLabel(
        text = "Guidance detail",
        modifier = Modifier.padding(bottom = 4.dp)
    )
    Text(
        "How much the voice says about each stretch in a guided routine. The screen always shows the how-to.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 8.dp)
    )
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(vertical = 4.dp)) {
            StretchGuidanceDetail.entries.forEach { option ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = option == detail,
                            role = Role.RadioButton,
                            onClick = { onDetailChange(option) }
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    RadioButton(selected = option == detail, onClick = null)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            when (option) {
                                StretchGuidanceDetail.FULL -> "Full How-To"
                                StretchGuidanceDetail.FIRST_TIME -> "How-To Once"
                                StretchGuidanceDetail.NAMES_ONLY -> "Names Only"
                            },
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            when (option) {
                                StretchGuidanceDetail.FULL -> "Reads how to do every stretch."
                                StretchGuidanceDetail.FIRST_TIME -> "Reads the how-to the first time a stretch comes up, then just its name."
                                StretchGuidanceDetail.NAMES_ONLY -> "Just the name and side of each stretch."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StretchGuidedTtsVoiceSection(
    voice: StretchGuidedTtsVoice,
    onVoiceChange: (StretchGuidedTtsVoice) -> Unit
) {
    FormSectionLabel(
        text = stringResource(R.string.settings_stretch_guided_voice_title),
        modifier = Modifier.padding(bottom = 4.dp)
    )
    Text(
        stringResource(R.string.settings_stretch_guided_voice_helper),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 8.dp)
    )
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.Timer,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = when (voice) {
                        StretchGuidedTtsVoice.SYSTEM_DEFAULT ->
                            stringResource(R.string.settings_stretch_guided_voice_default)
                        StretchGuidedTtsVoice.PREFER_FEMALE ->
                            stringResource(R.string.settings_stretch_guided_voice_female)
                        StretchGuidedTtsVoice.PREFER_MALE ->
                            stringResource(R.string.settings_stretch_guided_voice_male)
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = voice == StretchGuidedTtsVoice.SYSTEM_DEFAULT,
                    onClick = { onVoiceChange(StretchGuidedTtsVoice.SYSTEM_DEFAULT) },
                    shape = SegmentedButtonDefaults.itemShape(0, 3)
                ) {
                    Text(stringResource(R.string.settings_stretch_guided_voice_default))
                }
                SegmentedButton(
                    selected = voice == StretchGuidedTtsVoice.PREFER_FEMALE,
                    onClick = { onVoiceChange(StretchGuidedTtsVoice.PREFER_FEMALE) },
                    shape = SegmentedButtonDefaults.itemShape(1, 3)
                ) {
                    Text(stringResource(R.string.settings_stretch_guided_voice_female))
                }
                SegmentedButton(
                    selected = voice == StretchGuidedTtsVoice.PREFER_MALE,
                    onClick = { onVoiceChange(StretchGuidedTtsVoice.PREFER_MALE) },
                    shape = SegmentedButtonDefaults.itemShape(2, 3)
                ) {
                    Text(stringResource(R.string.settings_stretch_guided_voice_male))
                }
            }
        }
    }
}

@Composable
private fun ThemeSection(
    themeMode: ThemeMode,
    onThemeChange: (ThemeMode) -> Unit
) {
    FormSectionLabel(
        "Theme",
        modifier = Modifier.padding(bottom = 4.dp)
    )
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.SettingsBrightness,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = when (themeMode) {
                        ThemeMode.LIGHT -> "Light"
                        ThemeMode.SYSTEM -> "System"
                        ThemeMode.DARK -> "Dark"
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = themeMode == ThemeMode.LIGHT,
                    onClick = { onThemeChange(ThemeMode.LIGHT) },
                    shape = SegmentedButtonDefaults.itemShape(0, 3)
                ) {
                    Icon(Icons.Default.LightMode, contentDescription = "Light theme")
                }
                SegmentedButton(
                    selected = themeMode == ThemeMode.SYSTEM,
                    onClick = { onThemeChange(ThemeMode.SYSTEM) },
                    shape = SegmentedButtonDefaults.itemShape(1, 3)
                ) {
                    Icon(Icons.Default.SettingsBrightness, contentDescription = "System theme")
                }
                SegmentedButton(
                    selected = themeMode == ThemeMode.DARK,
                    onClick = { onThemeChange(ThemeMode.DARK) },
                    shape = SegmentedButtonDefaults.itemShape(2, 3)
                ) {
                    Icon(Icons.Default.DarkMode, contentDescription = "Dark theme")
                }
            }
        }
    }
}

@Composable
private fun IdentitySection(
    keyManager: KeyManager,
    userPreferences: UserPreferences,
    relayPool: RelayPool?,
    signer: EventSigner?,
    amberHost: com.erv.app.nostr.AmberLauncherHost?,
    scope: CoroutineScope,
    onNostrChanged: () -> Unit,
    onShowMessage: (String) -> Unit,
    onLogout: () -> Unit
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    var copiedLabel by remember { mutableStateOf<String?>(null) }

    val pubkey = keyManager.publicKeyHex
    val nostrReady = pubkey != null && signer != null && relayPool != null

    val localName by userPreferences.localProfileDisplayName.collectAsState(initial = null)
    val localPic by userPreferences.localProfilePictureUrl.collectAsState(initial = null)
    val localBio by userPreferences.localProfileBio.collectAsState(initial = null)

    var localDraftName by remember { mutableStateOf("") }
    var localDraftPic by remember { mutableStateOf("") }
    var localDraftBio by remember { mutableStateOf("") }
    LaunchedEffect(localName, localPic, localBio) {
        localDraftName = localName.orEmpty()
        localDraftPic = localPic.orEmpty()
        localDraftBio = localBio.orEmpty()
    }

    val cachedProfile = remember(localName, localPic, localBio) {
        ProfileMetadata(
            picture = localPic.orEmpty().trim(),
            about = localBio.orEmpty(),
        ).withUnifiedDisplayName(localName.orEmpty().trim())
    }
    var metaOverride by remember(pubkey) { mutableStateOf<ProfileMetadata?>(null) }
    val meta = metaOverride ?: cachedProfile
    var loadingProfile by remember(pubkey, relayPool, signer) {
        mutableStateOf(false)
    }
    var publishing by remember { mutableStateOf(false) }

    LaunchedEffect(copiedLabel) {
        if (copiedLabel != null) {
            kotlinx.coroutines.delay(1500)
            copiedLabel = null
        }
    }

    SectionHeader(
        "Identity",
        modifier = Modifier.padding(bottom = 8.dp)
    )
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 4.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            val npub = keyManager.npub
            val hex = keyManager.publicKeyHex

            Text(
                text = "Public Key (npub)",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = if (copiedLabel == "npub") "Copied!" else npub ?: "Not logged in",
                style = MaterialTheme.typography.bodySmall,
                color = if (copiedLabel == "npub") MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .padding(bottom = 8.dp)
                    .then(
                        if (npub != null) Modifier.clickable {
                            clipboardManager.setText(AnnotatedString(npub))
                            copiedLabel = "npub"
                        } else Modifier
                    )
            )

            Text(
                text = "Public Key (hex)",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = if (copiedLabel == "hex") "Copied!" else hex ?: "Not logged in",
                style = MaterialTheme.typography.bodySmall,
                color = if (copiedLabel == "hex") MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .padding(bottom = 8.dp)
                    .then(
                        if (hex != null) Modifier.clickable {
                            clipboardManager.setText(AnnotatedString(hex))
                            copiedLabel = "hex"
                        } else Modifier
                    )
            )

            Text(
                text = "Login Method",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = keyManager.loginMethod ?: "None",
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "If you use a remote signer, that signer may be able to sign or decrypt on your behalf. Only connect signers you trust.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    Spacer(Modifier.height(16.dp))
    SectionHeader(
        text = stringResource(R.string.settings_identity_profile_title),
        modifier = Modifier.padding(bottom = 8.dp)
    )
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 4.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            if (nostrReady) {
                Text(
                    text = stringResource(R.string.settings_identity_profile_helper_nostr),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
                if (loadingProfile) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(bottom = 12.dp)
                ) {
                    ProfilePicturePreview(
                        url = meta.picture,
                        modifier = Modifier.size(72.dp)
                    )
                    FilledTonalButton(
                        onClick = {
                            scope.launch {
                                loadingProfile = true
                                try {
                                    relayPool!!.awaitAtLeastOneConnected(10_000)
                                    val remote = Nip01Metadata.fetchLatestFromNetwork(
                                        relayPool!!,
                                        pubkey!!,
                                        timeoutMs = 8000
                                    )
                                    if (remote != null && remote.hasPublicTextOrPicture()) {
                                        metaOverride = remote
                                        userPreferences.setLocalProfileDisplayName(remote.primaryLabel())
                                        userPreferences.setLocalProfilePictureUrl(remote.picture)
                                        userPreferences.setLocalProfileBio(remote.about)
                                        onShowMessage(context.getString(R.string.settings_identity_fetch_loaded))
                                    } else {
                                        onShowMessage(context.getString(R.string.settings_identity_fetch_none))
                                    }
                                } catch (_: Exception) {
                                    onShowMessage(context.getString(R.string.settings_identity_fetch_failed))
                                } finally {
                                    loadingProfile = false
                                }
                            }
                        },
                        enabled = !loadingProfile && !publishing
                    ) {
                        Text(stringResource(R.string.settings_identity_fetch_profile))
                    }
                }
                OutlinedTextField(
                    value = meta.primaryLabel(),
                    onValueChange = { metaOverride = meta.withUnifiedDisplayName(it) },
                    label = { Text(stringResource(R.string.settings_identity_display_name)) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !loadingProfile && !publishing,
                    singleLine = true
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = meta.picture,
                    onValueChange = { metaOverride = meta.copy(picture = it) },
                    label = { Text(stringResource(R.string.settings_identity_picture_url)) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !loadingProfile && !publishing,
                    singleLine = true
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = meta.about,
                    onValueChange = { metaOverride = meta.copy(about = it) },
                    label = { Text(stringResource(R.string.settings_identity_bio)) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !loadingProfile && !publishing,
                    minLines = 3
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        scope.launch {
                            publishing = true
                            try {
                                val metaOk = Nip01Metadata.publish(
                                    relayPool = relayPool!!,
                                    signer = signer!!,
                                    meta = meta,
                                    relayUrls = keyManager.relayUrlsForKind0Publish()
                                )
                                val nip65Ok = if (metaOk) {
                                    Nip65.publishRelayListIfAllowed(
                                        userPreferences,
                                        relayPool!!,
                                        signer!!,
                                        keyManager,
                                    )
                                } else {
                                    false
                                }
                                if (metaOk) {
                                    userPreferences.setLocalProfileDisplayName(meta.primaryLabel())
                                    userPreferences.setLocalProfilePictureUrl(meta.picture.trim())
                                    userPreferences.setLocalProfileBio(meta.about)
                                    onShowMessage(
                                        if (nip65Ok) {
                                            context.getString(R.string.settings_identity_saved_nostr)
                                        } else {
                                            context.getString(R.string.settings_identity_saved_nostr_relay_list_failed)
                                        }
                                    )
                                } else {
                                    onShowMessage(context.getString(R.string.settings_identity_publish_failed))
                                }
                            } catch (_: Exception) {
                                onShowMessage(context.getString(R.string.settings_identity_publish_failed))
                            } finally {
                                publishing = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !loadingProfile && !publishing
                ) {
                    Text(stringResource(R.string.settings_identity_save_nostr))
                }
            } else {
                Text(
                    text = stringResource(R.string.settings_identity_profile_helper_local),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
                ProfilePicturePreview(
                    url = localDraftPic,
                    modifier = Modifier
                        .size(72.dp)
                        .padding(bottom = 12.dp)
                )
                OutlinedTextField(
                    value = localDraftName,
                    onValueChange = { localDraftName = it },
                    label = { Text(stringResource(R.string.settings_identity_display_name)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = localDraftPic,
                    onValueChange = { localDraftPic = it },
                    label = { Text(stringResource(R.string.settings_identity_picture_url)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = localDraftBio,
                    onValueChange = { localDraftBio = it },
                    label = { Text(stringResource(R.string.settings_identity_bio)) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        scope.launch {
                            userPreferences.setLocalProfileDisplayName(localDraftName)
                            userPreferences.setLocalProfilePictureUrl(localDraftPic)
                            userPreferences.setLocalProfileBio(localDraftBio)
                            onShowMessage(context.getString(R.string.settings_identity_saved_local))
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.settings_identity_save_local))
                }
            }
        }
    }

    if (keyManager.isLoggedIn) {
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = onLogout,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Disconnect Nostr key")
        }
    } else {
        Spacer(Modifier.height(12.dp))
        OptionalNostrConnectCard(
            keyManager = keyManager,
            amberHost = amberHost,
            scope = scope,
            onConnected = {
                onNostrChanged()
                onShowMessage("Nostr key connected for optional public sharing.")
            },
        )
    }
}

@Composable
private fun OptionalNostrConnectCard(
    keyManager: KeyManager,
    amberHost: com.erv.app.nostr.AmberLauncherHost?,
    scope: CoroutineScope,
    onConnected: () -> Unit,
) {
    val context = LocalContext.current
    val amberAvailable = remember(amberHost) {
        amberHost != null && com.erv.app.nostr.AmberSigner.isAvailable(context)
    }
    var nsecInput by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    SectionHeader("Optional Nostr Key", modifier = Modifier.padding(bottom = 8.dp))
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                "You don't need a Nostr key to use ERV or sync with your StartOS server. " +
                    "Connect one here only if you want to share workouts publicly on Nostr. " +
                    "A signer app like Amber is recommended.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (amberAvailable && amberHost != null) {
                Button(
                    onClick = {
                        errorMessage = null
                        scope.launch {
                            try {
                                val (pubkey, packageName) =
                                    com.erv.app.nostr.AmberSigner.getPublicKey(amberHost)
                                keyManager.loginWithAmber(pubkey, packageName)
                                onConnected()
                            } catch (e: Exception) {
                                errorMessage = e.message ?: "Connection failed"
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Connect with Amber")
                }
            }
            OutlinedTextField(
                value = nsecInput,
                onValueChange = {
                    nsecInput = it
                    errorMessage = null
                },
                label = { FieldLabel("Private key (nsec or hex)") },
                singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(
                onClick = {
                    try {
                        keyManager.loginWithNsec(nsecInput.trim())
                        nsecInput = ""
                        errorMessage = null
                        onConnected()
                    } catch (e: Exception) {
                        errorMessage = e.message ?: "Invalid key"
                    }
                },
                enabled = nsecInput.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Connect key")
            }
            errorMessage?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
internal fun RelaySelfSignedTlsRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.settings_relays_trust_self_signed_switch),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(R.string.settings_relays_trust_self_signed_helper),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun ProfilePicturePreview(
    url: String,
    modifier: Modifier = Modifier
) {
    var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(url) {
        bitmap = null
        val u = url.trim()
        if (u.isEmpty()) return@LaunchedEffect
        bitmap = withContext(Dispatchers.IO) {
            try {
                URL(u).openConnection().apply {
                    connectTimeout = 12_000
                    readTimeout = 12_000
                }.getInputStream().use { stream ->
                    BitmapFactory.decodeStream(stream)?.asImageBitmap()
                }
            } catch (_: Exception) {
                null
            }
        }
    }
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Icon(
                imageVector = Icons.Default.Person,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(36.dp)
            )
        }
    }
}

@Composable
private fun RelayAddRow(
    suffix: String,
    onSuffixChange: (String) -> Unit,
    onAdd: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
    ) {
        OutlinedTextField(
            value = suffix,
            onValueChange = onSuffixChange,
            prefix = {
                Text(
                    text = WSS_PREFIX,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 8.dp)
                )
            },
            label = { FieldLabel("Add relay") },
            singleLine = true,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(8.dp))
        IconButton(
            onClick = onAdd,
            enabled = suffix.isNotBlank()
        ) {
            Icon(Icons.Default.Add, contentDescription = "Add relay")
        }
    }
}

@Composable
private fun RelayRow(
    url: String,
    connectionState: ConnectionState,
    isData: Boolean,
    isSocial: Boolean,
    onToggleData: (Boolean) -> Unit,
    onToggleSocial: (Boolean) -> Unit,
    onRemove: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RelayConnectionLed(connectionState = connectionState)
            Spacer(Modifier.width(8.dp))
            Text(
                text = url,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = "Remove relay",
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        when (connectionState) {
            is ConnectionState.Error -> {
                Text(
                    text = connectionState.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(start = 18.dp, top = 2.dp)
                )
            }
            else -> Unit
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(start = 18.dp, top = 2.dp, bottom = 4.dp)
        ) {
            FilterChip(
                selected = isData,
                onClick = { onToggleData(!isData) },
                label = { FieldLabel("Data", style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.height(28.dp)
            )
            FilterChip(
                selected = isSocial,
                onClick = { onToggleSocial(!isSocial) },
                label = { FieldLabel("Social", style = MaterialTheme.typography.labelSmall) },
                modifier = Modifier.height(28.dp)
            )
        }
    }
}

@Composable
private fun RelayConnectionLed(connectionState: ConnectionState) {
    val (color, desc) = when (connectionState) {
        is ConnectionState.Connected, is ConnectionState.Authenticated -> Color(0xFF4CAF50) to "Connected"
        is ConnectionState.Connecting -> MaterialTheme.colorScheme.tertiary to "Connecting"
        is ConnectionState.Error, is ConnectionState.Disconnected -> Color(0xFFE53935) to "Disconnected"
    }
    Box(
        modifier = Modifier
            .size(10.dp)
            .background(color, CircleShape)
            .semantics { contentDescription = desc }
    )
}

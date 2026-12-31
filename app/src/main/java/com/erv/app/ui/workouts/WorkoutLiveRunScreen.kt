package com.erv.app.ui.workouts

import com.erv.app.weighttraining.formatValue
import com.erv.app.weighttraining.allDatedWorkouts
import com.erv.app.weighttraining.WeightWorkoutSource
import com.erv.app.weighttraining.WeightWorkoutSession
import com.erv.app.weighttraining.WeightRecords
import com.erv.app.weighttraining.WeightNewRecord
import kotlin.math.roundToInt
import com.erv.app.workouts.WorkoutCardioPrescription
import com.erv.app.data.coachTargetActionLabel
import com.erv.app.data.newestCoachReview
import com.erv.app.workouts.WorkoutCoachTargetMatch
import com.erv.app.workouts.canApplySessionCoachTargetSetCount
import com.erv.app.workouts.matchWorkoutCoachTarget
import com.erv.app.workouts.supportsCoachTargetWeight
import androidx.activity.compose.BackHandler
import com.erv.app.cardio.CardioGpsSplits
import com.erv.app.cardio.formatCardioElapsedClock
import com.erv.app.data.CardioLiveSplitMode
import com.erv.app.workouts.activeSessionPause
import com.erv.app.workouts.sessionStepElapsedSeconds
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.material3.Switch
import com.erv.app.cardio.CardioGpsMath
import com.erv.app.cardio.CardioGpsPoint
import com.erv.app.cardio.CardioGpsRecordingHub
import com.erv.app.cardio.formatCardioAveragePace
import com.erv.app.workouts.WorkoutSessionGps
import com.erv.app.ui.components.FieldLabel
import com.erv.app.ui.theme.ervTopAppBarColors
import com.erv.app.ui.theme.ervSessionTopAppBarColors
import com.erv.app.cardio.GPS_LIVE_LOG
import com.erv.app.hr.HeartRateRecording
import com.erv.app.local.ErvData
import com.erv.app.hr.HeartRatePill
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Power
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.runtime.saveable.rememberSaveable
import com.erv.app.cardio.CardioHrScaffolding
import com.erv.app.ui.media.WorkoutMediaControlPanel
import com.erv.app.ui.components.FormSectionLabel
import com.erv.app.ui.components.FormSectionLabelSmall
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.erv.app.R
import com.erv.app.ui.components.WorkoutKind1SharePreviewDialog
import com.erv.app.hr.HeartRateBleViewModel
import com.erv.app.hr.LocalHeartRateBle
import com.erv.app.ui.theme.ErvSessionRed
import com.erv.app.ui.weighttraining.WeightWorkoutSummaryFullScreen
import com.erv.app.ui.theme.ErvDarkTherapyRedDark
import com.erv.app.ui.theme.ErvDarkTherapyRedGlow
import com.erv.app.ui.theme.ErvDarkTherapyRedMid
import com.erv.app.ui.theme.ErvLightTherapyRedDark
import com.erv.app.ui.theme.ErvLightTherapyRedGlow
import com.erv.app.ui.theme.ErvLightTherapyRedMid
import com.erv.app.ui.weighttraining.WeightExerciseStatsSheet
import com.erv.app.ui.weighttraining.WeightLiveWorkoutFgsDisclosureDialog
import com.erv.app.ui.weighttraining.WeightLiveWorkoutViewModel
import com.erv.app.weighttraining.WeightLibraryState
import com.erv.app.weighttraining.historyForExercise
import com.erv.app.ui.weighttraining.PlateCalculatorUiState
import com.erv.app.ui.weighttraining.WeightHiitIntervalTimerOverlay
import com.erv.app.ui.weighttraining.WeightTimedSetTimerOverlay
import com.erv.app.weighttraining.PlateLoadingStyle
import com.erv.app.weighttraining.WeightExercise
import com.erv.app.weighttraining.WeightHiitIntervalPlan
import com.erv.app.weighttraining.WeightSet
import com.erv.app.weighttraining.WeightSetLoggingStyle
import com.erv.app.weighttraining.defaultBarForExercise
import com.erv.app.weighttraining.displayLabel
import com.erv.app.weighttraining.isWarmup
import com.erv.app.weighttraining.nominalWeightToKg
import com.erv.app.weighttraining.plateCalculatorBars
import com.erv.app.weighttraining.plateCalculatorPlates
import com.erv.app.weighttraining.plateLoading
import com.erv.app.weighttraining.setLoggingStyle
import com.erv.app.weighttraining.usesTimedHoldCountdownBeeps
import com.erv.app.workouts.DEFAULT_TIMED_PREP_SECONDS
import com.erv.app.workouts.canLogSessionHiitBlock
import com.erv.app.workouts.Workout
import com.erv.app.workouts.WorkoutActiveRun
import com.erv.app.workouts.WorkoutItem
import com.erv.app.workouts.nextAlternativeChoiceIndex
import com.erv.app.workouts.WorkoutRepository
import com.erv.app.workouts.WorkoutRunEngine
import com.erv.app.workouts.WorkoutRunPosition
import com.erv.app.workouts.WorkoutSegment
import com.erv.app.workouts.WorkoutSegmentKind
import com.erv.app.workouts.displayExerciseName
import com.erv.app.workouts.displaySummary
import com.erv.app.workouts.isFreshWithNothingLogged
import com.erv.app.workouts.isStarted
import com.erv.app.workouts.nowWorkoutEpochSeconds
import com.erv.app.weighttraining.RestTimerAlarm
import com.erv.app.weighttraining.restEndCueIsFresh
import com.erv.app.weighttraining.restSecondsRemaining
import com.erv.app.ui.media.playHiitWorkSegmentEndCue
import com.erv.app.ui.media.StretchCuePlayer
import com.erv.app.data.StretchSoundStyle
import com.erv.app.stretching.StretchCue
import com.erv.app.ui.stretching.GuidedStretchController
import com.erv.app.ui.stretching.GuidedStretchWorkoutOwner
import com.erv.app.ui.stretching.StretchGuidedSessionOverlay
import com.erv.app.workouts.guidedStretchBlock
import com.erv.app.stretching.stretchCueForSecondLeft
import com.erv.app.ui.media.playHiitWorkCountdownTickCue
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import com.erv.app.cardio.CardioBuiltinActivity
import com.erv.app.cardio.CardioMetEstimator
import com.erv.app.stretching.StretchingSync
import com.erv.app.cardio.CardioDistanceUnit
import com.erv.app.cardio.CardioLibraryState
import com.erv.app.cardio.CardioNewRecord
import com.erv.app.cardio.CardioRecords
import com.erv.app.cardio.allDatedSessions
import com.erv.app.cardio.formatValue
import com.erv.app.cardio.CardioRepository
import com.erv.app.cardio.formatCardioAveragePaceForSession
import com.erv.app.cardio.formatCardioDistanceFromMeters
import com.erv.app.cardio.CardioActivitySnapshot
import com.erv.app.cardio.isCyclingActivity
import com.erv.app.cardio.isErgMonitorActivity
import com.erv.app.cardio.CardioErgMetrics
import com.erv.app.cycling.Concept2BleConnectionState
import com.erv.app.cycling.Concept2Pm5BleViewModel
import com.erv.app.cycling.CyclingCscBleConnectionState
import com.erv.app.cycling.CyclingCscBleViewModel
import com.erv.app.cycling.FtmsBleConnectionState
import com.erv.app.cycling.FtmsBleViewModel
import com.erv.app.cycling.LocalConcept2Pm
import com.erv.app.cycling.LocalCyclingCsc
import com.erv.app.cycling.LocalFtms
import com.erv.app.cardio.resolveSnapshot
import com.erv.app.data.BodyWeightUnit
import com.erv.app.data.UserPreferences
import com.erv.app.data.WeightLiveRestTimerMode
import com.erv.app.programs.encodeStretchLaunch
import com.erv.app.hr.HeartRateSessionAnalyticsSection
import com.erv.app.hr.HeartRateZoneInputs
import com.erv.app.hr.heartRateWithinZoneFraction
import com.erv.app.hr.heartRateZoneIndex
import com.erv.app.hr.resolvedMaxHrForZones
import com.erv.app.stretching.StretchingRepository
import com.erv.app.ui.cardio.CardioBikeErgConnectInlineSection
import com.erv.app.ui.cardio.SessionFtmsConnectPanel
import com.erv.app.ui.cardio.CardioLiveWorkoutViewModel
import com.erv.app.ui.cardio.CardioWorkoutSummaryFullScreen
import com.erv.app.ui.cardio.supportsBikeErgSensorConnect
import com.erv.app.weighttraining.WeightEquipment
import com.erv.app.weighttraining.WeightRepository
import com.erv.app.weighttraining.formatHiitBlockSummaryLine
import com.erv.app.weighttraining.formatSetSummaryLine
import com.erv.app.weighttraining.totalSetCount
import com.erv.app.weighttraining.totalVolumeLoadTimesReps
import com.erv.app.weighttraining.weightLoadUnitSuffix
import com.erv.app.nostr.EventSigner
import com.erv.app.nostr.LocalKeyManager
import com.erv.app.nostr.RelayPool
import com.erv.app.nostr.buildWorkoutShareHashtagContentLineFromTopics
import com.erv.app.nostr.workoutShareBaseTopicTags
import com.erv.app.workouts.ComposedWorkoutHrSection
import com.erv.app.workouts.ComposedWorkoutHrSummary
import com.erv.app.workouts.summaryLabel
import com.erv.app.workouts.attachComposedWorkoutHeartRateToLinkedLogs
import com.erv.app.workouts.backupComposedWorkoutSessionMedia
import com.erv.app.workouts.buildComposedWorkoutHrSummary
import com.erv.app.workouts.buildComposedWorkoutKind1Draft
import com.erv.app.workouts.publishComposedWorkoutNote
import com.erv.app.workouts.resolveCardioLaunch
import com.erv.app.workouts.resolveStretchLaunch
import com.erv.app.workouts.weightItems
import com.erv.app.workouts.WorkoutSync
import com.erv.app.workouts.WorkoutTargetWeightChange
import com.erv.app.workouts.withTodaysWeights
import com.erv.app.weighttraining.formatWeightLoadNumber
import com.erv.app.weighttraining.WeightCalorieEstimator
import com.erv.app.workouts.WorkoutSessionEngine
import com.erv.app.workouts.WorkoutSessionEvent
import com.erv.app.workouts.WorkoutSessionNames
import com.erv.app.workouts.WorkoutSessionNotifier
import com.erv.app.workouts.WorkoutSessionPlan
import com.erv.app.workouts.WorkoutSessionRestKind
import com.erv.app.workouts.WorkoutSessionState
import com.erv.app.workouts.WorkoutSessionStep
import com.erv.app.workouts.WorkoutStepOutcome
import com.erv.app.workouts.displayTitle
import com.erv.app.workouts.isSessionComplete
import com.erv.app.workouts.sessionCountdownEndsAtEpochSeconds
import com.erv.app.workouts.attachSectionHeartRateToLiftLogs
import com.erv.app.workouts.canAddSessionSet
import com.erv.app.workouts.canAddSessionWarmups
import com.erv.app.workouts.defaultBarWeightKg
import com.erv.app.workouts.countdownSeconds
import com.erv.app.workouts.cardioSessionFor
import androidx.compose.runtime.rememberUpdatedState
import com.erv.app.workouts.WorkoutTargetWatcher
import com.erv.app.workouts.WorkoutTargetBand
import com.erv.app.workouts.WorkoutCardioGraphics
import com.erv.app.workouts.WorkoutPaceGoals
import com.erv.app.workouts.WorkoutSessionTargets
import com.erv.app.workouts.WorkoutSessionCardioCues
import com.erv.app.workouts.sessionCardioItemElapsedSeconds
import com.erv.app.workouts.sessionLapSplits
import com.erv.app.workouts.sessionLapsFor
import com.erv.app.cardio.CardioModality
import com.erv.app.workouts.standaloneCardioDraftFor
import com.erv.app.workouts.isSessionCardioActivity
import com.erv.app.workouts.linkFor
import com.erv.app.workouts.sessionCardioItemsToLog
import com.erv.app.workouts.sessionStretchSectionsToLog
import com.erv.app.workouts.canRemoveSessionSet
import com.erv.app.workouts.canRemoveSessionSetAt
import com.erv.app.workouts.isSessionWaitingForMore
import com.erv.app.workouts.isStandaloneWorkoutId
import com.erv.app.workouts.WorkoutSessionRestMode
import com.erv.app.workouts.WorkoutSessionRestOptions
import com.erv.app.workouts.sessionExerciseFor
import com.erv.app.workouts.sessionHasNothingDone
import com.erv.app.workouts.sessionItemKey
import com.erv.app.workouts.sessionLiftSectionsToLog
import com.erv.app.workouts.sessionPlan
import com.erv.app.workouts.sessionProgressLabel
import com.erv.app.workouts.sessionUpNextLabel
import com.erv.app.workouts.sessionFocusLiftIndex
import com.erv.app.workouts.weightSessionFor
import com.erv.app.workouts.WorkoutSessionAddition
import com.erv.app.workouts.adjustedWorkout
import com.erv.app.workouts.canMoveSessionItem
import com.erv.app.workouts.canMoveSessionSection
import com.erv.app.workouts.canRemoveSessionItem
import com.erv.app.workouts.canRewindSessionTo
import com.erv.app.workouts.describeAdjustmentsFrom
import com.erv.app.workouts.endingEarlyWithRunningTimedStep
import com.erv.app.workouts.hasActiveRunningTimedStep
import com.erv.app.workouts.sessionProgressFraction
import com.erv.app.cardio.cardioBuiltinActivitiesForUserSelection
import com.erv.app.ui.weighttraining.WeightPickExerciseDialog
import com.erv.app.ui.weighttraining.WeightExerciseEditorDialog
import com.erv.app.weighttraining.WeightSync
import com.erv.app.weighttraining.recentExerciseIds
import java.time.LocalDate
import androidx.compose.foundation.isSystemInDarkTheme
import com.erv.app.workouts.WorkoutLoggedItemKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkoutLiveRunScreen(
    workoutId: String,
    repository: WorkoutRepository,
    cardioRepository: CardioRepository,
    weightRepository: WeightRepository,
    stretchingRepository: StretchingRepository,
    activeRun: WorkoutActiveRun?,
    /** A started run of a different workout; this screen must not replace it without asking. */
    otherRunInProgress: WorkoutActiveRun? = null,
    workout: Workout?,
    weightState: WeightLibraryState,
    cardioState: CardioLibraryState,
    userPreferences: UserPreferences,
    weightLiveWorkoutViewModel: WeightLiveWorkoutViewModel,
    cardioLiveWorkoutViewModel: CardioLiveWorkoutViewModel,
    workoutSummaryViewModel: WorkoutSummaryViewModel,
    relayPool: RelayPool? = null,
    signer: EventSigner? = null,
    onBack: () -> Unit,
    /** Open the run screen of the workout already in progress. */
    onResumeOtherRun: (String) -> Unit = {},
    onOpenWeightCategory: () -> Unit,
    /** Opens the weight log, from a Quick Start workout's summary. */
    onOpenWeightLog: () -> Unit = onOpenWeightCategory,
    onOpenCardioCategory: () -> Unit,
    onOpenStretchCategory: () -> Unit,
    /** Opens Stretching with Build For Today, from the finish summary. */
    onStretchForToday: () -> Unit = onOpenStretchCategory,
    /** Opens an exercise's full stats page; the run keeps going underneath. */
    onOpenExerciseDetail: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val appContext = LocalContext.current.applicationContext
    // A standalone workout's only copy is its run, which is cleared when the athlete is done:
    // hold the last one seen so the summary and its last frame still have a workout.
    val lastWorkout = remember(workoutId) { mutableStateOf(workout) }
    SideEffect { if (workout != null) lastWorkout.value = workout }
    @Suppress("NAME_SHADOWING")
    val workout = workout ?: lastWorkout.value
    val isStandalone = isStandaloneWorkoutId(workoutId)
    val heartRateBle = LocalHeartRateBle.current
    val snackbarHostState = remember { SnackbarHostState() }
    val fgsDisclosureSeen by userPreferences.weightLiveWorkoutFgsDisclosureSeen.collectAsState(initial = false)
    val heartRateZoneInputs by userPreferences.heartRateZoneInputs.collectAsState(initial = HeartRateZoneInputs())
    val loadUnit by userPreferences.weightTrainingLoadUnit.collectAsState(initial = BodyWeightUnit.LB)
    val distanceUnit by userPreferences.cardioDistanceUnit.collectAsState(initial = CardioDistanceUnit.MILES)
    val fallbackBodyWeightKg by userPreferences.fallbackBodyWeightKg.collectAsState(initial = null)
    // Rest timer: null until the settings load, so a run never starts on a guessed setting.
    val restTimerMode by userPreferences.workoutSessionRestTimerMode.collectAsState(initial = null)
    val restTimerSeconds by userPreferences.weightLiveRestTimerSeconds.collectAsState(initial = null)
    val restCountdownSound by userPreferences.weightLiveRestTimerCountdownSoundEnabled.collectAsState(initial = true)
    val restEndSound by userPreferences.weightLiveRestTimerEndSoundEnabled.collectAsState(initial = true)
    // Picking an RPE logs the set and starts the rest; off, each set has a check button instead.
    val rpeLogsSet by userPreferences.workoutSessionRpeLogsSet.collectAsState(initial = true)
    var showRestSettings by remember { mutableStateOf(false) }
    var confirmFinish by remember { mutableStateOf(false) }
    var lastSessionId by rememberSaveable(workoutId) { mutableStateOf<String?>(null) }
    SideEffect { activeRun?.sessionId?.let { lastSessionId = it } }
    val summaryKey = activeRun?.sessionId ?: lastSessionId
    val pendingSummary by workoutSummaryViewModel.pendingSummary.collectAsState()
    val composedSummary = (pendingSummary as? PendingWorkoutSummary.Composed)
        ?.takeIf { it.sessionId == summaryKey }?.summary
    // A Quick Start workout that was only lifting finishes on the weight screen's summary.
    val weightSummary = (pendingSummary as? PendingWorkoutSummary.Weight)
        ?.takeIf { it.fromWorkoutRun && it.key == summaryKey }
    // One started from Cardio finishes on the cardio summary: pace, splits, heart rate, route.
    val cardioSummary = (pendingSummary as? PendingWorkoutSummary.Cardio)
        ?.takeIf { it.fromWorkoutRun && it.key == summaryKey }
    var finalizingSessionId by remember { mutableStateOf<String?>(null) }
    var finishingRun by remember { mutableStateOf(false) }
    // Set if building the finish summary failed, so the screen offers a way out instead.
    var finalizeFailed by remember { mutableStateOf(false) }
    var showTopOverflowMenu by remember { mutableStateOf(false) }
    var undoSnackbarJob by remember { mutableStateOf<Job?>(null) }
    var historyFor by remember { mutableStateOf<Pair<String, String>?>(null) }
    // Label of the item the athlete asked to skip; non-null while the confirmation dialog is up.
    var pendingSkipLabel by remember { mutableStateOf<String?>(null) }
    var showLeaveDialog by remember { mutableStateOf(false) }
    // Storyboard item (segment id to item id) being swapped, or picked from the whole library.
    var swapItem by remember { mutableStateOf<Pair<String, String>?>(null) }
    // The full-screen hold timer for a timed set, and the interval timer, while one is open.
    var holdTimer by remember { mutableStateOf<SessionHoldTimer?>(null) }
    var intervalTimer by remember { mutableStateOf<SessionIntervalTimer?>(null) }
    val ownedEquipment by userPreferences.ownedEquipment.collectAsState(initial = emptyList())
    val plateBarByExercise by userPreferences.plateBarByExercise.collectAsState(initial = emptyMap())
    val plateBars = remember(ownedEquipment, loadUnit) { plateCalculatorBars(ownedEquipment, loadUnit) }
    val platePlates = remember(ownedEquipment, loadUnit) { plateCalculatorPlates(ownedEquipment, loadUnit) }

    /** Plates per side for a plate-loaded lift, as the weight screen shows them; null otherwise. */
    fun plateCalculatorFor(exercise: WeightExercise?): PlateCalculatorUiState? {
        if (exercise == null) return null
        val loading = exercise.plateLoading() ?: return null
        if (loading == PlateLoadingStyle.NONE) return null
        val bar = defaultBarForExercise(exercise.name, plateBars.bars, plateBarByExercise[exercise.id]) ?: return null
        return PlateCalculatorUiState(
            loading = loading,
            bars = plateBars.bars,
            selectedBar = bar,
            plates = platePlates.plates,
            assumedInventory = plateBars.assumed || platePlates.assumed,
            onSelectBar = { barId -> scope.launch { userPreferences.setPlateBarForExercise(exercise.id, barId) } },
        )
    }
    var swapFromLibrary by remember { mutableStateOf<Pair<String, String>?>(null) }
    var addKind by remember { mutableStateOf<WorkoutSessionAddKind?>(null) }
    // Name typed in the picker for a new exercise, and the item it swaps in for (null: add it).
    var createExercise by remember { mutableStateOf<Pair<String, Pair<String, String>?>?>(null) }
    // Segment id, item id and name of the item the athlete asked to remove.
    var removeTarget by remember { mutableStateOf<Triple<String, String, String>?>(null) }
    var editingSet by remember { mutableStateOf<WorkoutSessionLoggedSet?>(null) }
    var disclosureDismissed by remember { mutableStateOf(false) }
    // The music bar under the workout, from the top bar's note button (as on the old weight screen).
    var mediaControlsShown by rememberSaveable { mutableStateOf(false) }
    // One section is logged at a time, so two quick taps can't save it twice.
    val liftLogMutex = remember { Mutex() }

    val plan = remember(activeRun?.sessionId, activeRun?.workoutSnapshot, activeRun?.sessionRestOptions) { activeRun?.sessionPlan() }
    val session = activeRun?.session
    val currentStep = if (plan != null && session != null) WorkoutSessionEngine.currentStep(plan, session) else null
    // The lift set whose exercise is on screen; during a rest, the one just done.
    val focusLiftIndex = if (plan != null) activeRun?.sessionFocusLiftIndex(plan) else null
    // Every exercise of today's run in order, so the lifting card can page back to a finished
    // one (or ahead) to look at or fix its sets.
    val liftItemKeys = remember(plan) {
        plan?.steps.orEmpty()
            .filterIsInstance<WorkoutSessionStep.LiftSet>()
            .map { it.segmentId to it.itemId }
            .distinct()
    }
    val liftItemKeySet = remember(liftItemKeys) { liftItemKeys.toSet() }
    val exercisesById = remember(weightState.exercises) {
        weightState.exercises.associateBy { it.id }
    }
    val stretchCatalogById = remember(stretchingRepository.catalog) {
        stretchingRepository.catalog.associateBy { it.id }
    }
    val focusLiftKey = (focusLiftIndex?.let { plan?.steps?.getOrNull(it) } as? WorkoutSessionStep.LiftSet)
        ?.let { it.segmentId to it.itemId }
    var viewedLiftKey by remember { mutableStateOf<Pair<String, String>?>(null) }
    // Moving on to another exercise brings the card back to it.
    LaunchedEffect(focusLiftKey) { viewedLiftKey = null }
    val shownLiftKey = viewedLiftKey?.takeIf { it in liftItemKeySet } ?: focusLiftKey
    val runListState = rememberLazyListState()

    val runKeyManager = LocalKeyManager.current
    val concept2Ble = LocalConcept2Pm.current
    val cyclingCscBle = LocalCyclingCsc.current
    val ftmsBle = LocalFtms.current

    val splitMode by userPreferences.cardioLiveSplitMode.collectAsState(initial = CardioLiveSplitMode.OFF)
    val autoSplitQuarterMiles by userPreferences.cardioLiveAutoSplitQuarterMiles.collectAsState(initial = 4)
    // Splits on this screen come from the route: one per split distance, unless splits are Off.
    val sessionSplitMeters = if (splitMode == CardioLiveSplitMode.OFF) {
        null
    } else {
        CardioGpsSplits.splitMeters(autoSplitQuarterMiles, distanceUnit)
    }

    suspend fun saveFinishedSections(taken: MutableList<() -> Unit>, afterwards: MutableList<() -> Unit>) {
        val run = repository.currentState().activeRun?.takeIf { it.workoutId == workoutId } ?: return
        // After a restart the recording may not have been picked up again yet.
        heartRateBle.beginWorkoutRecording("run:${run.sessionId}")
        val runPlan = run.sessionPlan()
        for (item in run.sessionCardioItemsToLog(runPlan)) {
            val today = LocalDate.now()
            val cardioLibrary = cardioRepository.currentState()
            // The route recorded on this screen for the item, if any (also after a restart).
            val gpsPoints = WorkoutSessionGps.take(
                appContext,
                WorkoutSessionGps.keyFor(run.sessionId, item.segmentId, item.itemId),
            )
            val routed = run.cardioSessionFor(item, cardioLibrary, gpsPoints) ?: continue
            val splitMeters = sessionSplitMeters
            // Laps tapped on the item are its splits; otherwise one per split distance on the route.
            val laps = run.sessionLapsFor(item.segmentId, item.itemId)
            val base = if (laps.isNotEmpty()) {
                routed.copy(splits = sessionLapSplits(laps, item.elapsedSeconds, item.finishedAtEpochSeconds, gpsPoints))
            } else if (splitMeters != null && gpsPoints.size >= 2) {
                routed.copy(splits = CardioGpsSplits.fromTrack(gpsPoints, splitMeters))
            } else {
                routed
            }
            // The per-item heart rate and sensor totals began when the item's first leg started.
            // Take both erg and cycling summaries to clear their buffers; prefer the erg's, as the
            // cardio screen does.
            val ergSummary = if (base.activity.isErgMonitorActivity()) concept2Ble.takeWorkoutSummary() else null
            val cscSummary = if (base.activity.isCyclingActivity()) cyclingCscBle.takeWorkoutSummary() else null
            val cscDistance = cscSummary?.distanceMeters
            // A smart trainer or treadmill (FTMS) comes next: its distance beats a wheel sensor's,
            // and indoors it is the only distance there is.
            val ftmsSummary = ftmsBle.takeWorkoutSummary()
            taken += {
                concept2Ble.giveBack(ergSummary)
                cyclingCscBle.giveBack(cscSummary)
                ftmsBle.giveBack(ftmsSummary)
            }
            val withSensors = base.copy(
                distanceMeters = ergSummary?.distanceMeters
                    ?: ftmsSummary?.distanceMeters?.takeIf { gpsPoints.size < 2 }
                    ?: cscDistance
                    ?: base.distanceMeters,
                erg = ergSummary?.let { summary ->
                    CardioErgMetrics(
                        avgPowerWatts = summary.avgPowerWatts,
                        maxPowerWatts = summary.maxPowerWatts,
                        avgCadenceRpm = summary.avgCadenceRpm,
                        maxCadenceRpm = summary.maxCadenceRpm,
                    )
                } ?: ftmsSummary?.takeIf { it.avgPowerWatts != null || it.avgCadenceRpm != null }?.let { summary ->
                    CardioErgMetrics(
                        source = "ftms",
                        avgPowerWatts = summary.avgPowerWatts,
                        maxPowerWatts = summary.maxPowerWatts,
                        avgCadenceRpm = summary.avgCadenceRpm,
                        maxCadenceRpm = summary.maxCadenceRpm,
                    )
                },
            )
            val withHr = heartRateBle.takeWorkoutHeartRateSummary()?.let { withSensors.copy(heartRate = it) } ?: withSensors
            val stored = CardioMetEstimator.applyEstimatedKcal(withHr, cardioLibrary, fallbackBodyWeightKg)
            // addSession uploads the day log in the background.
            cardioRepository.addSession(today, stored)
            repository.recordSessionCardioLog(item, today.toString(), stored.id)
            ErvData.place(appContext).stores?.write { db ->
                db.deleteLive(HeartRateRecording.SECTION)
                db.deleteLive(GPS_LIVE_LOG)
            }
        }
        for (section in run.sessionStretchSectionsToLog(runPlan)) {
            val today = LocalDate.now()
            val link = run.linkFor(section.segmentId, section.entries.first().itemId)
            stretchingRepository.logSession(
                date = today,
                stretchIds = section.entries.map { it.catalogId },
                totalMinutes = section.totalMinutes,
                workoutLink = link,
            )
            val log = stretchingRepository.currentState().logFor(today)
            val saved = log?.sessions?.lastOrNull { it.workoutLink == link } ?: continue
            repository.recordSessionStretchLog(section, today.toString(), saved.id)
            if (relayPool != null && signer != null) {
                // Off the save path, so the relays never hold up the workout.
                afterwards += {
                    scope.launch {
                        runCatching {
                            StretchingSync.publishDailyLog(
                                appContext,
                                relayPool,
                                signer,
                                log,
                                runKeyManager.relayUrlsForKind30078Publish(),
                            )
                        }
                    }
                }
            }
        }
        for (section in run.sessionLiftSectionsToLog(runPlan)) {
            val today = LocalDate.now()
            val base = run.weightSessionFor(section)
            val stored = base.copy(estimatedKcal = WeightCalorieEstimator.estimateKcal(base, fallbackBodyWeightKg))
            weightRepository.addWorkout(today, stored)
            // addWorkout uploads the day log in the background; waiting on the relays here held
            // up the finish summary.
            repository.recordSessionLiftLog(section, today.toString(), stored.id)
        }
    }

    /**
     * Saves what the session has finished to the silo logs: a weight entry per lifting section, a
     * cardio entry per cardio item, a stretch entry per stretching section.
     */
    suspend fun logFinishedSections() = liftLogMutex.withLock {
        val taken = ArrayList<() -> Unit>()
        val afterwards = ArrayList<() -> Unit>()
        saveFinishedWorkout(appContext, heartRateBle, emptySet(), giveBack = { taken.forEach { it() } }) {
            saveFinishedSections(taken, afterwards)
        }
        afterwards.forEach { it() }
    }

    suspend fun showUndoSnackbar(previousStepIndex: Int, message: String) {
        val currentRun = repository.currentState().activeRun ?: return
        if (!currentRun.canRewindSessionTo(previousStepIndex)) return
        undoSnackbarJob?.cancel()
        snackbarHostState.currentSnackbarData?.dismiss()
        undoSnackbarJob = scope.launch {
            val result = snackbarHostState.showSnackbar(
                message = message,
                actionLabel = "Undo",
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) {
                repository.rewindSessionTo(previousStepIndex)
            }
        }
    }

    /** Sends [event] for the step on screen; ignored if the session has already moved on. */
    fun send(event: WorkoutSessionEvent) {
        val atStep = session?.stepIndex
        scope.launch {
            repository.applySessionEvent(event, atStepIndex = atStep)
            logFinishedSections()
            if (atStep != null && (
                    event is WorkoutSessionEvent.SetLogged ||
                        event is WorkoutSessionEvent.SkipStep ||
                        event is WorkoutSessionEvent.SkipItem
                    )
            ) {
                val afterStep = repository.currentState().activeRun?.session?.stepIndex
                if (afterStep != null && afterStep > atStep) {
                    showUndoSnackbar(
                        previousStepIndex = atStep,
                        message = if (event is WorkoutSessionEvent.SetLogged) "Set logged" else "Skipped",
                    )
                }
            }
        }
    }

    /** Adds a set to the exercise on screen (1) or takes one away (-1), for today. */
    fun changeSetCount(delta: Int) {
        val atStep = session?.stepIndex
        scope.launch { repository.changeSessionSetCount(delta, atStepIndex = atStep) }
    }

    val coachReview by userPreferences.coachReview.collectAsState(initial = null)
    val coachWeeklyUpdates by userPreferences.coachWeeklyUpdates.collectAsState(initial = emptyList())
    val latestCoachReview = remember(coachReview, coachWeeklyUpdates) {
        newestCoachReview(coachReview, coachWeeklyUpdates)
    }
    var coachApplyRevisions by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }

    /** Sets logged for [exerciseId] the last time, so a standalone workout starts with as many. */
    fun lastSetCountFor(exerciseId: String): Int? =
        weightState.historyForExercise(exerciseId).firstOrNull()?.entry?.sets?.size?.takeIf { it > 0 }

    // The run's own copy: the plan is built from it, and sets added today live in it.
    fun itemOf(step: WorkoutSessionStep): WorkoutItem? =
        (activeRun?.workoutSnapshot ?: workout)?.segments?.getOrNull(step.segmentIndex)
            ?.items?.firstOrNull { it.id == step.itemId }

    fun liftName(step: WorkoutSessionStep.LiftSet): String {
        val exerciseId = activeRun?.sessionExerciseFor(step) ?: step.exerciseId
        val libraryName = exercisesById[exerciseId]?.name
        if (exerciseId != step.exerciseId) return libraryName ?: exerciseId
        return (itemOf(step) as? WorkoutItem.Weight)?.displayExerciseName(libraryName) ?: libraryName ?: exerciseId
    }

    val stepNames = WorkoutSessionNames { step ->
        when (step) {
            is WorkoutSessionStep.LiftSet -> liftName(step)
            is WorkoutSessionStep.CardioLeg -> (itemOf(step) as? WorkoutItem.Cardio)?.title?.takeIf { it.isNotBlank() }
            is WorkoutSessionStep.StretchHold ->
                (itemOf(step) as? WorkoutItem.Mobility)?.title?.takeIf { it.isNotBlank() }
                    ?: stretchCatalogById[step.catalogId]?.name
            else -> null
        }
    }

    pendingSkipLabel?.let { label ->
        AlertDialog(
            onDismissRequest = { pendingSkipLabel = null },
            title = { Text("Skip $label?") },
            text = {
                Text("Nothing more will be logged for it. It will be listed as skipped in the workout summary and the workout moves on.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingSkipLabel = null
                        send(WorkoutSessionEvent.SkipItem)
                    },
                ) {
                    Text("Skip")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingSkipLabel = null }) { Text("Keep going") }
            },
        )
    }

    // Tapping Start Workout on the Training tab is the start: opening the run begins the clock
    // and heart-rate recording, with no second Start tap on this screen.
    LaunchedEffect(workoutId, workout, otherRunInProgress?.sessionId) {
        if (
            !finishingRun &&
            workout != null &&
            otherRunInProgress == null &&
            (activeRun == null || activeRun.workoutId != workoutId || !activeRun.isStarted())
        ) {
            repository.beginRun(workoutId)
        }
    }

    // The run's steps live in the session; a run started before it existed joins it at its section.
    LaunchedEffect(activeRun?.sessionId, activeRun?.isStarted(), session == null) {
        if (!finishingRun && activeRun?.isStarted() == true && activeRun.session == null) {
            repository.startSession(workoutId)
        }
    }

    val sessionComplete = activeRun?.isStarted() == true && plan != null && activeRun.isSessionComplete(plan)
    // The rest timer setting follows the athlete's choice, also when it changes mid-run.
    LaunchedEffect(restTimerMode, restTimerSeconds, session == null, sessionComplete, finishingRun) {
        val mode = restTimerMode ?: return@LaunchedEffect
        val seconds = restTimerSeconds ?: return@LaunchedEffect
        if (session == null || sessionComplete || finishingRun) return@LaunchedEffect
        repository.setSessionRestOptions(WorkoutSessionRestOptions(mode.toSessionRestMode(), seconds))
    }

    // Opening a workout while a different one is running used to replace it silently.
    if (otherRunInProgress != null && activeRun == null && !finishingRun) {
        val otherName = otherRunInProgress.workoutSnapshot.name.ifBlank { "Another workout" }
        AlertDialog(
            onDismissRequest = onBack,
            title = { Text("Workout in progress") },
            text = {
                Text(
                    "“$otherName” is still running. Resume it, or discard it and start " +
                        "${workout?.name?.let { "“$it”" } ?: "this workout"}. Sections already " +
                        "logged in it stay in your history.",
                )
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { onResumeOtherRun(otherRunInProgress.workoutId) }) {
                        Text("Resume $otherName")
                    }
                    TextButton(
                        onClick = {
                            scope.launch {
                                if (
                                    otherRunInProgress.lastLaunchedSegmentId != null &&
                                    weightLiveWorkoutViewModel.hasLiveSession
                                ) {
                                    // The open weight session belongs to the run being discarded.
                                    weightLiveWorkoutViewModel.clearDraft()
                                }
                                heartRateBle.discardComposedWorkoutRunRecording()
                                repository.clearActiveRun()
                            }
                        },
                    ) {
                        Text("Discard It and Start This One")
                    }
                    TextButton(onClick = onBack) { Text("Cancel") }
                }
            },
        )
    }

    LaunchedEffect(activeRun?.startedAtEpochSeconds, workoutId) {
        if (activeRun?.workoutId == workoutId && activeRun.isStarted()) {
            heartRateBle.startComposedWorkoutRunRecording(activeRun.sessionId)
            heartRateBle.tryPreferredDeviceReconnectOnce()
        }
    }

    fun launchCardioItem(item: WorkoutItem.Cardio, segmentId: String) {
        if (weightLiveWorkoutViewModel.hasLiveSession) {
            scope.launch {
                snackbarHostState.showSnackbar("Finish or cancel your live weight workout first.")
            }
            return
        }
        if (cardioLiveWorkoutViewModel.hasActiveTimer) {
            cardioLiveWorkoutViewModel.setCardioLiveUiExpanded(true)
            onOpenCardioCategory()
            return
        }
        val timerSession = item.resolveCardioLaunch(cardioState, workout?.name) ?: run {
            scope.launch {
                snackbarHostState.showSnackbar("This cardio step is missing a valid activity or interval setup.")
            }
            return
        }
        // The workout's own notification covers the cardio timer too.
        if (!cardioLiveWorkoutViewModel.tryStartSession(
                timerSession,
                suppressNotification = true,
                launchedForWorkoutId = workoutId,
            )
        ) {
            scope.launch {
                snackbarHostState.showSnackbar("Finish or cancel your cardio timer first.")
            }
            return
        }
        heartRateBle.resetWorkoutRecordingOnLiveStart()
        scope.launch {
            repository.setLastLaunchedItem(segmentId, item.id)
            cardioLiveWorkoutViewModel.setCardioLiveUiExpanded(true)
            onOpenCardioCategory()
        }
    }

    fun launchMobilityItem(item: WorkoutItem.Mobility, segmentId: String) {
        val payload = item.resolveStretchLaunch() ?: run {
            scope.launch {
                snackbarHostState.showSnackbar("This stretch step is missing a catalog pose.")
            }
            return
        }
        scope.launch {
            repository.setLastLaunchedItem(segmentId, item.id)
            userPreferences.setProgramDashboardStretchLaunchJson(encodeStretchLaunch(payload))
            onOpenStretchCategory()
        }
    }

    /** Opens the cardio or stretching screen for [step] (saved cardio routines run there). */
    fun launchOwnScreenStep(step: WorkoutSessionStep?) {
        if (step == null) return
        when (val item = itemOf(step)) {
            is WorkoutItem.Cardio -> launchCardioItem(item, step.segmentId)
            is WorkoutItem.Mobility -> launchMobilityItem(item, step.segmentId)
            else -> Unit
        }
    }

    WeightLiveWorkoutFgsDisclosureDialog(
        visible = activeRun?.isStarted() == true && session != null && !fgsDisclosureSeen && !disclosureDismissed,
        onDismiss = { disclosureDismissed = true },
        onContinue = { scope.launch { userPreferences.setWeightLiveWorkoutFgsDisclosureSeen(true) } },
    )

    if (workout == null) {
        Scaffold(
            topBar = {
                TopAppBar(
                    colors = ervTopAppBarColors(),
                    title = { Text("Workout") },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                )
            },
        ) { padding ->
            Text(
                if (isStandaloneWorkoutId(workoutId)) {
                    "This workout is no longer in progress."
                } else {
                    "Workout not found."
                },
                modifier = Modifier.padding(padding).padding(24.dp),
            )
        }
        return
    }

    /** A storyboard item's name as the builder gave it (no swap applied). */
    fun storyboardItemName(item: WorkoutItem): String = when (item) {
        is WorkoutItem.Weight -> item.displayExerciseName(exercisesById[item.exerciseId]?.name)
        is WorkoutItem.Cardio -> item.title?.takeIf { it.isNotBlank() }
            ?: runCatching { CardioBuiltinActivity.valueOf(item.cardio.activity) }.getOrNull()
                ?.let { cardioState.resolveSnapshot(it, null).displayLabel }
            ?: item.cardio.activity
        is WorkoutItem.Mobility -> item.title?.takeIf { it.isNotBlank() }
            ?: stretchCatalogById[item.mobility.catalogId]?.name
            ?: "Stretch"
        is WorkoutItem.Rest -> "Rest"
        is WorkoutItem.Note -> "Note"
    }

    val runStarted = activeRun?.isStarted() == true
    val isComplete = runStarted && plan != null && activeRun?.isSessionComplete(plan) == true

    // Persist finished mid-workout stretch blocks once ErvNavHost records their holds.
    val pendingStretchSectionsCount = if (plan != null && activeRun != null) {
        activeRun.sessionStretchSectionsToLog(plan).size
    } else {
        0
    }
    LaunchedEffect(activeRun?.sessionId, pendingStretchSectionsCount) {
        if (!finishingRun && pendingStretchSectionsCount > 0) {
            try {
                logFinishedSections()
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
            }
        }
    }

    LaunchedEffect(isComplete) {
        if (isComplete) {
            undoSnackbarJob?.cancel()
            snackbarHostState.currentSnackbarData?.dismiss()
        }
    }

    fun triggerFinalize(sessionId: String) {
        if (finishingRun || finalizingSessionId == sessionId || workoutSummaryViewModel.hasSummaryFor(sessionId)) {
            return
        }
        finalizingSessionId = sessionId
        finalizeFailed = false
        scope.launch {
            try {
                try {
                    logFinishedSections()
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                }
                WorkoutSessionNotifier.stop(appContext)
                val run = repository.currentState().activeRun?.takeIf { it.sessionId == sessionId }
                if (run == null) {
                    finalizeFailed = true
                    return@launch
                }
                heartRateBle.startComposedWorkoutRunRecording(run.sessionId)
                val freshWholeRunHr = heartRateBle.takeComposedWorkoutRunHeartRateSummary()
                if (freshWholeRunHr != null) {
                    // The recording itself is dropped with the run, when the person leaves the summary.
                    saveFinishedWorkout(appContext, heartRateBle, emptySet()) {
                        try {
                            attachComposedWorkoutHeartRateToLinkedLogs(
                                run = run,
                                heartRate = freshWholeRunHr,
                                cardioRepository = cardioRepository,
                                weightRepository = weightRepository,
                                stretchingRepository = stretchingRepository,
                            )
                        } catch (c: CancellationException) {
                            throw c
                        } catch (_: Exception) {
                        }
                        try {
                            attachSectionHeartRateToLiftLogs(run, freshWholeRunHr, weightRepository)
                        } catch (c: CancellationException) {
                            throw c
                        } catch (_: Exception) {
                        }
                    }
                }
                try {
                    backupComposedWorkoutSessionMedia(
                        appContext = appContext,
                        run = run,
                        cardioRepository = cardioRepository,
                        weightRepository = weightRepository,
                    )
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                }
                val wholeRunHeartRate = freshWholeRunHr ?: recoverWholeRunHeartRateFromLogs(
                    run = run,
                    cardioRepository = cardioRepository,
                    weightRepository = weightRepository,
                    stretchingRepository = stretchingRepository,
                )
                // A Quick Start workout that was only lifting is one weight workout: it gets the weight
                // screen's summary, with calories, Update Routine, Remove from Log and Open Log.
                if (run.standalone != null) {
                    val logged = run.itemRecaps.filter { !it.skipped && it.linkedEntryId != null }
                    val entryIds = logged.mapNotNull { it.linkedEntryId }.distinct()
                    if (logged.isNotEmpty() && logged.all { it.kind == WorkoutLoggedItemKind.WEIGHT } && entryIds.size == 1) {
                        val logDate = logged.first().linkedLogDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                        val savedWeight = logDate?.let { date ->
                            weightRepository.currentState().logFor(date)?.workouts?.firstOrNull { it.id == entryIds.single() }
                        }
                        if (logDate != null && savedWeight != null) {
                            workoutSummaryViewModel.show(
                                PendingWorkoutSummary.Weight(
                                    key = run.sessionId,
                                    session = savedWeight,
                                    logDate = logDate,
                                    fromWorkoutRun = true,
                                ),
                            )
                            return@launch
                        }
                    }
                    if (logged.isNotEmpty() && logged.all { it.kind == WorkoutLoggedItemKind.CARDIO } && entryIds.size == 1) {
                        val logDate = logged.first().linkedLogDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                        val savedCardio = logDate?.let { date ->
                            cardioRepository.currentState().logFor(date)?.sessions?.firstOrNull { it.id == entryIds.single() }
                        }
                        if (logDate != null && savedCardio != null) {
                            val elapsed = run.session?.records
                                ?.filter { it.outcome == WorkoutStepOutcome.DONE }
                                ?.sumOf { it.elapsedSeconds ?: 0 }
                                ?.takeIf { it > 0 }
                            workoutSummaryViewModel.show(
                                PendingWorkoutSummary.Cardio(
                                    key = run.sessionId,
                                    session = savedCardio,
                                    logDate = logDate,
                                    elapsedSeconds = elapsed,
                                    logged = true,
                                    fromWorkoutRun = true,
                                ),
                            )
                            return@launch
                        }
                    }
                }
                val built = buildComposedWorkoutHrSummary(
                    run = run,
                    wholeRun = wholeRunHeartRate,
                    cardioRepository = cardioRepository,
                    weightRepository = weightRepository,
                    stretchingRepository = stretchingRepository,
                    baselineWorkout = if (run.standalone != null) run.workoutSnapshot else workout,
                )
                // What today's adjustments would change in the library copy, for "Save Changes to Workout".
                // A standalone workout has no library copy to change.
                val adjusted = run.adjustedWorkout()
                val adjustments = if (run.standalone != null) {
                    emptyList()
                } else {
                    try {
                        adjusted.describeAdjustmentsFrom(workout, ::storyboardItemName)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
                val finalSummary = if (adjustments.isNotEmpty()) {
                    built.copy(adjustedWorkout = adjusted, workoutAdjustments = adjustments)
                } else {
                    built
                }
                workoutSummaryViewModel.show(
                    PendingWorkoutSummary.Composed(
                        sessionId = run.sessionId,
                        summary = finalSummary,
                    ),
                )
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                finalizeFailed = true
            } finally {
                if (finalizingSessionId == sessionId) {
                    finalizingSessionId = null
                }
            }
        }
    }

    // Finalize once the run completes, however it got there: log any lifting section still
    // waiting, stamp the whole-workout HR onto each linked log and build the finish summary.
    LaunchedEffect(isComplete, activeRun?.sessionId) {
        val id = activeRun?.sessionId
        if (isComplete && id != null) {
            triggerFinalize(id)
        }
    }

    // Saving should take a moment; if it hangs, offer the way out rather than a stuck screen.
    LaunchedEffect(isComplete, activeRun?.sessionId, finalizeFailed) {
        if (!isComplete || finalizeFailed) return@LaunchedEffect
        delay(15_000L)
        val hasSummary = composedSummary != null || weightSummary != null || cardioSummary != null ||
            activeRun?.sessionId?.let { workoutSummaryViewModel.hasSummaryFor(it) } == true
        if (!hasSummary) finalizeFailed = true
    }

    // Keep the ongoing notification in step with the session. Heart rate is folded in every 15
    // seconds inside its own child scope rather than recomposing the whole run screen.
    SessionNotificationSyncEffect(
        appContext = appContext,
        activeRun = activeRun,
        heartRateBle = heartRateBle,
        stepNames = stepNames,
        fgsDisclosureSeen = fgsDisclosureSeen,
        loadUnit = loadUnit,
        finishingRun = finishingRun,
        isComplete = isComplete,
    )

    // Moving onto a saved cardio routine opens the cardio screen, which runs those.
    LaunchedEffect(activeRun?.autoAdvanceRequested, session?.stepIndex) {
        if (activeRun?.autoAdvanceRequested != true || isComplete) return@LaunchedEffect
        repository.clearAutoAdvance()
        launchOwnScreenStep(currentStep)
    }

    val awaitingStart = activeRun?.sessionStepAwaitingStart == true
    val sessionPaused = activeRun?.activeSessionPause() != null

    // GPS for outdoor cardio legs run here: on while a leg of the item runs (recovery legs too),
    // off between items. The route is taken when the item is logged.
    val cardioGpsPreferred by userPreferences.cardioGpsRecordingPreferred.collectAsState(initial = true)
    var locationGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    val requestLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        locationGranted = it
    }
    // Items the athlete turned GPS off for (a treadmill ruck in a workout, say).
    var gpsOffItemIds by remember { mutableStateOf(setOf<String>()) }
    val gpsLeg = (currentStep as? WorkoutSessionStep.CardioLeg)?.takeIf { it.cardioRoutineId == null }
    val gpsItem = gpsLeg?.let { itemOf(it) as? WorkoutItem.Cardio }
        ?.takeIf { isSessionCardioActivity(it.cardio.activity) }
    val gpsActivity = gpsItem?.let { item ->
        runCatching { CardioBuiltinActivity.valueOf(item.cardio.activity) }.getOrNull()
            ?.let { cardioState.resolveSnapshot(it, null) }
    }
    // A run started from Cardio indoors (treadmill, trainer) records no route.
    val gpsIndoor = gpsItem != null &&
        activeRun?.standaloneCardioDraftFor(gpsItem.id)?.let { it.modality != CardioModality.OUTDOOR } == true
    val gpsAvailable = gpsItem != null && cardioGpsPreferred && !gpsIndoor && WorkoutSessionGps.supports(gpsActivity)
    val gpsWanted = gpsAvailable && gpsItem?.id !in gpsOffItemIds
    val gpsKey = if (gpsLeg != null && gpsItem != null && activeRun != null) {
        WorkoutSessionGps.keyFor(activeRun.sessionId, gpsLeg.segmentId, gpsItem.id)
    } else {
        null
    }
    val recordingGpsKey = gpsKey?.takeIf { gpsWanted && locationGranted && !awaitingStart && !isComplete }
    LaunchedEffect(recordingGpsKey) {
        val key = recordingGpsKey
        if (key != null) {
            WorkoutSessionGps.start(appContext, gpsItem?.title?.takeIf { it.isNotBlank() } ?: "Cardio", key)
        } else if (!cardioLiveWorkoutViewModel.hasActiveTimer) {
            // Between items: stop, keeping the points for when the item is logged.
            WorkoutSessionGps.stopIfRecording(appContext)
        }
    }
    // A paused leg drops GPS fixes, so a stop adds no route or distance.
    LaunchedEffect(sessionPaused, recordingGpsKey) {
        if (recordingGpsKey != null) CardioGpsRecordingHub.paused = sessionPaused
    }
    // A paused leg on a trainer or treadmill adds no distance or power either.
    LaunchedEffect(sessionPaused) { ftmsBle.setRecordingPaused(sessionPaused) }

    // Shared distance-leg anchor passed to cardio effects and card without reading `.value` here.
    val distanceLegAnchor = CardioDistanceLegAnchor(
        startRouteMeters = remember(session?.stepIndex, recordingGpsKey) { mutableStateOf<Double?>(null) },
        startSensorMeters = rememberSaveable(session?.stepIndex) { mutableStateOf<Double?>(null) },
    )

    /** Start on a cardio or stretch step; a new cardio item starts its own heart rate summary. */
    fun startStep(step: WorkoutSessionStep) {
        if (step is WorkoutSessionStep.CardioLeg) {
            heartRateBle.resetWorkoutRecordingOnLiveStart()
            concept2Ble.resetWorkoutRecordingOnLiveStart()
            cyclingCscBle.resetWorkoutRecordingOnLiveStart()
            ftmsBle.resetWorkoutRecordingOnLiveStart()
        }
        val atStep = session?.stepIndex
        scope.launch { repository.startSessionStep(atStepIndex = atStep) }
    }

    // Cardio's Start already said go: its run starts the cardio leg straight away, once.
    var cardioAutoStarted by rememberSaveable(workoutId) { mutableStateOf(false) }
    LaunchedEffect(workoutId, awaitingStart, currentStep) {
        val step = currentStep as? WorkoutSessionStep.CardioLeg ?: return@LaunchedEffect
        val run = activeRun ?: return@LaunchedEffect
        if (cardioAutoStarted || !awaitingStart || run.workoutId != workoutId) return@LaunchedEffect
        if (run.standaloneCardioDraftFor(step.itemId) == null || session?.records?.isNotEmpty() == true) return@LaunchedEffect
        cardioAutoStarted = true
        startStep(step)
    }

    // A workout's stretches play in the guided stretch player, like Stretching > Routines > Play:
    // the voice, the calm screen and the gaps between stretches. It runs in GuidedStretchController
    // (so it keeps going with the screen off); this screen draws it and records each hold.
    val anyGuidedStretch by GuidedStretchController.state.collectAsState()
    val guidedStretch = anyGuidedStretch?.takeIf { it.workoutOwner?.workoutId == workoutId }

    /** Starts the stretch block at the current step in the guided player; false when it can't. */
    fun startGuidedStretchBlock(step: WorkoutSessionStep.StretchHold): Boolean {
        val runPlan = plan ?: return false
        val atStep = session?.stepIndex ?: return false
        val block = runPlan.guidedStretchBlock(atStep, stretchingRepository.catalog) ?: return false
        val sectionTitle = workout.segments.getOrNull(step.segmentIndex)?.title?.takeIf { it.isNotBlank() }
        GuidedStretchController.startSteps(
            context = appContext,
            routineId = "workout:${activeRun?.sessionId ?: workoutId}:$atStep",
            routineName = sectionTitle ?: workout.name.ifBlank { "Stretches" },
            entries = block.entries,
            steps = block.steps,
            stepHoldSeconds = block.holds,
            workoutOwner = GuidedStretchWorkoutOwner(workoutId, atStep),
        )
        return true
    }

    cardioSummary?.let { finished ->
        val darkTheme = isSystemInDarkTheme()
        CardioWorkoutSummaryFullScreen(
            session = finished.session,
            logDate = finished.logDate,
            repository = cardioRepository,
            elapsedSeconds = finished.elapsedSeconds,
            distanceUnit = distanceUnit,
            dark = if (darkTheme) ErvDarkTherapyRedDark else ErvLightTherapyRedDark,
            mid = if (darkTheme) ErvDarkTherapyRedMid else ErvLightTherapyRedMid,
            glow = if (darkTheme) ErvDarkTherapyRedGlow else ErvLightTherapyRedGlow,
            relayPool = relayPool,
            signer = signer,
            userPreferences = userPreferences,
            onDone = {
                finishingRun = true
                scope.launch {
                    heartRateBle.discardComposedWorkoutRunRecording()
                    repository.clearActiveRun()
                    workoutSummaryViewModel.dismiss(summaryKey)
                    onBack()
                }
            },
        )
        return
    }

    weightSummary?.let { finished ->
        val summaryKeyManager = LocalKeyManager.current
        val darkTheme = isSystemInDarkTheme()

        /** Clears the finished run, does [first] (still on this screen), then [then]. */
        fun leave(first: suspend () -> Unit = {}, then: () -> Unit) {
            finishingRun = true
            scope.launch {
                heartRateBle.discardComposedWorkoutRunRecording()
                repository.clearActiveRun()
                first()
                workoutSummaryViewModel.dismiss(summaryKey)
                then()
            }
        }
        WeightWorkoutSummaryFullScreen(
            session = finished.session,
            logDate = finished.logDate,
            library = weightState,
            loadUnit = loadUnit,
            userPreferences = userPreferences,
            dark = if (darkTheme) ErvDarkTherapyRedDark else ErvLightTherapyRedDark,
            mid = if (darkTheme) ErvDarkTherapyRedMid else ErvLightTherapyRedMid,
            glow = if (darkTheme) ErvDarkTherapyRedGlow else ErvLightTherapyRedGlow,
            relayPool = relayPool,
            signer = signer,
            repository = weightRepository,
            onAfterRoutineSync = {
                val pool = relayPool
                val s = signer
                if (pool != null && s != null) {
                    scope.launch {
                        WeightSync.publishRoutines(
                            appContext, pool, s, weightRepository.currentState().routines,
                            summaryKeyManager.relayUrlsForKind30078Publish(),
                        )
                    }
                }
            },
            // The weight log queues the day's sync itself.
            onRemoveFromLog = {
                leave(first = { weightRepository.deleteWorkout(finished.logDate, finished.session.id) }) { onBack() }
            },
            onOpenLog = { leave { onOpenWeightLog() } },
            onStretchForToday = { leave { onStretchForToday() } },
            onDone = { leave { onBack() } },
        )
        return
    }

    val summary = composedSummary
    if (summary != null) {
        val summaryKeyManager = LocalKeyManager.current
        // Only offered while the workout is still in the library and today changed a target.
        val canSaveTodaysWeights = summary.weightTargetChanges.isNotEmpty() && !isStandalone &&
            summary.workoutId != null && workout.id == summary.workoutId
        val adjustedWorkout = summary.adjustedWorkout
            ?.takeIf { summary.workoutId != null && workout.id == summary.workoutId }

        /** Applies [update] to the library copy and publishes it; false when the workout is gone. */
        suspend fun updateLibraryWorkout(update: (Workout) -> Workout): Boolean {
            val current = repository.currentState().workouts.firstOrNull { it.id == summary.workoutId }
                ?: return false
            val updated = update(current)
            if (updated != current) {
                repository.upsertWorkout(updated)
                WorkoutSync.publishLibraryIfSignedIn(
                    appContext = appContext,
                    relayPool = relayPool,
                    signer = signer,
                    state = repository.currentState(),
                    dataRelayUrls = summaryKeyManager.relayUrlsForKind30078Publish(),
                )
            }
            return true
        }
        ComposedWorkoutSummaryScreen(
            summary = summary,
            cardioState = cardioState,
            weightState = weightState,
            loadUnit = loadUnit,
            distanceUnit = distanceUnit,
            zoneInputs = heartRateZoneInputs,
            relayPool = relayPool,
            signer = signer,
            onSaveTodaysWeights = if (canSaveTodaysWeights) {
                { updateLibraryWorkout { it.withTodaysWeights(summary.weightTargetChanges) } }
            } else {
                null
            },
            onSaveWorkoutChanges = adjustedWorkout?.let { adjusted ->
                val save: suspend (Boolean) -> Boolean = { alsoTodaysWeights ->
                    updateLibraryWorkout { current ->
                        val changed = current.copy(segments = adjusted.segments)
                        // Saving the changes replaces the sections, so weights already saved
                        // as targets are written again on top.
                        if (alsoTodaysWeights) changed.withTodaysWeights(summary.weightTargetChanges) else changed
                    }
                }
                save
            },
            onStretchForToday = {
                finishingRun = true
                scope.launch {
                    heartRateBle.discardComposedWorkoutRunRecording()
                    repository.clearActiveRun()
                    workoutSummaryViewModel.dismiss(summaryKey)
                    onStretchForToday()
                }
            },
            onDone = {
                finishingRun = true
                scope.launch {
                    heartRateBle.discardComposedWorkoutRunRecording()
                    repository.clearActiveRun()
                    workoutSummaryViewModel.dismiss(summaryKey)
                    onBack()
                }
            },
        )
        return
    }

    fun discardRunAndLeave() {
        finishingRun = true
        if (!cardioLiveWorkoutViewModel.hasActiveTimer) WorkoutSessionGps.stopIfRecording(appContext)
        scope.launch {
            heartRateBle.discardComposedWorkoutRunRecording()
            repository.clearActiveRun()
            workoutSummaryViewModel.dismiss(summaryKey)
            onBack()
        }
    }

    // A section open on the cardio or stretch screen has to be finished or discarded there.
    val ownScreenSectionOpen = cardioLiveWorkoutViewModel.hasActiveTimer && activeRun?.lastLaunchedItemId != null

    // A run under way is never thrown away by a stray back tap: the arrow and the system back
    // gesture both ask first. Backing out within a minute of opening, before anything is done,
    // is a quick look and just leaves.
    fun requestLeave() {
        val quickLook = activeRun?.isFreshWithNothingLogged() != false &&
            activeRun?.sessionHasNothingDone() != false &&
            !ownScreenSectionOpen
        when {
            runStarted && !isComplete && !quickLook -> showLeaveDialog = true
            // Nothing of this workout's is running (another run is waiting): leave it alone.
            activeRun == null -> onBack()
            else -> discardRunAndLeave()
        }
    }

    BackHandler(enabled = runStarted && !isComplete) { requestLeave() }

    if (showLeaveDialog) {
        AlertDialog(
            onDismissRequest = { showLeaveDialog = false },
            title = { Text("Leave this workout?") },
            text = {
                Text(
                    buildString {
                        append("Keep Running leaves it in progress; open it again from Training to continue. ")
                        if (ownScreenSectionOpen) {
                            append("To end it now, finish or discard the open section first. ")
                        } else {
                            append("End Workout Now logs what you've done, marks the rest as skipped and shows the summary. ")
                        }
                        append("Discard stops it without a summary; sections already logged stay in your history.")
                    },
                )
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(
                        onClick = {
                            showLeaveDialog = false
                            onBack()
                        },
                    ) {
                        Text("Keep Running")
                    }
                    if (!ownScreenSectionOpen) {
                        TextButton(
                            onClick = {
                                showLeaveDialog = false
                                scope.launch {
                                    repository.endRunEarly()
                                    logFinishedSections()
                                }
                            },
                        ) {
                            Text("End Workout Now")
                        }
                    }
                    TextButton(
                        onClick = {
                            showLeaveDialog = false
                            discardRunAndLeave()
                        },
                    ) {
                        Text("Discard Workout", color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = { showLeaveDialog = false }) { Text("Cancel") }
                }
            },
        )
    }

    if (confirmFinish) {
        val hasRunningTimed = plan != null && activeRun?.hasActiveRunningTimedStep(plan) == true
        val nothingDone = activeRun?.sessionHasNothingDone() != false && !hasRunningTimed
        AlertDialog(
            onDismissRequest = { confirmFinish = false },
            title = { Text(if (nothingDone) "Nothing Logged Yet" else "Finish Workout?") },
            text = {
                Text(
                    if (nothingDone) {
                        "Nothing is logged yet, so there's nothing to save. Discard this workout?"
                    } else {
                        "Logs what you've done so far and shows the summary. Steps not done yet are left out."
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmFinish = false
                        if (nothingDone) {
                            discardRunAndLeave()
                        } else {
                            scope.launch {
                                repository.endRunEarly()
                                logFinishedSections()
                            }
                        }
                    },
                ) {
                    if (nothingDone) {
                        Text("Discard", color = MaterialTheme.colorScheme.error)
                    } else {
                        Text("Finish")
                    }
                }
            },
            dismissButton = { TextButton(onClick = { confirmFinish = false }) { Text("Keep Going") } },
        )
    }

    holdTimer?.let { timer ->
        WeightTimedSetTimerOverlay(
            exerciseName = timer.exerciseName,
            goalSeconds = timer.goalSeconds,
            prepSeconds = timer.prepSeconds,
            countdownBeeps = timer.countdownBeeps,
            onFinished = { seconds ->
                holdTimer = null
                val set = timer.base.copy(reps = 0, durationSeconds = seconds.coerceAtLeast(1), done = null)
                scope.launch {
                    repository.applySessionEvent(WorkoutSessionEvent.SetLogged(set), atStepIndex = timer.stepIndex)
                    logFinishedSections()
                }
            },
            onDismiss = { holdTimer = null },
        )
    }

    intervalTimer?.let { timer ->
        WeightHiitIntervalTimerOverlay(
            exerciseName = timer.exerciseName,
            plan = timer.plan,
            onFinished = { block ->
                intervalTimer = null
                scope.launch {
                    if (session?.stepIndex == timer.stepIndex) repository.logSessionHiitBlock(block)
                    logFinishedSections()
                }
            },
            onDismiss = { intervalTimer = null },
        )
    }

    if (showRestSettings) {
        WorkoutSessionRestSettingsDialog(
            initialMode = (restTimerMode ?: WeightLiveRestTimerMode.AUTO).toSessionRestMode(),
            initialSeconds = restTimerSeconds ?: 90,
            initialCountdownSound = restCountdownSound,
            initialEndSound = restEndSound,
            initialRpeLogsSet = rpeLogsSet,
            onDismiss = { showRestSettings = false },
            onSave = { mode, seconds, countdown, end, rpeLogs ->
                showRestSettings = false
                // Saving the setting is enough: the run follows it (see the effect above).
                scope.launch {
                    userPreferences.setWorkoutSessionRestTimerMode(mode.toSavedRestMode())
                    userPreferences.setWeightLiveRestTimerSeconds(seconds)
                    userPreferences.setWeightLiveRestTimerCountdownSoundEnabled(countdown)
                    userPreferences.setWeightLiveRestTimerEndSoundEnabled(end)
                    userPreferences.setWorkoutSessionRpeLogsSet(rpeLogs)
                }
            },
        )
    }

    val runWorkout = activeRun?.workoutSnapshot ?: workout
    fun runItem(segmentId: String, itemId: String): WorkoutItem? =
        runWorkout.segments.firstOrNull { it.id == segmentId }?.items?.firstOrNull { it.id == itemId }
    fun todaysExerciseOf(segmentId: String, item: WorkoutItem.Weight): String =
        activeRun?.sessionExerciseSwaps?.get(sessionItemKey(segmentId, item.id)) ?: item.exerciseId

    swapItem?.let { (swapSegmentId, swapItemId) ->
        val item = runItem(swapSegmentId, swapItemId) as? WorkoutItem.Weight
        if (item == null) {
            swapItem = null
        } else {
            val options = (listOf(item.exerciseId) + item.alternativeExerciseIds)
                .distinct()
                .map { id -> id to (exercisesById[id]?.name ?: id) }
            WorkoutSessionSwapDialog(
                options = options,
                currentExerciseId = todaysExerciseOf(swapSegmentId, item),
                onDismiss = { swapItem = null },
                onPick = { exerciseId ->
                    swapItem = null
                    scope.launch { repository.swapSessionExercise(swapSegmentId, swapItemId, exerciseId) }
                },
                onChooseFromLibrary = {
                    swapItem = null
                    swapFromLibrary = swapSegmentId to swapItemId
                },
            )
        }
    }

    // The run screen redraws every second; work out the recent list only when the logs change.
    val recentExerciseIds = remember(weightState.logs, weightState.exercises) { weightState.recentExerciseIds() }

    swapFromLibrary?.let { (swapSegmentId, swapItemId) ->
        val item = runItem(swapSegmentId, swapItemId) as? WorkoutItem.Weight
        WeightPickExerciseDialog(
            exercises = weightState.exercises,
            excludeIds = setOfNotNull(item?.let { todaysExerciseOf(swapSegmentId, it) }),
            onDismiss = { swapFromLibrary = null },
            recentExerciseIds = recentExerciseIds,
            onPick = { exerciseId ->
                swapFromLibrary = null
                scope.launch { repository.swapSessionExercise(swapSegmentId, swapItemId, exerciseId) }
            },
            onCreateNew = { typed ->
                swapFromLibrary = null
                createExercise = typed to (swapSegmentId to swapItemId)
            },
        )
    }

    createExercise?.let { (typedName, swapTarget) ->
        WeightExerciseEditorDialog(
            initial = null,
            title = "New Exercise",
            availableMuscleGroups = weightState.exercises.map { it.muscleGroup },
            initialName = typedName,
            onDismiss = { createExercise = null },
            onSave = { exercise ->
                createExercise = null
                scope.launch {
                    weightRepository.upsertExercise(exercise)
                    if (swapTarget != null) {
                        repository.swapSessionExercise(swapTarget.first, swapTarget.second, exercise.id)
                    } else {
                        repository.addSessionItem(WorkoutSessionAddition.Lift(exercise.id, exercise))
                    }
                }
                // Publish the library in the background; never hold the screen on relays.
                if (relayPool != null && signer != null) {
                    val urls = runKeyManager.relayUrlsForKind30078Publish()
                    scope.launch {
                        runCatching {
                            WeightSync.publishExercises(
                                appContext,
                                relayPool,
                                signer,
                                weightRepository.currentState().exercises,
                                urls,
                            )
                        }
                    }
                }
            },
        )
    }

    when (addKind) {
        WorkoutSessionAddKind.EXERCISE -> WeightPickExerciseDialog(
            exercises = weightState.exercises,
            excludeIds = emptySet(),
            onDismiss = { addKind = null },
            recentExerciseIds = recentExerciseIds,
            onPickMany = { exerciseIds ->
                addKind = null
                val additions = exerciseIds.map {
                    WorkoutSessionAddition.Lift(it, exercisesById[it], lastSetCount = lastSetCountFor(it))
                }
                scope.launch { repository.addSessionItems(additions) }
            },
            onCreateNew = { typed ->
                addKind = null
                createExercise = typed to null
            },
        )
        WorkoutSessionAddKind.CARDIO -> WorkoutSessionAddCardioDialog(
            activities = cardioBuiltinActivitiesForUserSelection()
                .filter { isSessionCardioActivity(it.name) }
                .map { it.name to cardioState.resolveSnapshot(it, null).displayLabel },
            onDismiss = { addKind = null },
            onAdd = { activity, minutes ->
                addKind = null
                scope.launch { repository.addSessionItem(WorkoutSessionAddition.Cardio(activity, minutes)) }
            },
        )
        WorkoutSessionAddKind.STRETCH -> WorkoutSessionAddStretchDialog(
            catalog = stretchingRepository.catalog,
            onDismiss = { addKind = null },
            onAdd = { entry, holdSeconds ->
                addKind = null
                val addition = WorkoutSessionAddition.Stretch(entry.id, holdSeconds, entry.requiresBothSides)
                scope.launch { repository.addSessionItem(addition) }
            },
        )
        null -> Unit
    }

    removeTarget?.let { (removeSegmentId, removeItemId, name) ->
        WorkoutSessionRemoveItemDialog(
            name = name,
            onDismiss = { removeTarget = null },
            onRemove = {
                removeTarget = null
                scope.launch { repository.removeSessionItem(removeSegmentId, removeItemId) }
            },
        )
    }

    val editing = editingSet
    if (editing != null && plan != null) {
        val editStep = plan.steps.getOrNull(editing.stepIndex) as? WorkoutSessionStep.LiftSet
        WorkoutSessionEditSetDialog(
            title = editStep?.let { liftName(it) } ?: "Edit set",
            logged = editing,
            loadUnit = loadUnit,
            onDismiss = { editingSet = null },
            onSave = { set ->
                editingSet = null
                scope.launch { repository.applySessionEvent(WorkoutSessionEvent.EditSet(editing.stepIndex, set)) }
            },
            onRemove = if (activeRun?.canRemoveSessionSetAt(editing.stepIndex, plan) == true) {
                {
                    editingSet = null
                    scope.launch {
                        repository.removeSessionSet(editing.stepIndex)
                        logFinishedSections()
                    }
                }
            } else {
                null
            },
        )
    }

    historyFor?.let { (exerciseId, name) ->
        WeightExerciseStatsSheet(
            exerciseId = exerciseId,
            exerciseName = name,
            library = weightState,
            loadUnit = loadUnit,
            onDismiss = { historyFor = null },
            onOpenFullPage = onOpenExerciseDetail?.let { open ->
                {
                    historyFor = null
                    open(exerciseId)
                }
            },
        )
    }

    val storyboardIndex = remember(plan, session) {
        buildWorkoutSessionStoryboardIndex(plan, session)
    }

    guidedStretch?.takeIf { it.outcome == null }?.let { stretchSession ->
        StretchGuidedSessionOverlay(session = stretchSession)
        return
    }

    Box(modifier = modifier.fillMaxSize()) {
    val activeStretchStep = currentStep as? WorkoutSessionStep.StretchHold
    if (runStarted && !isComplete && activeStretchStep != null && !awaitingStart && plan != null && activeRun != null) {
        WorkoutSessionStretchTimerEffect(
            appContext = appContext,
            activeRun = activeRun,
            plan = plan,
            step = activeStretchStep,
            stepIndex = session?.stepIndex ?: 0,
            userPreferences = userPreferences,
            onTimedStepDone = { seconds -> send(WorkoutSessionEvent.TimedStepDone(seconds)) },
        )
    }
    if (runStarted && !isComplete && gpsLeg != null && gpsItem != null && plan != null && activeRun != null) {
        key(gpsLeg.segmentId, gpsLeg.itemId) {
            WorkoutSessionCardioLiveEffects(
                appContext = appContext,
                activeRun = activeRun,
                plan = plan,
                step = gpsLeg,
                stepIndex = session?.stepIndex ?: 0,
                item = gpsItem,
                awaitingStart = awaitingStart,
                sessionPaused = sessionPaused,
                recordingGpsKey = recordingGpsKey,
                sessionSplitMeters = sessionSplitMeters,
                distanceUnit = distanceUnit,
                userPreferences = userPreferences,
                concept2Ble = concept2Ble,
                ftmsBle = ftmsBle,
                cyclingCscBle = cyclingCscBle,
                heartRateBle = heartRateBle,
                distanceLegAnchor = distanceLegAnchor,
                onTimedStepDone = { seconds -> send(WorkoutSessionEvent.TimedStepDone(seconds)) },
            )
        }
    }
    // The plug icon connects machines for the cardio on screen, or the workout's first cardio.
    val sensorActivity = run {
        val current = (currentStep as? WorkoutSessionStep.CardioLeg)?.let { itemOf(it) as? WorkoutItem.Cardio }
        val cardio = current ?: workout.segments.asSequence()
            .flatMap { it.items.asSequence() }
            .filterIsInstance<WorkoutItem.Cardio>()
            .firstOrNull()
        cardio?.let { runCatching { CardioBuiltinActivity.valueOf(it.cardio.activity) }.getOrNull() }
            ?.let { cardioState.resolveSnapshot(it, null) }
            ?.takeIf { sessionSensorKindsFor(it).isNotEmpty() }
    }
    var showSensorsDialog by remember { mutableStateOf(false) }
    if (showSensorsDialog && sensorActivity != null) {
        SessionSensorsDialog(
            activity = sensorActivity,
            sessionKey = activeRun?.sessionId ?: workoutId,
            onDismiss = { showSensorsDialog = false },
        )
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (mediaControlsShown) {
                Surface(tonalElevation = 3.dp, shadowElevation = 4.dp, modifier = Modifier.fillMaxWidth()) {
                    WorkoutMediaControlPanel(
                        showHeaderTitle = false,
                        compact = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
        },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(workout.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val startedAt = activeRun?.startedAtEpochSeconds
                        if (runStarted && !isComplete && startedAt != null) SessionTotalClock(startedAt)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { requestLeave() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (sensorActivity != null && !isComplete) {
                        SessionSensorsActionButton(
                            concept2Ble = concept2Ble,
                            ftmsBle = ftmsBle,
                            cyclingCscBle = cyclingCscBle,
                            onClick = { showSensorsDialog = true },
                        )
                    }
                    HeartRatePill(
                        viewModel = heartRateBle,
                        zoneInputs = heartRateZoneInputs,
                        contentColor = Color.White,
                    )
                    IconButton(onClick = { mediaControlsShown = !mediaControlsShown }) {
                        Icon(
                            Icons.Filled.MusicNote,
                            contentDescription = stringResource(R.string.media_control_cd_music),
                            tint = Color.White.copy(alpha = if (mediaControlsShown) 1f else 0.7f),
                        )
                    }
                    if (runStarted && !isComplete) {
                        IconButton(onClick = { showRestSettings = true }) {
                            Icon(Icons.Filled.Timer, contentDescription = "Rest timer", tint = Color.White.copy(alpha = 0.85f))
                        }
                    }
                    // A standalone workout ends when you say so; a library one ends with its last step.
                    if (isStandalone && runStarted && !isComplete) {
                        TextButton(onClick = { confirmFinish = true }) {
                            Text("Finish", color = Color.White)
                        }
                    } else if (!isStandalone && runStarted && !isComplete) {
                        Box {
                            IconButton(onClick = { showTopOverflowMenu = true }) {
                                Icon(
                                    Icons.Filled.MoreVert,
                                    contentDescription = "More options",
                                    tint = Color.White.copy(alpha = 0.85f),
                                )
                            }
                            DropdownMenu(
                                expanded = showTopOverflowMenu,
                                onDismissRequest = { showTopOverflowMenu = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Finish Workout Early") },
                                    enabled = !ownScreenSectionOpen,
                                    onClick = {
                                        showTopOverflowMenu = false
                                        confirmFinish = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Leave Workout") },
                                    onClick = {
                                        showTopOverflowMenu = false
                                        requestLeave()
                                    },
                                )
                            }
                        }
                    }
                },
                colors = ervSessionTopAppBarColors(),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
        val progressFraction = if (runStarted && !isComplete && plan != null && session != null) {
            sessionProgressFraction(plan, session)
        } else {
            null
        }
        if (progressFraction != null) {
            LinearProgressIndicator(
                progress = { progressFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp),
            )
        }
        // A rest is a bar over the workout, not a screen of its own: the exercise stays in view.
        val restStep = currentStep as? WorkoutSessionStep.Rest
        if (runStarted && !isComplete && restStep != null && plan != null && activeRun != null) {
            WorkoutSessionActiveRestBarHost(
                appContext = appContext,
                activeRun = activeRun,
                plan = plan,
                restStep = restStep,
                stepIndex = session?.stepIndex ?: 0,
                stepNames = stepNames,
                loadUnit = loadUnit,
                awaitingStart = awaitingStart,
                restCountdownSound = restCountdownSound,
                restEndSound = restEndSound,
                onSkip = { send(WorkoutSessionEvent.StepDone) },
                onTimedStepDone = { seconds -> send(WorkoutSessionEvent.TimedStepDone(seconds)) },
                onSubtractTime = { scope.launch { repository.adjustSessionCountdown(-15) } },
                onAddTime = { scope.launch { repository.adjustSessionCountdown(30) } },
                onStart = { startStep(restStep) },
            )
        }
        LazyColumn(
            state = runListState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                val progress = if (plan != null && session != null) sessionProgressLabel(plan, session) else null
                val sectionTitle = currentStep?.let { runWorkout.segments.getOrNull(it.segmentIndex)?.displayTitle() }
                Text(
                    text = when {
                        !runStarted || session == null -> "Starting…"
                        isComplete && !finalizeFailed -> "Workout complete. Saving…"
                        isComplete -> "Workout complete"
                        else -> listOfNotNull(sectionTitle, progress).joinToString(" · ").ifBlank { "Ready" }
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            if (isComplete && finalizeFailed) {
                item(key = "finalize-failed") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Couldn't build the workout summary yet.",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Button(
                                    onClick = {
                                        val id = activeRun?.sessionId
                                        if (id != null) {
                                            finalizeFailed = false
                                            finalizingSessionId = null
                                            triggerFinalize(id)
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Try Again")
                                }
                                OutlinedButton(
                                    onClick = { discardRunAndLeave() },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Done")
                                }
                            }
                        }
                    }
                }
            }
            val step = currentStep
            if (runStarted && !isComplete && step != null && step !is WorkoutSessionStep.LiftSet && step !is WorkoutSessionStep.Rest) {
                val stepItemKey = if (step is WorkoutSessionStep.CardioLeg && step.cardioRoutineId == null) {
                    "step-cardio-${step.segmentId}-${step.itemId}"
                } else {
                    "step-${session?.stepIndex}"
                }
                item(key = stepItemKey) {
                    when (step) {
                        // Lifts and the rests between them are drawn by the exercise card and the rest bar.
                        is WorkoutSessionStep.LiftSet, is WorkoutSessionStep.Rest -> Unit
                        is WorkoutSessionStep.Note -> WorkoutSessionNoteCard(
                            text = step.text,
                            onContinue = { send(WorkoutSessionEvent.StepDone) },
                        )
                        is WorkoutSessionStep.CardioLeg, is WorkoutSessionStep.StretchHold -> {
                            val item = itemOf(step)
                            when {
                                step is WorkoutSessionStep.CardioLeg && item is WorkoutItem.Cardio &&
                                    step.cardioRoutineId == null && isSessionCardioActivity(item.cardio.activity) &&
                                    plan != null && activeRun != null -> {
                                    WorkoutSessionActiveCardioCardHost(
                                        activeRun = activeRun,
                                        plan = plan,
                                        step = step,
                                        item = item,
                                        cardioState = cardioState,
                                        userPreferences = userPreferences,
                                        heartRateZoneInputs = heartRateZoneInputs,
                                        distanceUnit = distanceUnit,
                                        awaitingStart = awaitingStart,
                                        sessionPaused = sessionPaused,
                                        gpsAvailable = gpsAvailable,
                                        gpsWanted = gpsWanted,
                                        locationGranted = locationGranted,
                                        recordingGpsKey = recordingGpsKey,
                                        sessionSplitMeters = sessionSplitMeters,
                                        concept2Ble = concept2Ble,
                                        ftmsBle = ftmsBle,
                                        cyclingCscBle = cyclingCscBle,
                                        heartRateBle = heartRateBle,
                                        distanceLegAnchor = distanceLegAnchor,
                                        onPauseChange = { pause -> scope.launch { repository.setSessionStepPaused(pause) } },
                                        onLap = { scope.launch { repository.markSessionLap() } },
                                        onStart = { startStep(step) },
                                        onFinish = { send(WorkoutSessionEvent.TimedStepDone(activeRun.sessionStepElapsedSeconds(nowWorkoutEpochSeconds()))) },
                                        onSkipLeg = { send(WorkoutSessionEvent.SkipStep) },
                                        onSkipCardio = { pendingSkipLabel = item.title?.takeIf { it.isNotBlank() } ?: "this cardio" },
                                        onOpenCardioScreen = { launchCardioItem(item, step.segmentId) },
                                        onToggleCues = { on -> scope.launch { userPreferences.setWorkoutSessionCardioCues(on) } },
                                        onToggleGps = { on ->
                                            gpsOffItemIds = if (on) gpsOffItemIds - item.id else gpsOffItemIds + item.id
                                        },
                                        onAllowLocation = {
                                            requestLocation.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                                        },
                                    )
                                }
                                step is WorkoutSessionStep.StretchHold && item is WorkoutItem.Mobility &&
                                    plan != null && activeRun != null -> {
                                    val entry = stretchCatalogById[step.catalogId]
                                    WorkoutSessionActiveStretchCardHost(
                                        activeRun = activeRun,
                                        plan = plan,
                                        step = step,
                                        name = stepNames.nameFor(step) ?: entry?.name ?: "Stretch",
                                        procedure = entry?.procedure,
                                        awaitingStart = awaitingStart,
                                        onStart = { if (!startGuidedStretchBlock(step)) startStep(step) },
                                        onDone = { send(WorkoutSessionEvent.TimedStepDone(activeRun.sessionStepElapsedSeconds(nowWorkoutEpochSeconds()))) },
                                        onSkipHold = { send(WorkoutSessionEvent.SkipStep) },
                                        onSkipStretch = { pendingSkipLabel = stepNames.nameFor(step) ?: "this stretch" },
                                    )
                                }
                                // A saved cardio routine, or an activity only the cardio screen knows.
                                item is WorkoutItem.Cardio -> OwnScreenCardioCard(
                                    item = item,
                                    cardioState = cardioState,
                                    onStart = { launchCardioItem(item, step.segmentId) },
                                    onSkip = { pendingSkipLabel = item.title?.takeIf { it.isNotBlank() } ?: "this cardio" },
                                )
                                item is WorkoutItem.Mobility -> OwnScreenStretchCard(
                                    item = item,
                                    onStart = { launchMobilityItem(item, step.segmentId) },
                                    onSkip = { pendingSkipLabel = item.title?.takeIf { it.isNotBlank() } ?: "this stretch" },
                                )
                                else -> Unit
                            }
                        }
                    }
                }
            }
            // The exercise on screen, with all its sets; it stays put through the rests after them.
            // Swiping (or the arrows, or a storyboard tap) shows another exercise instead.
            val viewingOther = shownLiftKey != focusLiftKey
            val shownIndex = when {
                shownLiftKey == null -> null
                !viewingOther -> focusLiftIndex
                else -> plan?.steps?.indexOfFirst {
                    it is WorkoutSessionStep.LiftSet && it.segmentId == shownLiftKey.first && it.itemId == shownLiftKey.second
                }?.takeIf { it >= 0 }
            }
            val focusStep = shownIndex?.let { plan?.steps?.getOrNull(it) } as? WorkoutSessionStep.LiftSet
            if (runStarted && !isComplete && focusStep != null && shownIndex != null && plan != null && session != null) {
                item(key = "lift-card") {
                    val run = activeRun
                    val item = itemOf(focusStep) as? WorkoutItem.Weight
                    val onLift = step is WorkoutSessionStep.LiftSet && !viewingOther
                    val restIndex = session.stepIndex.takeIf { step is WorkoutSessionStep.Rest }
                    // The set logged now: the one on screen, or the one right after the rest on screen.
                    val nextIndex = when {
                        viewingOther -> null
                        onLift -> session.stepIndex
                        restIndex != null -> (restIndex + 1).takeIf { index ->
                            val after = plan.steps.getOrNull(index) as? WorkoutSessionStep.LiftSet
                            after != null && after.segmentId == focusStep.segmentId && after.itemId == focusStep.itemId
                        }
                        else -> null
                    }
                    val position = liftItemKeys.indexOf(focusStep.segmentId to focusStep.itemId)
                    val rows = remember(plan, session, focusStep.segmentId, focusStep.itemId, nextIndex, run) {
                        plan.steps.indices.mapNotNull { index ->
                            val other = plan.steps[index] as? WorkoutSessionStep.LiftSet ?: return@mapNotNull null
                            if (other.segmentId != focusStep.segmentId || other.itemId != focusStep.itemId) return@mapNotNull null
                            val record = session.recordFor(index)
                            WorkoutSessionSetRow(
                                stepIndex = index,
                                step = other,
                                logged = record?.takeIf { it.outcome == WorkoutStepOutcome.DONE }?.set,
                                skipped = record?.outcome == WorkoutStepOutcome.SKIPPED,
                                isNext = index == nextIndex,
                                canRemove = run?.canRemoveSessionSetAt(index, plan) == true,
                            )
                        }
                    }
                    val segment = runWorkout.segments.getOrNull(focusStep.segmentIndex)
                    val exerciseId = run?.sessionExerciseFor(focusStep) ?: focusStep.exerciseId
                    val exercise = exercisesById[exerciseId]
                    val lastLog = remember(exerciseId, weightState.logs, run?.sessionId) {
                        weightState.historyForExercise(exerciseId)
                            .firstOrNull { it.workout.workoutLink?.sessionId != run?.sessionId }
                    }
                    val liftStep = (step as? WorkoutSessionStep.LiftSet)?.takeIf { !viewingOther }
                    val goalSeconds = liftStep?.target?.takeIf { (it.targetReps ?: 0) <= 0 }?.targetDurationSeconds?.takeIf { it > 0 }
                    val canSkipLift = run?.standalone == null && liftStep != null
                    val itemKey = sessionItemKey(focusStep.segmentId, focusStep.itemId)
                    val supportsWeight = exercise.supportsCoachTargetWeight()
                    val allowSetCountChange = run?.canApplySessionCoachTargetSetCount(plan, focusStep.segmentId, focusStep.itemId) == true
                    val coachMatch = latestCoachReview?.matchWorkoutCoachTarget(
                        exerciseId = exerciseId,
                        workoutName = if (run?.standalone != null) "" else runWorkout.name,
                        prescription = item?.prescription,
                        loadUnit = loadUnit,
                        nowEpochSeconds = System.currentTimeMillis() / 1000,
                        supportsWeight = supportsWeight,
                        allowSetCountChange = allowSetCountChange,
                    )
                    val matchedCoach = coachMatch as? WorkoutCoachTargetMatch.Matched
                    val hasUnloggedWorkingSet = rows.any { it.logged == null && !it.skipped && !it.step.target.isWarmup() }
                    val coachTargetUi = matchedCoach?.let { match ->
                        WorkoutSessionCoachTargetUi(
                            targetLine = match.displayLine,
                            actionLabel = coachTargetActionLabel(match.resolved.action),
                            why = match.liftTarget.why.takeIf { it.isNotBlank() },
                            guardrailNote = match.liftTarget.guardrailNote?.takeIf { it.isNotBlank() },
                            workoutScopeLabel = if (match.scopedByWorkoutName) match.resolved.workoutName else null,
                            dupMismatch = match.dupMismatch,
                            mismatchReason = match.mismatchReason,
                            blockedHold = match.blockedHold,
                            alreadyMatchesPlan = match.alreadyMatchesPlan,
                            canApply = item != null && hasUnloggedWorkingSet && !match.blockedHold && !match.alreadyMatchesPlan,
                        )
                    }
                    val onApplyCoachTarget: (() -> Unit)? = matchedCoach
                        ?.takeIf { coachTargetUi?.canApply == true }
                        ?.let { match ->
                            {
                                scope.launch {
                                    repository.applySessionCoachTarget(
                                        segmentId = focusStep.segmentId,
                                        itemId = focusStep.itemId,
                                        resolved = match.resolved,
                                        loadUnit = loadUnit,
                                        reviewWeightUnit = match.reviewWeightUnit,
                                        supportsWeight = supportsWeight,
                                    )
                                    coachApplyRevisions = coachApplyRevisions +
                                        (itemKey to ((coachApplyRevisions[itemKey] ?: 0) + 1))
                                }
                            }
                        }
                    WorkoutSessionExerciseCard(
                        exerciseName = liftName(focusStep),
                        sectionTitle = segment?.takeIf { focusStep.inRounds }?.displayTitle(),
                        loadUnit = loadUnit,
                        rows = rows,
                        onLog = { set ->
                            if (restIndex != null) {
                                val loggedStepIndex = restIndex + 1
                                scope.launch {
                                    repository.logSessionSetOverRest(restIndex, set)
                                    logFinishedSections()
                                    val afterStep = repository.currentState().activeRun?.session?.stepIndex
                                    if (afterStep != null && afterStep > loggedStepIndex) {
                                        showUndoSnackbar(loggedStepIndex, "Set logged")
                                    }
                                }
                            } else {
                                send(WorkoutSessionEvent.SetLogged(set))
                            }
                        },
                        onEditSet = { index, set ->
                            scope.launch { repository.applySessionEvent(WorkoutSessionEvent.EditSet(index, set)) }
                        },
                        onRemoveSet = { index ->
                            scope.launch {
                                repository.removeSessionSet(index)
                                logFinishedSections()
                            }
                        },
                        canSwap = item != null && rows.none { it.logged != null },
                        onSwap = { swapItem = focusStep.segmentId to focusStep.itemId },
                        lastTime = lastLog?.let { describeLastTime(it, loadUnit, LocalDate.now()) },
                        lastTimeSets = lastLog?.entry?.sets.orEmpty(),
                        coachTarget = coachTargetUi,
                        onApplyCoachTarget = onApplyCoachTarget,
                        coachApplyRevision = coachApplyRevisions[itemKey] ?: 0,
                        onShowHistory = { historyFor = exerciseId to liftName(focusStep) },
                        canAddSet = run?.canAddSessionSet(plan, shownIndex) == true,
                        onAddSet = {
                            val atStep = session.stepIndex
                            scope.launch { repository.changeSessionSetCount(1, atStepIndex = atStep, liftStepIndex = shownIndex) }
                        },
                        canAddWarmup = run?.canAddSessionWarmups(plan, shownIndex) == true,
                        warmupCount = rows.count { it.logged?.isWarmup() ?: it.step.target.isWarmup() },
                        onAddWarmup = { count ->
                            val refWeightKg = lastLog?.entry?.sets
                                ?.filterNot { it.isWarmup() }
                                ?.mapNotNull { it.weightKg?.takeIf { w -> w > 0.0 } }
                                ?.maxOrNull()
                            val barKg = plateCalculatorFor(exercise)?.selectedBar?.weight
                                ?.let { nominalWeightToKg(it, loadUnit) }
                                ?: defaultBarWeightKg(exercise, loadUnit)
                            scope.launch {
                                repository.addSessionWarmups(
                                    addCount = count,
                                    liftStepIndex = shownIndex,
                                    referenceWorkingWeightKg = refWeightKg,
                                    loadUnit = loadUnit,
                                    barWeightKg = barKg,
                                )
                            }
                        },
                        // In a superset or circuit a set is a round of the whole section.
                        onRemoveRound = if (focusStep.inRounds && onLift && run?.canRemoveSessionSet(plan) == true) {
                            { changeSetCount(-1) }
                        } else {
                            null
                        },
                        onSkipSet = if (canSkipLift && focusStep.inRounds) ({ send(WorkoutSessionEvent.SkipStep) }) else null,
                        onSkipExercise = if (canSkipLift) ({ pendingSkipLabel = liftName(focusStep) }) else null,
                        equipmentLabel = exercise?.equipment?.displayLabel(),
                        plateCalculator = plateCalculatorFor(exercise),
                        onStartTimer = if (goalSeconds != null && liftStep != null) {
                            { base ->
                                holdTimer = SessionHoldTimer(
                                    stepIndex = session.stepIndex,
                                    exerciseName = liftName(liftStep),
                                    goalSeconds = goalSeconds,
                                    // The workout's get-ready time, else the weight screen's for a hold.
                                    prepSeconds = item?.prescription?.timedPrepSeconds
                                        ?: if (exercise?.setLoggingStyle() == WeightSetLoggingStyle.TIME_ONLY) DEFAULT_TIMED_PREP_SECONDS else 0,
                                    countdownBeeps = exercise?.usesTimedHoldCountdownBeeps() == true,
                                    base = base,
                                )
                            }
                        } else {
                            null
                        },
                        onStartIntervals = if (
                            exercise?.hiitCapable == true && liftStep != null &&
                            run?.canLogSessionHiitBlock(plan) == true
                        ) {
                            { intervals ->
                                intervalTimer = SessionIntervalTimer(session.stepIndex, liftName(liftStep), intervals)
                            }
                        } else {
                            null
                        },
                        rpeLogsSet = rpeLogsSet,
                        onPrevious = liftItemKeys.getOrNull(position - 1)?.let { key -> { viewedLiftKey = key } },
                        onNext = liftItemKeys.getOrNull(position + 1)?.takeIf { position >= 0 }?.let { key -> { viewedLiftKey = key } },
                        positionLabel = if (liftItemKeys.size > 1 && position >= 0) "Exercise ${position + 1} of ${liftItemKeys.size}" else null,
                        onBackToCurrent = if (viewingOther) ({ viewedLiftKey = null }) else null,
                    )
                }
            }
            // A standalone workout that has done everything so far waits here for more, or Finish.
            if (runStarted && !isComplete && step == null && plan != null && activeRun?.isSessionWaitingForMore(plan) == true) {
                item(key = "standalone-next") {
                    WorkoutSessionStandaloneNextCard(
                        empty = plan.size == 0,
                        onAddExercise = { addKind = WorkoutSessionAddKind.EXERCISE },
                        onFinish = { confirmFinish = true },
                    )
                }
            }
            // Today's run can be changed while it goes: swap, add, remove and reorder. None of it
            // touches the saved workout unless the athlete saves the changes at the end.
            val editRun = activeRun?.takeIf { runStarted && !isComplete && plan != null && session != null }
            val editPlan = plan
            item {
                FormSectionLabelSmall("Storyboard")
            }
            if (editRun != null) {
                item(key = "add-to-workout") {
                    WorkoutSessionAddButton(onPick = { addKind = it })
                }
            }
            // The run's own copy, so sets added or taken away today show here too.
            val storyboard = activeRun?.workoutSnapshot?.takeIf { runStarted } ?: workout
            itemsIndexed(storyboard.segments, key = { _, segment -> segment.id }) { index, segment ->
                val isCurrent = runStarted && !isComplete && currentStep?.segmentIndex == index
                val isRounds = segment.kind == WorkoutSegmentKind.CIRCUIT || segment.kind == WorkoutSegmentKind.SUPERSET
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = segment.displayTitle() + if (isCurrent) " · now" else "",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                            if (editRun != null && editPlan != null) {
                                WorkoutSessionRowMenu(
                                    contentDescription = "Section options",
                                    actions = listOf(
                                        WorkoutSessionMenuAction(
                                            "Move Section Up",
                                            editRun.canMoveSessionSection(segment.id, -1, editPlan),
                                        ) { scope.launch { repository.moveSessionSection(segment.id, -1) } },
                                        WorkoutSessionMenuAction(
                                            "Move Section Down",
                                            editRun.canMoveSessionSection(segment.id, 1, editPlan),
                                        ) { scope.launch { repository.moveSessionSection(segment.id, 1) } },
                                    ),
                                )
                            }
                        }
                        if (isRounds) {
                            Text(
                                text = buildString {
                                    append("${segment.rounds} rounds")
                                    if (segment.restPolicy.restBetweenItemsSeconds > 0) {
                                        append(" · ${segment.restPolicy.restBetweenItemsSeconds}s between exercises")
                                    }
                                    if (segment.restPolicy.restAfterRoundSeconds > 0) {
                                        append(" · ${segment.restPolicy.restAfterRoundSeconds}s between rounds")
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        segment.restAfterSeconds?.takeIf { it > 0 }?.let { seconds ->
                            Text(
                                text = "${seconds}s rest after section",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        val items = if (isRounds) segment.weightItems() else segment.items
                        items.forEach { item ->
                            val isCurrentItem = isCurrent && currentStep?.itemId == item.id
                            val itemKey = segment.id to item.id
                            val status = storyboardIndex.itemStatusByItem[itemKey]?.let { " · $it" }.orEmpty()
                            val text = when (item) {
                                is WorkoutItem.Weight -> {
                                    val swapped = activeRun?.sessionExerciseSwaps?.get(sessionItemKey(segment.id, item.id))
                                    val name = swapped?.let { exercisesById[it]?.name ?: it }
                                        ?: item.displayExerciseName(exercisesById[item.exerciseId]?.name)
                                    "$name (${item.prescription.displaySummary(loadUnit)})"
                                }
                                is WorkoutItem.Cardio -> item.displaySummary()
                                is WorkoutItem.Mobility -> item.displaySummary()
                                is WorkoutItem.Rest -> "Rest ${item.durationSeconds}s"
                                is WorkoutItem.Note -> "Note: " + item.text.take(48).ifBlank { "…" }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = (if (isCurrentItem) "▸ " else "· ") + text + status,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = when {
                                        isCurrentItem -> MaterialTheme.colorScheme.primary
                                        status.isNotEmpty() || item is WorkoutItem.Rest || item is WorkoutItem.Note ->
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        else -> MaterialTheme.colorScheme.onSurface
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .then(
                                            // A lift opens on the card above, finished or still to come.
                                            if (itemKey in liftItemKeySet) {
                                                Modifier.clickable {
                                                    viewedLiftKey = itemKey
                                                    scope.launch { runListState.animateScrollToItem(0) }
                                                }
                                            } else {
                                                Modifier
                                            },
                                        ),
                                )
                                if (editRun != null && editPlan != null) {
                                    val name = (item as? WorkoutItem.Weight)
                                        ?.let { exercisesById[todaysExerciseOf(segment.id, it)]?.name }
                                        ?: storyboardItemName(item)
                                    WorkoutSessionRowMenu(
                                        contentDescription = "Options for $name",
                                        actions = listOf(
                                            WorkoutSessionMenuAction(
                                                "Swap Exercise",
                                                item is WorkoutItem.Weight && status.isEmpty(),
                                            ) { swapItem = itemKey },
                                            WorkoutSessionMenuAction(
                                                "Move Up",
                                                editRun.canMoveSessionItem(segment.id, item.id, -1, editPlan),
                                            ) { scope.launch { repository.moveSessionItem(segment.id, item.id, -1) } },
                                            WorkoutSessionMenuAction(
                                                "Move Down",
                                                editRun.canMoveSessionItem(segment.id, item.id, 1, editPlan),
                                            ) { scope.launch { repository.moveSessionItem(segment.id, item.id, 1) } },
                                            WorkoutSessionMenuAction(
                                                "Remove",
                                                editRun.canRemoveSessionItem(segment.id, item.id, editPlan),
                                            ) { removeTarget = Triple(segment.id, item.id, name) },
                                        ),
                                    )
                                }
                            }
                            if (item is WorkoutItem.Weight) {
                                // What was logged, so finished sets and sections stay readable;
                                // tap one to fix it.
                                storyboardIndex.loggedSetsByItem[itemKey].orEmpty().forEach { (label, logged) ->
                                    Text(
                                        text = "$label: ${describeSessionSet(logged.set, loadUnit)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { editingSet = logged }
                                            .padding(start = 16.dp, top = 2.dp, bottom = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        }
    }
    }
}

internal data class WorkoutSessionStoryboardIndex(
    val loggedSetsByItem: Map<Pair<String, String>, List<Pair<String, WorkoutSessionLoggedSet>>> = emptyMap(),
    val itemStatusByItem: Map<Pair<String, String>, String> = emptyMap(),
)

/**
 * Computes logged set labels and completion status for every storyboard item in one pass over
 * [plan]. Keeps warm-up, working set, and round numbering identical to the prior per-item scan.
 */
internal fun buildWorkoutSessionStoryboardIndex(
    plan: WorkoutSessionPlan?,
    session: WorkoutSessionState?,
): WorkoutSessionStoryboardIndex {
    if (plan == null || session == null) return WorkoutSessionStoryboardIndex()
    val loggedByItem = LinkedHashMap<Pair<String, String>, MutableList<Triple<Int, WorkoutSessionStep.LiftSet, WeightSet>>>()
    val hasIncompleteByItem = HashMap<Pair<String, String>, Boolean>()
    val hasDoneByItem = HashMap<Pair<String, String>, Boolean>()
    val hasAnyStepByItem = LinkedHashSet<Pair<String, String>>()
    for (index in plan.steps.indices) {
        val step = plan.steps[index]
        val itemId = step.itemId ?: continue
        val key = step.segmentId to itemId
        hasAnyStepByItem += key
        val record = session.recordFor(index)
        if (record == null) {
            hasIncompleteByItem[key] = true
        } else if (record.outcome == WorkoutStepOutcome.DONE) {
            hasDoneByItem[key] = true
            if (step is WorkoutSessionStep.LiftSet) {
                val set = record.set
                if (set != null) {
                    loggedByItem.getOrPut(key) { mutableListOf() }.add(Triple(index, step, set))
                }
            }
        }
    }
    val loggedSetsByItem = LinkedHashMap<Pair<String, String>, List<Pair<String, WorkoutSessionLoggedSet>>>(loggedByItem.size)
    for ((key, logged) in loggedByItem) {
        val warmupTotal = logged.count { (_, step, set) -> !step.inRounds && set.isWarmup() }
        var warmupSeen = 0
        var workingSeen = 0
        loggedSetsByItem[key] = logged.map { (index, step, set) ->
            val label = when {
                step.inRounds -> "Round ${step.round}"
                set.isWarmup() -> {
                    warmupSeen += 1
                    if (warmupTotal > 1) "Warm-up $warmupSeen" else "Warm-up"
                }
                else -> {
                    workingSeen += 1
                    "Set $workingSeen"
                }
            }
            label to WorkoutSessionLoggedSet(index, set)
        }
    }
    val itemStatusByItem = HashMap<Pair<String, String>, String>(hasAnyStepByItem.size)
    for (key in hasAnyStepByItem) {
        if (hasIncompleteByItem[key] != true) {
            itemStatusByItem[key] = if (hasDoneByItem[key] == true) "done" else "skipped"
        }
    }
    return WorkoutSessionStoryboardIndex(
        loggedSetsByItem = loggedSetsByItem,
        itemStatusByItem = itemStatusByItem,
    )
}

private class CardioDistanceLegAnchor(
    val startRouteMeters: MutableState<Double?>,
    val startSensorMeters: MutableState<Double?>,
)

@Composable
private fun SessionNotificationSyncEffect(
    appContext: Context,
    activeRun: WorkoutActiveRun?,
    heartRateBle: HeartRateBleViewModel,
    stepNames: WorkoutSessionNames,
    fgsDisclosureSeen: Boolean,
    loadUnit: BodyWeightUnit,
    finishingRun: Boolean,
    isComplete: Boolean,
) {
    var notifiedBpm by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            notifiedBpm = heartRateBle.displayBpm.value
            delay(15_000L)
        }
    }
    LaunchedEffect(
        activeRun?.session,
        activeRun?.sessionStepStartedAtEpochSeconds,
        activeRun?.sessionStepAwaitingStart,
        activeRun?.sessionExerciseSwaps,
        activeRun?.sessionPause,
        notifiedBpm,
        fgsDisclosureSeen,
        loadUnit,
        isComplete,
    ) {
        val run = activeRun ?: return@LaunchedEffect
        if (!fgsDisclosureSeen || run.session == null || finishingRun || isComplete) return@LaunchedEffect
        WorkoutSessionNotifier.sync(appContext, run, stepNames, loadUnit, notifiedBpm)
    }
}

@Composable
private fun SessionSensorsActionButton(
    concept2Ble: Concept2Pm5BleViewModel,
    ftmsBle: FtmsBleViewModel,
    cyclingCscBle: CyclingCscBleViewModel,
    onClick: () -> Unit,
) {
    val ergConnection by concept2Ble.connectionState.collectAsState()
    val ftmsConnection by ftmsBle.connectionState.collectAsState()
    val cscConnection by cyclingCscBle.connectionState.collectAsState()
    val anySensorConnected = ergConnection == Concept2BleConnectionState.Connected ||
        ftmsConnection == FtmsBleConnectionState.Connected ||
        cscConnection == CyclingCscBleConnectionState.Connected
    IconButton(onClick = onClick) {
        Icon(
            Icons.Filled.Power,
            contentDescription = "Sensors and equipment",
            tint = if (anySensorConnected) Color(0xFF80CBC4) else Color.White.copy(alpha = 0.85f),
        )
    }
}

@Composable
private fun WorkoutSessionActiveRestBarHost(
    appContext: Context,
    activeRun: WorkoutActiveRun,
    plan: WorkoutSessionPlan,
    restStep: WorkoutSessionStep.Rest,
    stepIndex: Int,
    stepNames: WorkoutSessionNames,
    loadUnit: BodyWeightUnit,
    awaitingStart: Boolean,
    restCountdownSound: Boolean,
    restEndSound: Boolean,
    onSkip: () -> Unit,
    onTimedStepDone: (Int) -> Unit,
    onSubtractTime: () -> Unit,
    onAddTime: () -> Unit,
    onStart: () -> Unit,
) {
    val countdownEnd = activeRun.sessionCountdownEndsAtEpochSeconds(plan)
    var clockTick by remember(stepIndex, activeRun.sessionStepStartedAtEpochSeconds, countdownEnd, awaitingStart) {
        mutableIntStateOf(0)
    }
    val latestOnTimedStepDone by rememberUpdatedState(onTimedStepDone)
    val latestRestCountdownSound by rememberUpdatedState(restCountdownSound)
    val latestRestEndSound by rememberUpdatedState(restEndSound)
    LaunchedEffect(stepIndex, activeRun.sessionStepStartedAtEpochSeconds, countdownEnd, awaitingStart, clockTick) {
        if (awaitingStart) return@LaunchedEffect
        val end = countdownEnd
        val now = nowWorkoutEpochSeconds()
        if (end != null && now >= end) {
            // One that ended while ERV was in the background already alerted from the alarm.
            if (restEndCueIsFresh(end, now)) {
                if (latestRestEndSound) playHiitWorkSegmentEndCue(appContext)
                RestTimerAlarm.vibrateRestOver(appContext)
            }
            latestOnTimedStepDone(restStep.seconds)
            return@LaunchedEffect
        }
        // One beep a second over the last five seconds of a rest.
        if (end != null && latestRestCountdownSound && (end - now) in 1..5) {
            playHiitWorkCountdownTickCue(appContext)
        }
        delay(1_000L)
        clockTick++
    }
    val remaining = countdownEnd?.let { (it - nowWorkoutEpochSeconds()).toInt() } ?: restStep.seconds
    val restTitle = when {
        restStep.kind == WorkoutSessionRestKind.AFTER_SECTION -> "Rest Before the Next Section"
        restStep.kind == WorkoutSessionRestKind.BETWEEN_SETS &&
            (plan.steps.getOrNull(stepIndex - 1) as? WorkoutSessionStep.LiftSet)?.target?.isWarmup() == true -> "Warm-up Rest"
        else -> "Rest"
    }
    WorkoutSessionRestBar(
        title = restTitle,
        secondsRemaining = remaining,
        totalSeconds = restStep.seconds,
        nextLabel = activeRun.sessionUpNextLabel(stepNames, loadUnit, plan),
        onSkip = onSkip,
        onSubtractTime = onSubtractTime,
        onAddTime = onAddTime,
        awaitingStart = awaitingStart,
        onStart = onStart,
    )
}

@Composable
private fun WorkoutSessionStretchTimerEffect(
    appContext: Context,
    activeRun: WorkoutActiveRun,
    plan: WorkoutSessionPlan,
    step: WorkoutSessionStep.StretchHold,
    stepIndex: Int,
    userPreferences: UserPreferences,
    onTimedStepDone: (Int) -> Unit,
) {
    val stretchSoundStyle by userPreferences.stretchSoundStyle.collectAsState(initial = StretchSoundStyle.SOFT_CHIME)
    val countdownEnd = activeRun.sessionCountdownEndsAtEpochSeconds(plan)
    var clockTick by remember(stepIndex, activeRun.sessionStepStartedAtEpochSeconds, countdownEnd) {
        mutableIntStateOf(0)
    }
    val latestOnTimedStepDone by rememberUpdatedState(onTimedStepDone)
    val latestSoundStyle by rememberUpdatedState(stretchSoundStyle)
    val latestPaused by rememberUpdatedState(activeRun.activeSessionPause() != null)
    LaunchedEffect(stepIndex, activeRun.sessionStepStartedAtEpochSeconds, countdownEnd, clockTick) {
        val end = countdownEnd
        val now = nowWorkoutEpochSeconds()
        if (end != null && now >= end) {
            if (restEndCueIsFresh(end, now)) {
                val style = latestSoundStyle
                if (style != StretchSoundStyle.CLASSIC) {
                    StretchCuePlayer.play(appContext, style, StretchCue.HOLD_END)
                    if (style != StretchSoundStyle.VIBRATE_ONLY) StretchCuePlayer.nudge(appContext)
                } else {
                    playHiitWorkSegmentEndCue(appContext)
                    RestTimerAlarm.vibrateRestOver(appContext)
                }
            }
            latestOnTimedStepDone(step.holdSeconds)
            return@LaunchedEffect
        }
        val style = latestSoundStyle
        if (end != null && style != StretchSoundStyle.CLASSIC && !latestPaused) {
            stretchCueForSecondLeft(style, step.holdSeconds, (end - now).toInt())?.let { cue ->
                StretchCuePlayer.play(appContext, style, cue)
            }
        }
        delay(1_000L)
        clockTick++
    }
}

@Composable
private fun WorkoutSessionActiveStretchCardHost(
    activeRun: WorkoutActiveRun,
    plan: WorkoutSessionPlan,
    step: WorkoutSessionStep.StretchHold,
    name: String,
    procedure: String?,
    awaitingStart: Boolean,
    onStart: () -> Unit,
    onDone: () -> Unit,
    onSkipHold: () -> Unit,
    onSkipStretch: () -> Unit,
) {
    val countdownEnd = activeRun.sessionCountdownEndsAtEpochSeconds(plan)
    var now by remember(activeRun.session?.stepIndex, activeRun.sessionStepStartedAtEpochSeconds, awaitingStart) {
        mutableStateOf(nowWorkoutEpochSeconds())
    }
    LaunchedEffect(activeRun.session?.stepIndex, activeRun.sessionStepStartedAtEpochSeconds, countdownEnd, awaitingStart) {
        if (awaitingStart) return@LaunchedEffect
        while (true) {
            now = nowWorkoutEpochSeconds()
            delay(1_000L)
        }
    }
    val remaining = countdownEnd?.let { (it - now).toInt().coerceAtLeast(0) } ?: step.holdSeconds
    WorkoutSessionStretchCard(
        step = step,
        name = name,
        procedure = procedure,
        awaitingStart = awaitingStart,
        secondsLeft = remaining,
        onStart = onStart,
        onDone = onDone,
        onSkipHold = onSkipHold,
        onSkipStretch = onSkipStretch,
    )
}

@Composable
private fun WorkoutSessionCardioLiveEffects(
    appContext: Context,
    activeRun: WorkoutActiveRun,
    plan: WorkoutSessionPlan,
    step: WorkoutSessionStep.CardioLeg,
    stepIndex: Int,
    item: WorkoutItem.Cardio,
    awaitingStart: Boolean,
    sessionPaused: Boolean,
    recordingGpsKey: Long?,
    sessionSplitMeters: Double?,
    distanceUnit: CardioDistanceUnit,
    userPreferences: UserPreferences,
    concept2Ble: Concept2Pm5BleViewModel,
    ftmsBle: FtmsBleViewModel,
    cyclingCscBle: CyclingCscBleViewModel,
    heartRateBle: HeartRateBleViewModel,
    distanceLegAnchor: CardioDistanceLegAnchor,
    onTimedStepDone: (Int) -> Unit,
) {
    // Spoken and buzzed cues on cardio legs: route splits, laps, each interval leg, 3-2-1.
    val cardioCuesOn by userPreferences.workoutSessionCardioCues.collectAsState(initial = true)
    val cuePlayer = rememberSessionCardioCuePlayer()
    val countdownEnd = activeRun.sessionCountdownEndsAtEpochSeconds(plan)
    val latestOnTimedStepDone by rememberUpdatedState(onTimedStepDone)
    val latestCuesOn by rememberUpdatedState(cardioCuesOn)
    val latestPaused by rememberUpdatedState(sessionPaused)
    val latestRun by rememberUpdatedState(activeRun)

    val halfwaySecond = WorkoutSessionCardioCues.halfwaySecond(step)
    var clockTick by remember(stepIndex, activeRun.sessionStepStartedAtEpochSeconds, countdownEnd, awaitingStart, sessionPaused) {
        mutableIntStateOf(0)
    }
    LaunchedEffect(stepIndex, activeRun.sessionStepStartedAtEpochSeconds, countdownEnd, awaitingStart, sessionPaused, clockTick) {
        if (awaitingStart || sessionPaused) return@LaunchedEffect
        val end = countdownEnd
        if (end == null && halfwaySecond == null) return@LaunchedEffect
        val now = nowWorkoutEpochSeconds()
        if (end != null && now >= end) {
            if (restEndCueIsFresh(end, now)) {
                playHiitWorkSegmentEndCue(appContext)
                RestTimerAlarm.vibrateRestOver(appContext)
            }
            latestOnTimedStepDone(step.targetSeconds ?: 0)
            return@LaunchedEffect
        }
        if (latestCuesOn) {
            if (end != null && (end - now) in 1..3) cuePlayer.tick()
            if (halfwaySecond != null && latestRun.sessionStepElapsedSeconds(now) == halfwaySecond) {
                cuePlayer.say("Halfway")
            }
        }
        delay(1_000L)
        clockTick++
    }

    fun cueBpm(): Int? = heartRateBle.displayBpm.value?.takeIf { it > 0 }
    val cueLeg = step.takeIf { !awaitingStart }
    val hubPoints by CardioGpsRecordingHub.pointsFlow.collectAsState()
    val liveRoute = if (recordingGpsKey != null && CardioGpsRecordingHub.sessionKey() == recordingGpsKey) hubPoints else null
    val routeSplits = remember(liveRoute, sessionSplitMeters) {
        val meters = sessionSplitMeters
        if (meters == null || liveRoute == null) emptyList() else CardioGpsSplits.fromTrack(liveRoute, meters)
    }
    var cuedSplitCount by remember(recordingGpsKey) { mutableStateOf<Int?>(null) }
    LaunchedEffect(routeSplits.size, recordingGpsKey) {
        val seen = cuedSplitCount
        cuedSplitCount = routeSplits.size
        if (seen != null && routeSplits.size > seen && latestCuesOn) {
            cuePlayer.say(WorkoutSessionCardioCues.splitCue(routeSplits.last(), distanceUnit, cueBpm()))
        }
    }
    val cueLaps = cueLeg?.let { leg -> activeRun.sessionLapsFor(leg.segmentId, leg.itemId) }.orEmpty()
    var cuedLapCount by remember(cueLeg?.segmentId, cueLeg?.itemId) { mutableStateOf<Int?>(null) }
    LaunchedEffect(cueLaps.size, cueLeg?.itemId) {
        val seen = cuedLapCount
        cuedLapCount = cueLaps.size
        if (seen != null && cueLaps.size > seen && latestCuesOn) {
            val last = cueLaps.last()
            val before = cueLaps.getOrNull(cueLaps.size - 2)?.elapsedSeconds ?: 0
            cuePlayer.say(WorkoutSessionCardioCues.lapCue(cueLaps.size, last.elapsedSeconds - before, cueBpm()))
        }
    }
    val distanceLeg = cueLeg?.takeIf { (it.targetMeters ?: 0.0) > 0.0 }
    val legStartedAt = activeRun.sessionStepStartedAtEpochSeconds
    if (distanceLeg != null && liveRoute != null && distanceLegAnchor.startRouteMeters.value == null && legStartedAt != null) {
        distanceLegAnchor.startRouteMeters.value = CardioGpsSplits.distanceAtEpoch(liveRoute, legStartedAt)
    }
    val ergConnection by concept2Ble.connectionState.collectAsState()
    val ftmsConnection by ftmsBle.connectionState.collectAsState()
    val cscConnection by cyclingCscBle.connectionState.collectAsState()
    val ergMeters by concept2Ble.workoutDistanceMeters.collectAsState()
    val ftmsMeters by ftmsBle.workoutDistanceMeters.collectAsState()
    val cscMeters by cyclingCscBle.workoutDistanceMeters.collectAsState()
    val sensorMeters = when {
        ergConnection == Concept2BleConnectionState.Connected && ergMeters != null -> ergMeters
        ftmsConnection == FtmsBleConnectionState.Connected && ftmsMeters != null -> ftmsMeters
        cscConnection == CyclingCscBleConnectionState.Connected && cscMeters != null -> cscMeters
        else -> null
    }
    val sensorLegMeters = sensorMeters?.takeIf { distanceLeg != null && liveRoute == null }
    if (sensorLegMeters != null && distanceLegAnchor.startSensorMeters.value == null) {
        distanceLegAnchor.startSensorMeters.value = sensorLegMeters
    }
    val legMeters = if (distanceLeg != null && liveRoute != null) {
        distanceLegAnchor.startRouteMeters.value?.let { start ->
            (CardioGpsMath.pathLengthMeters(liveRoute) - start).coerceAtLeast(0.0)
        }
    } else if (sensorLegMeters != null) {
        distanceLegAnchor.startSensorMeters.value?.let { start ->
            (sensorLegMeters - start).coerceAtLeast(0.0)
        }
    } else {
        null
    }
    LaunchedEffect(legMeters != null && distanceLeg != null && legMeters >= (distanceLeg.targetMeters ?: Double.MAX_VALUE)) {
        val leg = distanceLeg ?: return@LaunchedEffect
        val covered = legMeters ?: return@LaunchedEffect
        if (covered < (leg.targetMeters ?: return@LaunchedEffect) || latestPaused) return@LaunchedEffect
        playHiitWorkSegmentEndCue(appContext)
        RestTimerAlarm.vibrateRestOver(appContext)
        latestOnTimedStepDone(latestRun.sessionStepElapsedSeconds(nowWorkoutEpochSeconds()))
    }
    val paceGoal = cueLeg?.takeIf { !it.isRecovery }?.let {
        WorkoutPaceGoals.goalFor(item.cardio, activeRun.standaloneCardioDraftFor(item.id)?.paceGoal)
    }
    val itemCoveredMeters = liveRoute?.let { CardioGpsMath.pathLengthMeters(it) } ?: sensorMeters
    val latestCoveredMeters by rememberUpdatedState(itemCoveredMeters)
    LaunchedEffect(stepIndex, paceGoal, cueLeg != null) {
        val goal = paceGoal ?: return@LaunchedEffect
        val leg = cueLeg ?: return@LaunchedEffect
        val watch = WorkoutTargetWatcher(holdSeconds = 20, repeatSeconds = 90)
        val band = WorkoutTargetBand(low = -WorkoutPaceGoals.ON_PACE_SECONDS.toDouble(), high = Double.MAX_VALUE)
        while (true) {
            delay(1_000L)
            val covered = latestCoveredMeters
            if (latestPaused || !latestCuesOn || covered == null) {
                watch.reset()
                continue
            }
            val now = nowWorkoutEpochSeconds()
            val elapsed = latestRun.sessionCardioItemElapsedSeconds(leg, now)
            val status = WorkoutPaceGoals.status(goal, elapsed, covered)
            if (watch.update(now, status.aheadSeconds.toDouble(), band) != null) {
                cuePlayer.say("Behind goal pace by ${WorkoutSessionCardioCues.spokenClock(-status.aheadSeconds)}")
            }
        }
    }
    val paceBand = cueLeg?.takeIf { !it.isRecovery }?.let { WorkoutSessionTargets.paceBand(item.cardio) }
    val heartRateBand = cueLeg?.takeIf { !it.isRecovery }?.let {
        WorkoutSessionTargets.heartRateBand(item.cardio, cueLeg.hrTargetBpm)
    }
    val latestRoute by rememberUpdatedState(liveRoute)
    LaunchedEffect(stepIndex, paceBand, heartRateBand) {
        if (paceBand == null && heartRateBand == null) return@LaunchedEffect
        val paceWatch = WorkoutTargetWatcher()
        val heartWatch = WorkoutTargetWatcher()
        while (true) {
            delay(1_000L)
            val now = nowWorkoutEpochSeconds()
            if (latestPaused || !latestCuesOn) {
                paceWatch.reset()
                heartWatch.reset()
                continue
            }
            val pace = latestRoute?.let { WorkoutSessionTargets.recentPaceSecondsPerKm(it, now) }
            val bpm = cueBpm()
            val paceDrift = paceWatch.update(now, pace, paceBand)
            val heartDrift = heartWatch.update(now, bpm?.toDouble(), heartRateBand)
            when {
                paceDrift != null && pace != null -> cuePlayer.say(WorkoutSessionTargets.paceAlert(paceDrift, pace, distanceUnit))
                heartDrift != null && bpm != null -> cuePlayer.say(WorkoutSessionTargets.heartRateAlert(heartDrift, bpm))
            }
        }
    }
    var cuedLegStep by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(stepIndex, cueLeg != null) {
        val leg = cueLeg ?: return@LaunchedEffect
        if (cuedLegStep == stepIndex) return@LaunchedEffect
        cuedLegStep = stepIndex
        val elapsed = latestRun.sessionStepElapsedSeconds(nowWorkoutEpochSeconds())
        if (latestCuesOn && elapsed <= 3) WorkoutSessionCardioCues.legStartCue(leg)?.let(cuePlayer::say)
    }
}

@Composable
private fun WorkoutSessionActiveCardioCardHost(
    activeRun: WorkoutActiveRun,
    plan: WorkoutSessionPlan,
    step: WorkoutSessionStep.CardioLeg,
    item: WorkoutItem.Cardio,
    cardioState: CardioLibraryState,
    userPreferences: UserPreferences,
    heartRateZoneInputs: HeartRateZoneInputs,
    distanceUnit: CardioDistanceUnit,
    awaitingStart: Boolean,
    sessionPaused: Boolean,
    gpsAvailable: Boolean,
    gpsWanted: Boolean,
    locationGranted: Boolean,
    recordingGpsKey: Long?,
    sessionSplitMeters: Double?,
    concept2Ble: Concept2Pm5BleViewModel,
    ftmsBle: FtmsBleViewModel,
    cyclingCscBle: CyclingCscBleViewModel,
    heartRateBle: HeartRateBleViewModel,
    distanceLegAnchor: CardioDistanceLegAnchor,
    onPauseChange: (Boolean) -> Unit,
    onLap: () -> Unit,
    onStart: () -> Unit,
    onFinish: () -> Unit,
    onSkipLeg: () -> Unit,
    onSkipCardio: () -> Unit,
    onOpenCardioScreen: () -> Unit,
    onToggleCues: (Boolean) -> Unit,
    onToggleGps: (Boolean) -> Unit,
    onAllowLocation: () -> Unit,
) {
    val cardioCuesOn by userPreferences.workoutSessionCardioCues.collectAsState(initial = true)
    val hubPoints by CardioGpsRecordingHub.pointsFlow.collectAsState()
    val liveRoute = if (recordingGpsKey != null && CardioGpsRecordingHub.sessionKey() == recordingGpsKey) hubPoints else null
    val liveGpsLine = liveRoute?.let { sessionGpsLiveLine(it, distanceUnit) }
    val liveCardioStats = liveRoute?.let { sessionCardioLiveStats(it, distanceUnit, sessionSplitMeters) }.orEmpty()
    val ergConnection by concept2Ble.connectionState.collectAsState()
    val ftmsConnection by ftmsBle.connectionState.collectAsState()
    val cscConnection by cyclingCscBle.connectionState.collectAsState()
    val ergMeters by concept2Ble.workoutDistanceMeters.collectAsState()
    val ftmsMeters by ftmsBle.workoutDistanceMeters.collectAsState()
    val cscMeters by cyclingCscBle.workoutDistanceMeters.collectAsState()
    val sensorMeters = when {
        ergConnection == Concept2BleConnectionState.Connected && ergMeters != null -> ergMeters
        ftmsConnection == FtmsBleConnectionState.Connected && ftmsMeters != null -> ftmsMeters
        cscConnection == CyclingCscBleConnectionState.Connected && cscMeters != null -> cscMeters
        else -> null
    }
    val anySensorConnected = ergConnection == Concept2BleConnectionState.Connected ||
        ftmsConnection == FtmsBleConnectionState.Connected ||
        cscConnection == CyclingCscBleConnectionState.Connected
    val liveBpm by heartRateBle.displayBpm.collectAsState()

    var now by remember(activeRun.session?.stepIndex, activeRun.sessionStepStartedAtEpochSeconds, awaitingStart, sessionPaused) {
        mutableStateOf(nowWorkoutEpochSeconds())
    }
    LaunchedEffect(activeRun.session?.stepIndex, activeRun.sessionStepStartedAtEpochSeconds, awaitingStart, sessionPaused) {
        if (awaitingStart || sessionPaused) return@LaunchedEffect
        while (true) {
            now = nowWorkoutEpochSeconds()
            delay(1_000L)
        }
    }
    val stepElapsedSeconds = activeRun.sessionStepElapsedSeconds(now)

    val cueLeg = step.takeIf { !awaitingStart }
    val distanceLeg = cueLeg?.takeIf { (it.targetMeters ?: 0.0) > 0.0 }
    val legStartedAt = activeRun.sessionStepStartedAtEpochSeconds
    if (distanceLeg != null && liveRoute != null && distanceLegAnchor.startRouteMeters.value == null && legStartedAt != null) {
        distanceLegAnchor.startRouteMeters.value = CardioGpsSplits.distanceAtEpoch(liveRoute, legStartedAt)
    }
    val sensorLegMeters = sensorMeters?.takeIf { distanceLeg != null && liveRoute == null }
    if (sensorLegMeters != null && distanceLegAnchor.startSensorMeters.value == null) {
        distanceLegAnchor.startSensorMeters.value = sensorLegMeters
    }
    val legMeters = if (distanceLeg != null && liveRoute != null) {
        distanceLegAnchor.startRouteMeters.value?.let { start ->
            (CardioGpsMath.pathLengthMeters(liveRoute) - start).coerceAtLeast(0.0)
        }
    } else if (sensorLegMeters != null) {
        distanceLegAnchor.startSensorMeters.value?.let { start ->
            (sensorLegMeters - start).coerceAtLeast(0.0)
        }
    } else {
        null
    }
    val distanceLegTile = distanceLeg?.targetMeters?.let { target ->
        legMeters?.let { "To Go" to formatCardioDistanceFromMeters((target - it).coerceAtLeast(0.0), distanceUnit) }
    }
    val paceGoal = cueLeg?.takeIf { !it.isRecovery }?.let {
        WorkoutPaceGoals.goalFor(item.cardio, activeRun.standaloneCardioDraftFor(item.id)?.paceGoal)
    }
    val itemCoveredMeters = liveRoute?.let { CardioGpsMath.pathLengthMeters(it) } ?: sensorMeters
    val paceGoalStatus = if (paceGoal != null && cueLeg != null && itemCoveredMeters != null) {
        val elapsed = activeRun.sessionCardioItemElapsedSeconds(cueLeg, now)
        WorkoutPaceGoals.status(paceGoal, elapsed, itemCoveredMeters)
    } else {
        null
    }
    val openEndedLeg = cueLeg?.takeIf {
        paceGoal == null && it.legCount <= 1 && (it.targetSeconds ?: 0) <= 0 && (it.targetMeters ?: 0.0) <= 0.0
    }
    val zoneBarLeg = cueLeg?.takeIf { paceGoal == null && it.legCount <= 1 }
    val runStartedAt = activeRun.startedAtEpochSeconds
    val ghostActivity = openEndedLeg?.let { item.cardio.activity }
    val lastSessionGhost = remember(ghostActivity, runStartedAt, cardioState.logs) {
        ghostActivity?.let { WorkoutCardioGraphics.lastSessionGhost(cardioState, it, runStartedAt ?: Long.MAX_VALUE) }
    }
    val ghostStatus = if (lastSessionGhost != null && openEndedLeg != null && itemCoveredMeters != null) {
        val elapsed = activeRun.sessionCardioItemElapsedSeconds(openEndedLeg, now)
        WorkoutPaceGoals.status(lastSessionGhost, elapsed, itemCoveredMeters)
    } else {
        null
    }
    val activitySnapshot = remember(item.cardio.activity, cardioState) {
        runCatching { CardioBuiltinActivity.valueOf(item.cardio.activity) }
            .getOrNull()?.let { cardioState.resolveSnapshot(it, null) }
    }
    val activityLabel = activitySnapshot?.displayLabel
    WorkoutSessionCardioCard(
        step = step,
        title = item.title?.takeIf { it.isNotBlank() } ?: activityLabel ?: "Cardio",
        heartRateTarget = cardioHeartRateTarget(item, step),
        awaitingStart = awaitingStart,
        clockSeconds = if ((step.targetSeconds ?: 0) > 0) {
            ((step.targetSeconds ?: 0) - stepElapsedSeconds).coerceAtLeast(0)
        } else {
            stepElapsedSeconds
        },
        paused = sessionPaused,
        onPauseChange = onPauseChange,
        liveStats = listOfNotNull(distanceLegTile) + liveCardioStats +
            sessionSensorTiles(
                concept2Ble,
                ftmsBle,
                cyclingCscBle,
                distanceUnit,
                withDistance = liveCardioStats.none { it.first == "Distance" },
            ).takeIf { !awaitingStart }.orEmpty() +
            listOfNotNull(sessionLapTile(activeRun, step)),
        targetDistance = step.targetMeters?.let { formatCardioDistanceFromMeters(it, distanceUnit) },
        paceTarget = sessionPaceBandText(item.cardio, distanceUnit),
        onLap = onLap,
        onStart = onStart,
        onFinish = onFinish,
        onSkipLeg = onSkipLeg,
        onSkipCardio = onSkipCardio,
        onOpenCardioScreen = onOpenCardioScreen,
        gpsStatus = when {
            !gpsWanted || awaitingStart -> null
            !locationGranted -> "GPS off: location not allowed"
            liveGpsLine == null -> "GPS: waiting for a fix"
            else -> null
        },
        cueControls = {
            SessionCueSwitch(
                on = cardioCuesOn,
                onToggle = onToggleCues,
            )
        },
        gpsControls = {
            if (gpsAvailable) {
                SessionGpsControls(
                    on = gpsWanted,
                    locationGranted = locationGranted,
                    onToggle = onToggleGps,
                    onAllowLocation = onAllowLocation,
                )
            }
        },
        sensors = {
            if (awaitingStart && !anySensorConnected &&
                sessionSensorKindsFor(activitySnapshot).isNotEmpty()
            ) {
                Text(
                    "Tap the plug icon above to connect a bike, trainer or sensor.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        hasGraphic = cueLeg?.itemId == item.id && (
            paceGoal != null ||
                (lastSessionGhost != null && ghostStatus != null) ||
                (zoneBarLeg != null && (liveBpm ?: 0) > 0)
            ),
        graphic = {
            val goal = paceGoal
            val status = paceGoalStatus
            val ghost = lastSessionGhost
            val versusGhost = ghostStatus
            val bpm = liveBpm?.takeIf { it > 0 }
            val cycling = activitySnapshot?.isCyclingActivity() == true
            when {
                cueLeg?.itemId != item.id -> Unit
                goal != null && status != null -> SessionPaceGoalTrack(
                    goal = goal,
                    status = status,
                    distanceUnit = distanceUnit,
                    cycling = cycling,
                )
                goal != null -> Text(
                    if (gpsWanted) {
                        "Pace goal starts once GPS has a fix."
                    } else {
                        "Connect a bike, trainer or sensor with the plug icon to race your pace goal."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ghost != null && versusGhost != null -> SessionPaceGoalTrack(
                    goal = ghost,
                    status = versusGhost,
                    distanceUnit = distanceUnit,
                    cycling = cycling,
                    versus = if (cycling) "last ride" else "last time",
                )
                zoneBarLeg != null && bpm != null -> {
                    val maxHr = resolvedMaxHrForZones(heartRateZoneInputs)
                    val zone = heartRateZoneIndex(
                        bpm,
                        maxHr,
                        heartRateZoneInputs.restingBpm,
                        heartRateZoneInputs.method,
                    )
                    SessionHeartRateZoneBar(
                        bpm = bpm,
                        zone = zone,
                        withinZone = heartRateWithinZoneFraction(
                            bpm,
                            zone,
                            maxHr,
                            heartRateZoneInputs.restingBpm,
                            heartRateZoneInputs.method,
                        ),
                    )
                }
            }
        },
        progress = when {
            paceGoal != null -> null
            (step.targetSeconds ?: 0) > 0 ->
                stepElapsedSeconds.toFloat() / (step.targetSeconds ?: 1)
            (step.targetMeters ?: 0.0) > 0.0 ->
                legMeters?.let { (it / (step.targetMeters ?: 1.0)).toFloat() } ?: 0f
            else -> null
        },
        intervalStrip = WorkoutCardioGraphics.intervalStrip(plan.steps, step),
        legProgress = when {
            (step.targetSeconds ?: 0) > 0 ->
                stepElapsedSeconds.toFloat() / (step.targetSeconds ?: 1)
            (step.targetMeters ?: 0.0) > 0.0 ->
                legMeters?.let { (it / (step.targetMeters ?: 1.0)).toFloat() } ?: 0f
            else -> 0f
        },
    )
}

/**
 * Live sensor numbers for the tiles under the cardio clock: the Concept2 monitor's when it is
 * connected, then a smart trainer's or treadmill's, then a cycling speed and cadence sensor's.
 * [withDistance] false leaves distance to the GPS route.
 */
@Composable
private fun sessionSensorTiles(
    concept2Ble: Concept2Pm5BleViewModel,
    ftmsBle: FtmsBleViewModel,
    cyclingCscBle: CyclingCscBleViewModel,
    distanceUnit: CardioDistanceUnit,
    withDistance: Boolean,
): List<Pair<String, String>> {
    val ftmsConnection by ftmsBle.connectionState.collectAsState()
    val ftmsPower by ftmsBle.currentPowerWatts.collectAsState()
    val ftmsCadence by ftmsBle.currentCadenceRpm.collectAsState()
    val ftmsSpeed by ftmsBle.currentSpeedKmh.collectAsState()
    val ftmsIncline by ftmsBle.currentInclinePercent.collectAsState()
    val ftmsDistance by ftmsBle.workoutDistanceMeters.collectAsState()
    val ergConnection by concept2Ble.connectionState.collectAsState()
    val ergPower by concept2Ble.currentPowerWatts.collectAsState()
    val ergCadence by concept2Ble.currentCadenceRpm.collectAsState()
    val ergSpeed by concept2Ble.currentSpeedKmh.collectAsState()
    val ergDistance by concept2Ble.workoutDistanceMeters.collectAsState()
    val cscConnection by cyclingCscBle.connectionState.collectAsState()
    val cscSpeed by cyclingCscBle.currentSpeedKmh.collectAsState()
    val cscCadence by cyclingCscBle.currentCadenceRpm.collectAsState()
    val cscDistance by cyclingCscBle.workoutDistanceMeters.collectAsState()
    fun speed(kmh: Double?): Pair<String, String>? = kmh?.takeIf { it > 0.0 }?.let {
        "Speed" to when (distanceUnit) {
            CardioDistanceUnit.MILES -> "%.1f mph".format(it * 0.621371)
            CardioDistanceUnit.KILOMETERS -> "%.1f km/h".format(it)
        }
    }
    fun distance(meters: Double?): Pair<String, String>? =
        meters?.takeIf { withDistance && it > 0.0 }?.let { "Distance" to formatCardioDistanceFromMeters(it, distanceUnit) }
    fun watts(w: Int?) = w?.takeIf { it > 0 }?.let { "Watts" to "$it" }
    fun cadence(rpm: Int?) = rpm?.takeIf { it > 0 }?.let { "Cadence" to "$it rpm" }
    return when {
        ergConnection == Concept2BleConnectionState.Connected ->
            listOfNotNull(watts(ergPower), cadence(ergCadence), speed(ergSpeed), distance(ergDistance))
        ftmsConnection == FtmsBleConnectionState.Connected -> listOfNotNull(
            watts(ftmsPower),
            cadence(ftmsCadence),
            speed(ftmsSpeed),
            ftmsIncline?.takeIf { it != 0.0 }?.let { "Incline" to "%.1f%%".format(it) },
            distance(ftmsDistance),
        )
        cscConnection == CyclingCscBleConnectionState.Connected ->
            listOfNotNull(speed(cscSpeed), cadence(cscCadence), distance(cscDistance))
        else -> emptyList()
    }
}

/** What can connect for a cardio activity, behind the plug icon. */
private enum class SessionSensorKind { CONCEPT2, SMART_TRAINER, TREADMILL, SPEED_SENSOR }

private fun sessionSensorKindsFor(activity: CardioActivitySnapshot?): Set<SessionSensorKind> {
    if (activity == null) return emptySet()
    return buildSet {
        if (activity.supportsBikeErgSensorConnect()) add(SessionSensorKind.CONCEPT2)
        if (activity.isCyclingActivity()) {
            add(SessionSensorKind.SMART_TRAINER)
            add(SessionSensorKind.SPEED_SENSOR)
        }
        if (activity.builtin in SESSION_TREADMILL_ACTIVITIES) add(SessionSensorKind.TREADMILL)
    }
}

private val SESSION_TREADMILL_ACTIVITIES = setOf(
    CardioBuiltinActivity.WALK,
    CardioBuiltinActivity.RUN,
    CardioBuiltinActivity.RUCK,
    CardioBuiltinActivity.HIKE,
)

/**
 * The plug icon's sheet: connect a Concept2 monitor, smart trainer, treadmill or speed sensor for
 * [activity] without the panels taking room on the workout card.
 */
@Composable
private fun SessionSensorsDialog(
    activity: CardioActivitySnapshot,
    sessionKey: Any,
    onDismiss: () -> Unit,
) {
    val kinds = sessionSensorKindsFor(activity)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sensors and Equipment") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (SessionSensorKind.CONCEPT2 in kinds) {
                    CardioBikeErgConnectInlineSection(
                        activitySupportsErg = true,
                        sessionKey = sessionKey,
                        compact = false,
                        cyclingSensorApplicable = SessionSensorKind.SPEED_SENSOR in kinds,
                    )
                }
                if (SessionSensorKind.SMART_TRAINER in kinds || SessionSensorKind.TREADMILL in kinds) {
                    SessionFtmsConnectPanel(
                        treadmill = SessionSensorKind.SMART_TRAINER !in kinds,
                        sessionKey = sessionKey,
                    )
                }
                Text(
                    "Heart rate straps connect from the heart rate button in the top bar.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

/** Time since the workout started, ticking once a second: the top bar's running total. */
@Composable
private fun SessionTotalClock(startedAtEpochSeconds: Long, modifier: Modifier = Modifier) {
    var now by remember { mutableStateOf(nowWorkoutEpochSeconds()) }
    LaunchedEffect(startedAtEpochSeconds) {
        while (true) {
            now = nowWorkoutEpochSeconds()
            delay(1_000L)
        }
    }
    Text(
        "Total ${formatCardioElapsedClock((now - startedAtEpochSeconds).toInt().coerceAtLeast(0))}",
        style = MaterialTheme.typography.labelMedium,
        color = Color.White.copy(alpha = 0.8f),
        modifier = modifier,
    )
}

/** "Zone 2 · 130–145 bpm" or "170 bpm" for a cardio leg, when the builder set a target. */
private fun cardioHeartRateTarget(item: WorkoutItem.Cardio, step: WorkoutSessionStep.CardioLeg): String? {
    val cardio = item.cardio
    val min = cardio.hrTargetMinBpm
    val max = cardio.hrTargetMaxBpm
    val bpm = if (min != null && max != null) {
        "$min–$max bpm"
    } else {
        (step.hrTargetBpm ?: cardio.hrTargetBpm)?.let { "$it bpm" }
    }
    return listOfNotNull(cardio.hrZoneLabel?.takeIf { it.isNotBlank() }, bpm).joinToString(" · ").ifBlank { null }
}

/** A saved cardio routine (or an activity the session can't log), which runs on the cardio screen. */
@Composable
private fun OwnScreenCardioCard(
    item: WorkoutItem.Cardio,
    cardioState: CardioLibraryState,
    onStart: () -> Unit,
    onSkip: () -> Unit,
) {
    val ergSnapshot = remember(item.cardio.activity) {
        runCatching { CardioBuiltinActivity.valueOf(item.cardio.activity) }.getOrNull()
            ?.let { builtin -> cardioState.resolveSnapshot(builtin, null) }
    }
    val supportsErg = ergSnapshot?.supportsBikeErgSensorConnect() ?: false
    val cyclingApplicable = ergSnapshot?.isCyclingActivity() ?: false
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = item.title?.takeIf { it.isNotBlank() } ?: "Cardio",
                style = MaterialTheme.typography.titleLarge,
            )
            Text(text = item.displaySummary(), style = MaterialTheme.typography.bodyMedium)
            if (supportsErg) {
                CardioBikeErgConnectInlineSection(
                    activitySupportsErg = true,
                    sessionKey = item.id,
                    compact = true,
                    cyclingSensorApplicable = cyclingApplicable,
                )
            }
            Button(onClick = onStart, modifier = Modifier.fillMaxWidth()) { Text("Start timer") }
            WorkoutSkipStepButton(label = "Skip cardio", onClick = onSkip)
        }
    }
}

/** A stretch with no catalog pose to hold, which opens the stretching screen. */
@Composable
private fun OwnScreenStretchCard(
    item: WorkoutItem.Mobility,
    onStart: () -> Unit,
    onSkip: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = item.title?.takeIf { it.isNotBlank() } ?: "Mobility",
                style = MaterialTheme.typography.titleLarge,
            )
            Text(text = item.displaySummary(), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onStart, modifier = Modifier.fillMaxWidth()) { Text("Start stretch") }
            WorkoutSkipStepButton(label = "Skip stretch", onClick = onSkip)
        }
    }
}

/** "Save Changes to Workout": what today's run changed in the workout, with one button to keep it. */
@Composable
private fun WorkoutChangesCard(
    changes: List<String>,
    saving: Boolean,
    saved: Boolean,
    onSave: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = if (saved) {
                    "Saved. The workout now runs the way you did it today."
                } else {
                    "You changed this workout today. Keep the changes for next time?"
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            changes.forEach { line ->
                Text(
                    text = "· $line",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!saved) {
                Button(
                    onClick = onSave,
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (saving) "Saving…" else "Save Changes to Workout")
                }
            }
        }
    }
}

/** "Save today's weights": lists each target today's lifting would change, with one button to save them all. */
@Composable
private fun TodaysWeightsCard(
    changes: List<WorkoutTargetWeightChange>,
    weightState: WeightLibraryState,
    loadUnit: BodyWeightUnit,
    saving: Boolean,
    saved: Boolean,
    onSave: () -> Unit,
) {
    val suffix = weightLoadUnitSuffix(loadUnit)
    fun weights(values: List<Double?>): String =
        values.joinToString(", ") { kg -> kg?.let { formatWeightLoadNumber(it, loadUnit) } ?: "none" }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = if (saved) {
                    "Saved. Next time this workout starts from today's weights."
                } else {
                    "Today's weights differ from the workout's targets. Save them as the new targets?"
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            changes.forEach { change ->
                val name = weightState.exerciseById(change.exerciseId)?.name ?: change.exerciseId
                Text(
                    text = "$name: ${weights(change.beforeKg)} → ${weights(change.afterKg)} $suffix",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!saved) {
                Button(
                    onClick = onSave,
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (saving) "Saving…" else "Save Today's Weights")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ComposedWorkoutSummaryScreen(
    summary: ComposedWorkoutHrSummary,
    /** The cardio log, for the records today's cardio set. */
    cardioState: CardioLibraryState,
    weightState: WeightLibraryState,
    loadUnit: BodyWeightUnit,
    distanceUnit: CardioDistanceUnit,
    zoneInputs: HeartRateZoneInputs,
    relayPool: RelayPool?,
    signer: EventSigner?,
    /** Writes today's weights back as the workout's targets; null hides the card. Returns false if the workout is gone. */
    onSaveTodaysWeights: (suspend () -> Boolean)? = null,
    /**
     * Writes today's swaps, additions, removals and order into the saved workout; null hides the
     * card. Its argument is true when today's weights were already saved as targets.
     */
    onSaveWorkoutChanges: (suspend (Boolean) -> Boolean)? = null,
    /** Build a stretch for what this workout worked; null hides the button. */
    onStretchForToday: (() -> Unit)? = null,
    onDone: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var savingWeights by remember { mutableStateOf(false) }
    var savedWeights by remember { mutableStateOf(false) }
    var savingChanges by remember { mutableStateOf(false) }
    var savedChanges by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var shared by remember { mutableStateOf(false) }
    var sharePersonalMessage by remember { mutableStateOf("") }
    var shareHashtags by remember {
        mutableStateOf(buildWorkoutShareHashtagContentLineFromTopics(workoutShareBaseTopicTags))
    }
    var showSharePreview by remember { mutableStateOf(false) }
    val keyManager = LocalKeyManager.current
    val sharePreviewContent = remember(summary, sharePersonalMessage, shareHashtags) {
        buildComposedWorkoutKind1Draft(
            summary = summary,
            personalMessage = sharePersonalMessage,
            hashtagsInput = shareHashtags,
        ).content
    }
    val kind1ShareSuccessMsg = stringResource(R.string.kind1_share_success)
    val kind1NoSocialMsg = stringResource(R.string.kind1_share_no_social_relays)
    val kind1FailureMsg = stringResource(R.string.kind1_share_failed)
    val loadSuffix = weightLoadUnitSuffix(loadUnit)
    val weightSessions = summary.sections.mapNotNull { it.weightSession }
    val totalSets = weightSessions.sumOf { it.totalSetCount() }
    val totalVolume = weightSessions.sumOf { it.totalVolumeLoadTimesReps(loadUnit) }
    // Lift records today's run beat, against everything logged before it. The run's sessions are
    // looked at as one, so a lift split over two sections isn't compared with itself.
    val liftRecords = remember(weightSessions, weightState.logs) {
        if (weightSessions.isEmpty()) {
            emptyList()
        } else {
            val todaysIds = weightSessions.map { it.id }.toSet()
            val combined = WeightWorkoutSession(
                id = "this-run",
                source = WeightWorkoutSource.LIVE,
                entries = weightSessions.flatMap { it.entries },
            )
            val earlier = weightState.allDatedWorkouts().filter { it.workout.id !in todaysIds }
            WeightRecords.newRecords(earlier, combined, LocalDate.now())
        }
    }
    BackHandler(enabled = !showSharePreview) { onDone() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Workout complete") },
                colors = ervSessionTopAppBarColors(),
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Text(summary.workoutName, style = MaterialTheme.typography.headlineSmall)
            }
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        summary.totalElapsedSeconds?.takeIf { it > 0 }?.let { seconds ->
                            Text(
                                text = "Total time  ${seconds / 60}:${"%02d".format(seconds % 60)}",
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }
                        if (summary.sectionCount > 0) {
                            Text(
                                text = buildString {
                                    append("${summary.sectionCount} section(s) completed")
                                    if (summary.skippedItems.isNotEmpty()) {
                                        append(" · ${summary.skippedItems.size} step(s) skipped")
                                    }
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (weightSessions.isNotEmpty()) {
                            Text(
                                text = buildString {
                                    append("${weightSessions.sumOf { it.entries.size }} exercises • $totalSets sets")
                                    if (totalVolume > 0.5) {
                                        append(" • Volume ~${totalVolume.toInt()} ${loadSuffix}×reps")
                                    }
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            val liftingKcal = weightSessions.sumOf { it.estimatedKcal ?: 0.0 }
                            if (liftingKcal > 0.5) {
                                Text(
                                    text = "Est. calories from lifting: ~${liftingKcal.toInt()} kcal",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        summary.wholeRun?.let { hr ->
                            Text(
                                text = "Heart rate  avg ${hr.avgBpm} · max ${hr.maxBpm} bpm",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            if (liftRecords.isNotEmpty()) {
                item(key = "lift_records") {
                    LiftNewRecordsBanner(liftRecords, weightState, loadUnit)
                }
            }
            if (summary.wholeRun != null) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("Heart rate", style = MaterialTheme.typography.titleMedium)
                            HeartRateSessionAnalyticsSection(
                                heartRate = summary.wholeRun,
                                zoneInputs = zoneInputs,
                                useLightOnDarkBackground = false,
                                sectionMarkers = summary.sectionChartMarkers(),
                            )
                        }
                    }
                }
            } else if (!summary.hasAnyHeartRate) {
                item {
                    Text(
                        "No heart rate was recorded for this workout. Connect a heart rate monitor " +
                            "before your next session to see effort analysis.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (summary.sections.isNotEmpty()) {
                item {
                    FormSectionLabel("Workout log")
                }
                // Two sections can share a title, so they are keyed by position.
                summary.sections.forEachIndexed { index, section ->
                    item(key = "section_log_$index") {
                        val cardio = section.cardioSession
                        val newRecords = remember(cardio, cardioState.logs) {
                            cardio?.let { session ->
                                val day = session.startEpochSeconds
                                    ?.let { java.time.Instant.ofEpochSecond(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate() }
                                    ?: LocalDate.now()
                                CardioRecords.newRecords(cardioState.allDatedSessions(), session, day)
                            }.orEmpty()
                        }
                        ComposedWorkoutSectionLogCard(
                            section = section,
                            weightState = weightState,
                            loadUnit = loadUnit,
                            loadSuffix = loadSuffix,
                            distanceUnit = distanceUnit,
                            newRecords = newRecords,
                        )
                    }
                }
            }
            if (onSaveTodaysWeights != null || onSaveWorkoutChanges != null) {
                item {
                    FormSectionLabel("Next time")
                }
            }
            if (onSaveWorkoutChanges != null) {
                item {
                    WorkoutChangesCard(
                        changes = summary.workoutAdjustments,
                        saving = savingChanges,
                        saved = savedChanges,
                        onSave = {
                            if (savingChanges || savedChanges) return@WorkoutChangesCard
                            savingChanges = true
                            scope.launch {
                                val ok = runCatching { onSaveWorkoutChanges(savedWeights) }.getOrDefault(false)
                                savingChanges = false
                                if (ok) {
                                    savedChanges = true
                                } else {
                                    snackbarHostState.showSnackbar("Couldn't update the workout. It may have been deleted.")
                                }
                            }
                        },
                    )
                }
            }
            if (onSaveTodaysWeights != null) {
                item {
                    TodaysWeightsCard(
                        changes = summary.weightTargetChanges,
                        weightState = weightState,
                        loadUnit = loadUnit,
                        saving = savingWeights,
                        saved = savedWeights,
                        onSave = {
                            if (savingWeights || savedWeights) return@TodaysWeightsCard
                            savingWeights = true
                            scope.launch {
                                val ok = runCatching { onSaveTodaysWeights() }.getOrDefault(false)
                                savingWeights = false
                                if (ok) {
                                    savedWeights = true
                                } else {
                                    snackbarHostState.showSnackbar("Couldn't update the workout. It may have been deleted.")
                                }
                            }
                        },
                    )
                }
            }
            if (summary.skippedItems.isNotEmpty()) {
                item {
                    FormSectionLabel("Skipped steps")
                }
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            summary.skippedItems.forEach { label ->
                                Text(
                                    text = "· $label",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            if (relayPool != null && signer != null) {
                item {
                    OutlinedTextField(
                        value = sharePersonalMessage,
                        onValueChange = { sharePersonalMessage = it },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !sharing && !shared,
                        label = { Text("Add a note (optional)") },
                        minLines = 2,
                        maxLines = 5,
                    )
                }
                item {
                    OutlinedTextField(
                        value = shareHashtags,
                        onValueChange = { shareHashtags = it },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !sharing && !shared,
                        label = { Text("Hashtags") },
                        minLines = 1,
                        maxLines = 3,
                    )
                }
                item {
                    OutlinedButton(
                        onClick = {
                            if (sharing || shared) return@OutlinedButton
                            showSharePreview = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !sharing && !shared,
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            when {
                                sharing -> "Sharing…"
                                shared -> "Shared"
                                else -> "Share workout"
                            },
                        )
                    }
                }
            }
            onStretchForToday?.let { stretch ->
                item {
                    OutlinedButton(onClick = stretch, modifier = Modifier.fillMaxWidth()) {
                        Text("Stretch for today")
                    }
                }
            }
            item {
                Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) {
                    Text("Done")
                }
            }
        }
    }
    if (showSharePreview && relayPool != null && signer != null) {
        WorkoutKind1SharePreviewDialog(
            content = sharePreviewContent,
            socialRelayUrls = keyManager.relayUrlsForKind1Publish(),
            confirming = sharing,
            onDismiss = { if (!sharing) showSharePreview = false },
            onConfirm = {
                sharing = true
                scope.launch {
                    val result = publishComposedWorkoutNote(
                        relayPool = relayPool,
                        keyManager = keyManager,
                        signer = signer,
                        summary = summary,
                        personalMessage = sharePersonalMessage,
                        hashtagsInput = shareHashtags,
                        successMessage = kind1ShareSuccessMsg,
                        noSocialRelaysMessage = kind1NoSocialMsg,
                        failureMessage = kind1FailureMsg,
                    )
                    sharing = false
                    if (result.ok) {
                        shared = true
                        showSharePreview = false
                    }
                    snackbarHostState.showSnackbar(result.userMessage)
                }
            },
        )
    }
}

/** Secondary "skip this step" action under a step card's primary button; opens the confirm dialog. */
@Composable
private fun WorkoutSkipStepButton(
    label: String,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * "New Record" for the lifts: one line per exercise with each record it beat today and the old
 * value, e.g. "Bench Press: Est. 1RM 268 lb (was 262 lb) · Heaviest 245 lb × 2 (was 240 lb × 3)".
 */
@Composable
private fun LiftNewRecordsBanner(
    records: List<WeightNewRecord>,
    weightState: WeightLibraryState,
    loadUnit: BodyWeightUnit,
) {
    val byExercise = records.groupBy { it.record.exerciseId }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    Icons.Filled.EmojiEvents,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                )
                Text(
                    if (records.size == 1) "New Record" else "${records.size} New Records",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
            byExercise.forEach { (exerciseId, list) ->
                val name = weightState.exerciseById(exerciseId)?.name ?: "Exercise"
                Text(
                    "$name: " + list.joinToString(" · ") { (record, previous) ->
                        "${record.kind.title} ${record.formatValue(loadUnit)} (was ${previous.formatValue(loadUnit)})"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
        }
    }
}

/** "New Record" with each record today's cardio set, and what it beat. */
@Composable
private fun CardioNewRecordsBanner(records: List<CardioNewRecord>, distanceUnit: CardioDistanceUnit) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    Icons.Filled.EmojiEvents,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                )
                Text(
                    if (records.size == 1) "New Record" else "${records.size} New Records",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
            records.forEach { (record, previous) ->
                Text(
                    buildString {
                        append("${record.kind.title}: ${record.formatValue(distanceUnit)}")
                        if (previous != null) append(" (was ${previous.formatValue(distanceUnit)})")
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
        }
    }
}

@Composable
private fun ComposedWorkoutSectionLogCard(
    section: ComposedWorkoutHrSection,
    weightState: WeightLibraryState,
    loadUnit: BodyWeightUnit,
    loadSuffix: String,
    distanceUnit: CardioDistanceUnit,
    /** Records the section's cardio set today. */
    newRecords: List<CardioNewRecord> = emptyList(),
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(section.title, style = MaterialTheme.typography.titleMedium)
            Text(
                section.kind.summaryLabel(),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            when {
                section.weightSession != null -> {
                    section.weightSession.entries.forEach { entry ->
                        val exercise = weightState.exerciseById(entry.exerciseId)
                        val addedLoad = exercise?.equipment == WeightEquipment.OTHER
                        Text(
                            "• ${exercise?.name ?: entry.exerciseId}",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        entry.hiitBlock?.let { block ->
                            Text(
                                formatHiitBlockSummaryLine(block, loadUnit, loadSuffix, addedLoad),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 16.dp),
                            )
                        } ?: entry.sets.forEachIndexed { idx, set ->
                            Text(
                                formatSetSummaryLine(
                                    set = set,
                                    setNumber = idx + 1,
                                    loadUnit = loadUnit,
                                    loadSuffix = loadSuffix,
                                    weightIsAddedLoad = addedLoad,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 16.dp),
                            )
                        }
                    }
                }
                section.cardioSession != null -> {
                    val session = section.cardioSession
                    Text(
                        session.activity.displayLabel,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        buildString {
                            append("${session.durationMinutes} min")
                            session.distanceMeters?.takeIf { it > 1.0 }?.let { meters ->
                                append(" • ${formatCardioDistanceFromMeters(meters, distanceUnit)}")
                            }
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    formatCardioAveragePaceForSession(session, distanceUnit, null)?.let { pace ->
                        Text(
                            "Avg pace: $pace",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (newRecords.isNotEmpty()) CardioNewRecordsBanner(newRecords, distanceUnit)
                }
                section.stretchSession != null -> {
                    val session = section.stretchSession
                    Text(
                        buildString {
                            append("${session.totalMinutes} min")
                            session.routineName?.takeIf { it.isNotBlank() }?.let { append(" • $it") }
                            if (session.routineName.isNullOrBlank() && session.stretchIds.isNotEmpty()) {
                                append(" • ${session.stretchIds.size} stretches")
                            }
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> {
                    Text(
                        "No logged details for this section.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** The saved rest timer choice as the session engine names it. */
private fun WeightLiveRestTimerMode.toSessionRestMode(): WorkoutSessionRestMode = when (this) {
    WeightLiveRestTimerMode.OFF -> WorkoutSessionRestMode.OFF
    WeightLiveRestTimerMode.AUTO -> WorkoutSessionRestMode.AUTO
    WeightLiveRestTimerMode.MANUAL -> WorkoutSessionRestMode.MANUAL
}

private fun WorkoutSessionRestMode.toSavedRestMode(): WeightLiveRestTimerMode = when (this) {
    WorkoutSessionRestMode.OFF -> WeightLiveRestTimerMode.OFF
    WorkoutSessionRestMode.AUTO -> WeightLiveRestTimerMode.AUTO
    WorkoutSessionRestMode.MANUAL -> WeightLiveRestTimerMode.MANUAL
}

/** The hold timer open for the timed set at [stepIndex]; [base] has the weight and RPE typed. */
private data class SessionHoldTimer(
    val stepIndex: Int,
    val exerciseName: String,
    val goalSeconds: Int,
    val prepSeconds: Int,
    val countdownBeeps: Boolean,
    val base: WeightSet,
)

/** The interval timer open for the exercise on screen at [stepIndex]. */
private data class SessionIntervalTimer(
    val stepIndex: Int,
    val exerciseName: String,
    val plan: WeightHiitIntervalPlan,
)

/** Recovers a previously attached whole-run HR summary from linked silo logs after rebuilds. */
private suspend fun recoverWholeRunHeartRateFromLogs(
    run: WorkoutActiveRun,
    cardioRepository: CardioRepository,
    weightRepository: WeightRepository,
    stretchingRepository: StretchingRepository,
): CardioHrScaffolding? {
    for (recap in run.itemRecaps) {
        val logDate = recap.linkedLogDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: continue
        val entryId = recap.linkedEntryId ?: continue
        val hr = when (recap.kind) {
            WorkoutLoggedItemKind.CARDIO -> cardioRepository.currentState().logFor(logDate)
                ?.sessions?.firstOrNull { it.id == entryId }?.workoutLink?.sessionHeartRate
            WorkoutLoggedItemKind.WEIGHT -> weightRepository.currentState().logFor(logDate)
                ?.workouts?.firstOrNull { it.id == entryId }?.workoutLink?.sessionHeartRate
            WorkoutLoggedItemKind.MOBILITY -> stretchingRepository.currentState().logFor(logDate)
                ?.sessions?.firstOrNull { it.id == entryId }?.workoutLink?.sessionHeartRate
        }
        if (hr != null) return hr
    }
    return null
}

/** "1.24 mi · 9:48 /mi" from the route so far, or null before there is any distance. */
private fun sessionGpsLiveLine(points: List<CardioGpsPoint>, unit: CardioDistanceUnit): String? {
    if (points.size < 2) return null
    val meters = CardioGpsMath.pathLengthMeters(points)
    if (meters <= 1.0) return null
    val pace = formatCardioAveragePace(movingSecondsOf(points), meters, unit)
    return listOfNotNull(formatCardioDistanceFromMeters(meters, unit), pace).joinToString(" · ")
}

/** Before Start on an outdoor cardio leg: record the route or not, and the location prompt. */
@Composable
private fun SessionCueSwitch(on: Boolean, onToggle: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FieldLabel("Voice and vibration cues", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = on, onCheckedChange = onToggle)
    }
}

@Composable
private fun SessionGpsControls(
    on: Boolean,
    locationGranted: Boolean,
    onToggle: (Boolean) -> Unit,
    onAllowLocation: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FieldLabel("Record GPS route", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Switch(checked = on, onCheckedChange = onToggle)
        }
        if (on && !locationGranted) {
            TextButton(onClick = onAllowLocation, modifier = Modifier.fillMaxWidth()) {
                Text("Allow Location for GPS")
            }
        }
    }
}

/** Distance, pace and the last split as tiles for the live cardio card, from the route so far. */
private fun sessionCardioLiveStats(
    points: List<CardioGpsPoint>,
    unit: CardioDistanceUnit,
    splitMeters: Double?,
): List<Pair<String, String>> {
    if (points.size < 2) return emptyList()
    val meters = CardioGpsMath.pathLengthMeters(points)
    if (meters <= 1.0) return emptyList()
    val splits = splitMeters?.let { CardioGpsSplits.fromTrack(points, it) }.orEmpty()
    val movingSeconds = movingSecondsOf(points)
    return listOfNotNull(
        "Distance" to formatCardioDistanceFromMeters(meters, unit),
        formatCardioAveragePace(movingSeconds, meters, unit)?.let { "Avg Pace" to it },
        splits.lastOrNull()?.let { split ->
            "Split ${split.orderIndex + 1}" to formatCardioElapsedClock(split.segmentElapsedSeconds)
        },
    )
}

/** "9:30–10:00 /mi" from the builder's pace band, or null when it set none. */
private fun sessionPaceBandText(cardio: WorkoutCardioPrescription, unit: CardioDistanceUnit): String? {
    val perUnit = if (unit == CardioDistanceUnit.MILES) 1.609344 else 1.0
    val suffix = if (unit == CardioDistanceUnit.MILES) "/mi" else "/km"
    val fast = cardio.paceTargetFastSecondsPerKm?.takeIf { it > 0 }?.let { formatCardioElapsedClock((it * perUnit).roundToInt()) }
    val slow = cardio.paceTargetSlowSecondsPerKm?.takeIf { it > 0 }?.let { formatCardioElapsedClock((it * perUnit).roundToInt()) }
    val band = when {
        fast != null && slow != null && fast != slow -> "$fast–$slow"
        else -> fast ?: slow
    } ?: return null
    return "$band $suffix"
}

/** "Lap 3" and the time on the lap so far, once a lap has been tapped on this item. */
private fun sessionLapTile(run: WorkoutActiveRun, step: WorkoutSessionStep.CardioLeg): Pair<String, String>? {
    val laps = run.sessionLapsFor(step.segmentId, step.itemId)
    if (laps.isEmpty()) return null
    val soFar = run.sessionCardioItemElapsedSeconds(step, nowWorkoutEpochSeconds())
    return "Lap ${laps.size + 1}" to formatCardioElapsedClock((soFar - laps.last().elapsedSeconds).coerceAtLeast(0))
}

/** Time between fixes, leaving out gaps (pauses, lost GPS) the way the splits do. */
private fun movingSecondsOf(points: List<CardioGpsPoint>): Int =
    points.zipWithNext { a, b -> (b.epochSeconds - a.epochSeconds).coerceAtLeast(0L) }
        .filter { it <= CardioGpsSplits.DEFAULT_MAX_GAP_SECONDS }
        .sum()
        .toInt()

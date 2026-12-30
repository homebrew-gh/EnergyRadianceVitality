package com.erv.app.ui.navigation

import com.erv.app.ui.theme.ervTopAppBarColors
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.erv.app.data.UserPreferences
import com.erv.app.nostr.AmberLauncherHost
import com.erv.app.nostr.KeyManager
import com.erv.app.nostr.EventSigner
import com.erv.app.nostr.RelayPool
import com.erv.app.lighttherapy.LightLibraryState
import com.erv.app.lighttherapy.LightTherapyRepository
import com.erv.app.supplements.SupplementLibraryState
import com.erv.app.ui.dashboard.DashboardScreen
import com.erv.app.ui.dashboard.DashboardViewModel
import com.erv.app.ui.lighttherapy.LightLogScreen
import com.erv.app.ui.lighttherapy.LightTherapyCategoryScreen
import com.erv.app.ui.settings.SettingsScreen
import com.erv.app.cardio.CardioLibraryState
import com.erv.app.cardio.CardioRepository
import com.erv.app.supplements.SupplementRepository
import com.erv.app.ui.cardio.CardioCategoryScreen
import com.erv.app.ui.cardio.CardioLogScreen
import com.erv.app.ui.cardio.CardioSessionDetailScreen
import com.erv.app.ui.weighttraining.WeightLiveWorkoutViewModel
import com.erv.app.ui.cardio.CardioLiveWorkoutViewModel
import com.erv.app.ui.weighttraining.WeightExerciseDetailScreen
import com.erv.app.ui.weighttraining.WeightTrainingCategoryScreen
import com.erv.app.ui.weighttraining.WeightTrainingLogScreen
import com.erv.app.data.BodyWeightUnit
import com.erv.app.stretching.StretchLibraryState
import com.erv.app.stretching.StretchingRepository
import com.erv.app.ui.stretching.StretchingCategoryScreen
import com.erv.app.ui.stretching.StretchingLogScreen
import com.erv.app.heatcold.HeatColdLibraryState
import com.erv.app.heatcold.HeatColdMode
import com.erv.app.heatcold.HeatColdRepository
import com.erv.app.fasting.FastingRepository
import com.erv.app.programs.ProgramRepository
import com.erv.app.reminders.RoutineReminderRepository
import com.erv.app.unifiedroutines.UnifiedRoutineLibraryState
import com.erv.app.unifiedroutines.UnifiedRoutineRepository
import com.erv.app.bodytracker.BodyTrackerRepository
import com.erv.app.ui.bodytracker.BodyTrackerCategoryScreen
import com.erv.app.ui.bodytracker.BodyTrackerLogScreen
import com.erv.app.ui.standards.StandardsScreen
import com.erv.app.weighttraining.WeightLibraryState
import com.erv.app.weighttraining.WeightRepository
import com.erv.app.ui.heatcold.HeatColdCategoryScreen
import com.erv.app.ui.heatcold.HeatColdLogScreen
import com.erv.app.ui.fasting.FastingLogScreen
import com.erv.app.ui.fasting.FastingScreen
import com.erv.app.ui.programs.ProgramDetailScreen
import com.erv.app.ui.programs.ProgramsCategoryScreen
import com.erv.app.ui.supplements.SupplementCategoryScreen
import com.erv.app.ui.supplements.SupplementDetailScreen
import com.erv.app.ui.supplements.SupplementLogScreen
import com.erv.app.ui.training.TrainingCategoryScreen
import com.erv.app.ui.workouts.WorkoutComposerScreen
import com.erv.app.ui.workouts.WorkoutLibraryScreen
import com.erv.app.ui.workouts.workoutPlannedItemLabelContext
import com.erv.app.cardio.CardioDistanceUnit
import com.erv.app.ui.workouts.WorkoutLiveRunScreen
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.erv.app.stretching.StretchingSync
import com.erv.app.ui.cardio.CardioWorkoutSummaryFullScreen
import com.erv.app.ui.stretching.GuidedStretchController
import com.erv.app.ui.stretching.GuidedStretchOutcome
import com.erv.app.ui.stretching.StretchWorkoutSummaryFullScreen
import com.erv.app.ui.theme.ErvDarkTherapyRedDark
import com.erv.app.ui.theme.ErvDarkTherapyRedGlow
import com.erv.app.ui.theme.ErvDarkTherapyRedMid
import com.erv.app.ui.theme.ErvLightTherapyRedDark
import com.erv.app.ui.theme.ErvLightTherapyRedGlow
import com.erv.app.ui.theme.ErvLightTherapyRedMid
import com.erv.app.ui.weighttraining.WeightWorkoutSummaryFullScreen
import com.erv.app.ui.workouts.PendingWorkoutSummary
import com.erv.app.ui.workouts.WorkoutSummaryViewModel
import com.erv.app.weighttraining.WeightSync
import com.erv.app.workouts.WorkoutLibraryState
import com.erv.app.workouts.WorkoutLoggedItemKind
import com.erv.app.workouts.WorkoutRepository
import com.erv.app.workouts.activeWorkoutMobilityLaunch
import com.erv.app.workouts.guidedStretchBlock
import com.erv.app.workouts.isStarted
import com.erv.app.workouts.linkFor
import com.erv.app.workouts.sessionPlan
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

object Routes {
    const val DASHBOARD = "dashboard"
    const val SETTINGS = "settings"
    const val SERVER = "server"
    fun category(id: String) = "category/$id"
    fun supplementDetail(id: String) = "category/supplements/detail/$id"
    const val supplementLog = "category/supplements/log"
    const val lightTherapyLog = "category/light_therapy/log"
    const val cardioLog = "category/cardio/log"
    const val cardioLogOpenCalendarRoute = "category/cardio/log/open/{logDate}"
    fun cardioLogOpenCalendar(logDateIso: String) = "category/cardio/log/open/$logDateIso"
    const val cardioSessionDetailRoute = "category/cardio/log/session/{logDate}/{sessionId}"
    fun cardioSessionDetail(logDateIso: String, sessionId: String) =
        "category/cardio/log/session/$logDateIso/$sessionId"
    const val cardioCategory = "category/cardio"
    const val cardioCategoryRoute = "category/cardio?tab={tab}"
    fun cardioCategoryTab(tab: String) = "category/cardio?tab=$tab"
    const val cardioCategoryNewWorkout = "category/cardio?openNewWorkout=true"
    const val weightTrainingCategory = "category/weight_training"
    const val weightTrainingCategoryRoute = "category/weight_training?tab={tab}"
    fun weightTrainingCategoryTab(tab: String) = "category/weight_training?tab=$tab"
    const val trainingCategory = "category/training"
    const val workoutLibrary = "category/training/workouts"
    const val workoutComposerRoute = "category/training/workouts/edit/{workoutId}"
    fun workoutComposer(workoutId: String) = "category/training/workouts/edit/$workoutId"
    const val workoutComposerNew = "category/training/workouts/edit/new"
    const val workoutRunRoute = "category/training/workouts/run/{workoutId}"
    fun workoutRun(workoutId: String) = "category/training/workouts/run/$workoutId"
    const val weightTrainingLog = "category/weight_training/log"
    const val weightTrainingLogOpenCalendarRoute = "category/weight_training/log/open/{logDate}"
    fun weightTrainingLogOpenCalendar(logDateIso: String) = "category/weight_training/log/open/$logDateIso"
    const val weightExerciseDetailRoute = "category/weight_training/exercise/{exerciseId}"
    fun weightExerciseDetail(exerciseId: String) = "category/weight_training/exercise/$exerciseId"
    const val heatColdLog = "category/heat_cold/log"
    const val fasting = "category/fasting"
    const val fastingLog = "category/fasting/log"
    const val stretchingLog = "category/stretching/log"
    const val stretchingCategoryRoute = "category/stretching?tab={tab}"
    fun stretchingCategoryTab(tab: String) = "category/stretching?tab=$tab"
    const val programsCategory = "category/programs"
    const val programDetailRoute = "category/programs/{programId}"
    fun programDetail(programId: String) = "category/programs/$programId"
    const val bodyTracker = "category/body_tracker"
    const val bodyTrackerLog = "category/body_tracker/log"
    const val bodyTrackerLogOpenCalendarRoute = "category/body_tracker/log/open/{logDate}"
    fun bodyTrackerLogOpenCalendar(logDateIso: String) = "category/body_tracker/log/open/$logDateIso"
    const val bodyTrackerDayRoute = "category/body_tracker/day/{date}"
    fun bodyTrackerDay(dateIso: String) = "category/body_tracker/day/$dateIso"
    const val standards = "standards"

    /** Cardio flows show live HR in-session; the global HR strip above the nav host is redundant there. */
    fun isCardioDestination(route: String?): Boolean =
        route != null && route.startsWith("category/cardio")
}

@Composable
fun ErvNavHost(
    navController: NavHostController,
    keyManager: KeyManager,
    amberHost: AmberLauncherHost,
    userPreferences: UserPreferences,
    dashboardViewModel: DashboardViewModel,
    supplementRepository: SupplementRepository,
    lightTherapyRepository: LightTherapyRepository,
    cardioRepository: CardioRepository,
    weightRepository: WeightRepository,
    heatColdRepository: HeatColdRepository,
    fastingRepository: FastingRepository,
    stretchingRepository: StretchingRepository,
    programRepository: ProgramRepository,
    unifiedRoutineRepository: UnifiedRoutineRepository,
    workoutRepository: WorkoutRepository,
    bodyTrackerRepository: BodyTrackerRepository,
    reminderRepository: RoutineReminderRepository,
    weightLiveWorkoutViewModel: WeightLiveWorkoutViewModel,
    cardioLiveWorkoutViewModel: CardioLiveWorkoutViewModel,
    workoutSummaryViewModel: WorkoutSummaryViewModel,
    relayPool: RelayPool?,
    signer: EventSigner?,
    pendingReminderRoutineId: StateFlow<String?>,
    consumePendingReminderRoutineId: () -> Unit,
    navigateToWeightLiveWorkout: MutableStateFlow<Boolean>,
    navigateToCardioLiveWorkout: MutableStateFlow<Boolean>,
    navigateToFasting: MutableStateFlow<Boolean>,
    navigateToWorkoutRun: MutableStateFlow<String?>,
    onRelaysChanged: () -> Unit = {},
    onPullRelayData: suspend () -> Unit = {},
    showDeferNostrLoginEntry: Boolean = false,
    onRequestNostrLogin: () -> Unit = {},
    onNostrChanged: () -> Unit = {},
    onLogout: () -> Unit,
    onAllDataDeleted: () -> Unit,
    modifier: Modifier = Modifier
) {
    val rootScope = rememberCoroutineScope()
    val appContext = LocalContext.current.applicationContext
    val pendingRoutineId = pendingReminderRoutineId.collectAsState(initial = null).value
    val openWeightLive by navigateToWeightLiveWorkout.collectAsState()
    val openCardioLive by navigateToCardioLiveWorkout.collectAsState()
    val openFasting by navigateToFasting.collectAsState()
    val openWorkoutRunId by navigateToWorkoutRun.collectAsState()
    val pendingSummary by workoutSummaryViewModel.pendingSummary.collectAsState()
    val guidedStretchState by GuidedStretchController.state.collectAsState()
    // Root-level guided stretch completion handler: runs in rootScope after clear() so clearing
    // the controller state can never cancel persistence, workout progression, or summary display.
    LaunchedEffect(guidedStretchState?.outcome) {
        val ended = guidedStretchState ?: return@LaunchedEffect
        val outcome = ended.outcome ?: return@LaunchedEffect
        GuidedStretchController.clear()
        rootScope.launch {
            val owner = ended.workoutOwner
            if (owner != null) {
                if (outcome !is GuidedStretchOutcome.Finished) return@launch
                val run = workoutRepository.currentState().activeRun?.takeIf { it.workoutId == owner.workoutId }
                val block = run?.sessionPlan()?.guidedStretchBlock(owner.firstStepIndex, stretchingRepository.catalog)
                if (block != null && block.steps.size == ended.steps.size) {
                    workoutRepository.applySessionEvents(
                        block.recordEvents(ended.heldStepIndexes),
                        atStepIndex = owner.firstStepIndex,
                    )
                    val targetRoute = Routes.workoutRun(owner.workoutId)
                    val onTargetRun = navController.currentBackStackEntry?.destination?.route == Routes.workoutRunRoute &&
                        navController.currentBackStackEntry?.arguments?.getString("workoutId") == owner.workoutId
                    if (!onTargetRun && !navController.popBackStack(targetRoute, false)) {
                        navController.navigate(targetRoute) { launchSingleTop = true }
                    }
                }
                return@launch
            }
            val wState = workoutRepository.currentState()
            val hasExplicitMobilityLaunch = wState.activeRun?.lastLaunchedSegmentId != null &&
                wState.activeRun.lastLaunchedItemId != null
            val workoutLaunch = if (hasExplicitMobilityLaunch) wState.activeWorkoutMobilityLaunch() else null
            if (outcome !is GuidedStretchOutcome.Finished) {
                if (workoutLaunch != null) {
                    val targetRoute = Routes.workoutRun(workoutLaunch.workoutId)
                    if (!navController.popBackStack(targetRoute, false)) {
                        navController.navigate(targetRoute) { launchSingleTop = true }
                    }
                }
                return@launch
            }
            val result = outcome.result
            val today = LocalDate.now()
            val workoutLink = workoutLaunch?.let { launch ->
                wState.activeRun?.linkFor(launch.segmentId, launch.itemId)
            }
            val saved = stretchingRepository.logSession(
                date = today,
                routineId = ended.routineId,
                routineName = ended.routineName,
                stretchIds = result.stretchIds,
                totalMinutes = result.totalMinutes,
                workoutLink = workoutLink,
            )
            if (relayPool != null && signer != null) {
                val urls = keyManager.relayUrlsForKind30078Publish()
                launch {
                    runCatching {
                        stretchingRepository.currentState().logFor(today)?.let { log ->
                            StretchingSync.publishDailyLog(appContext, relayPool, signer, log, urls)
                        }
                    }
                }
            }
            if (workoutLaunch != null) {
                workoutRepository.completeLaunchedItem(
                    logDate = today.toString(),
                    entryId = saved.id,
                    kind = WorkoutLoggedItemKind.MOBILITY,
                )
                val targetRoute = Routes.workoutRun(workoutLaunch.workoutId)
                if (!navController.popBackStack(targetRoute, false)) {
                    navController.navigate(targetRoute) { launchSingleTop = true }
                }
            } else {
                workoutSummaryViewModel.show(
                    PendingWorkoutSummary.Stretch(
                        key = saved.id,
                        session = saved,
                        logDate = today,
                        activeSeconds = ended.activeSeconds.takeIf { it > 0 },
                    ),
                )
            }
        }
    }
    LaunchedEffect(pendingRoutineId) {
        if (pendingRoutineId != null) {
            navController.navigate(Routes.DASHBOARD) {
                launchSingleTop = true
            }
        }
    }
    LaunchedEffect(openWeightLive) {
        if (openWeightLive) {
            weightLiveWorkoutViewModel.setLiveWorkoutUiExpanded(true)
            navController.navigate(Routes.weightTrainingCategory) {
                launchSingleTop = true
            }
            navigateToWeightLiveWorkout.value = false
        }
    }
    LaunchedEffect(openCardioLive) {
        if (openCardioLive) {
            cardioLiveWorkoutViewModel.setCardioLiveUiExpanded(true)
            navController.navigate(Routes.cardioCategory) {
                launchSingleTop = true
            }
            navigateToCardioLiveWorkout.value = false
        }
    }
    LaunchedEffect(openFasting) {
        if (openFasting) {
            navController.navigate(Routes.fasting) {
                launchSingleTop = true
            }
            navigateToFasting.value = false
        }
    }
    // The guided stretch notification was tapped: show the Stretching screen, which draws the running routine.
    val openGuidedStretch by com.erv.app.ui.stretching.GuidedStretchController.openRequests.collectAsState()
    LaunchedEffect(openGuidedStretch) {
        if (!openGuidedStretch) return@LaunchedEffect
        com.erv.app.ui.stretching.GuidedStretchController.openRequests.value = false
        val guided = com.erv.app.ui.stretching.GuidedStretchController.state.value
        val owner = guided?.workoutOwner
        when {
            guided == null -> Unit
            // A workout's stretch block plays on the workout screen.
            owner != null -> navController.navigate(Routes.workoutRun(owner.workoutId)) {
                launchSingleTop = true
            }
            else -> navController.navigate(Routes.stretchingCategoryTab("Routines")) {
                launchSingleTop = true
            }
        }
    }
    // The wellness timer notification was tapped: open the section whose timer is running.
    val openWellnessTimer by com.erv.app.ui.wellness.WellnessTimerController.openRequests.collectAsState()
    LaunchedEffect(openWellnessTimer) {
        if (!openWellnessTimer) return@LaunchedEffect
        com.erv.app.ui.wellness.WellnessTimerController.openRequests.value = false
        val route = when (com.erv.app.ui.wellness.WellnessTimerController.state.value?.kind) {
            com.erv.app.ui.wellness.WellnessTimerKind.LIGHT -> Routes.category("light_therapy")
            com.erv.app.ui.wellness.WellnessTimerKind.SAUNA,
            com.erv.app.ui.wellness.WellnessTimerKind.COLD_PLUNGE -> Routes.category("heat_cold")
            null -> null
        }
        if (route != null) {
            navController.navigate(route) { launchSingleTop = true }
        }
    }
    LaunchedEffect(openWorkoutRunId) {
        val workoutId = openWorkoutRunId ?: return@LaunchedEffect
        navController.navigate(Routes.workoutRun(workoutId)) {
            launchSingleTop = true
        }
        navigateToWorkoutRun.value = null
    }
    Box(modifier = modifier) {
    NavHost(
        navController = navController,
        startDestination = Routes.DASHBOARD,
        modifier = Modifier.fillMaxSize(),
    ) {
        composable(Routes.DASHBOARD) {
            DashboardScreen(
                onNavigateToSettings = {
                    navController.navigate(Routes.SETTINGS)
                },
                supplementRepository = supplementRepository,
                lightTherapyRepository = lightTherapyRepository,
                cardioRepository = cardioRepository,
                weightRepository = weightRepository,
                bodyTrackerRepository = bodyTrackerRepository,
                weightLiveWorkoutViewModel = weightLiveWorkoutViewModel,
                cardioLiveWorkoutViewModel = cardioLiveWorkoutViewModel,
                workoutSummaryViewModel = workoutSummaryViewModel,
                userPreferences = userPreferences,
                relayPool = relayPool,
                signer = signer,
                pendingReminderRoutineId = pendingRoutineId,
                onConsumePendingReminderRoutineId = consumePendingReminderRoutineId,
                onNavigateToCategory = { category ->
                    navController.navigate(category.route)
                },
                onOpenCardioNewWorkout = {
                    navController.navigate(Routes.cardioCategoryNewWorkout) {
                        launchSingleTop = true
                    }
                },
                onOpenCardioLogBackfill = { dashboardDate ->
                    navController.navigate(Routes.cardioLogOpenCalendar(dashboardDate.toString())) {
                        launchSingleTop = true
                    }
                },
                onOpenWeightLogBackfill = { dashboardDate ->
                    navController.navigate(Routes.weightTrainingLogOpenCalendar(dashboardDate.toString())) {
                        launchSingleTop = true
                    }
                },
                onOpenWeightExercisesTab = {
                    navController.navigate(Routes.weightTrainingCategoryTab("Exercises")) {
                        launchSingleTop = true
                    }
                },
                onOpenWeightRoutinesTab = {
                    navController.navigate(Routes.weightTrainingCategoryTab("Routines")) {
                        launchSingleTop = true
                    }
                },
                onOpenHeatColdLog = {
                    navController.navigate(Routes.heatColdLog) { launchSingleTop = true }
                },
                onOpenWorkoutRun = { workoutId ->
                    navController.navigate(Routes.workoutRun(workoutId)) {
                        launchSingleTop = true
                    }
                },
                onOpenStandards = {
                    navController.navigate(Routes.standards) { launchSingleTop = true }
                },
                heatColdRepository = heatColdRepository,
                stretchingRepository = stretchingRepository,
                programRepository = programRepository,
                workoutRepository = workoutRepository,
                viewModel = dashboardViewModel
            )
        }

        composable(Routes.SETTINGS) {
            SettingsScreen(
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
                workoutRepository = workoutRepository,
                bodyTrackerRepository = bodyTrackerRepository,
                reminderRepository = reminderRepository,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() },
                onRelaysChanged = onRelaysChanged,
                onPullRelayData = onPullRelayData,
                showDeferNostrLoginEntry = showDeferNostrLoginEntry,
                onRequestNostrLogin = onRequestNostrLogin,
                amberHost = amberHost,
                onNostrChanged = onNostrChanged,
                onLogout = onLogout,
                onAllDataDeleted = onAllDataDeleted,
                onOpenServer = { navController.navigate(Routes.SERVER) { launchSingleTop = true } },
            )
        }

        composable(Routes.SERVER) {
            val unit by userPreferences.weightTrainingLoadUnit.collectAsState(initial = com.erv.app.data.BodyWeightUnit.LB)
            com.erv.app.ui.server.ServerScreen(
                signer = signer,
                amberHost = amberHost,
                weightUnit = unit,
                onBack = { navController.popBackStack() },
            )
        }

        composable(Routes.category("supplements")) {
            SupplementCategoryScreen(
                repository = supplementRepository,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() },
                onOpenLog = {
                    navController.navigate(Routes.supplementLog) {
                        launchSingleTop = true
                    }
                },
                onOpenSupplementDetail = { id ->
                    navController.navigate(Routes.supplementDetail(id))
                }
            )
        }

        composable(Routes.supplementLog) {
            val state = supplementRepository.state.collectAsState(initial = SupplementLibraryState()).value
            SupplementLogScreen(
                repository = supplementRepository,
                state = state,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() }
            )
        }

        composable(Routes.category("light_therapy")) {
            LightTherapyCategoryScreen(
                repository = lightTherapyRepository,
                userPreferences = userPreferences,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() },
                onOpenLog = {
                    navController.navigate(Routes.lightTherapyLog) { launchSingleTop = true }
                }
            )
        }

        composable(Routes.lightTherapyLog) {
            val state = lightTherapyRepository.state.collectAsState(initial = LightLibraryState()).value
            LightLogScreen(
                repository = lightTherapyRepository,
                state = state,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() }
            )
        }

        composable(Routes.cardioCategoryNewWorkout) {
            CardioCategoryScreen(
                repository = cardioRepository,
                workoutRepository = workoutRepository,
                userPreferences = userPreferences,
                cardioLiveWorkoutViewModel = cardioLiveWorkoutViewModel,
                weightLiveWorkoutViewModel = weightLiveWorkoutViewModel,
                workoutSummaryViewModel = workoutSummaryViewModel,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() },
                onReturnToWorkoutRun = { workoutId ->
                    if (!navController.popBackStack(Routes.workoutRun(workoutId), false)) {
                        navController.navigate(Routes.workoutRun(workoutId)) { launchSingleTop = true }
                    }
                },
                onOpenLog = {
                    navController.navigate(Routes.cardioLog) { launchSingleTop = true }
                },
                initialOpenNewWorkout = true,
                onConsumedInitialOpenNewWorkout = {}
            )
        }

        composable(
            route = Routes.cardioCategoryRoute,
            arguments = listOf(navArgument("tab") {
                type = NavType.StringType
                defaultValue = "Activities"
            })
        ) { backStackEntry ->
            val initialTab = backStackEntry.arguments?.getString("tab") ?: "Activities"
            CardioCategoryScreen(
                repository = cardioRepository,
                workoutRepository = workoutRepository,
                userPreferences = userPreferences,
                cardioLiveWorkoutViewModel = cardioLiveWorkoutViewModel,
                weightLiveWorkoutViewModel = weightLiveWorkoutViewModel,
                workoutSummaryViewModel = workoutSummaryViewModel,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() },
                onReturnToWorkoutRun = { workoutId ->
                    if (!navController.popBackStack(Routes.workoutRun(workoutId), false)) {
                        navController.navigate(Routes.workoutRun(workoutId)) { launchSingleTop = true }
                    }
                },
                onOpenLog = {
                    navController.navigate(Routes.cardioLog) { launchSingleTop = true }
                },
                initialTab = initialTab,
                initialOpenNewWorkout = false,
                onConsumedInitialOpenNewWorkout = {}
            )
        }

        composable(Routes.cardioLog) {
            val cardioState by cardioRepository.state.collectAsState(initial = CardioLibraryState())
            CardioLogScreen(
                repository = cardioRepository,
                state = cardioState,
                userPreferences = userPreferences,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() },
                onOpenSessionDetail = { logDate, sessionId ->
                    navController.navigate(Routes.cardioSessionDetail(logDate.toString(), sessionId))
                }
            )
        }

        composable(
            route = Routes.cardioLogOpenCalendarRoute,
            arguments = listOf(navArgument("logDate") { type = NavType.StringType })
        ) { backStackEntry ->
            val logDateStr = backStackEntry.arguments?.getString("logDate").orEmpty()
            val initialDate = runCatching { LocalDate.parse(logDateStr) }.getOrElse { LocalDate.now() }
            val cardioState by cardioRepository.state.collectAsState(initial = CardioLibraryState())
            CardioLogScreen(
                repository = cardioRepository,
                state = cardioState,
                userPreferences = userPreferences,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() },
                onOpenSessionDetail = { logDate, sessionId ->
                    navController.navigate(Routes.cardioSessionDetail(logDate.toString(), sessionId))
                },
                initialSelectedDate = initialDate,
                openCalendarInitially = true
            )
        }

        composable(
            route = Routes.cardioSessionDetailRoute,
            arguments = listOf(
                navArgument("logDate") { type = NavType.StringType },
                navArgument("sessionId") { type = NavType.StringType }
            )
        ) { backStackEntry ->
            val logDateStr = backStackEntry.arguments?.getString("logDate").orEmpty()
            val sessionId = backStackEntry.arguments?.getString("sessionId").orEmpty()
            val logDate = runCatching { LocalDate.parse(logDateStr) }.getOrElse { LocalDate.now() }
            val cardioState by cardioRepository.state.collectAsState(initial = CardioLibraryState())
            CardioSessionDetailScreen(
                state = cardioState,
                logDate = logDate,
                sessionId = sessionId,
                userPreferences = userPreferences,
                onBack = { navController.popBackStack() }
            )
        }

        composable(
            route = Routes.weightTrainingCategoryRoute,
            arguments = listOf(navArgument("tab") {
                type = NavType.StringType
                defaultValue = "Exercises"
            })
        ) { backStackEntry ->
            val initialTab = backStackEntry.arguments?.getString("tab") ?: "Exercises"
            WeightTrainingCategoryScreen(
                repository = weightRepository,
                workoutRepository = workoutRepository,
                liveWorkoutViewModel = weightLiveWorkoutViewModel,
                cardioLiveWorkoutViewModel = cardioLiveWorkoutViewModel,
                workoutSummaryViewModel = workoutSummaryViewModel,
                userPreferences = userPreferences,
                initialTab = initialTab,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() },
                onReturnToWorkoutRun = { workoutId ->
                    if (!navController.popBackStack(Routes.workoutRun(workoutId), false)) {
                        navController.navigate(Routes.workoutRun(workoutId)) { launchSingleTop = true }
                    }
                },
                onReturnToWorkoutLibrary = {
                    // Single pop that clears the weight-training category and the composed run
                    // off the back stack at once, landing directly on the workout library.
                    if (!navController.popBackStack(Routes.workoutLibrary, false)) {
                        navController.navigate(Routes.workoutLibrary) { launchSingleTop = true }
                    }
                },
                onOpenLog = {
                    navController.navigate(Routes.weightTrainingLog) { launchSingleTop = true }
                },
                onOpenExerciseDetail = { exerciseId ->
                    navController.navigate(Routes.weightExerciseDetail(exerciseId))
                }
            )
        }

        composable(Routes.trainingCategory) {
            val programsState by programRepository.state.collectAsState(initial = com.erv.app.programs.ProgramsLibraryState())
            val workoutState by workoutRepository.state.collectAsState(initial = WorkoutLibraryState())
            val weightState by weightRepository.state.collectAsState(initial = WeightLibraryState())
            val cardioState by cardioRepository.state.collectAsState(initial = CardioLibraryState())
            val stretchState by stretchingRepository.state.collectAsState(initial = StretchLibraryState())
            val loadUnit by userPreferences.weightTrainingLoadUnit.collectAsState(initial = BodyWeightUnit.LB)
            val distanceUnit by userPreferences.cardioDistanceUnit.collectAsState(initial = CardioDistanceUnit.MILES)
            TrainingCategoryScreen(
                loadUnit = loadUnit,
                distanceUnit = distanceUnit,
                programsState = programsState,
                workoutState = workoutState,
                workoutRepository = workoutRepository,
                weightState = weightState,
                cardioState = cardioState,
                stretchState = stretchState,
                stretchCatalog = stretchingRepository.catalog,
                keyManager = keyManager,
                relayPool = relayPool,
                signer = signer,
                onPullFromRelay = onPullRelayData,
                onBack = { navController.popBackStack() },
                onOpenWeeklyPlanner = {
                    navController.navigate(Routes.programsCategory) { launchSingleTop = true }
                },
                onOpenComposer = { workoutId ->
                    if (workoutId == null) {
                        navController.navigate(Routes.workoutComposerNew) { launchSingleTop = true }
                    } else {
                        navController.navigate(Routes.workoutComposer(workoutId)) { launchSingleTop = true }
                    }
                },
                onRunWorkout = { workoutId ->
                    navController.navigate(Routes.workoutRun(workoutId)) { launchSingleTop = true }
                },
            )
        }

        composable(Routes.workoutLibrary) {
            val workoutState by workoutRepository.state.collectAsState(initial = WorkoutLibraryState())
            val weightState by weightRepository.state.collectAsState(initial = WeightLibraryState())
            val loadUnit by userPreferences.weightTrainingLoadUnit.collectAsState(initial = BodyWeightUnit.LB)
            val distanceUnit by userPreferences.cardioDistanceUnit.collectAsState(initial = CardioDistanceUnit.MILES)
            val labelContext = remember(weightState) {
                workoutPlannedItemLabelContext(weightState, stretchingRepository.catalog)
            }
            WorkoutLibraryScreen(
                plannedItemContext = labelContext,
                loadUnit = loadUnit,
                distanceUnit = distanceUnit,
                state = workoutState,
                repository = workoutRepository,
                keyManager = keyManager,
                relayPool = relayPool,
                signer = signer,
                onPullFromRelay = onPullRelayData,
                onBack = { navController.popBackStack() },
                onOpenComposer = { workoutId ->
                    if (workoutId == null) {
                        navController.navigate(Routes.workoutComposerNew) { launchSingleTop = true }
                    } else {
                        navController.navigate(Routes.workoutComposer(workoutId)) { launchSingleTop = true }
                    }
                },
                onOpenRun = { workoutId ->
                    navController.navigate(Routes.workoutRun(workoutId)) { launchSingleTop = true }
                },
            )
        }

        composable(Routes.workoutComposerNew) {
            val weightState by weightRepository.state.collectAsState(initial = WeightLibraryState())
            val cardioState by cardioRepository.state.collectAsState(initial = CardioLibraryState())
            WorkoutComposerScreen(
                existing = null,
                repository = workoutRepository,
                weightState = weightState,
                cardioState = cardioState,
                stretchCatalog = stretchingRepository.catalog,
                keyManager = keyManager,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() },
                onSaved = {
                    navController.popBackStack()
                },
            )
        }

        composable(
            route = Routes.workoutComposerRoute,
            arguments = listOf(navArgument("workoutId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val workoutId = backStackEntry.arguments?.getString("workoutId").orEmpty()
            val workoutState by workoutRepository.state.collectAsState(initial = WorkoutLibraryState())
            val weightState by weightRepository.state.collectAsState(initial = WeightLibraryState())
            val cardioState by cardioRepository.state.collectAsState(initial = CardioLibraryState())
            WorkoutComposerScreen(
                existing = workoutState.workoutById(workoutId),
                repository = workoutRepository,
                weightState = weightState,
                cardioState = cardioState,
                stretchCatalog = stretchingRepository.catalog,
                keyManager = keyManager,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() },
                onSaved = {
                    navController.popBackStack()
                },
            )
        }

        composable(
            route = Routes.workoutRunRoute,
            arguments = listOf(navArgument("workoutId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val workoutId = backStackEntry.arguments?.getString("workoutId").orEmpty()
            val workoutState by workoutRepository.state.collectAsState(initial = WorkoutLibraryState())
            val weightState by weightRepository.state.collectAsState(initial = WeightLibraryState())
            val cardioState by cardioRepository.state.collectAsState(initial = CardioLibraryState())
            WorkoutLiveRunScreen(
                workoutId = workoutId,
                repository = workoutRepository,
                cardioRepository = cardioRepository,
                weightRepository = weightRepository,
                stretchingRepository = stretchingRepository,
                activeRun = workoutState.activeRun?.takeIf { it.workoutId == workoutId },
                otherRunInProgress = workoutState.activeRun?.takeIf {
                    it.workoutId != workoutId && it.isStarted()
                },
                // A standalone workout (Quick Start) lives only in its run.
                workout = workoutState.workoutById(workoutId)
                    ?: workoutState.activeRun?.takeIf { it.workoutId == workoutId && it.standalone != null }?.workoutSnapshot,
                weightState = weightState,
                cardioState = cardioState,
                userPreferences = userPreferences,
                weightLiveWorkoutViewModel = weightLiveWorkoutViewModel,
                cardioLiveWorkoutViewModel = cardioLiveWorkoutViewModel,
                workoutSummaryViewModel = workoutSummaryViewModel,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() },
                onResumeOtherRun = { otherWorkoutId ->
                    navController.navigate(Routes.workoutRun(otherWorkoutId)) {
                        popUpTo(Routes.workoutRunRoute) { inclusive = true }
                        launchSingleTop = true
                    }
                },
                onOpenWeightCategory = {
                    navController.navigate(Routes.weightTrainingCategory) { launchSingleTop = true }
                },
                onOpenWeightLog = {
                    navController.navigate(Routes.weightTrainingLog) {
                        popUpTo(Routes.workoutRunRoute) { inclusive = true }
                        launchSingleTop = true
                    }
                },
                onOpenCardioCategory = {
                    navController.navigate(Routes.cardioCategory) { launchSingleTop = true }
                },
                onOpenStretchCategory = {
                    navController.navigate(Routes.category("stretching")) { launchSingleTop = true }
                },
                onStretchForToday = {
                    com.erv.app.ui.stretching.StretchBuildForTodayRequests.request()
                    navController.navigate(Routes.stretchingCategoryTab("Routines")) { launchSingleTop = true }
                },
                onOpenExerciseDetail = { exerciseId ->
                    navController.navigate(Routes.weightExerciseDetail(exerciseId))
                },
            )
        }

        composable(Routes.weightTrainingLog) {
            WeightTrainingLogScreen(
                repository = weightRepository,
                workoutRepository = workoutRepository,
                userPreferences = userPreferences,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() }
            )
        }

        composable(Routes.category("heat_cold")) {
            HeatColdCategoryScreen(
                initialMode = HeatColdMode.SAUNA,
                repository = heatColdRepository,
                userPreferences = userPreferences,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() },
                onOpenLog = {
                    navController.navigate(Routes.heatColdLog) { launchSingleTop = true }
                }
            )
        }

        composable(Routes.heatColdLog) {
            val state = heatColdRepository.state.collectAsState(initial = HeatColdLibraryState()).value
            HeatColdLogScreen(
                repository = heatColdRepository,
                state = state,
                userPreferences = userPreferences,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() }
            )
        }

        composable(Routes.fasting) {
            FastingScreen(
                repository = fastingRepository,
                bodyTrackerRepository = bodyTrackerRepository,
                userPreferences = userPreferences,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() },
                onOpenLog = {
                    navController.navigate(Routes.fastingLog) { launchSingleTop = true }
                }
            )
        }

        composable(Routes.fastingLog) {
            FastingLogScreen(
                repository = fastingRepository,
                onBack = { navController.popBackStack() },
                relayPool = relayPool,
                signer = signer,
            )
        }

        composable(
            route = Routes.stretchingCategoryRoute,
            arguments = listOf(navArgument("tab") {
                type = NavType.StringType
                defaultValue = "Stretches"
            })
        ) { backStackEntry ->
            val initialTab = backStackEntry.arguments?.getString("tab") ?: "Stretches"
            StretchingCategoryScreen(
                repository = stretchingRepository,
                workoutRepository = workoutRepository,
                weightRepository = weightRepository,
                cardioRepository = cardioRepository,
                programRepository = programRepository,
                userPreferences = userPreferences,
                relayPool = relayPool,
                signer = signer,
                initialTab = initialTab,
                onBack = { navController.popBackStack() },
                onReturnToWorkoutRun = { workoutId ->
                    if (!navController.popBackStack(Routes.workoutRun(workoutId), false)) {
                        navController.navigate(Routes.workoutRun(workoutId)) { launchSingleTop = true }
                    }
                },
                onOpenLog = {
                    navController.navigate(Routes.stretchingLog) { launchSingleTop = true }
                }
            )
        }

        composable(Routes.stretchingLog) {
            val state = stretchingRepository.state.collectAsState(initial = StretchLibraryState()).value
            StretchingLogScreen(
                repository = stretchingRepository,
                state = state,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() }
            )
        }

        composable(Routes.programsCategory) {
            ProgramsCategoryScreen(
                programRepository = programRepository,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() },
                onOpenProgram = { id ->
                    navController.navigate(Routes.programDetail(id))
                }
            )
        }

        composable(Routes.standards) {
            StandardsScreen(
                userPreferences = userPreferences,
                weightRepository = weightRepository,
                cardioRepository = cardioRepository,
                bodyTrackerRepository = bodyTrackerRepository,
                onBack = { navController.popBackStack() },
            )
        }

        composable(Routes.bodyTracker) {
            BodyTrackerCategoryScreen(
                repository = bodyTrackerRepository,
                userPreferences = userPreferences,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() },
                onOpenLog = {
                    navController.navigate(Routes.bodyTrackerLog) {
                        launchSingleTop = true
                    }
                }
            )
        }

        composable(Routes.bodyTrackerLog) {
            BodyTrackerLogScreen(
                repository = bodyTrackerRepository,
                userPreferences = userPreferences,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() },
                onEditDay = { day -> navController.navigate(Routes.bodyTrackerDay(day.toString())) }
            )
        }

        composable(
            route = Routes.bodyTrackerDayRoute,
            arguments = listOf(navArgument("date") { type = NavType.StringType })
        ) { backStackEntry ->
            val dateStr = backStackEntry.arguments?.getString("date").orEmpty()
            val day = runCatching { LocalDate.parse(dateStr) }.getOrElse { LocalDate.now() }
            BodyTrackerCategoryScreen(
                repository = bodyTrackerRepository,
                userPreferences = userPreferences,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() },
                onOpenLog = null,
                initialDate = day
            )
        }

        composable(
            route = Routes.bodyTrackerLogOpenCalendarRoute,
            arguments = listOf(navArgument("logDate") { type = NavType.StringType })
        ) { backStackEntry ->
            val logDateStr = backStackEntry.arguments?.getString("logDate").orEmpty()
            val initialDate = runCatching { LocalDate.parse(logDateStr) }.getOrElse { LocalDate.now() }
            BodyTrackerLogScreen(
                repository = bodyTrackerRepository,
                userPreferences = userPreferences,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() },
                onEditDay = { day -> navController.navigate(Routes.bodyTrackerDay(day.toString())) },
                initialDate = initialDate,
                openCalendarInitially = true
            )
        }

        composable(
            route = Routes.programDetailRoute,
            arguments = listOf(navArgument("programId") { type = NavType.StringType })
        ) { backStackEntry ->
            val pid = backStackEntry.arguments?.getString("programId").orEmpty()
            val weightState by weightRepository.state.collectAsState(initial = WeightLibraryState())
            val cardioState by cardioRepository.state.collectAsState(initial = CardioLibraryState())
            val stretchState by stretchingRepository.state.collectAsState(initial = StretchLibraryState())
            val unifiedState by unifiedRoutineRepository.state.collectAsState(initial = UnifiedRoutineLibraryState())
            val workoutState by workoutRepository.state.collectAsState(initial = WorkoutLibraryState())
            ProgramDetailScreen(
                programId = pid,
                programRepository = programRepository,
                weightRepository = weightRepository,
                stretchingRepository = stretchingRepository,
                weightState = weightState,
                cardioState = cardioState,
                stretchState = stretchState,
                stretchCatalog = stretchingRepository.catalog,
                unifiedRoutineState = unifiedState,
                workoutState = workoutState,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() },
                onStartWorkout = { workoutId ->
                    // A training block's workout: its run offers Skip Set and Skip Exercise.
                    workoutRepository.noteTrainingBlockLaunch(workoutId)
                    navController.navigate(Routes.workoutRun(workoutId)) { launchSingleTop = true }
                }
            )
        }

        composable(
            route = Routes.weightTrainingLogOpenCalendarRoute,
            arguments = listOf(navArgument("logDate") { type = NavType.StringType })
        ) { backStackEntry ->
            val logDateStr = backStackEntry.arguments?.getString("logDate").orEmpty()
            val initialDate = runCatching { LocalDate.parse(logDateStr) }.getOrElse { LocalDate.now() }
            WeightTrainingLogScreen(
                repository = weightRepository,
                workoutRepository = workoutRepository,
                userPreferences = userPreferences,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() },
                initialSelectedDate = initialDate,
                openCalendarInitially = true
            )
        }

        composable(
            route = Routes.weightExerciseDetailRoute,
            arguments = listOf(navArgument("exerciseId") { type = NavType.StringType })
        ) { backStackEntry ->
            val exerciseId = backStackEntry.arguments?.getString("exerciseId").orEmpty()
            val state by weightRepository.state.collectAsState(initial = WeightLibraryState())
            val loadUnit by userPreferences.weightTrainingLoadUnit.collectAsState(initial = BodyWeightUnit.LB)
            WeightExerciseDetailScreen(
                exerciseId = exerciseId,
                library = state,
                loadUnit = loadUnit,
                repository = weightRepository,
                relayPool = relayPool,
                signer = signer,
                onBack = { navController.popBackStack() }
            )
        }

        composable(
            route = Routes.supplementDetail("{supplementId}"),
            arguments = listOf(navArgument("supplementId") { type = NavType.StringType })
        ) { backStackEntry ->
            val supplementId = backStackEntry.arguments?.getString("supplementId").orEmpty()
            SupplementDetailScreen(
                repository = supplementRepository,
                relayPool = relayPool,
                signer = signer,
                supplementId = supplementId,
                onBack = { navController.popBackStack() }
            )
        }

        categories.forEach { cat ->
            if (cat.id in implementedCategoryIds) return@forEach
            composable(cat.route) {
                ComingSoonScreen(
                    title = cat.label,
                    onBack = { navController.popBackStack() }
                )
            }
        }
    }

    val darkTheme = isSystemInDarkTheme()
    val summaryDark = if (darkTheme) ErvDarkTherapyRedDark else ErvLightTherapyRedDark
    val summaryMid = if (darkTheme) ErvDarkTherapyRedMid else ErvLightTherapyRedMid
    val summaryGlow = if (darkTheme) ErvDarkTherapyRedGlow else ErvLightTherapyRedGlow

    when (val summary = pendingSummary) {
        is PendingWorkoutSummary.Stretch -> {
            StretchWorkoutSummaryFullScreen(
                session = summary.session,
                logDate = summary.logDate,
                catalog = stretchingRepository.catalog,
                activeSeconds = summary.activeSeconds,
                relayPool = relayPool,
                signer = signer,
                onRemoveFromLog = {
                    workoutSummaryViewModel.dismiss(summary.key)
                    rootScope.launch {
                        stretchingRepository.deleteSession(summary.logDate, summary.session.id)
                        if (relayPool != null && signer != null) {
                            val urls = keyManager.relayUrlsForKind30078Publish()
                            runCatching {
                                stretchingRepository.currentState().logFor(summary.logDate)?.let { log ->
                                    StretchingSync.publishDailyLog(appContext, relayPool, signer, log, urls)
                                }
                            }
                        }
                    }
                },
                onOpenLog = {
                    workoutSummaryViewModel.dismiss(summary.key)
                    navController.navigate(Routes.stretchingLog) { launchSingleTop = true }
                },
                onDone = { workoutSummaryViewModel.dismiss(summary.key) },
            )
        }
        is PendingWorkoutSummary.Cardio -> if (!summary.fromWorkoutRun) {
            PendingCardioSummaryOverlay(
                summary = summary,
                cardioRepository = cardioRepository,
                userPreferences = userPreferences,
                workoutSummaryViewModel = workoutSummaryViewModel,
                keyManager = keyManager,
                relayPool = relayPool,
                signer = signer,
                summaryDark = summaryDark,
                summaryMid = summaryMid,
                summaryGlow = summaryGlow,
                rootScope = rootScope,
                appContext = appContext,
            )
        }
        is PendingWorkoutSummary.Weight -> if (!summary.fromWorkoutRun) {
            PendingWeightSummaryOverlay(
                summary = summary,
                weightRepository = weightRepository,
                userPreferences = userPreferences,
                workoutSummaryViewModel = workoutSummaryViewModel,
                keyManager = keyManager,
                relayPool = relayPool,
                signer = signer,
                navController = navController,
                summaryDark = summaryDark,
                summaryMid = summaryMid,
                summaryGlow = summaryGlow,
                rootScope = rootScope,
                appContext = appContext,
            )
        }
        is PendingWorkoutSummary.Composed, null -> Unit
    }
    }
}

@Composable
private fun PendingCardioSummaryOverlay(
    summary: PendingWorkoutSummary.Cardio,
    cardioRepository: CardioRepository,
    userPreferences: UserPreferences,
    workoutSummaryViewModel: WorkoutSummaryViewModel,
    keyManager: KeyManager,
    relayPool: RelayPool?,
    signer: EventSigner?,
    summaryDark: Color,
    summaryMid: Color,
    summaryGlow: Color,
    rootScope: CoroutineScope,
    appContext: android.content.Context,
) {
    val distanceUnit by userPreferences.cardioDistanceUnit.collectAsState(initial = CardioDistanceUnit.MILES)
    CardioWorkoutSummaryFullScreen(
        session = summary.session,
        logDate = summary.logDate,
        repository = cardioRepository,
        elapsedSeconds = summary.elapsedSeconds,
        distanceUnit = distanceUnit,
        dark = summaryDark,
        mid = summaryMid,
        glow = summaryGlow,
        relayPool = relayPool,
        signer = signer,
        userPreferences = userPreferences,
        logged = summary.logged,
        onLogWorkout = if (!summary.logged) {
            {
                rootScope.launch {
                    cardioRepository.addSession(summary.logDate, summary.session)
                    workoutSummaryViewModel.markCardioLogged(summary.key)
                    if (relayPool != null && signer != null) {
                        val urls = keyManager.relayUrlsForKind30078Publish()
                        launch {
                            runCatching {
                                cardioRepository.currentState().logFor(summary.logDate)?.let { log ->
                                    com.erv.app.cardio.CardioSync.publishDailyLog(
                                        appContext,
                                        relayPool,
                                        signer,
                                        log,
                                        urls,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            null
        },
        onDone = { workoutSummaryViewModel.dismiss(summary.key) },
    )
}

@Composable
private fun PendingWeightSummaryOverlay(
    summary: PendingWorkoutSummary.Weight,
    weightRepository: WeightRepository,
    userPreferences: UserPreferences,
    workoutSummaryViewModel: WorkoutSummaryViewModel,
    keyManager: KeyManager,
    relayPool: RelayPool?,
    signer: EventSigner?,
    navController: NavHostController,
    summaryDark: Color,
    summaryMid: Color,
    summaryGlow: Color,
    rootScope: CoroutineScope,
    appContext: android.content.Context,
) {
    val loadUnit by userPreferences.weightTrainingLoadUnit.collectAsState(initial = BodyWeightUnit.LB)
    val weightState by weightRepository.state.collectAsState(initial = WeightLibraryState())
    WeightWorkoutSummaryFullScreen(
        session = summary.session,
        logDate = summary.logDate,
        library = weightState,
        loadUnit = loadUnit,
        userPreferences = userPreferences,
        dark = summaryDark,
        mid = summaryMid,
        glow = summaryGlow,
        relayPool = relayPool,
        signer = signer,
        repository = weightRepository,
        onAfterRoutineSync = {
            if (relayPool != null && signer != null) {
                val urls = keyManager.relayUrlsForKind30078Publish()
                rootScope.launch {
                    val s = weightRepository.currentState()
                    WeightSync.publishExercises(appContext, relayPool, signer, s.exercises, urls)
                    WeightSync.publishRoutines(appContext, relayPool, signer, s.routines, urls)
                }
            }
        },
        onRemoveFromLog = {
            workoutSummaryViewModel.dismiss(summary.key)
            rootScope.launch {
                weightRepository.deleteWorkout(summary.logDate, summary.session.id)
                if (relayPool != null && signer != null) {
                    val urls = keyManager.relayUrlsForKind30078Publish()
                    runCatching {
                        weightRepository.currentState().logFor(summary.logDate)?.let { log ->
                            WeightSync.publishDayLog(appContext, relayPool, signer, log, urls)
                        }
                    }
                }
            }
        },
        onOpenLog = {
            workoutSummaryViewModel.dismiss(summary.key)
            navController.navigate(Routes.weightTrainingLog) { launchSingleTop = true }
        },
        onStretchForToday = {
            workoutSummaryViewModel.dismiss(summary.key)
            com.erv.app.ui.stretching.StretchBuildForTodayRequests.request()
            navController.navigate(Routes.stretchingCategoryTab("Routines")) { launchSingleTop = true }
        },
        onDone = { workoutSummaryViewModel.dismiss(summary.key) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ComingSoonScreen(title: String, onBack: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                colors = ervTopAppBarColors(),
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Coming soon", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(12.dp))
            Text(
                "This feature is under development.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

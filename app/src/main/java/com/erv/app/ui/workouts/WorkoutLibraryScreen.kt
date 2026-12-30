package com.erv.app.ui.workouts

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.erv.app.cardio.CardioBuiltinActivity
import com.erv.app.cardio.CardioDistanceUnit
import com.erv.app.cardio.displayName
import com.erv.app.data.BodyWeightUnit
import com.erv.app.nostr.EventSigner
import com.erv.app.nostr.KeyManager
import com.erv.app.nostr.RelayPool
import com.erv.app.stretching.StretchCatalogEntry
import com.erv.app.ui.theme.ervTopAppBarColors
import com.erv.app.weighttraining.WeightLibraryState
import com.erv.app.weighttraining.WeightRoutine
import com.erv.app.workouts.Workout
import com.erv.app.workouts.WorkoutActiveRun
import com.erv.app.workouts.WorkoutLibraryCardGroup
import com.erv.app.workouts.WorkoutLibraryState
import com.erv.app.workouts.WorkoutPlannedItemLabelContext
import com.erv.app.workouts.WorkoutRepository
import com.erv.app.workouts.WorkoutSegmentKind
import com.erv.app.workouts.WorkoutSync
import com.erv.app.workouts.duplicateCopy
import com.erv.app.workouts.exerciseCount
import com.erv.app.workouts.isStarted
import com.erv.app.workouts.libraryCardGroups
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

/** Names for the exercises, stretches and cardio activities a workout lists. */
fun workoutPlannedItemLabelContext(
    weightState: WeightLibraryState,
    stretchCatalog: List<StretchCatalogEntry>,
): WorkoutPlannedItemLabelContext = WorkoutPlannedItemLabelContext(
    weightExerciseName = { id -> weightState.exercises.firstOrNull { it.id == id }?.name },
    stretchName = { id -> stretchCatalog.firstOrNull { it.id == id }?.name },
    cardioActivityLabel = { activity ->
        runCatching { CardioBuiltinActivity.valueOf(activity) }.getOrNull()?.displayName() ?: activity
    },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkoutLibraryScreen(
    state: WorkoutLibraryState,
    repository: WorkoutRepository,
    keyManager: KeyManager,
    relayPool: RelayPool?,
    signer: EventSigner?,
    onPullFromRelay: suspend () -> Unit = {},
    onBack: () -> Unit,
    onOpenComposer: (String?) -> Unit,
    onOpenRun: (String) -> Unit,
    modifier: Modifier = Modifier,
    plannedItemContext: WorkoutPlannedItemLabelContext = WorkoutPlannedItemLabelContext(),
    loadUnit: BodyWeightUnit = BodyWeightUnit.LB,
    distanceUnit: CardioDistanceUnit = CardioDistanceUnit.MILES,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var deleting by remember { mutableStateOf<Workout?>(null) }
    var syncing by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        syncing = true
        try {
            onPullFromRelay()
        } finally {
            syncing = false
        }
    }

    suspend fun publishLibrary() {
        WorkoutSync.publishLibraryIfSignedIn(
            appContext = context.applicationContext,
            relayPool = relayPool,
            signer = signer,
            state = repository.currentState(),
            dataRelayUrls = keyManager.relayUrlsForKind30078Publish(),
        )
    }

    if (deleting != null) {
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete workout?") },
            text = { Text("“${deleting!!.name}” will be removed from your library.") },
            confirmButton = {
                TextButton(onClick = {
                    val id = deleting!!.id
                    deleting = null
                    scope.launch {
                        repository.deleteWorkout(id)
                        publishLibrary()
                    }
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text("Cancel") }
            },
        )
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        floatingActionButton = {
            FloatingActionButton(onClick = { onOpenComposer(null) }) {
                Icon(Icons.Default.Add, contentDescription = "New workout")
            }
        },
        topBar = {
            TopAppBar(
                title = { Text("Workout Library") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (!com.erv.app.nostr.PrivateRelays.off) IconButton(
                        onClick = {
                            scope.launch {
                                syncing = true
                                try {
                                    onPullFromRelay()
                                } finally {
                                    syncing = false
                                }
                            }
                        },
                        enabled = !syncing && signer != null && relayPool != null,
                    ) {
                        Icon(Icons.Default.Sync, contentDescription = "Sync from relay")
                    }
                },
                colors = ervTopAppBarColors(),
            )
        },
    ) { padding ->
        WorkoutLibraryListContent(
            state = state,
            onRun = onOpenRun,
            onEdit = onOpenComposer,
            onAddWorkout = { onOpenComposer(null) },
            onDuplicate = { workout ->
                scope.launch {
                    repository.upsertWorkout(workout.duplicateCopy())
                    publishLibrary()
                }
            },
            onDelete = { deleting = it },
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            plannedItemContext = plannedItemContext,
            loadUnit = loadUnit,
            distanceUnit = distanceUnit,
        )
    }
}

@Composable
fun WorkoutLibraryListContent(
    state: WorkoutLibraryState,
    onRun: (String) -> Unit,
    onEdit: (String) -> Unit,
    onDuplicate: (Workout) -> Unit,
    onDelete: (Workout) -> Unit,
    modifier: Modifier = Modifier,
    /** Resolves exercise, stretch and cardio names for the exercise list on each card. */
    plannedItemContext: WorkoutPlannedItemLabelContext = WorkoutPlannedItemLabelContext(),
    loadUnit: BodyWeightUnit = BodyWeightUnit.LB,
    distanceUnit: CardioDistanceUnit = CardioDistanceUnit.MILES,
    /** Weight routines offered by Quick Start. */
    weightRoutines: List<WeightRoutine> = emptyList(),
    /** Starts a workout that isn't in the library: empty (null) or from a weight routine. Null hides Quick Start. */
    onQuickStart: ((WeightRoutine?) -> Unit)? = null,
    /** Opens the composer for a brand-new workout from the empty state. */
    onAddWorkout: (() -> Unit)? = null,
) {
    var pickRoutine by remember { mutableStateOf(false) }
    if (pickRoutine && onQuickStart != null) {
        QuickStartRoutineDialog(
            routines = weightRoutines,
            onDismiss = { pickRoutine = false },
            onPick = { routine ->
                pickRoutine = false
                onQuickStart(routine)
            },
        )
    }
    val startedRun = state.activeRun?.takeIf { it.isStarted() }
    LazyColumn(
        modifier = modifier,
        // Bottom room so the last card's buttons clear the New Workout button.
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (onQuickStart != null) {
            item(key = "quick-start") {
                QuickStartCard(
                    hasRoutines = weightRoutines.isNotEmpty(),
                    onEmpty = { onQuickStart(null) },
                    onFromRoutine = { pickRoutine = true },
                )
            }
        }
        item(key = "library-header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Saved Workouts",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (state.workouts.isNotEmpty()) {
                    Text(
                        text = state.workouts.size.toString(),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (state.workouts.isEmpty()) {
            item(key = "library-empty") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(24.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "No workouts yet. Build a workout here or on the web app, then run it live.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (onAddWorkout != null) {
                        Button(onClick = onAddWorkout) {
                            Text("Add a workout")
                        }
                    }
                }
            }
        } else {
            items(state.workouts, key = { it.id }) { workout ->
                WorkoutLibraryCard(
                    workout = workout,
                    plannedItemContext = plannedItemContext,
                    loadUnit = loadUnit,
                    distanceUnit = distanceUnit,
                    inProgressRun = startedRun?.takeIf { it.workoutId == workout.id },
                    onRun = { onRun(workout.id) },
                    onEdit = { onEdit(workout.id) },
                    onDuplicate = { onDuplicate(workout) },
                    onDelete = { onDelete(workout) },
                )
            }
        }
    }
}

private val libraryRunStartFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault())

/** A saved workout: name, every exercise with its target, and Start / Edit / more. */
@Composable
private fun WorkoutLibraryCard(
    workout: Workout,
    plannedItemContext: WorkoutPlannedItemLabelContext,
    loadUnit: BodyWeightUnit,
    distanceUnit: CardioDistanceUnit,
    inProgressRun: WorkoutActiveRun?,
    onRun: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val groups = remember(workout, plannedItemContext, loadUnit, distanceUnit) {
        workout.libraryCardGroups(plannedItemContext, loadUnit, distanceUnit)
    }
    val exerciseCount = groups.exerciseCount()
    var menuOpen by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(scheme.surfaceContainerHigh)
            .then(
                if (inProgressRun != null) {
                    Modifier.border(1.5.dp, scheme.primary, RoundedCornerShape(24.dp))
                } else {
                    Modifier
                }
            )
            .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (inProgressRun != null) {
                    val started = inProgressRun.startedAtEpochSeconds?.let {
                        "Started " + Instant.ofEpochSecond(it).atZone(ZoneId.systemDefault())
                            .format(libraryRunStartFormatter)
                    }
                    Text(
                        text = listOfNotNull("In Progress", started).joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(
                    text = workout.name.ifBlank { "Untitled Workout" },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                val meta = buildList {
                    add(if (exerciseCount == 1) "1 exercise" else "$exerciseCount exercises")
                    if (workout.segments.size > 1) add("${workout.segments.size} sections")
                    addAll(workout.tags.filter { it.isNotBlank() }.take(2))
                }
                Text(
                    text = meta.joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurfaceVariant,
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "More for ${workout.name}")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Duplicate") },
                        leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onDuplicate()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete") },
                        leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                    )
                }
            }
        }
        Column(
            modifier = Modifier.padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            workout.description?.takeIf { it.isNotBlank() }?.let { description ->
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (groups.isEmpty()) {
                Text(
                    text = "No exercises in this workout yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(scheme.surfaceContainerLowest)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    groups.forEach { group -> LibraryExerciseGroup(group) }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onRun,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (inProgressRun != null) "Resume Workout" else "Start Workout",
                        maxLines = 1,
                    )
                }
                OutlinedButton(
                    onClick = onEdit,
                    modifier = Modifier.height(48.dp),
                ) {
                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Edit", maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun LibraryExerciseGroup(group: WorkoutLibraryCardGroup) {
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        group.title?.let { title ->
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = scheme.primary,
            )
        }
        group.lines.forEach { line ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = line.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                line.target?.let { target ->
                    Text(
                        text = target,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        textAlign = TextAlign.End,
                        modifier = Modifier.widthIn(max = 170.dp),
                    )
                }
            }
        }
    }
}

fun defaultWorkoutSegmentKindLabel(kind: WorkoutSegmentKind): String = when (kind) {
    WorkoutSegmentKind.STRAIGHT_SETS -> "Straight sets"
    WorkoutSegmentKind.CIRCUIT -> "Circuit"
    WorkoutSegmentKind.SUPERSET -> "Superset"
    WorkoutSegmentKind.COMPOSITE -> "Flow block"
    WorkoutSegmentKind.CARDIO -> "Cardio"
    WorkoutSegmentKind.INTERVAL -> "Intervals"
    else -> kind.name.replace('_', ' ').lowercase().replaceFirstChar { it.titlecase() }
}

/** Start a workout on the spot: an empty one built as you go, or one from a weight routine. */
@Composable
private fun QuickStartCard(hasRoutines: Boolean, onEmpty: () -> Unit, onFromRoutine: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(scheme.secondaryContainer)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "Quick Start",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = scheme.onSecondaryContainer,
        )
        Text(
            text = "Lift without a saved workout: add exercises as you go.",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSecondaryContainer.copy(alpha = 0.8f),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(onClick = onEmpty, modifier = Modifier.weight(1f)) {
                Text("Empty Workout", maxLines = 1)
            }
            OutlinedButton(onClick = onFromRoutine, enabled = hasRoutines, modifier = Modifier.weight(1f)) {
                Text("From Routine", maxLines = 1)
            }
        }
    }
}

@Composable
private fun QuickStartRoutineDialog(
    routines: List<WeightRoutine>,
    onDismiss: () -> Unit,
    onPick: (WeightRoutine) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Start From Routine") },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                items(routines.sortedBy { it.name.lowercase() }, key = { it.id }) { routine ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPick(routine) }
                            .padding(vertical = 10.dp),
                    ) {
                        Text(routine.name, style = MaterialTheme.typography.bodyLarge)
                        val count = routine.exerciseIds.size
                        Text(
                            if (count == 1) "1 exercise" else "$count exercises",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

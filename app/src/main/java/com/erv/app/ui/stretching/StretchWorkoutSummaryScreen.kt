package com.erv.app.ui.stretching

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.erv.app.R
import com.erv.app.nostr.EventSigner
import com.erv.app.nostr.KeyManager
import com.erv.app.nostr.Kind1PublishResult
import com.erv.app.nostr.Kind1ShareDraft
import com.erv.app.nostr.Kind1SocialShare
import com.erv.app.nostr.LocalKeyManager
import com.erv.app.nostr.RelayPool
import com.erv.app.nostr.buildWorkoutShareHashtagContentLineFromTopics
import com.erv.app.nostr.parseWorkoutShareTopics
import com.erv.app.nostr.workoutShareBaseTopicTags
import com.erv.app.nostr.workoutShareKind1TopicTagsFromTopics
import com.erv.app.stretching.StretchCatalogEntry
import com.erv.app.stretching.StretchSession
import com.erv.app.stretching.stretchCategoryDisplayLabel
import com.erv.app.ui.components.FieldLabel
import com.erv.app.ui.components.WorkoutKind1SharePreviewDialog
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val StretchSummaryTop = Color(0xFF243047)
private val StretchSummaryBottom = Color(0xFF2F4A45)
private val StretchSummaryInk = Color(0xFFECEFE8)

private val defaultStretchShareTopics: List<String> = workoutShareBaseTopicTags + "stretching"

internal fun buildStretchWorkoutNoteContent(
    session: StretchSession,
    catalog: List<StretchCatalogEntry>,
    logDate: LocalDate,
    activeSeconds: Int? = null,
    personalMessage: String = "",
    topics: List<String> = emptyList(),
): String = buildString {
    val byId = catalog.associateBy { it.id }
    val headline = session.routineName?.trim()?.takeIf { it.isNotEmpty() }
        ?.let { "\uD83E\uDDD8 $it" }
        ?: "\uD83E\uDDD8 Stretching session"
    append("$headline\n")
    personalMessage.trim().takeIf { it.isNotEmpty() }?.let { message ->
        append(message)
        append("\n\n")
    }
    append("Date: ${logDate.format(DateTimeFormatter.ISO_LOCAL_DATE)}\n")
    val elapsed = activeSeconds?.takeIf { it > 0 }
    if (elapsed != null) {
        append("Duration: %d:%02d\n".format(elapsed / 60, elapsed % 60))
    } else if (session.totalMinutes > 0) {
        append("Duration: ${session.totalMinutes} min\n")
    }
    val count = session.stretchIds.size
    if (count > 0) {
        val areas = session.stretchIds
            .mapNotNull { id -> byId[id]?.category?.trim()?.takeIf { it.isNotEmpty() } }
            .map(::stretchCategoryDisplayLabel)
            .distinct()
            .sorted()
        val label = if (count == 1) "1 stretch" else "$count stretches"
        if (areas.isNotEmpty()) {
            append("$label · ${areas.joinToString(", ")}\n")
        } else {
            append("$label\n")
        }
        append("\n")
        session.stretchIds.forEach { id ->
            val entry = byId[id]
            val name = titleCaseStretchLabel(entry?.name ?: id)
            val bothSides = if (entry?.requiresBothSides == true) " (both sides)" else ""
            append("• $name$bothSides\n")
        }
    }
    if (topics.isNotEmpty()) {
        append("\n")
        append(buildWorkoutShareHashtagContentLineFromTopics(topics))
    }
}

internal fun buildStretchWorkoutKind1Draft(
    session: StretchSession,
    catalog: List<StretchCatalogEntry>,
    logDate: LocalDate,
    activeSeconds: Int? = null,
    personalMessage: String = "",
    hashtagsInput: String = "",
): Kind1ShareDraft {
    val topics = parseWorkoutShareTopics(hashtagsInput)
    return Kind1ShareDraft(
        content = buildStretchWorkoutNoteContent(
            session = session,
            catalog = catalog,
            logDate = logDate,
            activeSeconds = activeSeconds,
            personalMessage = personalMessage,
            topics = topics,
        ),
        tags = workoutShareKind1TopicTagsFromTopics(topics),
    )
}

internal suspend fun publishStretchWorkoutNote(
    relayPool: RelayPool,
    keyManager: KeyManager,
    signer: EventSigner,
    session: StretchSession,
    catalog: List<StretchCatalogEntry>,
    logDate: LocalDate,
    activeSeconds: Int? = null,
    personalMessage: String = "",
    hashtagsInput: String = "",
    successMessage: String = "Shared to your social relays.",
    noSocialRelaysMessage: String =
        "No social relays configured. Open Settings → Relays and enable Social on at least one relay.",
    failureMessage: String = "Failed to share — check social relay connections.",
): Kind1PublishResult {
    val draft = buildStretchWorkoutKind1Draft(
        session = session,
        catalog = catalog,
        logDate = logDate,
        activeSeconds = activeSeconds,
        personalMessage = personalMessage,
        hashtagsInput = hashtagsInput,
    )
    return Kind1SocialShare.publish(
        relayPool = relayPool,
        keyManager = keyManager,
        signer = signer,
        draft = draft,
        successMessage = successMessage,
        noSocialRelaysMessage = noSocialRelaysMessage,
        failureMessage = failureMessage,
    )
}

@Composable
fun StretchWorkoutSummaryFullScreen(
    session: StretchSession,
    logDate: LocalDate,
    catalog: List<StretchCatalogEntry>,
    activeSeconds: Int?,
    relayPool: RelayPool?,
    signer: EventSigner?,
    onRemoveFromLog: (() -> Unit)? = null,
    onOpenLog: (() -> Unit)? = null,
    onDone: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val keyManager = LocalKeyManager.current
    val byId = remember(catalog) { catalog.associateBy { it.id } }
    var sharing by remember { mutableStateOf(false) }
    var shared by remember { mutableStateOf(false) }
    var sharePersonalMessage by remember { mutableStateOf("") }
    var shareHashtags by remember {
        mutableStateOf(buildWorkoutShareHashtagContentLineFromTopics(defaultStretchShareTopics))
    }
    var showSharePreview by remember { mutableStateOf(false) }
    var showDiscardLogConfirm by remember { mutableStateOf(false) }
    val sharePreviewContent = remember(session, catalog, logDate, activeSeconds, sharePersonalMessage, shareHashtags) {
        buildStretchWorkoutKind1Draft(
            session = session,
            catalog = catalog,
            logDate = logDate,
            activeSeconds = activeSeconds,
            personalMessage = sharePersonalMessage,
            hashtagsInput = shareHashtags,
        ).content
    }
    val kind1ShareSuccessMsg = stringResource(R.string.kind1_share_success)
    val kind1NoSocialMsg = stringResource(R.string.kind1_share_no_social_relays)
    val kind1FailureMsg = stringResource(R.string.kind1_share_failed)

    val areas = remember(session.stretchIds, byId) {
        session.stretchIds
            .mapNotNull { id -> byId[id]?.category?.trim()?.takeIf { it.isNotEmpty() } }
            .map(::stretchCategoryDisplayLabel)
            .distinct()
            .sorted()
    }

    BackHandler(enabled = !showSharePreview && !showDiscardLogConfirm) { onDone() }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = StretchSummaryInk,
        unfocusedTextColor = StretchSummaryInk,
        disabledTextColor = StretchSummaryInk.copy(alpha = 0.6f),
        focusedLabelColor = StretchSummaryInk.copy(alpha = 0.85f),
        unfocusedLabelColor = StretchSummaryInk.copy(alpha = 0.72f),
        disabledLabelColor = StretchSummaryInk.copy(alpha = 0.5f),
        focusedBorderColor = StretchSummaryInk.copy(alpha = 0.9f),
        unfocusedBorderColor = StretchSummaryInk.copy(alpha = 0.5f),
        disabledBorderColor = StretchSummaryInk.copy(alpha = 0.35f),
        cursorColor = StretchSummaryInk,
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(colors = listOf(StretchSummaryTop, StretchSummaryBottom))),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Stretching logged",
                style = MaterialTheme.typography.headlineSmall,
                color = StretchSummaryInk,
            )
            Text(
                text = logDate.format(DateTimeFormatter.ISO_LOCAL_DATE),
                style = MaterialTheme.typography.titleMedium,
                color = StretchSummaryInk.copy(alpha = 0.9f),
            )
            session.routineName?.trim()?.takeIf { it.isNotEmpty() }?.let { name ->
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodyLarge,
                    color = StretchSummaryInk.copy(alpha = 0.88f),
                )
            }
            val elapsed = activeSeconds?.takeIf { it > 0 }
            val durationLine = if (elapsed != null) {
                "Elapsed: %d:%02d".format(elapsed / 60, elapsed % 60)
            } else {
                "${session.totalMinutes} min"
            }
            Text(
                text = durationLine,
                style = MaterialTheme.typography.titleMedium,
                color = StretchSummaryInk.copy(alpha = 0.9f),
            )
            if (session.stretchIds.isNotEmpty()) {
                val countLabel = if (session.stretchIds.size == 1) "1 stretch" else "${session.stretchIds.size} stretches"
                val subtitle = if (areas.isNotEmpty()) "$countLabel · ${areas.joinToString(", ")}" else countLabel
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyLarge,
                    color = StretchSummaryInk.copy(alpha = 0.85f),
                )
            }
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 8.dp),
                color = StretchSummaryInk.copy(alpha = 0.3f),
            )
            session.stretchIds.forEach { id ->
                val entry = byId[id]
                val name = titleCaseStretchLabel(entry?.name ?: id)
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "• $name",
                        style = MaterialTheme.typography.titleSmall,
                        color = StretchSummaryInk.copy(alpha = 0.9f),
                    )
                    if (entry?.requiresBothSides == true) {
                        Text(
                            text = "Both sides",
                            style = MaterialTheme.typography.bodySmall,
                            color = StretchSummaryInk.copy(alpha = 0.72f),
                            modifier = Modifier.padding(start = 16.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            if (relayPool != null && signer != null) {
                OutlinedTextField(
                    value = sharePersonalMessage,
                    onValueChange = { sharePersonalMessage = it },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !sharing && !shared,
                    label = { FieldLabel("Add a note (optional)") },
                    minLines = 2,
                    maxLines = 5,
                    colors = fieldColors,
                )
                OutlinedTextField(
                    value = shareHashtags,
                    onValueChange = { shareHashtags = it },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !sharing && !shared,
                    label = { FieldLabel("Hashtags") },
                    minLines = 1,
                    maxLines = 3,
                    colors = fieldColors,
                )
                OutlinedButton(
                    onClick = {
                        if (sharing || shared) return@OutlinedButton
                        showSharePreview = true
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !sharing && !shared,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = StretchSummaryInk),
                    border = ButtonDefaults.outlinedButtonBorder
                        .copy(brush = SolidColor(StretchSummaryInk)),
                ) {
                    Icon(Icons.Default.Share, contentDescription = null)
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
            if (onRemoveFromLog != null) {
                OutlinedButton(
                    onClick = { showDiscardLogConfirm = true },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = StretchSummaryInk.copy(alpha = 0.9f)),
                    border = ButtonDefaults.outlinedButtonBorder
                        .copy(brush = SolidColor(StretchSummaryInk.copy(alpha = 0.6f))),
                ) {
                    Text("Discard session (remove from log)")
                }
            }
            onOpenLog?.let { openLog ->
                OutlinedButton(
                    onClick = openLog,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = StretchSummaryInk),
                    border = ButtonDefaults.outlinedButtonBorder
                        .copy(brush = SolidColor(StretchSummaryInk)),
                ) {
                    Text("Open log")
                }
            }
            Button(
                onClick = onDone,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = StretchSummaryInk,
                    contentColor = StretchSummaryTop,
                ),
            ) {
                Text("Done")
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(16.dp),
        )
    }

    if (showDiscardLogConfirm && onRemoveFromLog != null) {
        AlertDialog(
            onDismissRequest = { showDiscardLogConfirm = false },
            title = { Text("Discard Session?") },
            text = { Text("Remove this stretching session from your log? This cannot be undone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDiscardLogConfirm = false
                        onRemoveFromLog()
                    },
                ) {
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardLogConfirm = false }) { Text("Cancel") }
            },
        )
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
                    val result = publishStretchWorkoutNote(
                        relayPool = relayPool,
                        keyManager = keyManager,
                        signer = signer,
                        session = session,
                        catalog = catalog,
                        logDate = logDate,
                        activeSeconds = activeSeconds,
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

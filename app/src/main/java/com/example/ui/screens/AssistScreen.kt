package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.ActionPlanCard
import com.example.ui.AssistantState
import com.example.ui.ChatEntry
import com.example.ui.MessageSource
import com.example.ui.PendingConfirmation
import com.example.ui.RunMode
import com.example.ui.SkimUiState
import com.example.ui.components.PipMascot
import com.example.voice.ListenStatus

@Composable
fun AssistScreen(
    state: SkimUiState,
    onInputChange: (String) -> Unit,
    onSend: (String?) -> Unit,
    onStopAgent: () -> Unit,
    onContinueAgent: () -> Unit,
    onRetryAgent: () -> Unit,
    onConfirmAction: () -> Unit,
    onCancelAction: () -> Unit,
    onToggleRunMode: () -> Unit,
    onVoiceTap: () -> Unit,
    onPickScreenshot: () -> Unit,
    onClearAttachment: () -> Unit,
    onClearSession: () -> Unit,
    onOpenDeviceTab: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onPauseAlwaysListen: () -> Unit = {},
    onResumeAlwaysListen: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val imeBottomPx = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(state.messages.size, imeBottomPx > 0) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.lastIndex)
        }
    }

    val isActing = state.assistantState is AssistantState.Acting
    val isBusy = state.assistantState is AssistantState.Thinking ||
        state.assistantState is AssistantState.Streaming ||
        isActing
    val showWelcome = state.messages.size <= 1 && !isBusy

    Column(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 680.dp)
            .padding(horizontal = 16.dp)
    ) {
        // Ultra-minimal top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PipMascot(
                size = 28.dp,
                liteMode = state.settings.liteMode,
                isActive = isBusy
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Skim",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(modifier = Modifier.width(6.dp))
            Surface(
                onClick = onOpenDeviceTab,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier.testTag("guide_status_button")
            ) {
                Box(
                    modifier = Modifier.size(width = 24.dp, height = 48.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    state.accessibilityConnected -> MaterialTheme.colorScheme.primary
                                    state.accessibilityEnabledInSettings -> MaterialTheme.colorScheme.tertiary
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                }
                            )
                    )
                }
            }
            Spacer(modifier = Modifier.weight(1f))

            // Single minimal Act / Chat pill switch
            Surface(
                onClick = onToggleRunMode,
                shape = RoundedCornerShape(50),
                color = if (state.runMode == RunMode.ACT) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                modifier = Modifier.testTag("run_mode_pill")
            ) {
                Text(
                    text = state.runMode.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (state.runMode == RunMode.ACT) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }

            IconButton(
                onClick = onClearSession,
                modifier = Modifier.testTag("clear_session_button")
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(R.drawable.ic_delete_outline),
                    contentDescription = "Clear",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        // Compact background listening indicator with Pause / Resume control
        if (state.voiceListenState.status != ListenStatus.OFF) {
            val isPaused = state.voiceListenState.status == ListenStatus.PAUSED ||
                state.voiceListenState.status == ListenStatus.ERROR
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (isPaused) MaterialTheme.colorScheme.surfaceContainerHigh
                else MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .testTag("bg_listening_banner")
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(if (isPaused) R.drawable.ic_mic_off else R.drawable.ic_mic),
                        contentDescription = null,
                        tint = if (isPaused) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = when (state.voiceListenState.status) {
                            ListenStatus.PAUSED -> "Listening paused"
                            ListenStatus.PROCESSING -> "Transcribing…"
                            ListenStatus.ERROR -> state.voiceListenState.detail.ifBlank { "Voice paused" }
                            else -> "Listening in background"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isPaused) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    androidx.compose.material3.TextButton(
                        onClick = if (isPaused) onResumeAlwaysListen else onPauseAlwaysListen,
                        modifier = Modifier.testTag("assist_pause_resume_listening_button")
                    ) {
                        Text(if (isPaused) "Resume" else "Pause")
                    }
                }
            }
        }

        // Slim live progress bar when acting
        if (state.assistantState is AssistantState.Acting) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .testTag("agent_running_banner")
            ) {
                Column {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    )
                    Row(
                        modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = state.assistantState.status,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = onStopAgent,
                            modifier = Modifier.testTag("stop_agent_button")
                        ) {
                            Icon(
                                imageVector = ImageVector.vectorResource(R.drawable.ic_stop),
                                contentDescription = "Stop",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }

        // Safety confirmation bar before sensitive steps
        state.pendingConfirmation?.let { pending ->
            ConfirmationCard(
                pending = pending,
                onConfirm = onConfirmAction,
                onCancel = onCancelAction
            )
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (!state.notificationsEnabled) {
            Surface(
                onClick = onOpenDeviceTab,
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .testTag("notifications_blocked_banner")
            ) {
                Text(
                    text = "Notifications are blocked — open Device to enable live progress.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
        }

        // Clean airy conversation stream (or centered starter state)
        if (showWelcome) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(horizontal = 24.dp)
                ) {
                    PipMascot(
                        size = 56.dp,
                        liteMode = state.settings.liteMode,
                        isActive = state.voiceListenState.status == ListenStatus.LISTENING
                    )
                    Text(
                        text = "Skim is ready",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = if (state.voiceListenState.status == ListenStatus.LISTENING) {
                            "Auto-listening is on — speak anytime or type below."
                        } else {
                            "Type or speak a task and I'll handle it on your phone."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StarterChip("Read screen") { onSend("read screen") }
                        StarterChip("Battery") { onSend("battery") }
                        StarterChip("Flashlight") { onSend("flashlight") }
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                items(state.messages, key = { it.id }) { entry ->
                    MessageBubble(
                        entry = entry,
                        onRunShortcut = { shortcut -> onSend(shortcut) },
                        onOpenAccessibility = onOpenAccessibility,
                        onContinueAgent = onContinueAgent,
                        onRetryAgent = onRetryAgent
                    )
                }

                if (state.assistantState is AssistantState.Thinking) {
                    item(key = "thinking_row") {
                        Row(
                            modifier = Modifier.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Thinking…",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Attached screenshot preview
        state.pendingAttachment?.let { attachment ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp)
            ) {
                Row(
                    modifier = Modifier.padding(start = 6.dp, top = 4.dp, bottom = 4.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        bitmap = attachment.bitmap.asImageBitmap(),
                        contentDescription = "Screenshot",
                        modifier = Modifier.size(32.dp).clip(RoundedCornerShape(6.dp)),
                        contentScale = ContentScale.Crop
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = attachment.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onClearAttachment, modifier = Modifier.testTag("remove_attachment_button")) {
                        Icon(Icons.Outlined.Close, contentDescription = "Remove", modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        // Single clean pill composer
        MinimalComposerBar(
            text = state.inputText,
            runMode = state.runMode,
            isListening = state.assistantState is AssistantState.Listening,
            isBusy = isBusy,
            onTextChange = onInputChange,
            onSend = { onSend(null) },
            onStop = onStopAgent,
            onVoiceTap = onVoiceTap,
            onPickScreenshot = onPickScreenshot
        )

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun StarterChip(label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.heightIn(min = 48.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun ConfirmationCard(
    pending: PendingConfirmation,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("agent_confirm_card")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(ImageVector.vectorResource(R.drawable.ic_shield), contentDescription = null, tint = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.size(16.dp))
                Text(
                    text = pending.decision.reason.ifBlank { pending.decision.action.name },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.weight(1f).testTag("cancel_action_button")
                ) { Text("Cancel") }
                Button(
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f).testTag("confirm_action_button")
                ) { Text("Confirm") }
            }
        }
    }
}

@Composable
private fun MessageBubble(
    entry: ChatEntry,
    onRunShortcut: (String) -> Unit,
    onOpenAccessibility: () -> Unit,
    onContinueAgent: () -> Unit,
    onRetryAgent: () -> Unit
) {
    val isUser = entry.source == MessageSource.USER
    val isError = entry.source == MessageSource.ERROR
    var showTrace by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        if (isUser) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.widthIn(max = 300.dp)
            ) {
                Text(
                    text = entry.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
        } else {
            Column(modifier = Modifier.widthIn(max = 340.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (entry.isStreaming) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Text(
                        text = entry.text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }

                // Compact collapsible step summary instead of noisy tall traces
                if (entry.agentTrace.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showTrace = !showTrace }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "${entry.agentTrace.size} steps" +
                                if (entry.latencyMs != null) " · ${entry.latencyMs / 1000.0}s" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Icon(
                            imageVector = ImageVector.vectorResource(if (showTrace) R.drawable.ic_expand_less else R.drawable.ic_expand_more),
                            contentDescription = "Toggle steps",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    AnimatedVisibility(visible = showTrace) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                            modifier = Modifier.padding(top = 2.dp, bottom = 4.dp)
                        ) {
                            entry.agentTrace.forEach { log ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = ImageVector.vectorResource(if (log.succeeded) R.drawable.ic_check_circle else R.drawable.ic_error_outline),
                                        contentDescription = null,
                                        tint = if (log.succeeded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = "${log.stepNumber}. ${log.summary}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                } else if (entry.latencyMs != null) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "${entry.source.badge} · ${entry.latencyMs} ms",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                }

                if (entry.needsAccessibilityCta || entry.canContinue || entry.canRetry) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (entry.needsAccessibilityCta) {
                            Button(
                                onClick = onOpenAccessibility,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                                ),
                                modifier = Modifier.testTag("enable_guide_cta_button")
                            ) {
                                Text("Enable Screen Guide")
                            }
                        }
                        if (entry.canContinue) {
                            Button(
                                onClick = onContinueAgent,
                                modifier = Modifier.testTag("continue_agent_button")
                            ) {
                                Text("Continue")
                            }
                        }
                        if (entry.canRetry) {
                            OutlinedButton(
                                onClick = onRetryAgent,
                                modifier = Modifier.testTag("retry_agent_button")
                            ) {
                                Text("Retry")
                            }
                        }
                    }
                }

                entry.plan?.let { plan ->
                    Spacer(modifier = Modifier.height(8.dp))
                    MinimalPlanList(plan = plan, onRunShortcut = onRunShortcut)
                }
            }
        }
    }
}

@Composable
private fun MinimalPlanList(plan: ActionPlanCard, onRunShortcut: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        plan.steps.forEachIndexed { idx, step ->
            Text(
                text = "${idx + 1}. ${step.action}${if (step.target.isNotBlank()) " · ${step.target}" else ""} — ${step.explanation}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (plan.offlineShortcut.isNotBlank()) {
            OutlinedButton(
                onClick = { onRunShortcut(plan.offlineShortcut) },
                modifier = Modifier.testTag("run_plan_shortcut_button")
            ) {
                Text("Run: ${plan.offlineShortcut}", fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun MinimalComposerBar(
    text: String,
    runMode: RunMode,
    isListening: Boolean,
    isBusy: Boolean,
    onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onVoiceTap: () -> Unit,
    onPickScreenshot: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = if (focused) {
            BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        } else {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        },
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            IconButton(
                onClick = onVoiceTap,
                modifier = Modifier.testTag("voice_button")
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(if (isListening) R.drawable.ic_mic_off else R.drawable.ic_mic),
                    contentDescription = if (isListening) "Stop listening" else "Voice input",
                    tint = if (isListening) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(21.dp)
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (text.isEmpty()) {
                    Text(
                        text = when {
                            isListening -> "Listening…"
                            runMode == RunMode.ACT -> "Ask Skim to do anything…"
                            else -> "Message Skim…"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = text,
                    onValueChange = onTextChange,
                    maxLines = 4,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { if (!isBusy) onSend() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp)
                        .onFocusChanged { focused = it.isFocused }
                        .testTag("prompt_input")
                )
            }

            IconButton(
                onClick = onPickScreenshot,
                modifier = Modifier.testTag("pick_screenshot_button")
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(R.drawable.ic_image),
                    contentDescription = "Attach screenshot",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }

            Surface(
                onClick = { if (isBusy) onStop() else onSend() },
                shape = CircleShape,
                color = if (isBusy) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("send_prompt_button")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = when {
                            isBusy -> ImageVector.vectorResource(R.drawable.ic_stop)
                            runMode == RunMode.ACT -> Icons.Outlined.PlayArrow
                            else -> Icons.AutoMirrored.Filled.Send
                        },
                        contentDescription = when {
                            isBusy -> "Stop"
                            runMode == RunMode.ACT -> "Run"
                            else -> "Send"
                        },
                        tint = if (isBusy) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

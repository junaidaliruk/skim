package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.ui.AiMode
import com.example.ui.SkimUiState
import com.example.voice.ListenStatus
import kotlin.math.roundToInt

@Composable
fun DeviceScreen(
    state: SkimUiState,
    onRefreshStats: () -> Unit,
    onManageModels: () -> Unit,
    onTestAi: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenAssistantSettings: () -> Unit,
    onTogglePipBubble: () -> Unit,
    onToggleAlwaysListen: (Boolean) -> Unit,
    onPauseAlwaysListen: () -> Unit,
    onResumeAlwaysListen: () -> Unit,
    onSelectAiMode: (AiMode) -> Unit,
    onToggleLiteMode: (Boolean) -> Unit,
    onToggleSpeakReplies: (Boolean) -> Unit,
    onToggleMaskPasswords: (Boolean) -> Unit,
    onChangeNodeLimit: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val snap = state.deviceSnapshot
    val ramFraction = if (snap.ramTotalMb > 0) {
        (snap.ramUsedMb.toFloat() / snap.ramTotalMb.toFloat()).coerceIn(0f, 1f)
    } else 0f

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 680.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Device",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
                IconButton(onClick = onRefreshStats, modifier = Modifier.testTag("refresh_device_stats_button")) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Refresh", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        // Clean single-surface permissions block
        item {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Screen Guide", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                            val guideText = when {
                                state.accessibilityConnected -> "Active"
                                state.accessibilityEnabledInSettings -> "Paused by Android — toggle off & on"
                                else -> "Needed for in-app taps & typing"
                            }
                            val guideColor = when {
                                state.accessibilityConnected -> MaterialTheme.colorScheme.primary
                                state.accessibilityEnabledInSettings -> MaterialTheme.colorScheme.tertiary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Text(
                                guideText,
                                style = MaterialTheme.typography.bodySmall,
                                color = guideColor
                            )
                        }
                        OutlinedButton(
                            onClick = onOpenAccessibilitySettings,
                            modifier = Modifier.testTag("open_accessibility_settings_button")
                        ) {
                            Text(if (state.accessibilityConnected) "Manage" else "Enable")
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Pip Bubble", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                            Text(
                                if (state.pipRunning) "Floating over apps" else "Shows live status & Stop button",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (state.pipRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Button(
                            onClick = onTogglePipBubble,
                            colors = if (state.pipRunning) ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer
                            ) else ButtonDefaults.buttonColors(),
                            modifier = Modifier.testTag("toggle_pip_bubble_button")
                        ) {
                            Text(if (state.pipRunning) "Stop" else "Start")
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Notifications", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                            Text(
                                if (state.notificationsEnabled) "On · live step progress enabled" else "Blocked · tap Fix to allow",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (state.notificationsEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                            )
                        }
                        OutlinedButton(
                            onClick = onOpenNotificationSettings,
                            modifier = Modifier.testTag("open_notification_settings_button")
                        ) {
                            Text(if (state.notificationsEnabled) "Settings" else "Fix")
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Keep Alive", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                            Text(
                                "Exclude Skim from battery killer for long tasks",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = onOpenBatterySettings,
                            modifier = Modifier.testTag("open_battery_settings_button")
                        ) {
                            Text("Battery")
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    val listenState = state.voiceListenState
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text("Always Listening", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                                val listenSubtitle = when (listenState.status) {
                                    ListenStatus.LISTENING -> if (listenState.usingFallbackVad) "Listening in background (voice detector)" else "Listening in background · ready for actions"
                                    ListenStatus.PROCESSING -> "Transcribing command…"
                                    ListenStatus.PAUSED -> "Paused · tap Resume or use notification"
                                    ListenStatus.ERROR -> listenState.detail.ifBlank { "Needs microphone permission" }
                                    ListenStatus.OFF -> "Auto-listen in background & run voice actions"
                                }
                                val listenColor = when (listenState.status) {
                                    ListenStatus.LISTENING, ListenStatus.PROCESSING -> MaterialTheme.colorScheme.primary
                                    ListenStatus.PAUSED -> MaterialTheme.colorScheme.tertiary
                                    ListenStatus.ERROR -> MaterialTheme.colorScheme.error
                                    ListenStatus.OFF -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                Text(
                                    listenSubtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = listenColor
                                )
                            }
                            Switch(
                                checked = state.settings.alwaysListenInBg,
                                onCheckedChange = onToggleAlwaysListen,
                                modifier = Modifier.testTag("toggle_always_listen_switch")
                            )
                        }
                        if (listenState.status != ListenStatus.OFF) {
                            OutlinedButton(
                                onClick = {
                                    if (listenState.status == ListenStatus.PAUSED || listenState.status == ListenStatus.ERROR) {
                                        onResumeAlwaysListen()
                                    } else {
                                        onPauseAlwaysListen()
                                    }
                                },
                                modifier = Modifier.testTag("pause_resume_listening_button")
                            ) {
                                Text(
                                    if (listenState.status == ListenStatus.PAUSED || listenState.status == ListenStatus.ERROR) "Resume listening"
                                    else "Pause listening"
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Always Available", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                            Text(
                                "Set as Default Assistant or add the Skim Voice Quick Settings tile",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = onOpenAssistantSettings,
                            modifier = Modifier.testTag("open_assistant_settings_button")
                        ) {
                            Text("Setup")
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("AI Connection", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                            val healthText = state.aiHealthStatus ?: "Tap Test to check if ${state.settings.activeProfile.name} responds"
                            val healthColor = when (state.aiHealthOk) {
                                true -> MaterialTheme.colorScheme.primary
                                false -> MaterialTheme.colorScheme.error
                                null -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Text(
                                healthText,
                                style = MaterialTheme.typography.bodySmall,
                                color = healthColor
                            )
                        }
                        Button(
                            onClick = onTestAi,
                            enabled = !state.aiTestRunning,
                            modifier = Modifier.testTag("test_ai_connection_button")
                        ) {
                            Text(if (state.aiTestRunning) "…" else "Test")
                        }
                    }
                }
            }
        }

        // Clean hardware summary
        item {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${snap.manufacturer} ${snap.model}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                        Text("${snap.primaryAbi} · API ${snap.sdkInt}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    LinearProgressIndicator(
                        progress = { ramFraction },
                        modifier = Modifier.fillMaxWidth().height(5.dp),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        MiniStat("RAM free", "${snap.ramAvailMb} MB")
                        MiniStat("Battery", "${snap.batteryPercent}%")
                        MiniStat("Storage", "${"%.1f".format(snap.storageFreeGb)} GB")
                    }
                }
            }
        }

        // Model-agnostic active provider & API key management card
        item {
            val active = state.settings.activeProfile
            val fallback = state.settings.fallbackProfile
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Active Model", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                            Text(
                                "${active.name} · ${active.kind.label}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                active.modelId.ifBlank { "No model ID" } +
                                    if (fallback != null) " · Fallback: ${fallback.name}" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Button(
                            onClick = onManageModels,
                            modifier = Modifier.testTag("manage_models_button")
                        ) {
                            Text("Models")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AiMode.entries.forEach { mode ->
                            val targetId = if (mode == AiMode.DEEP) "builtin_deep" else "builtin_fast"
                            val selected = active.id == targetId
                            Surface(
                                onClick = { onSelectAiMode(mode) },
                                shape = RoundedCornerShape(12.dp),
                                color = if (selected) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.weight(1f).testTag("select_ai_mode_${mode.name.lowercase()}")
                            ) {
                                Text(
                                    text = "Built-in ${mode.label}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Clean preference switches
        item {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    MinimalToggle("Lite Mode", state.settings.liteMode, onToggleLiteMode, "toggle_lite_mode")
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    MinimalToggle("Speak replies", state.settings.speakReplies, onToggleSpeakReplies, "toggle_speak_replies")
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    MinimalToggle("Mask passwords", state.settings.maskPasswords, onToggleMaskPasswords, "toggle_mask_passwords")
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(modifier = Modifier.padding(vertical = 8.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Screen node cap", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                            Text("${state.settings.maxScreenNodes}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                        Slider(
                            value = state.settings.maxScreenNodes.toFloat(),
                            onValueChange = { onChangeNodeLimit(it.roundToInt()) },
                            valueRange = 40f..120f,
                            steps = 7,
                            modifier = Modifier.testTag("node_limit_slider")
                        )
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(12.dp)) }
    }
}

@Composable
private fun MiniStat(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun MinimalToggle(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        Switch(checked = checked, onCheckedChange = onCheckedChange, modifier = Modifier.testTag(testTag))
    }
}

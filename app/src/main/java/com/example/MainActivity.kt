package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ai.configureAppCheck
import com.example.overlay.PipOverlayService
import com.example.ui.SkimTab
import com.example.ui.SkimViewModel
import com.example.ui.components.ModelsBottomSheet
import com.example.ui.screens.ActionsScreen
import com.example.ui.screens.AssistScreen
import com.example.ui.screens.DeviceScreen
import com.example.ui.theme.SkimTheme

class MainActivity : ComponentActivity() {

    private var pendingReadFromPip by mutableStateOf(false)
    private var pendingVoiceTrigger by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure Firebase App Check with launch intent before any UI or ViewModel
        configureAppCheck(this, intent)

        if (intent?.getBooleanExtra(PipOverlayService.EXTRA_TRIGGER_READ_SCREEN, false) == true) {
            pendingReadFromPip = true
        }
        if (intent?.getBooleanExtra(PipOverlayService.EXTRA_TRIGGER_VOICE, false) == true ||
            intent?.action == Intent.ACTION_ASSIST
        ) {
            pendingVoiceTrigger = true
        }

        enableEdgeToEdge()

        setContent {
            SkimTheme {
                SkimAppRoot(
                    pendingReadFromPip = pendingReadFromPip,
                    onConsumeReadTrigger = { pendingReadFromPip = false },
                    pendingVoiceTrigger = pendingVoiceTrigger,
                    onConsumeVoiceTrigger = { pendingVoiceTrigger = false }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(PipOverlayService.EXTRA_TRIGGER_READ_SCREEN, false)) {
            pendingReadFromPip = true
        }
        if (intent.getBooleanExtra(PipOverlayService.EXTRA_TRIGGER_VOICE, false) ||
            intent.action == Intent.ACTION_ASSIST
        ) {
            pendingVoiceTrigger = true
        }
    }
}

@Composable
private fun SkimAppRoot(
    pendingReadFromPip: Boolean,
    onConsumeReadTrigger: () -> Unit,
    pendingVoiceTrigger: Boolean,
    onConsumeVoiceTrigger: () -> Unit,
    vm: SkimViewModel = viewModel()
) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }
    var showModelsSheet by remember { mutableStateOf(false) }

    // Refresh live Accessibility / Overlay / RAM state when returning from system settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.refreshSystemStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Handle quick "Read" trigger from floating Pip bubble
    LaunchedEffect(pendingReadFromPip) {
        if (pendingReadFromPip) {
            onConsumeReadTrigger()
            vm.triggerReadScreen(askAiToExplain = true)
        }
    }

    LaunchedEffect(state.statusBanner) {
        val msg = state.statusBanner
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            vm.clearBanner()
        }
    }

    // Back button returns to Assist tab from secondary tabs
    BackHandler(enabled = state.activeTab != SkimTab.ASSIST) {
        vm.selectTab(SkimTab.ASSIST)
    }

    // Runtime microphone permission launcher
    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            vm.toggleVoiceInput(hasMicPermission = true, requestPermission = {})
        }
    }

    // Runtime permission launcher for Always Listening (mic + notifications on API 33+)
    val alwaysListenPermissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (micGranted) {
            vm.setAlwaysListenInBg(true)
        } else {
            vm.setAlwaysListenInBg(false)
        }
    }

    val handleToggleAlwaysListen: (Boolean) -> Unit = { enable ->
        if (!enable) {
            vm.setAlwaysListenInBg(false)
        } else {
            val missing = buildList {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    add(Manifest.permission.RECORD_AUDIO)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            if (missing.isEmpty()) {
                vm.setAlwaysListenInBg(true)
            } else {
                alwaysListenPermissionsLauncher.launch(missing.toTypedArray())
            }
        }
    }

    // Default auto-listen: ask for mic/notification permissions once on first launch
    var promptedAutoListen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.settings.alwaysListenInBg, pendingVoiceTrigger) {
        if (!promptedAutoListen && !pendingVoiceTrigger && state.settings.alwaysListenInBg) {
            val hasMic = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasMic) {
                promptedAutoListen = true
                handleToggleAlwaysListen(true)
            }
        }
    }

    // Handle quick "Voice" trigger from Quick Settings tile, Pip bubble, or long-press Home
    LaunchedEffect(pendingVoiceTrigger) {
        if (pendingVoiceTrigger) {
            onConsumeVoiceTrigger()
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            vm.toggleVoiceInput(
                hasMicPermission = granted,
                requestPermission = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
            )
        }
    }

    val openOverlaySettings: () -> Unit = {
        val overlayIntent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        )
        runCatching {
            context.startActivity(overlayIntent)
        }.onFailure {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                )
            }
        }
    }

    // Runtime notification permission launcher for Android 13+ foreground Pip bubble
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        vm.togglePipBubble(onNeedOverlayPermission = openOverlaySettings)
    }

    // Zero-permission Android Photo Picker for inspecting screenshots
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            vm.attachScreenshot(uri)
        }
    }

    val openAccessibility: () -> Unit = {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }.onFailure {
            runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }
    }

    val openBatterySettings: () -> Unit = {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }.onFailure {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS))
            }.onFailure {
                runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
            }
        }
    }

    val openNotificationSettings: () -> Unit = {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        }
        runCatching { context.startActivity(intent) }
    }

    val openAssistantSettings: () -> Unit = {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
        }.onFailure {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
            }.onFailure {
                runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
            }
        }
    }

    val handleTogglePip = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !PipOverlayService.isRunning.value &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            vm.togglePipBubble(onNeedOverlayPermission = openOverlaySettings)
        }
    }

    val tabs = listOf(
        Triple(SkimTab.ASSIST, stringResource(R.string.nav_assist), Pair(ImageVector.vectorResource(R.drawable.ic_auto_awesome_filled), ImageVector.vectorResource(R.drawable.ic_auto_awesome))),
        Triple(SkimTab.ACTIONS, stringResource(R.string.nav_actions), Pair(ImageVector.vectorResource(R.drawable.ic_grid_view_filled), ImageVector.vectorResource(R.drawable.ic_grid_view))),
        Triple(SkimTab.DEVICE, stringResource(R.string.nav_device), Pair(ImageVector.vectorResource(R.drawable.ic_tune), ImageVector.vectorResource(R.drawable.ic_tune)))
    )

    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 720.dp

        Scaffold(
            contentWindowInsets = WindowInsets.systemBars,
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useRail && !imeVisible) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        tabs.forEach { (tab, label, icons) ->
                            val selected = state.activeTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { vm.selectTab(tab) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) icons.first else icons.second,
                                        contentDescription = label
                                    )
                                },
                                label = { Text(label) },
                                modifier = Modifier.testTag("nav_${tab.name.lowercase()}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .imePadding()
            ) {
                if (useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        tabs.forEach { (tab, label, icons) ->
                            val selected = state.activeTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { vm.selectTab(tab) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) icons.first else icons.second,
                                        contentDescription = label
                                    )
                                },
                                label = { Text(label) },
                                modifier = Modifier.testTag("rail_${tab.name.lowercase()}")
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Crossfade(
                        targetState = state.activeTab,
                        label = "skim_tab_fade"
                    ) { tab ->
                        when (tab) {
                            SkimTab.ASSIST -> AssistScreen(
                                state = state,
                                onInputChange = vm::updateInput,
                                onSend = { override -> vm.submitPrompt(overrideText = override, planMode = false) },
                                onStopAgent = { vm.stopAgent() },
                                onContinueAgent = vm::continueAgent,
                                onRetryAgent = vm::retryAgent,
                                onConfirmAction = vm::confirmPendingAction,
                                onCancelAction = vm::cancelPendingAction,
                                onToggleRunMode = vm::toggleRunMode,
                                onVoiceTap = {
                                    val granted = ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.RECORD_AUDIO
                                    ) == PackageManager.PERMISSION_GRANTED
                                    vm.toggleVoiceInput(
                                        hasMicPermission = granted,
                                        requestPermission = {
                                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                    )
                                },
                                onPickScreenshot = {
                                    photoPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                onClearAttachment = vm::clearAttachment,
                                onClearSession = vm::clearSession,
                                onOpenDeviceTab = { vm.selectTab(SkimTab.DEVICE) },
                                onOpenAccessibility = openAccessibility,
                                onPauseAlwaysListen = vm::pauseBackgroundListening,
                                onResumeAlwaysListen = vm::resumeBackgroundListening
                            )

                            SkimTab.ACTIONS -> ActionsScreen(
                                state = state,
                                onRunCommand = { cmd -> vm.submitPrompt(overrideText = cmd, planMode = false) },
                                onReadScreen = { vm.triggerReadScreen(askAiToExplain = false) },
                                onAddNote = vm::addNote,
                                onDeleteNote = vm::deleteNote
                            )

                            SkimTab.DEVICE -> DeviceScreen(
                                state = state,
                                onRefreshStats = vm::refreshSystemStatus,
                                onManageModels = { showModelsSheet = true },
                                onTestAi = vm::runAiHealthCheck,
                                onOpenAccessibilitySettings = openAccessibility,
                                onOpenNotificationSettings = openNotificationSettings,
                                onOpenBatterySettings = openBatterySettings,
                                onOpenAssistantSettings = openAssistantSettings,
                                onTogglePipBubble = handleTogglePip,
                                onToggleAlwaysListen = handleToggleAlwaysListen,
                                onPauseAlwaysListen = vm::pauseBackgroundListening,
                                onResumeAlwaysListen = vm::resumeBackgroundListening,
                                onSelectAiMode = vm::setAiMode,
                                onToggleLiteMode = vm::setLiteMode,
                                onToggleSpeakReplies = vm::setSpeakReplies,
                                onToggleMaskPasswords = vm::setMaskPasswords,
                                onChangeNodeLimit = vm::setMaxScreenNodes
                            )
                        }
                    }
                }
            }
        }

        if (showModelsSheet) {
            ModelsBottomSheet(
                allProfiles = state.settings.allProfiles,
                activeProfileId = state.settings.activeProfile.id,
                fallbackProfileId = state.settings.fallbackProfileId,
                aiHealthStatus = state.aiHealthStatus,
                aiHealthOk = state.aiHealthOk,
                aiTestRunning = state.aiTestRunning,
                getSavedApiKey = vm::getSavedApiKey,
                onSelectActive = vm::selectModelProfile,
                onSelectFallback = vm::selectFallbackProfile,
                onSaveProfile = vm::saveCustomProfile,
                onDeleteProfile = vm::deleteCustomProfile,
                onTestProfile = vm::testModelProfile,
                onFetchModels = vm::fetchModelsForEditor,
                onDismiss = { showModelsSheet = false }
            )
        }
    }
}

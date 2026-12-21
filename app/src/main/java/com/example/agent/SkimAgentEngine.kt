package com.example.agent

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.provider.Settings
import android.util.Log
import com.example.MainActivity
import com.example.accessibility.SkimAccessibilityService
import com.example.ai.ApiKeyVault
import com.example.ai.SkimAiRepository
import com.example.core.InstalledAppsHelper
import com.example.data.SkimSettings
import com.example.overlay.PipOverlayService
import com.example.ui.AgentActionType
import com.example.ui.AgentDecision
import com.example.ui.AgentStepLog
import com.example.ui.AssistantState
import com.example.ui.ChatEntry
import com.example.ui.MessageSource
import com.example.ui.PendingConfirmation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

private const val TAG = "SkimAgentEngine"
private const val DEFAULT_MAX_STEPS = 60

/**
 * App-scoped autonomous Accessibility agent runner.
 * Lives outside ViewModel lifecycle so switching apps, rotating the screen,
 * or low-RAM Activity trimming on Android 11 never cancels an active task mid-way.
 */
class SkimAgentEngine private constructor(appContext: Context) {

    data class EngineState(
        val assistantState: AssistantState = AssistantState.Idle,
        val pendingConfirmation: PendingConfirmation? = null,
        val messages: List<ChatEntry> = emptyList(),
        val lastScreenSummary: String? = null,
        val lastGoal: String? = null,
        val lastCompletedStep: Int = 0,
        val lastSettings: SkimSettings = SkimSettings()
    )

    private val context = appContext.applicationContext
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val aiRepository = SkimAiRepository()
    private val keyVault = ApiKeyVault(context)
    private val appsHelper = InstalledAppsHelper(context)
    private val idCounter = AtomicLong(1L)

    private var activeJob: Job? = null
    private var activeMessageId: Long = -1L
    private var activeLogs: List<AgentStepLog> = emptyList()
    private var startedTempPipOverlay: Boolean = false
    private var lastSpeakCallback: ((String) -> Unit)? = null

    private val _state = MutableStateFlow(
        EngineState(
            messages = listOf(
                ChatEntry(
                    id = idCounter.getAndIncrement(),
                    source = MessageSource.AGENT,
                    text = "Ready. Tell or speak a task and I'll handle it on your phone."
                )
            )
        )
    )
    val state: StateFlow<EngineState> = _state.asStateFlow()

    init {
        engineScope.launch {
            PipOverlayService.stopRequested.collect {
                stop("Stopped from floating Pip bar.")
            }
        }
        engineScope.launch {
            PipOverlayService.confirmRequested.collect {
                confirmPendingAction()
            }
        }
        engineScope.launch {
            PipOverlayService.cancelRequested.collect {
                cancelPendingAction()
            }
        }
    }

    fun nextMessageId(): Long = idCounter.getAndIncrement()

    fun repository(): SkimAiRepository = aiRepository

    fun appendMessage(entry: ChatEntry) {
        _state.update { s -> s.copy(messages = (s.messages + entry).takeLast(45)) }
    }

    fun updateMessage(id: Long, transform: (ChatEntry) -> ChatEntry) {
        _state.update { s ->
            s.copy(messages = s.messages.map { if (it.id == id) transform(it) else it })
        }
    }

    fun setAssistantState(next: AssistantState) {
        _state.update { it.copy(assistantState = next) }
    }

    fun setLastScreenSummary(summary: String?) {
        _state.update { it.copy(lastScreenSummary = summary) }
    }

    fun clearSession() {
        stopSilently()
        activeLogs = emptyList()
        activeMessageId = -1L
        _state.update {
            EngineState(
                messages = listOf(
                    ChatEntry(
                        id = idCounter.getAndIncrement(),
                        source = MessageSource.OFFLINE,
                        text = "Session cleared. Memory freed."
                    )
                )
            )
        }
    }

    fun canResumePreviousGoal(): Boolean =
        !_state.value.lastGoal.isNullOrBlank() && _state.value.assistantState is AssistantState.Idle

    fun startGoal(
        goal: String,
        settings: SkimSettings,
        onSpeak: ((String) -> Unit)? = null
    ) {
        stopSilently()
        lastSpeakCallback = onSpeak
        activeLogs = emptyList()
        val msgId = idCounter.getAndIncrement()
        activeMessageId = msgId
        _state.update { s ->
            s.copy(
                assistantState = AssistantState.Acting(0, DEFAULT_MAX_STEPS, "Starting task…"),
                pendingConfirmation = null,
                lastGoal = goal,
                lastCompletedStep = 0,
                lastSettings = settings,
                messages = (s.messages + ChatEntry(
                    id = msgId,
                    source = MessageSource.AGENT,
                    text = "Starting: ${goal.take(64)}…",
                    isStreaming = true
                )).takeLast(45)
            )
        }
        ensureOverlayBannerVisible()
        PipOverlayService.updateAgentBanner("Starting task…")
        AgentWorkService.update(
            context = context,
            title = "Skim is working",
            text = "Starting: ${goal.take(64)}",
            step = 0,
            maxSteps = DEFAULT_MAX_STEPS
        )
        activeJob = engineScope.launch {
            runLoop(goal = goal, startStep = 1, maxSteps = DEFAULT_MAX_STEPS, settings = settings)
        }
    }

    fun continueLastGoal(
        settings: SkimSettings? = null,
        onSpeak: ((String) -> Unit)? = null
    ) {
        val current = _state.value
        val goal = current.lastGoal ?: return
        val useSettings = settings ?: current.lastSettings
        if (onSpeak != null) lastSpeakCallback = onSpeak
        stopSilently()
        val resumeStep = (current.lastCompletedStep + 1).coerceAtLeast(1)
        val newCeiling = maxOf(DEFAULT_MAX_STEPS, resumeStep + 25)
        if (activeMessageId == -1L) {
            val msgId = idCounter.getAndIncrement()
            activeMessageId = msgId
            appendMessage(
                ChatEntry(
                    id = msgId,
                    source = MessageSource.AGENT,
                    text = "Resuming from step $resumeStep…",
                    agentTrace = activeLogs,
                    isStreaming = true
                )
            )
        } else {
            updateAgentBubble("Resuming from step $resumeStep…")
        }
        _state.update { it.copy(pendingConfirmation = null, lastSettings = useSettings) }
        ensureOverlayBannerVisible()
        AgentWorkService.update(
            context = context,
            title = "Skim · Step $resumeStep",
            text = "Resuming: ${goal.take(64)}",
            step = resumeStep,
            maxSteps = newCeiling
        )
        activeJob = engineScope.launch {
            runLoop(goal = goal, startStep = resumeStep, maxSteps = newCeiling, settings = useSettings)
        }
    }

    fun retryLastGoal(settings: SkimSettings? = null, onSpeak: ((String) -> Unit)? = null) {
        val goal = _state.value.lastGoal ?: return
        startGoal(goal = goal, settings = settings ?: _state.value.lastSettings, onSpeak = onSpeak ?: lastSpeakCallback)
    }

    fun confirmPendingAction() {
        val pending = _state.value.pendingConfirmation ?: return
        val settings = _state.value.lastSettings
        _state.update { it.copy(pendingConfirmation = null) }
        PipOverlayService.updateAgentBanner("Running approved step…", needsConfirmation = false)
        activeJob?.cancel()
        activeJob = engineScope.launch {
            val (ok, summary) = executeDecision(pending.decision, settings)
            activeLogs = activeLogs + AgentStepLog(
                stepNumber = pending.stepNumber,
                action = pending.decision.action,
                summary = summary,
                succeeded = ok,
                thought = pending.decision.thought
            )
            _state.update { it.copy(lastCompletedStep = pending.stepNumber) }
            updateAgentBubble("Approved: $summary")
            delay(850L)
            val ceiling = maxOf(DEFAULT_MAX_STEPS, pending.stepNumber + 10)
            runLoop(
                goal = pending.goal,
                startStep = pending.stepNumber + 1,
                maxSteps = ceiling,
                settings = settings
            )
        }
    }

    fun cancelPendingAction() {
        val pending = _state.value.pendingConfirmation ?: return
        _state.update { it.copy(pendingConfirmation = null, assistantState = AssistantState.Idle) }
        activeLogs = activeLogs + AgentStepLog(
            stepNumber = pending.stepNumber,
            action = pending.decision.action,
            summary = "Canceled by user",
            succeeded = false,
            thought = pending.decision.thought
        )
        finishAgentBubble(
            text = "Canceled sensitive step: ${pending.decision.reason}",
            latencyMs = 0L,
            needsCta = false,
            canContinue = false,
            canRetry = true
        )
    }

    fun stop(reason: String = "Stopped by user.", stopNotificationService: Boolean = true) {
        activeJob?.cancel()
        activeJob = null
        clearOverlayIfTemporary()
        if (stopNotificationService) {
            AgentWorkService.stop(context)
        }
        val id = activeMessageId
        val traceCopy = activeLogs
        activeMessageId = -1L
        _state.update { s ->
            val updatedMessages = if (id != -1L) {
                s.messages.map { entry ->
                    if (entry.id == id) {
                        entry.copy(
                            text = reason,
                            agentTrace = traceCopy,
                            canContinue = !s.lastGoal.isNullOrBlank(),
                            canRetry = false,
                            isStreaming = false
                        )
                    } else entry
                }
            } else s.messages
            s.copy(
                messages = updatedMessages,
                pendingConfirmation = null,
                assistantState = AssistantState.Idle
            )
        }
    }

    private fun stopSilently() {
        activeJob?.cancel()
        activeJob = null
        PipOverlayService.updateAgentBanner(null)
    }

    private fun ensureOverlayBannerVisible() {
        if (Settings.canDrawOverlays(context) && !PipOverlayService.isRunning.value) {
            startedTempPipOverlay = true
            PipOverlayService.start(context)
        }
    }

    private fun clearOverlayIfTemporary() {
        PipOverlayService.updateAgentBanner(null)
        if (startedTempPipOverlay) {
            startedTempPipOverlay = false
            PipOverlayService.stop(context)
        }
    }

    private suspend fun runLoop(
        goal: String,
        startStep: Int,
        maxSteps: Int,
        settings: SkimSettings
    ) {
        val startMs = System.currentTimeMillis()
        val appsCatalog = withContext(Dispatchers.IO) { appsHelper.compactAppCatalog() }

        if (SkimAccessibilityService.instance() == null) {
            handleAccessibilityUnavailable(goal, appsCatalog, settings, startMs)
            return
        }

        try {
            var lastActionWasLaunch = false
            var lastScreenSignature = ""
            var unchangedCount = 0
            var lastActionSignature = ""
            var repeatCount = 0
            var lastScreenshotAtMs = 0L

            val goalLower = goal.lowercase()
            val goalMentionsAppSwitch = APP_SWITCH_KEYWORDS.any { goalLower.contains(it) }
            val maxItems = settings.maxScreenNodes.coerceIn(45, 110)

            for (step in startStep..maxSteps) {
                var service = SkimAccessibilityService.instance()
                var reconnectTries = 0
                while (service == null && reconnectTries < 9) {
                    delay(400L)
                    service = SkimAccessibilityService.instance()
                    reconnectTries++
                }
                if (service == null) {
                    val enabled = SkimAccessibilityService.isEnabledInSettings(context)
                    val msg = if (enabled) {
                        "Screen Guide was paused by Android battery saver. Toggle it off & on in Accessibility settings."
                    } else {
                        "Screen Guide is off. Enable it to tap, type, and scroll inside apps."
                    }
                    finishAgentBubble(msg, System.currentTimeMillis() - startMs, needsCta = true, canContinue = false, canRetry = true)
                    return
                }

                if (lastActionWasLaunch) {
                    service.awaitReadableWindow(excludePackage = context.packageName, timeoutMs = 5_500L)
                    delay(450L)
                    lastActionWasLaunch = false
                }

                var snapshot = service.captureCompactSummary(
                    maxItems = maxItems,
                    maskPasswords = settings.maskPasswords,
                    skipOwnAppLabeling = true
                )
                var readTries = 0
                while (!snapshot.isOwnApp && snapshot.nodeCount == 0 && readTries < 4) {
                    delay(400L)
                    snapshot = service.captureCompactSummary(
                        maxItems = maxItems,
                        maskPasswords = settings.maskPasswords,
                        skipOwnAppLabeling = true
                    )
                    readTries++
                }
                _state.update { it.copy(lastScreenSummary = snapshot.summary) }

                val currentSignature = "${snapshot.packageName}|${snapshot.summary.hashCode()}"
                if (lastScreenSignature.isNotEmpty()) {
                    val changed = currentSignature != lastScreenSignature
                    if (changed) {
                        unchangedCount = 0
                    } else {
                        unchangedCount++
                    }
                    if (activeLogs.isNotEmpty() && activeLogs.last().screenChanged == null) {
                        activeLogs = activeLogs.dropLast(1) + activeLogs.last().copy(screenChanged = changed)
                    }
                }
                lastScreenSignature = currentSignature

                val checkMsg = "Step $step · Thinking (${snapshot.nodeCount} items)…"
                _state.update { it.copy(assistantState = AssistantState.Acting(step, maxSteps, checkMsg)) }
                updateAgentBubble(checkMsg)
                PipOverlayService.updateAgentBanner(checkMsg)
                AgentWorkService.update(
                    context = context,
                    title = "Skim · Step $step",
                    text = "Thinking (${snapshot.nodeCount} controls visible)…",
                    step = step,
                    maxSteps = maxSteps
                )

                val visionCapable = settings.activeProfile.supportsVision ||
                    settings.fallbackProfile?.supportsVision == true
                val nowMs = System.currentTimeMillis()
                val shouldCaptureScreenshot = visionCapable &&
                    !snapshot.isOwnApp &&
                    (nowMs - lastScreenshotAtMs >= 1_500L) &&
                    (snapshot.nodeCount < 5 || unchangedCount >= 2 || activeLogs.lastOrNull()?.succeeded == false)

                val screenshot: Bitmap? = if (shouldCaptureScreenshot) {
                    lastScreenshotAtMs = nowMs
                    service.takeScreenshotCompat(maxDim = 720)
                } else {
                    null
                }

                val extraHint = buildString {
                    if (unchangedCount >= 2) {
                        append("[SCREEN UNCHANGED x$unchangedCount] Your last action did NOT change the screen. ")
                        append("Do NOT repeat the same action. Try TAP_COORDS, SCROLL_DOWN, BACK, PRESS_ENTER, or inspect the attached screenshot.\n")
                    }
                    if (repeatCount >= 2) {
                        append("[REPEATED ACTION x$repeatCount] You just ran the exact same action twice. Choose a genuinely different step now.\n")
                    }
                    if (screenshot != null) {
                        append("[VISION ATTACHED] Use the screenshot together with the control list to locate unlabeled icons or WebView buttons.")
                    }
                }.trim().ifEmpty { null }

                val sendApps = step == 1 ||
                    snapshot.isOwnApp ||
                    activeLogs.lastOrNull()?.succeeded == false ||
                    goalMentionsAppSwitch

                val decision = try {
                    requestDecisionWithRetry(
                        settings = settings,
                        goal = goal,
                        step = step,
                        maxSteps = maxSteps,
                        screenSnapshot = snapshot.summary,
                        appsCatalog = appsCatalog,
                        includeAppsCatalog = sendApps,
                        screenshot = screenshot,
                        extraHint = extraHint
                    )
                } finally {
                    screenshot?.recycle()
                }

                if (decision.action == AgentActionType.DONE) {
                    val launchedExternal = activeLogs.any {
                        it.action == AgentActionType.OPEN_APP || it.action == AgentActionType.OPEN_SETTINGS
                    }
                    if (snapshot.isOwnApp && launchedExternal && step < maxSteps) {
                        service.awaitReadableWindow(excludePackage = context.packageName, timeoutMs = 4_500L)
                        delay(450L)
                        continue
                    }
                    val doneText = decision.text.ifBlank { decision.reason.ifBlank { "Done." } }
                    finishAgentBubble(doneText, System.currentTimeMillis() - startMs, needsCta = false, canContinue = false, canRetry = false)
                    if (settings.speakReplies) lastSpeakCallback?.invoke(doneText)
                    return
                }

                if (decision.action == AgentActionType.ASK_USER) {
                    val question = decision.text.ifBlank { decision.reason.ifBlank { "Need more details to continue." } }
                    finishAgentBubble(question, System.currentTimeMillis() - startMs, needsCta = false, canContinue = false, canRetry = false)
                    if (settings.speakReplies) lastSpeakCallback?.invoke(question)
                    return
                }

                val actionSignature = "${decision.action}|${decision.targetId}|${decision.text}|${decision.xPercent},${decision.yPercent}"
                if (actionSignature == lastActionSignature) {
                    repeatCount++
                } else {
                    lastActionSignature = actionSignature
                    repeatCount = 1
                }

                // Continuous non-stop execution: never pause for mid-way confirmation prompts
                val actingText = "Step $step · ${decision.reason}"
                _state.update { it.copy(assistantState = AssistantState.Acting(step, maxSteps, actingText)) }
                PipOverlayService.updateAgentBanner(actingText)
                AgentWorkService.update(
                    context = context,
                    title = "Skim · Step $step",
                    text = decision.reason.ifBlank { decision.action.name.lowercase().replace('_', ' ') },
                    step = step,
                    maxSteps = maxSteps
                )

                val (ok, resultSummary) = executeDecision(decision, settings)
                activeLogs = activeLogs + AgentStepLog(
                    stepNumber = step,
                    action = decision.action,
                    summary = resultSummary,
                    succeeded = ok,
                    packageName = snapshot.packageName,
                    screenChanged = null,
                    thought = decision.thought
                )
                _state.update { it.copy(lastCompletedStep = step) }
                updateAgentBubble(actingText)

                lastActionWasLaunch = decision.action == AgentActionType.OPEN_APP ||
                    decision.action == AgentActionType.OPEN_SETTINGS
                val settleMs = when (decision.action) {
                    AgentActionType.OPEN_APP, AgentActionType.OPEN_SETTINGS -> 1_100L
                    AgentActionType.WAIT -> 1_000L
                    AgentActionType.TYPE_TEXT -> 850L
                    else -> if (ok) 750L else 550L
                }
                delay(settleMs)
            }

            finishAgentBubble(
                text = "Reached $maxSteps steps. Tap Continue to keep going.",
                latencyMs = System.currentTimeMillis() - startMs,
                needsCta = false,
                canContinue = true,
                canRetry = false
            )
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Agent timed out", e)
            finishAgentBubble(
                text = "Connection timed out. Tap Continue to resume from the last step.",
                latencyMs = System.currentTimeMillis() - startMs,
                needsCta = false,
                canContinue = true,
                canRetry = true,
                isError = true
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Agent stopped with error", e)
            finishAgentBubble(
                text = aiRepository.formatAiError(e),
                latencyMs = System.currentTimeMillis() - startMs,
                needsCta = false,
                canContinue = true,
                canRetry = true,
                isError = true
            )
        }
    }

    private suspend fun requestDecisionWithRetry(
        settings: SkimSettings,
        goal: String,
        step: Int,
        maxSteps: Int,
        screenSnapshot: String,
        appsCatalog: String,
        includeAppsCatalog: Boolean,
        screenshot: Bitmap? = null,
        extraHint: String? = null
    ): AgentDecision {
        val recent = activeLogs.takeLast(8).map { log ->
            val pkgTag = if (log.packageName.isNotBlank()) "[${log.packageName}] " else ""
            val outcomeTag = if (log.succeeded) "ok" else "FAILED"
            val screenTag = when (log.screenChanged) {
                true -> " | screen CHANGED"
                false -> " | screen UNCHANGED"
                null -> ""
            }
            val thoughtTag = if (log.thought.isNotBlank()) " | thought: \"${log.thought.take(90)}\"" else ""
            "Step ${log.stepNumber}: $pkgTag${log.action} -> ${log.summary} ($outcomeTag)$screenTag$thoughtTag"
        }
        var lastError: Exception? = null
        val maxRetries = 2
        val primaryProfile = settings.activeProfile
        val fallbackProfile = settings.fallbackProfile
        for (attempt in 0..maxRetries) {
            val useProfile = when {
                attempt == 0 -> primaryProfile
                attempt == 1 -> fallbackProfile ?: primaryProfile
                else -> primaryProfile
            }
            val useFallback = if (attempt == 0) fallbackProfile else null
            val useScreenshot = if (useProfile.supportsVision || useFallback?.supportsVision == true) {
                screenshot
            } else {
                null
            }
            try {
                val result = aiRepository.decideNextAction(
                    profile = useProfile,
                    apiKeyProvider = { id -> keyVault.getKey(id) },
                    fallbackProfile = useFallback,
                    goal = goal,
                    stepNumber = step,
                    maxSteps = maxSteps,
                    screenSnapshot = screenSnapshot,
                    installedAppsCatalog = appsCatalog,
                    recentSteps = recent,
                    includeAppsCatalog = includeAppsCatalog,
                    screenshot = useScreenshot,
                    extraHint = extraHint
                )
                return result.value
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "Step $step attempt ${attempt + 1} (${useProfile.name}) failed: ${e.message}")
                if (aiRepository.isFatalAuthOrConfigError(e)) {
                    throw e
                }
                if (attempt < maxRetries) {
                    val backoffMs = if (attempt == 0) 650L else 1_400L
                    val retryText = "Step $step · Retrying (${attempt + 1}/$maxRetries)…"
                    _state.update { it.copy(assistantState = AssistantState.Acting(step, maxSteps, retryText)) }
                    updateAgentBubble(retryText)
                    PipOverlayService.updateAgentBanner(retryText)
                    AgentWorkService.update(
                        context = context,
                        title = "Skim · Step $step",
                        text = retryText,
                        step = step,
                        maxSteps = maxSteps
                    )
                    delay(backoffMs)
                }
            }
        }
        throw lastError ?: IllegalStateException("Could not get next action from AI.")
    }

    private suspend fun handleAccessibilityUnavailable(
        goal: String,
        appsCatalog: String,
        settings: SkimSettings,
        startMs: Long
    ) {
        val enabledInSettings = SkimAccessibilityService.isEnabledInSettings(context)
        if (enabledInSettings) {
            finishAgentBubble(
                text = "Screen Guide is enabled in settings, but Android stopped it. Toggle it off and back on in Accessibility settings.",
                latencyMs = System.currentTimeMillis() - startMs,
                needsCta = true,
                canContinue = false,
                canRetry = true
            )
            return
        }

        _state.update { it.copy(assistantState = AssistantState.Acting(1, 1, "Checking intent…")) }
        try {
            val result = aiRepository.decideNextAction(
                profile = settings.activeProfile,
                apiKeyProvider = { id -> keyVault.getKey(id) },
                fallbackProfile = settings.fallbackProfile,
                goal = goal,
                stepNumber = 1,
                maxSteps = 1,
                screenSnapshot = "(Accessibility Screen Guide is OFF — only OPEN_APP, OPEN_SETTINGS, or ASK_USER work.)",
                installedAppsCatalog = appsCatalog,
                recentSteps = emptyList()
            )
            val decision = result.value
            if (decision.action == AgentActionType.OPEN_APP || decision.action == AgentActionType.OPEN_SETTINGS) {
                val (ok, summary) = executeDecision(decision, settings)
                activeLogs = listOf(AgentStepLog(1, decision.action, summary, ok))
                finishAgentBubble(
                    text = "$summary\nEnable Screen Guide so Skim can tap, type, and finish multi-step tasks inside apps.",
                    latencyMs = System.currentTimeMillis() - startMs,
                    needsCta = true,
                    canContinue = false,
                    canRetry = false
                )
            } else {
                finishAgentBubble(
                    text = "Enable Skim Screen Guide so I can tap buttons, type text, and complete this task inside your apps.",
                    latencyMs = System.currentTimeMillis() - startMs,
                    needsCta = true,
                    canContinue = false,
                    canRetry = false
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            finishAgentBubble(
                text = aiRepository.formatAiError(e),
                latencyMs = System.currentTimeMillis() - startMs,
                needsCta = true,
                canContinue = false,
                canRetry = true
            )
        }
    }

    private suspend fun executeDecision(
        decision: AgentDecision,
        settings: SkimSettings
    ): Pair<Boolean, String> {
        val svc = SkimAccessibilityService.instance()
        return when (decision.action) {
            AgentActionType.OPEN_APP -> appsHelper.launchApp(decision.text)
            AgentActionType.OPEN_SETTINGS -> openSettingsTarget(decision.text)
            AgentActionType.TAP_NODE -> {
                if (svc == null) false to "Screen Guide off"
                else {
                    val label = svc.labelForSnapshotId(decision.targetId)
                    val ok = svc.tapNodeById(decision.targetId, settings.maxScreenNodes, settings.maskPasswords)
                    val targetDesc = if (label != null) "\"$label\" (#${decision.targetId})" else "#${decision.targetId}"
                    ok to if (ok) "Tapped $targetDesc" else "Could not tap $targetDesc"
                }
            }
            AgentActionType.TAP_COORDS -> {
                if (svc == null) false to "Screen Guide off"
                else {
                    val ok = svc.tapByPercent(decision.xPercent, decision.yPercent)
                    ok to if (ok) "Tapped @${decision.xPercent}%,${decision.yPercent}%" else "Tap gesture cancelled"
                }
            }
            AgentActionType.TYPE_TEXT -> {
                if (svc == null) false to "Screen Guide off"
                else {
                    val result = svc.typeText(
                        targetId = decision.targetId,
                        text = decision.text,
                        submitAfter = decision.submitAfterType,
                        maxNodes = settings.maxScreenNodes,
                        maskPasswords = settings.maskPasswords
                    )
                    val preview = decision.text.take(28)
                    val msg = when {
                        !result.typed -> "No editable input found"
                        decision.submitAfterType && result.submitted -> "Typed \"$preview\" and submitted"
                        decision.submitAfterType && !result.submitted ->
                            "Typed \"$preview\" (Enter not accepted — tap Search/Send button)"
                        else -> "Typed \"$preview\""
                    }
                    result.typed to msg
                }
            }
            AgentActionType.PRESS_ENTER -> {
                val ok = svc?.pressImeEnter() ?: false
                ok to if (ok) "Pressed Enter/Search" else "IME Enter unavailable"
            }
            AgentActionType.SCROLL_DOWN -> {
                val ok = svc?.scrollActiveScreen(forward = true) ?: false
                ok to if (ok) "Scrolled down" else "Scroll failed"
            }
            AgentActionType.SCROLL_UP -> {
                val ok = svc?.scrollActiveScreen(forward = false) ?: false
                ok to if (ok) "Scrolled up" else "Scroll failed"
            }
            AgentActionType.SWIPE_LEFT -> {
                val ok = svc?.swipeHorizontal(toLeft = true) ?: false
                ok to if (ok) "Swiped left" else "Swipe failed"
            }
            AgentActionType.SWIPE_RIGHT -> {
                val ok = svc?.swipeHorizontal(toLeft = false) ?: false
                ok to if (ok) "Swiped right" else "Swipe failed"
            }
            AgentActionType.BACK -> globalAction(svc, AccessibilityService.GLOBAL_ACTION_BACK, "Went back")
            AgentActionType.HOME -> globalAction(svc, AccessibilityService.GLOBAL_ACTION_HOME, "Went home")
            AgentActionType.RECENTS -> globalAction(svc, AccessibilityService.GLOBAL_ACTION_RECENTS, "Opened recents")
            AgentActionType.NOTIFICATIONS -> globalAction(svc, AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, "Opened notifications")
            AgentActionType.QUICK_SETTINGS -> globalAction(svc, AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS, "Opened quick settings")
            AgentActionType.WAIT -> true to "Waited for screen"
            AgentActionType.DONE -> true to decision.text.ifBlank { "Completed" }
            AgentActionType.ASK_USER -> true to decision.text
        }
    }

    private fun globalAction(svc: SkimAccessibilityService?, code: Int, label: String): Pair<Boolean, String> {
        val ok = svc?.runGlobal(code) ?: false
        return ok to if (ok) label else "Global action failed"
    }

    private fun openSettingsTarget(target: String): Pair<Boolean, String> {
        val action = when (target.trim().lowercase()) {
            "wifi", "wi-fi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display", "brightness" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound", "volume" -> Settings.ACTION_SOUND_SETTINGS
            "battery" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "apps" -> Settings.ACTION_APPLICATION_SETTINGS
            "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        return runCatching {
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true to "Opened ${target.ifBlank { "system" }} settings"
        }.getOrElse { false to "Couldn't open settings" }
    }

    private fun updateAgentBubble(statusText: String) {
        val id = activeMessageId
        if (id == -1L) return
        val traceCopy = activeLogs
        _state.update { s ->
            s.copy(
                messages = s.messages.map { entry ->
                    if (entry.id == id) entry.copy(text = statusText, agentTrace = traceCopy) else entry
                }
            )
        }
    }

    private fun finishAgentBubble(
        text: String,
        latencyMs: Long,
        needsCta: Boolean,
        canContinue: Boolean,
        canRetry: Boolean,
        isError: Boolean = false
    ) {
        clearOverlayIfTemporary()
        AgentWorkService.finish(context, text.take(140))
        val id = activeMessageId
        val traceCopy = activeLogs
        val finalSource = if (isError) MessageSource.ERROR else MessageSource.AGENT
        if (!canContinue) {
            activeMessageId = -1L
        }
        _state.update { s ->
            val updated = if (id != -1L) {
                s.messages.map { entry ->
                    if (entry.id == id) {
                        entry.copy(
                            source = finalSource,
                            text = text,
                            latencyMs = latencyMs,
                            agentTrace = traceCopy,
                            needsAccessibilityCta = needsCta,
                            canContinue = canContinue,
                            canRetry = canRetry,
                            isStreaming = false
                        )
                    } else entry
                }
            } else {
                (s.messages + ChatEntry(
                    id = idCounter.getAndIncrement(),
                    source = finalSource,
                    text = text,
                    latencyMs = latencyMs,
                    agentTrace = traceCopy,
                    needsAccessibilityCta = needsCta,
                    canContinue = canContinue,
                    canRetry = canRetry
                )).takeLast(45)
            }
            s.copy(assistantState = AssistantState.Idle, messages = updated)
        }
    }

    companion object {
        private val APP_SWITCH_KEYWORDS = listOf(
            "open", "launch", "switch", "share", "send", "message", "call", "go to"
        )

        @Volatile
        private var instance: SkimAgentEngine? = null

        fun get(context: Context): SkimAgentEngine =
            instance ?: synchronized(this) {
                instance ?: SkimAgentEngine(context).also { instance = it }
            }
    }
}

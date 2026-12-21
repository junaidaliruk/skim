package com.example.ui

import android.app.Application
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.accessibility.SkimAccessibilityService
import com.example.agent.SkimAgentEngine
import com.example.ai.AiModelProfile
import com.example.ai.CustomChatMessage
import com.example.core.AudioClipRecorder
import com.example.core.DeviceDiagnostics
import com.example.core.InstalledAppsHelper
import com.example.core.OfflineCommandEngine
import com.example.core.OfflineResult
import com.example.core.SpeechController
import com.example.data.NoteEntity
import com.example.data.SkimDatabase
import com.example.data.SkimPreferences
import com.example.data.SkimSettings
import com.example.overlay.PipOverlayService
import com.example.voice.ListenStatus
import com.example.voice.ListenUiState
import com.example.voice.VoiceListenService
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.content
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "SkimViewModel"
private const val MAX_HISTORY_TURNS = 6

data class SkimUiState(
    val activeTab: SkimTab = SkimTab.ASSIST,
    val runMode: RunMode = RunMode.ACT,
    val inputText: String = "",
    val assistantState: AssistantState = AssistantState.Idle,
    val messages: List<ChatEntry> = emptyList(),
    val pendingAttachment: PendingAttachment? = null,
    val pendingConfirmation: PendingConfirmation? = null,
    val lastScreenSummary: String? = null,
    val settings: SkimSettings = SkimSettings(),
    val deviceSnapshot: DeviceSnapshot = DeviceSnapshot(),
    val accessibilityEnabledInSettings: Boolean = false,
    val accessibilityConnected: Boolean = false,
    val overlayPermissionGranted: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val pipRunning: Boolean = false,
    val voiceListenState: ListenUiState = ListenUiState(),
    val aiHealthStatus: String? = null,
    val aiHealthOk: Boolean? = null,
    val aiTestRunning: Boolean = false,
    val savedNotes: List<SavedNote> = emptyList(),
    val statusBanner: String? = null
)

private data class LocalUiSlice(
    val activeTab: SkimTab = SkimTab.ASSIST,
    val runMode: RunMode = RunMode.ACT,
    val inputText: String = "",
    val pendingAttachment: PendingAttachment? = null,
    val deviceSnapshot: DeviceSnapshot = DeviceSnapshot(),
    val accessibilityEnabledInSettings: Boolean = false,
    val overlayPermissionGranted: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val aiHealthStatus: String? = null,
    val aiHealthOk: Boolean? = null,
    val aiTestRunning: Boolean = false,
    val statusBanner: String? = null
)

class SkimViewModel(application: Application) : AndroidViewModel(application) {

    private val context = application.applicationContext
    private val agentEngine = SkimAgentEngine.get(context)
    private val aiRepository = agentEngine.repository()
    private val appsHelper = InstalledAppsHelper(context)
    private val offlineEngine = OfflineCommandEngine(context, appsHelper)
    private val preferences = SkimPreferences(context)
    private val database = SkimDatabase.get(context)
    private val speechController = SpeechController(context)
    private val audioRecorder = AudioClipRecorder(context)

    private val chatHistory = ArrayDeque<Content>()
    private val customChatHistory = ArrayDeque<CustomChatMessage>()
    private var chatJob: Job? = null
    private var transcribeJob: Job? = null
    private var lastVoicePromptKey: String = ""
    private var lastVoicePromptAtMs: Long = 0L

    private val _localSlice = MutableStateFlow(
        LocalUiSlice(deviceSnapshot = DeviceDiagnostics.snapshot(context))
    )

    val uiState: StateFlow<SkimUiState> = combine(
        _localSlice,
        agentEngine.state,
        preferences.settingsFlow,
        database.noteDao().observeNotes(),
        combine(
            SkimAccessibilityService.isConnected,
            PipOverlayService.isRunning,
            VoiceListenService.state
        ) { acc, pip, voice -> Triple(acc, pip, voice) }
    ) { local, engine, settings, notes, statusTriple ->
        SkimUiState(
            activeTab = local.activeTab,
            runMode = local.runMode,
            inputText = local.inputText,
            assistantState = engine.assistantState,
            messages = engine.messages,
            pendingAttachment = local.pendingAttachment,
            pendingConfirmation = engine.pendingConfirmation,
            lastScreenSummary = engine.lastScreenSummary,
            settings = settings,
            deviceSnapshot = local.deviceSnapshot,
            accessibilityEnabledInSettings = local.accessibilityEnabledInSettings,
            accessibilityConnected = statusTriple.first,
            overlayPermissionGranted = local.overlayPermissionGranted,
            notificationsEnabled = local.notificationsEnabled,
            pipRunning = statusTriple.second,
            voiceListenState = statusTriple.third,
            aiHealthStatus = local.aiHealthStatus,
            aiHealthOk = local.aiHealthOk,
            aiTestRunning = local.aiTestRunning,
            savedNotes = notes.map { SavedNote(it.id, it.title, it.body, it.createdAtMs) },
            statusBanner = local.statusBanner
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SkimUiState(
            deviceSnapshot = _localSlice.value.deviceSnapshot,
            messages = agentEngine.state.value.messages
        )
    )

    init {
        speechController.initTts()
        refreshSystemStatus()
        viewModelScope.launch {
            val s = preferences.settingsFlow.first()
            if (s.alwaysListenInBg &&
                VoiceListenService.state.value.status == ListenStatus.OFF &&
                VoiceListenService.hasMicPermission(context)
            ) {
                VoiceListenService.start(context)
            }
        }
    }

    fun selectTab(tab: SkimTab) {
        _localSlice.update { it.copy(activeTab = tab) }
        if (tab == SkimTab.DEVICE || tab == SkimTab.ASSIST) refreshSystemStatus()
    }

    fun toggleRunMode() {
        _localSlice.update {
            it.copy(runMode = if (it.runMode == RunMode.ACT) RunMode.CHAT else RunMode.ACT)
        }
    }

    fun updateInput(text: String) {
        _localSlice.update { it.copy(inputText = text) }
    }

    fun clearBanner() {
        _localSlice.update { it.copy(statusBanner = null) }
    }

    fun refreshSystemStatus() {
        val snap = DeviceDiagnostics.snapshot(context)
        val accEnabled = SkimAccessibilityService.isEnabledInSettings(context)
        val overlayOk = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
        val notifOk = runCatching {
            androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
        }.getOrDefault(true)
        _localSlice.update {
            it.copy(
                deviceSnapshot = snap,
                accessibilityEnabledInSettings = accEnabled,
                overlayPermissionGranted = overlayOk,
                notificationsEnabled = notifOk
            )
        }
    }

    fun runAiHealthCheck() {
        val active = uiState.value.settings.activeProfile
        testModelProfile(active, apiKeyOverride = null)
    }

    fun testModelProfile(profile: AiModelProfile, apiKeyOverride: String? = null) {
        if (_localSlice.value.aiTestRunning) return
        _localSlice.update { it.copy(aiTestRunning = true, aiHealthStatus = "Testing ${profile.name}…", aiHealthOk = null) }
        viewModelScope.launch {
            val key = apiKeyOverride ?: preferences.getApiKey(profile.id)
            val (ok, msg) = aiRepository.testProfile(profile, key)
            _localSlice.update {
                it.copy(
                    aiTestRunning = false,
                    aiHealthOk = ok,
                    aiHealthStatus = msg,
                    statusBanner = if (ok) "${profile.name} is working!" else "${profile.name} test failed."
                )
            }
        }
    }

    fun selectModelProfile(profileId: String) = viewModelScope.launch {
        preferences.setActiveProfileId(profileId)
        _localSlice.update { it.copy(aiHealthStatus = null, aiHealthOk = null) }
    }

    fun selectFallbackProfile(profileId: String) = viewModelScope.launch {
        preferences.setFallbackProfileId(profileId)
    }

    fun saveCustomProfile(profile: AiModelProfile, apiKeyInput: String?, setAsActive: Boolean = true) {
        viewModelScope.launch {
            val keySaved = preferences.saveCustomProfile(profile, apiKeyInput, setAsActive)
            val banner = if (keySaved) {
                "Saved ${profile.name}."
            } else {
                "Saved ${profile.name}, but API key couldn't be encrypted on this device."
            }
            _localSlice.update {
                it.copy(
                    aiHealthStatus = null,
                    aiHealthOk = null,
                    statusBanner = banner
                )
            }
        }
    }

    fun deleteCustomProfile(profileId: String) = viewModelScope.launch {
        preferences.deleteCustomProfile(profileId)
        _localSlice.update { it.copy(statusBanner = "Model profile removed.") }
    }

    fun getSavedApiKey(profileId: String): String = preferences.getApiKey(profileId)

    suspend fun fetchModelsForEditor(profile: AiModelProfile, apiKeyInput: String): Result<List<String>> {
        val key = apiKeyInput.ifBlank { preferences.getApiKey(profile.id) }
        return aiRepository.fetchModelsForProfile(profile, key)
    }

    fun setAiMode(mode: AiMode) = viewModelScope.launch { preferences.setAiMode(mode) }
    fun setLiteMode(enabled: Boolean) = viewModelScope.launch { preferences.setLiteMode(enabled) }
    fun setSpeakReplies(enabled: Boolean) = viewModelScope.launch {
        preferences.setSpeakReplies(enabled)
        if (!enabled) speechController.stopSpeaking()
    }
    fun setMaskPasswords(enabled: Boolean) = viewModelScope.launch { preferences.setMaskPasswords(enabled) }
    fun setMaxScreenNodes(limit: Int) = viewModelScope.launch { preferences.setMaxScreenNodes(limit) }

    fun setAlwaysListenInBg(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setAlwaysListenInBg(enabled)
            if (enabled) {
                if (VoiceListenService.hasMicPermission(context)) {
                    VoiceListenService.start(context)
                    _localSlice.update { it.copy(statusBanner = "Background listening enabled. Pause anytime from notification.") }
                } else {
                    _localSlice.update { it.copy(statusBanner = "Microphone permission required for background listening.") }
                }
            } else {
                VoiceListenService.stop(context)
                _localSlice.update { it.copy(statusBanner = "Background listening turned off.") }
            }
        }
    }

    fun pauseBackgroundListening() {
        VoiceListenService.pause(context)
    }

    fun resumeBackgroundListening() {
        if (VoiceListenService.hasMicPermission(context)) {
            VoiceListenService.resume(context)
        } else {
            _localSlice.update { it.copy(statusBanner = "Microphone permission required to resume.") }
        }
    }

    fun attachScreenshot(uri: Uri) {
        viewModelScope.launch {
            val lowMem = uiState.value.settings.liteMode || uiState.value.deviceSnapshot.isLiteRecommended
            val bitmap = withContext(Dispatchers.IO) {
                DeviceDiagnostics.decodeScaledBitmap(
                    context = context,
                    uri = uri,
                    maxDimension = if (lowMem) 860 else 1080,
                    useLowMemoryConfig = lowMem
                )
            }
            if (bitmap == null) {
                _localSlice.update { it.copy(statusBanner = "Couldn't read that image.") }
                return@launch
            }
            _localSlice.update { slice ->
                slice.pendingAttachment?.bitmap?.recycleIfSafe()
                slice.copy(
                    pendingAttachment = PendingAttachment(
                        bitmap,
                        "Screenshot ${bitmap.width}×${bitmap.height}",
                        bitmap.width,
                        bitmap.height
                    ),
                    statusBanner = "Screenshot attached."
                )
            }
        }
    }

    fun clearAttachment() {
        _localSlice.update { slice ->
            slice.pendingAttachment?.bitmap?.recycleIfSafe()
            slice.copy(pendingAttachment = null)
        }
    }

    fun stopAgent(reason: String = "Stopped by user.") {
        chatJob?.cancel()
        chatJob = null
        agentEngine.stop(reason = reason, stopNotificationService = true)
    }

    fun continueAgent() {
        agentEngine.continueLastGoal(
            settings = uiState.value.settings,
            onSpeak = { text -> speechController.speak(text) }
        )
    }

    fun retryAgent() {
        agentEngine.retryLastGoal(
            settings = uiState.value.settings,
            onSpeak = { text -> speechController.speak(text) }
        )
    }

    fun confirmPendingAction() = agentEngine.confirmPendingAction()

    fun cancelPendingAction() = agentEngine.cancelPendingAction()

    fun clearSession() {
        chatJob?.cancel()
        chatJob = null
        chatHistory.clear()
        customChatHistory.clear()
        speechController.stopSpeaking()
        agentEngine.clearSession()
        _localSlice.update { slice ->
            slice.pendingAttachment?.bitmap?.recycleIfSafe()
            slice.copy(pendingAttachment = null)
        }
        refreshSystemStatus()
    }

    fun toggleVoiceInput(hasMicPermission: Boolean, requestPermission: () -> Unit) {
        if (!hasMicPermission) {
            requestPermission()
            return
        }
        // Second tap while using fallback audio recorder stops and transcribes via AI
        if (audioRecorder.isRecording) {
            finishRecordedVoiceClip()
            return
        }
        if (agentEngine.state.value.assistantState is AssistantState.Listening) {
            speechController.stopListening()
            VoiceListenService.foregroundMicBusy = false
            agentEngine.setAssistantState(AssistantState.Idle)
            return
        }
        VoiceListenService.foregroundMicBusy = true
        agentEngine.setAssistantState(AssistantState.Listening)
        _localSlice.update { it.copy(statusBanner = "Listening…", activeTab = SkimTab.ASSIST) }
        speechController.startListening(
            onPartial = { partial -> _localSlice.update { it.copy(inputText = partial) } },
            onResult = { finalText ->
                VoiceListenService.foregroundMicBusy = false
                _localSlice.update { it.copy(inputText = "", statusBanner = null) }
                agentEngine.setAssistantState(AssistantState.Idle)
                submitPrompt(overrideText = finalText, fromVoice = true)
            },
            onError = { errorMsg ->
                VoiceListenService.foregroundMicBusy = false
                agentEngine.setAssistantState(AssistantState.Idle)
                _localSlice.update { it.copy(statusBanner = errorMsg) }
            },
            onFallbackToRecorder = {
                startFallbackRecorder()
            }
        )
    }

    private fun startFallbackRecorder() {
        val result = audioRecorder.start(onMaxDurationReached = { finishRecordedVoiceClip() })
        if (result.isSuccess) {
            VoiceListenService.foregroundMicBusy = true
            agentEngine.setAssistantState(AssistantState.Listening)
            _localSlice.update {
                it.copy(statusBanner = "Recording… tap mic again to send")
            }
        } else {
            VoiceListenService.foregroundMicBusy = false
            agentEngine.setAssistantState(AssistantState.Idle)
            _localSlice.update {
                it.copy(statusBanner = "Couldn't open microphone for recording.")
            }
        }
    }

    private fun finishRecordedVoiceClip() {
        val file = audioRecorder.stopAndGetFile()
        VoiceListenService.foregroundMicBusy = false
        if (file == null) {
            agentEngine.setAssistantState(AssistantState.Idle)
            _localSlice.update { it.copy(statusBanner = "Recording too short. Try speaking longer.") }
            return
        }
        agentEngine.setAssistantState(AssistantState.Thinking)
        _localSlice.update { it.copy(statusBanner = "Transcribing…") }
        val settings = uiState.value.settings
        transcribeJob?.cancel()
        transcribeJob = viewModelScope.launch {
            try {
                val route = aiRepository.transcribeAudio(
                    profile = settings.activeProfile,
                    apiKeyProvider = { id -> preferences.getApiKey(id) },
                    fallbackProfile = settings.fallbackProfile,
                    audioFile = file,
                    mimeType = "audio/mp4"
                )
                val transcript = route.value.trim()
                _localSlice.update { it.copy(inputText = "", statusBanner = null) }
                agentEngine.setAssistantState(AssistantState.Idle)
                submitPrompt(overrideText = transcript, fromVoice = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Audio transcription failed", e)
                agentEngine.setAssistantState(AssistantState.Idle)
                _localSlice.update {
                    it.copy(statusBanner = "Voice failed: ${aiRepository.formatAiError(e)}")
                }
            } finally {
                file.delete()
            }
        }
    }

    fun triggerReadScreen(askAiToExplain: Boolean = false) {
        val currentSettings = uiState.value.settings
        val service = SkimAccessibilityService.instance()
        if (service == null) {
            val enabled = SkimAccessibilityService.isEnabledInSettings(context)
            val msg = if (enabled) {
                "Screen Guide is enabled in settings, but Android stopped it. Toggle it off and back on in Accessibility settings."
            } else {
                "Screen Guide is off. Enable it to read, tap, and type inside any app."
            }
            agentEngine.appendMessage(
                ChatEntry(
                    id = agentEngine.nextMessageId(),
                    source = MessageSource.ACCESSIBILITY,
                    text = msg,
                    needsAccessibilityCta = true
                )
            )
            _localSlice.update { it.copy(activeTab = SkimTab.ASSIST) }
            return
        }
        val capture = service.captureCompactSummary(
            maxItems = currentSettings.maxScreenNodes.coerceIn(45, 80),
            maskPasswords = currentSettings.maskPasswords,
            skipOwnAppLabeling = true
        )
        agentEngine.setLastScreenSummary(capture.summary)
        _localSlice.update { it.copy(activeTab = SkimTab.ASSIST) }
        agentEngine.appendMessage(
            ChatEntry(
                id = agentEngine.nextMessageId(),
                source = MessageSource.ACCESSIBILITY,
                text = "Read ${capture.nodeCount} controls from ${capture.packageName.ifBlank { "active app" }}.\n${capture.summary.take(550)}"
            )
        )
        if (askAiToExplain) {
            submitPrompt(
                overrideText = "Summarize what's on this screen and the best next tap.",
                forceChat = true
            )
        }
    }

    fun submitPrompt(
        overrideText: String? = null,
        planMode: Boolean = false,
        forceChat: Boolean = false,
        fromVoice: Boolean = false
    ) {
        val raw = (overrideText ?: _localSlice.value.inputText).trim()
        val attachment = _localSlice.value.pendingAttachment
        if (raw.isEmpty() && attachment == null) return

        val prompt = raw.ifEmpty { "What is on this screenshot and what should I tap next?" }
        if (fromVoice) {
            val now = System.currentTimeMillis()
            val normalized = prompt.lowercase()
            if (VoiceListenService.isDuplicateTranscript(normalized, lastVoicePromptKey, lastVoicePromptAtMs, now, 3_000L)) {
                return
            }
            lastVoicePromptKey = normalized
            lastVoicePromptAtMs = now
        }
        val currentSettings = uiState.value.settings
        val useActMode = !forceChat && !planMode && attachment == null && _localSlice.value.runMode == RunMode.ACT

        _localSlice.update {
            it.copy(
                inputText = if (overrideText == null) "" else it.inputText,
                activeTab = SkimTab.ASSIST,
                pendingAttachment = null
            )
        }

        // Direct "continue" / "keep going" resumes the paused agent goal instead of restarting
        val normalized = prompt.lowercase()
        if (useActMode && (normalized == "continue" || normalized == "keep going" || normalized == "resume") &&
            agentEngine.canResumePreviousGoal()
        ) {
            agentEngine.appendMessage(
                ChatEntry(id = agentEngine.nextMessageId(), source = MessageSource.USER, text = prompt)
            )
            continueAgent()
            return
        }

        agentEngine.appendMessage(
            ChatEntry(
                id = agentEngine.nextMessageId(),
                source = MessageSource.USER,
                text = prompt,
                hasScreenshot = attachment != null
            )
        )

        if (!planMode && attachment == null) {
            chatJob?.cancel()
            chatJob = viewModelScope.launch {
                val startedAt = System.currentTimeMillis()
                val offline = offlineEngine.tryExecute(prompt, currentSettings.maxScreenNodes, currentSettings.maskPasswords)
                if (offline is OfflineResult.Handled) {
                    val elapsed = System.currentTimeMillis() - startedAt
                    val body = buildString {
                        append(offline.reply)
                        if (!offline.screenReadText.isNullOrBlank()) {
                            append("\n\n").append(offline.screenReadText.take(550))
                        }
                    }
                    agentEngine.appendMessage(
                        ChatEntry(
                            id = agentEngine.nextMessageId(),
                            source = MessageSource.OFFLINE,
                            text = body,
                            latencyMs = elapsed
                        )
                    )
                    if (!offline.screenReadText.isNullOrBlank()) {
                        agentEngine.setLastScreenSummary(offline.screenReadText)
                    }
                    if (!offline.saveNoteBody.isNullOrBlank()) {
                        addNote(offline.saveNoteTitle ?: "Quick Note", offline.saveNoteBody)
                    }
                    if (currentSettings.speakReplies) speechController.speak(offline.reply)
                    refreshSystemStatus()
                    return@launch
                }

                if (useActMode) {
                    agentEngine.startGoal(
                        goal = prompt,
                        settings = currentSettings,
                        onSpeak = { text -> speechController.speak(text) }
                    )
                } else {
                    runChatOrPlan(prompt, planMode = false, attachment = null, settings = currentSettings)
                }
            }
            return
        }

        chatJob?.cancel()
        chatJob = viewModelScope.launch {
            runChatOrPlan(prompt, planMode = planMode, attachment = attachment, settings = currentSettings)
        }
    }

    private suspend fun runChatOrPlan(
        prompt: String,
        planMode: Boolean,
        attachment: PendingAttachment?,
        settings: SkimSettings
    ) {
        val startMs = System.currentTimeMillis()
        agentEngine.setAssistantState(AssistantState.Thinking)

        val activeProfile = settings.activeProfile
        val fallbackProfile = settings.fallbackProfile
        val replySource = if (activeProfile.id == "builtin_deep") MessageSource.AI_DEEP else MessageSource.AI_FAST
        val screenContext = agentEngine.state.value.lastScreenSummary

        try {
            if (planMode) {
                val result = aiRepository.generateActionPlan(
                    profile = activeProfile,
                    apiKeyProvider = { id -> preferences.getApiKey(id) },
                    fallbackProfile = fallbackProfile,
                    goal = prompt,
                    screenSummary = screenContext,
                    screenshot = attachment?.bitmap
                )
                val plan = result.value
                agentEngine.appendMessage(
                    ChatEntry(
                        id = agentEngine.nextMessageId(),
                        source = replySource,
                        text = plan.summary,
                        latencyMs = System.currentTimeMillis() - startMs,
                        plan = plan
                    )
                )
                agentEngine.setAssistantState(AssistantState.Idle)
                if (settings.speakReplies) speechController.speak(plan.summary)
            } else {
                val placeholderId = agentEngine.nextMessageId()
                var firstTokenSeen = false

                val result = aiRepository.streamReply(
                    profile = activeProfile,
                    apiKeyProvider = { id -> preferences.getApiKey(id) },
                    fallbackProfile = fallbackProfile,
                    prompt = prompt,
                    screenSummary = screenContext,
                    screenshot = attachment?.bitmap,
                    firebaseHistory = chatHistory.toList(),
                    customHistory = customChatHistory.toList(),
                    onDelta = { partial ->
                        if (!firstTokenSeen) {
                            firstTokenSeen = true
                            agentEngine.setAssistantState(AssistantState.Streaming)
                            agentEngine.appendMessage(
                                ChatEntry(
                                    id = placeholderId,
                                    source = replySource,
                                    text = partial,
                                    isStreaming = true
                                )
                            )
                        } else {
                            agentEngine.updateMessage(placeholderId) { it.copy(text = partial) }
                        }
                    }
                )
                val fullText = result.value
                val latency = System.currentTimeMillis() - startMs
                if (fullText.isBlank()) {
                    agentEngine.setAssistantState(AssistantState.Error("Empty reply."))
                    agentEngine.appendMessage(
                        ChatEntry(agentEngine.nextMessageId(), MessageSource.ERROR, "${result.usedLabel} returned an empty response.")
                    )
                } else {
                    if (!firstTokenSeen) {
                        agentEngine.appendMessage(
                            ChatEntry(placeholderId, replySource, fullText, latencyMs = latency)
                        )
                    } else {
                        agentEngine.updateMessage(placeholderId) {
                            it.copy(source = replySource, text = fullText, latencyMs = latency, isStreaming = false)
                        }
                    }
                    recordChatHistory(prompt, fullText)
                    agentEngine.setAssistantState(AssistantState.Idle)
                    if (settings.speakReplies) speechController.speak(fullText)
                }
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "AI call timed out", e)
            val msg = "${activeProfile.name} timed out. Check connection or switch model."
            agentEngine.setAssistantState(AssistantState.Error(msg))
            agentEngine.appendMessage(ChatEntry(agentEngine.nextMessageId(), MessageSource.ERROR, msg))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "AI inference failed", e)
            val msg = aiRepository.formatAiError(e)
            agentEngine.setAssistantState(AssistantState.Error(msg))
            agentEngine.appendMessage(ChatEntry(agentEngine.nextMessageId(), MessageSource.ERROR, msg))
        } finally {
            attachment?.bitmap?.recycleIfSafe()
        }
    }

    fun addNote(title: String, body: String) {
        val cleanTitle = title.trim().ifBlank { "Quick Note" }
        val cleanBody = body.trim()
        if (cleanBody.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            database.noteDao().insert(NoteEntity(title = cleanTitle, body = cleanBody))
        }
    }

    fun deleteNote(id: Long) {
        viewModelScope.launch(Dispatchers.IO) { database.noteDao().deleteById(id) }
    }

    fun togglePipBubble(onNeedOverlayPermission: () -> Unit) {
        if (PipOverlayService.isRunning.value) {
            PipOverlayService.stop(context)
            return
        }
        if (!Settings.canDrawOverlays(context)) {
            onNeedOverlayPermission()
            return
        }
        PipOverlayService.start(context)
    }

    private fun recordChatHistory(userPrompt: String, modelReply: String) {
        val trimmedReply = modelReply.take(800)
        chatHistory.addLast(content("user") { text(userPrompt) })
        chatHistory.addLast(content("model") { text(trimmedReply) })
        customChatHistory.addLast(CustomChatMessage("user", userPrompt))
        customChatHistory.addLast(CustomChatMessage("assistant", trimmedReply))
        while (chatHistory.size > MAX_HISTORY_TURNS * 2) chatHistory.removeFirst()
        while (customChatHistory.size > MAX_HISTORY_TURNS * 2) customChatHistory.removeFirst()
    }

    private fun android.graphics.Bitmap.recycleIfSafe() {
        try {
            if (!isRecycled) recycle()
        } catch (_: Exception) {
        }
    }

    override fun onCleared() {
        // NOTE: Do NOT cancel SkimAgentEngine or VoiceListenService here — they must survive rotation & app switching!
        chatJob?.cancel()
        transcribeJob?.cancel()
        VoiceListenService.foregroundMicBusy = false
        audioRecorder.stopAndDiscard()
        speechController.release()
        offlineEngine.release()
        _localSlice.value.pendingAttachment?.bitmap?.recycleIfSafe()
        super.onCleared()
    }
}

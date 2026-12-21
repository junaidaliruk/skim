package com.example.voice

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.agent.SkimAgentEngine
import com.example.core.OfflineCommandEngine
import com.example.core.OfflineResult
import com.example.data.NoteEntity
import com.example.data.SkimDatabase
import com.example.data.SkimPreferences
import com.example.ui.ChatEntry
import com.example.ui.MessageSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

private const val TAG = "VoiceListenService"

enum class ListenStatus {
    OFF,
    LISTENING,
    PROCESSING,
    PAUSED,
    ERROR
}

data class ListenUiState(
    val status: ListenStatus = ListenStatus.OFF,
    val detail: String = "",
    val usingFallbackVad: Boolean = false
)

/**
 * Foreground microphone service providing continuous background listening while Skim
 * is running in the background, with Pause / Resume / Stop actions directly in the notification.
 *
 * Uses on-device SpeechRecognizer when available, and automatically falls back to a tiny
 * energy-based AudioRecord VAD loop + AI transcription on devices without Speech Services
 * (such as Android 11 Go Edition).
 */
class VoiceListenService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var preferences: SkimPreferences
    private lateinit var offlineEngine: OfflineCommandEngine
    private lateinit var agentEngine: SkimAgentEngine

    private var recognizer: SpeechRecognizer? = null
    private var vadJob: Job? = null
    private var dispatchJob: Job? = null

    @Volatile
    private var isPaused: Boolean = false

    @Volatile
    private var useFallbackVad: Boolean = false

    @Volatile
    private var isDestroyed: Boolean = false

    private var retryDelayMs: Long = 400L

    @Volatile
    private var lastTranscriptNormalized: String = ""

    @Volatile
    private var lastTranscriptAtMs: Long = 0L

    private val restartRecognizerRunnable = Runnable {
        if (!isDestroyed && !isPaused && !useFallbackVad) {
            if (isExternalAudioBusy()) {
                scheduleRecognizerRestart(600L)
            } else {
                startSpeechRecognizerLoop()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        preferences = SkimPreferences(this)
        offlineEngine = OfflineCommandEngine(this)
        agentEngine = SkimAgentEngine.get(this)
        ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                isPaused = true
                stopCapture()
                serviceScope.launch {
                    runCatching { preferences.setAlwaysListenInBg(false) }
                }
                _state.value = ListenUiState(status = ListenStatus.OFF)
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                isPaused = true
                stopCapture()
                val pausedState = ListenUiState(
                    status = ListenStatus.PAUSED,
                    detail = getString(R.string.voice_listen_paused_text),
                    usingFallbackVad = useFallbackVad
                )
                _state.value = pausedState
                val hasMic = hasMicPermission(this)
                if (!hasMic) {
                    runCatching {
                        getSystemService(NotificationManager::class.java)
                            ?.notify(NOTIFICATION_ID, buildNotification(this, pausedState))
                    }
                    stopForegroundCompat()
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundCompat(buildNotification(this, pausedState), requireMicType = true)
                return START_STICKY
            }
            ACTION_RESUME, ACTION_START, null -> {
                isPaused = false
                if (!hasMicPermission(this)) {
                    val errState = ListenUiState(
                        status = ListenStatus.ERROR,
                        detail = "Microphone permission required."
                    )
                    _state.value = errState
                    runCatching {
                        getSystemService(NotificationManager::class.java)
                            ?.notify(NOTIFICATION_ID, buildNotification(this, errState))
                    }
                    stopForegroundCompat()
                    stopSelf()
                    return START_NOT_STICKY
                }
                val listeningState = ListenUiState(
                    status = ListenStatus.LISTENING,
                    detail = getString(R.string.voice_listen_active_text),
                    usingFallbackVad = useFallbackVad
                )
                _state.value = listeningState
                val ok = startForegroundCompat(buildNotification(this, listeningState), requireMicType = true)
                if (!ok) {
                    _state.value = ListenUiState(
                        status = ListenStatus.ERROR,
                        detail = "Open Skim to start background listening."
                    )
                    stopSelf()
                    return START_NOT_STICKY
                }
                startCapture()
                return START_STICKY
            }
            else -> return START_STICKY
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // User swiped Skim away from Recents — release mic & stop cleanly
        isPaused = true
        stopCapture()
        _state.value = ListenUiState(status = ListenStatus.OFF)
        stopForegroundCompat()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        isDestroyed = true
        isPaused = true
        stopCapture()
        dispatchJob?.cancel()
        offlineEngine.release()
        serviceScope.cancel()
        _state.value = ListenUiState(status = ListenStatus.OFF)
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun startCapture() {
        stopCapture()
        if (isPaused || isDestroyed) return
        if (!hasMicPermission(this)) return

        if (useFallbackVad || !SpeechRecognizer.isRecognitionAvailable(this)) {
            useFallbackVad = true
            startVadFallbackLoop()
        } else {
            mainHandler.post {
                if (!isPaused && !isDestroyed && !useFallbackVad) {
                    startSpeechRecognizerLoop()
                }
            }
        }
    }

    private fun stopCapture() {
        mainHandler.removeCallbacks(restartRecognizerRunnable)
        mainHandler.post { destroyRecognizer() }
        vadJob?.cancel()
        vadJob = null
    }

    private fun scheduleRecognizerRestart(delayMs: Long) {
        mainHandler.removeCallbacks(restartRecognizerRunnable)
        if (!isDestroyed && !isPaused && !useFallbackVad) {
            mainHandler.postDelayed(restartRecognizerRunnable, delayMs)
        }
    }

    private fun startSpeechRecognizerLoop() {
        if (isDestroyed || isPaused || useFallbackVad) return
        if (!hasMicPermission(this)) {
            setStatusAndNotify(ListenStatus.ERROR, "Microphone permission revoked.")
            return
        }
        if (isExternalAudioBusy()) {
            scheduleRecognizerRestart(600L)
            return
        }

        destroyRecognizer()
        val sr = try {
            SpeechRecognizer.createSpeechRecognizer(this)
        } catch (e: Exception) {
            Log.w(TAG, "SpeechRecognizer unavailable, switching to VAD fallback", e)
            useFallbackVad = true
            startVadFallbackLoop()
            return
        }
        recognizer = sr
        var sessionHandled = false

        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (sessionHandled || recognizer !== sr) return
                retryDelayMs = 400L
                if (!isPaused && _state.value.status != ListenStatus.PROCESSING) {
                    setStatusAndNotify(
                        ListenStatus.LISTENING,
                        getString(R.string.voice_listen_active_text)
                    )
                }
            }

            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit

            override fun onError(error: Int) {
                if (sessionHandled || recognizer !== sr || isPaused || isDestroyed) return
                sessionHandled = true
                when (error) {
                    SpeechRecognizer.ERROR_CLIENT,
                    SpeechRecognizer.ERROR_SERVER,
                    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                    SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
                    SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT -> {
                        Log.i(TAG, "SpeechRecognizer error=$error; switching to VAD fallback")
                        destroyRecognizer()
                        useFallbackVad = true
                        setStatusAndNotify(
                            ListenStatus.LISTENING,
                            getString(R.string.voice_listen_vad_text)
                        )
                        startVadFallbackLoop()
                    }
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        destroyRecognizer()
                        isPaused = true
                        setStatusAndNotify(ListenStatus.ERROR, "Microphone permission required.")
                    }
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                        retryDelayMs = 350L
                        scheduleRecognizerRestart(retryDelayMs)
                    }
                    else -> {
                        retryDelayMs = (retryDelayMs * 2).coerceAtMost(2_500L)
                        scheduleRecognizerRestart(retryDelayMs)
                    }
                }
            }

            override fun onResults(results: Bundle?) {
                if (sessionHandled || recognizer !== sr || isPaused || isDestroyed) return
                sessionHandled = true
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                retryDelayMs = 350L
                if (text.isNotEmpty() && !isExternalAudioBusy()) {
                    handleTranscript(text)
                }
                scheduleRecognizerRestart(750L)
            }

            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
        }
        try {
            sr.startListening(intent)
        } catch (e: Exception) {
            Log.w(TAG, "SpeechRecognizer startListening failed, switching to VAD fallback", e)
            destroyRecognizer()
            useFallbackVad = true
            startVadFallbackLoop()
        }
    }

    private fun destroyRecognizer() {
        val sr = recognizer ?: return
        recognizer = null
        runCatching {
            sr.stopListening()
            sr.cancel()
            sr.destroy()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startVadFallbackLoop() {
        vadJob?.cancel()
        setStatusAndNotify(
            ListenStatus.LISTENING,
            getString(R.string.voice_listen_vad_text)
        )
        vadJob = serviceScope.launch {
            val minBuf = AudioRecord.getMinBufferSize(
                VoiceVadHelper.SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(VoiceVadHelper.FRAME_BYTES * 2)

            val tracker = SpeechSegmentTracker()
            val frame = ShortArray(VoiceVadHelper.FRAME_SAMPLES)

            var initFailures = 0
            var audioSource = MediaRecorder.AudioSource.MIC

            while (isActive && !isPaused && !isDestroyed) {
                if (isExternalAudioBusy()) {
                    tracker.reset()
                    delay(400L)
                    continue
                }
                if (!hasMicPermission(this@VoiceListenService)) {
                    isPaused = true
                    setStatusAndNotify(ListenStatus.ERROR, "Microphone permission required.")
                    break
                }

                var record: AudioRecord? = null
                try {
                    record = AudioRecord(
                        audioSource,
                        VoiceVadHelper.SAMPLE_RATE_HZ,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuf
                    )
                    if (record.state != AudioRecord.STATE_INITIALIZED) {
                        initFailures++
                        Log.w(TAG, "AudioRecord failed to initialize (source=$audioSource, attempt=$initFailures)")
                        if (audioSource == MediaRecorder.AudioSource.MIC) {
                            audioSource = MediaRecorder.AudioSource.VOICE_RECOGNITION
                        }
                        if (initFailures >= 3) {
                            isPaused = true
                            setStatusAndNotify(ListenStatus.ERROR, "Microphone unavailable on this device.")
                            break
                        }
                        delay(1_500L)
                        continue
                    }
                    initFailures = 0
                    record.startRecording()

                    while (isActive && !isPaused && !isDestroyed && !isExternalAudioBusy()) {
                        val activeRecord = record ?: break
                        val readCount = activeRecord.read(frame, 0, frame.size)
                        if (readCount <= 0) {
                            delay(25L)
                            continue
                        }
                        val rms = VoiceVadHelper.computeRms(frame, readCount)
                        val bytes = VoiceVadHelper.pcm16ToLittleEndianBytes(frame, readCount)
                        val utterance = tracker.feedFrame(bytes, rms)
                        if (utterance != null) {
                            // Release mic briefly while transcribing to avoid echo & save battery
                            runCatching { activeRecord.stop() }
                            runCatching { activeRecord.release() }
                            record = null
                            transcribeAndDispatch(utterance)
                            break
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "VAD recording loop error", e)
                    delay(1_200L)
                } finally {
                    record?.let {
                        runCatching { it.stop() }
                        runCatching { it.release() }
                    }
                }
            }
        }
    }

    private suspend fun transcribeAndDispatch(pcmData: ByteArray) {
        if (isPaused || isDestroyed) return
        setStatusAndNotify(ListenStatus.PROCESSING, "Transcribing command…")
        val wavFile = File(cacheDir, "skim_bg_voice.wav")
        try {
            wavFile.writeBytes(VoiceVadHelper.buildWavBytes(pcmData))
            val settings = preferences.settingsFlow.first()
            val route = agentEngine.repository().transcribeAudio(
                profile = settings.activeProfile,
                apiKeyProvider = { id -> preferences.getApiKey(id) },
                fallbackProfile = settings.fallbackProfile,
                audioFile = wavFile,
                mimeType = "audio/wav"
            )
            val transcript = route.value.trim()
            if (transcript.isNotEmpty() && !isPaused) {
                handleTranscript(transcript)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Background transcription failed", e)
            val msg = agentEngine.repository().formatAiError(e).take(64)
            setStatusAndNotify(ListenStatus.LISTENING, "Retry: $msg")
            delay(1_500L)
        } finally {
            wavFile.delete()
            if (!isPaused && !isDestroyed) {
                setStatusAndNotify(
                    ListenStatus.LISTENING,
                    getString(R.string.voice_listen_vad_text)
                )
            }
        }
    }

    private fun handleTranscript(transcript: String) {
        val clean = transcript.trim()
        if (clean.isEmpty() || isPaused || isDestroyed) return

        val key = clean.lowercase()
        val now = System.currentTimeMillis()
        if (isDuplicateTranscript(key, lastTranscriptNormalized, lastTranscriptAtMs, now, windowMs = 3_500L)) {
            Log.d(TAG, "Ignoring duplicate transcript: $clean")
            return
        }
        lastTranscriptNormalized = key
        lastTranscriptAtMs = now
        if (key == "pause listening" || key == "stop listening") {
            pause(this)
            return
        }
        if (key == "stop" || key == "stop task" || key == "cancel task") {
            agentEngine.stop("Stopped by voice command.")
            setStatusAndNotify(ListenStatus.LISTENING, "Stopped active task.")
            return
        }

        dispatchJob?.cancel()
        dispatchJob = serviceScope.launch {
            val settings = preferences.settingsFlow.first()
            val startedAt = System.currentTimeMillis()
            agentEngine.appendMessage(
                ChatEntry(
                    id = agentEngine.nextMessageId(),
                    source = MessageSource.USER,
                    text = clean
                )
            )
            val offline = offlineEngine.tryExecute(
                rawInput = clean,
                maxNodes = settings.maxScreenNodes,
                maskPasswords = settings.maskPasswords
            )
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
                    runCatching {
                        SkimDatabase.get(this@VoiceListenService).noteDao().insert(
                            NoteEntity(
                                title = offline.saveNoteTitle?.ifBlank { "Quick Note" } ?: "Quick Note",
                                body = offline.saveNoteBody
                            )
                        )
                    }
                }
                if (!isPaused) {
                    setStatusAndNotify(ListenStatus.LISTENING, "Done: ${offline.reply.take(40)}")
                }
            } else {
                if (!isPaused) {
                    setStatusAndNotify(ListenStatus.LISTENING, "Running: ${clean.take(40)}")
                }
                agentEngine.startGoal(goal = clean, settings = settings)
            }
        }
    }

    private fun isExternalAudioBusy(): Boolean = foregroundMicBusy || ttsSpeaking

    private fun setStatusAndNotify(status: ListenStatus, detail: String) {
        val next = ListenUiState(
            status = status,
            detail = detail,
            usingFallbackVad = useFallbackVad
        )
        _state.value = next
        if (!isDestroyed) {
            runCatching {
                getSystemService(NotificationManager::class.java)
                    ?.notify(NOTIFICATION_ID, buildNotification(this, next))
            }
        }
    }

    private fun startForegroundCompat(notification: Notification, requireMicType: Boolean = true): Boolean = try {
        if (requireMicType && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        true
    } catch (e: Exception) {
        Log.e(TAG, "Failed to start microphone foreground service", e)
        false
    }

    private fun stopForegroundCompat() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
    }

    companion object {
        private const val CHANNEL_ID = "skim_voice_listen_v1"
        private const val NOTIFICATION_ID = 4105

        private const val ACTION_START = "com.example.voice.ACTION_START"
        private const val ACTION_PAUSE = "com.example.voice.ACTION_PAUSE"
        private const val ACTION_RESUME = "com.example.voice.ACTION_RESUME"
        private const val ACTION_STOP = "com.example.voice.ACTION_STOP"

        private val _state = MutableStateFlow(ListenUiState())
        val state: StateFlow<ListenUiState> = _state.asStateFlow()

        @Volatile
        private var activeInstance: VoiceListenService? = null

        @Volatile
        var foregroundMicBusy: Boolean = false
            set(value) {
                if (field == value) return
                field = value
                val instance = activeInstance ?: return
                if (value) {
                    instance.stopCapture()
                } else if (!instance.isPaused && !instance.isDestroyed) {
                    instance.startCapture()
                }
            }

        @Volatile
        var ttsSpeaking: Boolean = false

        fun isDuplicateTranscript(
            normalized: String,
            previous: String,
            previousAtMs: Long,
            nowMs: Long,
            windowMs: Long = 3_500L
        ): Boolean = normalized.isNotBlank() && normalized == previous && (nowMs - previousAtMs) in 0..windowMs

        fun hasMicPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED

        fun start(context: Context) {
            ensureChannel(context)
            val intent = Intent(context, VoiceListenService::class.java).apply {
                action = ACTION_START
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Unable to start VoiceListenService", e)
                _state.value = ListenUiState(
                    status = ListenStatus.ERROR,
                    detail = "Open Skim to start listening."
                )
            }
        }

        fun pause(context: Context) {
            if (_state.value.status == ListenStatus.OFF) return
            runCatching {
                context.startService(
                    Intent(context, VoiceListenService::class.java).apply {
                        action = ACTION_PAUSE
                    }
                )
            }
        }

        fun resume(context: Context) {
            if (_state.value.status == ListenStatus.OFF) {
                start(context)
                return
            }
            runCatching {
                context.startService(
                    Intent(context, VoiceListenService::class.java).apply {
                        action = ACTION_RESUME
                    }
                )
            }
        }

        fun stop(context: Context) {
            if (_state.value.status == ListenStatus.OFF) return
            runCatching {
                context.startService(
                    Intent(context, VoiceListenService::class.java).apply {
                        action = ACTION_STOP
                    }
                )
            }
        }

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = context.getSystemService(NotificationManager::class.java) ?: return
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.voice_listen_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = context.getString(R.string.voice_listen_channel_description)
                    setShowBadge(false)
                    enableVibration(false)
                    setSound(null, null)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
                manager.createNotificationChannel(channel)
            }
        }

        private fun buildNotification(context: Context, uiState: ListenUiState): Notification {
            val openPending = PendingIntent.getActivity(
                context,
                30,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val stopPending = PendingIntent.getService(
                context,
                31,
                Intent(context, VoiceListenService::class.java).apply { action = ACTION_STOP },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val isPausedOrError = uiState.status == ListenStatus.PAUSED || uiState.status == ListenStatus.ERROR
            val toggleActionIntent = Intent(context, VoiceListenService::class.java).apply {
                action = if (isPausedOrError) ACTION_RESUME else ACTION_PAUSE
            }
            val togglePending = PendingIntent.getService(
                context,
                32,
                toggleActionIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val title = when (uiState.status) {
                ListenStatus.PAUSED -> context.getString(R.string.voice_listen_paused_title)
                ListenStatus.PROCESSING -> context.getString(R.string.voice_listen_processing_title)
                ListenStatus.ERROR -> context.getString(R.string.voice_listen_paused_title)
                else -> context.getString(R.string.voice_listen_active_title)
            }
            val text = uiState.detail.ifBlank {
                if (isPausedOrError) context.getString(R.string.voice_listen_paused_text)
                else context.getString(R.string.voice_listen_active_text)
            }
            val smallIcon = if (isPausedOrError) R.drawable.ic_mic_off else R.drawable.ic_mic
            val toggleLabel = if (isPausedOrError) {
                context.getString(R.string.voice_listen_resume)
            } else {
                context.getString(R.string.voice_listen_pause)
            }

            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(smallIcon)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(openPending)
                .addAction(0, toggleLabel, togglePending)
                .addAction(0, context.getString(R.string.voice_listen_stop), stopPending)
                .build()
        }
    }
}

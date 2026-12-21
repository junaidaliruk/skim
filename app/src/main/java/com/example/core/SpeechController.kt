package com.example.core

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.example.voice.VoiceListenService
import java.util.Locale

/**
 * Lightweight on-device SpeechRecognizer + TextToSpeech controller.
 * Avoids keeping audio buffers in memory for 3 GB RAM devices.
 */
class SpeechController(context: Context) {
    private val appContext = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    fun initTts() {
        if (tts != null) return
        runCatching {
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    runCatching { tts?.language = Locale.getDefault() }
                    runCatching {
                        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) {
                                VoiceListenService.ttsSpeaking = true
                            }
                            override fun onDone(utteranceId: String?) {
                                VoiceListenService.ttsSpeaking = false
                            }
                            @Deprecated("Deprecated in Java")
                            override fun onError(utteranceId: String?) {
                                VoiceListenService.ttsSpeaking = false
                            }
                        })
                    }
                    ttsReady = true
                }
            }
        }
    }

    fun speak(text: String) {
        if (!ttsReady) return
        val concise = text.replace("\n", ". ").take(320)
        VoiceListenService.ttsSpeaking = true
        runCatching { tts?.speak(concise, TextToSpeech.QUEUE_FLUSH, null, "skim_reply") }
            .onFailure { VoiceListenService.ttsSpeaking = false }
    }

    fun stopSpeaking() {
        VoiceListenService.ttsSpeaking = false
        runCatching { tts?.stop() }
    }

    fun isRecognitionAvailable(): Boolean =
        SpeechRecognizer.isRecognitionAvailable(appContext)

    fun startListening(
        onResult: (String) -> Unit,
        onPartial: (String) -> Unit,
        onError: (String) -> Unit,
        onFallbackToRecorder: () -> Unit = {}
    ) {
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            onFallbackToRecorder()
            return
        }
        stopListening()
        val sr = try {
            SpeechRecognizer.createSpeechRecognizer(appContext)
        } catch (_: Exception) {
            onFallbackToRecorder()
            return
        }
        recognizer = sr
        var sessionHandled = false
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit

            override fun onError(error: Int) {
                if (sessionHandled || recognizer !== sr) return
                sessionHandled = true
                if (error == SpeechRecognizer.ERROR_CLIENT ||
                    error == SpeechRecognizer.ERROR_SERVER ||
                    error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                    error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                    error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ||
                    error == SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT
                ) {
                    stopListening()
                    onFallbackToRecorder()
                    return
                }
                val msg = when (error) {
                    SpeechRecognizer.ERROR_AUDIO -> "Audio capture error."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required."
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        "Voice network timed out."
                    SpeechRecognizer.ERROR_NO_MATCH -> "Didn't catch that. Try again."
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected."
                    else -> "Voice input stopped (code $error)."
                }
                stopListening()
                onError(msg)
            }

            override fun onResults(results: Bundle?) {
                if (sessionHandled || recognizer !== sr) return
                sessionHandled = true
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val first = matches?.firstOrNull()?.trim()
                stopListening()
                if (!first.isNullOrEmpty()) {
                    onResult(first)
                } else {
                    onError("No words recognized.")
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (sessionHandled || recognizer !== sr) return
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                if (!partial.isNullOrEmpty()) onPartial(partial)
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
        }
        try {
            sr.startListening(intent)
        } catch (_: Exception) {
            if (!sessionHandled) {
                sessionHandled = true
                stopListening()
                onFallbackToRecorder()
            }
        }
    }

    fun stopListening() {
        try {
            recognizer?.stopListening()
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
    }

    fun release() {
        stopListening()
        VoiceListenService.ttsSpeaking = false
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        ttsReady = false
    }
}

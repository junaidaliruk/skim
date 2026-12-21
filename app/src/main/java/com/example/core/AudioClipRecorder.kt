package com.example.core

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import java.io.File

private const val TAG = "AudioClipRecorder"
private const val CLIP_FILE_NAME = "skim_voice_clip.m4a"
private const val MAX_DURATION_MS = 60_000

/**
 * Lightweight zero-dependency voice clip recorder used whenever on-device SpeechRecognizer
 * is missing or fails (common on Android Go Edition phones).
 * Captures mono 16 kHz / 32 kbps AAC (~4 KB/sec) into app cacheDir.
 */
class AudioClipRecorder(context: Context) {

    private val appContext = context.applicationContext
    private var recorder: MediaRecorder? = null
    private var currentFile: File? = null
    private var startedAtMs: Long = 0L

    val isRecording: Boolean
        get() = recorder != null

    fun start(onMaxDurationReached: (() -> Unit)? = null): Result<File> = runCatching {
        stopAndDiscard()
        val outFile = File(appContext.cacheDir, CLIP_FILE_NAME)
        if (outFile.exists()) outFile.delete()

        val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(appContext)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }

        mr.setAudioSource(MediaRecorder.AudioSource.MIC)
        mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        mr.setAudioChannels(1)
        mr.setAudioSamplingRate(16_000)
        mr.setAudioEncodingBitRate(32_000)
        mr.setMaxDuration(MAX_DURATION_MS)
        mr.setOutputFile(outFile.absolutePath)
        mr.setOnInfoListener { _, what, _ ->
            if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                onMaxDurationReached?.invoke()
            }
        }
        mr.prepare()
        mr.start()

        recorder = mr
        currentFile = outFile
        startedAtMs = System.currentTimeMillis()
        outFile
    }.onFailure { err ->
        Log.e(TAG, "Failed to start MediaRecorder", err)
        releaseQuietly()
    }

    /**
     * Stops recording and returns the recorded file if it contains usable audio.
     * Caller should delete the file after transcribing.
     */
    fun stopAndGetFile(): File? {
        val mr = recorder ?: return null
        val file = currentFile
        val elapsed = System.currentTimeMillis() - startedAtMs
        recorder = null
        currentFile = null
        try {
            mr.stop()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Recorder stop failed (elapsed=${elapsed}ms)", e)
            file?.delete()
            return null
        } finally {
            try {
                mr.reset()
                mr.release()
            } catch (_: Exception) {
            }
        }
        return file?.takeIf { it.exists() && it.length() > 512L }
    }

    fun stopAndDiscard() {
        val file = currentFile
        releaseQuietly()
        file?.delete()
    }

    private fun releaseQuietly() {
        val mr = recorder
        recorder = null
        currentFile = null
        if (mr != null) {
            try {
                mr.stop()
            } catch (_: Exception) {
            }
            try {
                mr.reset()
                mr.release()
            } catch (_: Exception) {
            }
        }
    }
}

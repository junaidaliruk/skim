package com.example.voice

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Dependency-free energy-based Voice Activity Detection (VAD) and WAV encoding helpers.
 * Used as the background listening fallback on devices where on-device SpeechRecognizer
 * is unavailable or unreliable (e.g., Android 11 Go Edition).
 */
object VoiceVadHelper {
    const val SAMPLE_RATE_HZ = 16_000
    const val CHANNELS = 1
    const val BITS_PER_SAMPLE = 16
    const val BYTES_PER_SAMPLE = 2
    const val FRAME_SAMPLES = 640 // 40 ms at 16 kHz
    const val FRAME_BYTES = FRAME_SAMPLES * BYTES_PER_SAMPLE // 1280 bytes

    const val MIN_SPEECH_RMS = 650.0
    const val NOISE_MULTIPLIER = 3.0
    const val SPEECH_START_FRAMES = 2 // ~80 ms
    const val SILENCE_END_FRAMES = 26 // ~1.04 s
    const val PRE_ROLL_FRAMES = 6 // ~240 ms
    const val MIN_UTTERANCE_BYTES = 14_400 // ~0.45 s
    const val MAX_UTTERANCE_BYTES = 480_000 // ~15 s

    fun computeRms(samples: ShortArray, count: Int): Double {
        if (count <= 0) return 0.0
        var sumSq = 0.0
        for (i in 0 until count) {
            val s = samples[i].toDouble()
            sumSq += s * s
        }
        return sqrt(sumSq / count)
    }

    fun pcm16ToLittleEndianBytes(samples: ShortArray, count: Int): ByteArray {
        val out = ByteArray(count * 2)
        var idx = 0
        for (i in 0 until count) {
            val v = samples[i].toInt()
            out[idx++] = (v and 0xFF).toByte()
            out[idx++] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }

    fun buildWavBytes(
        pcmData: ByteArray,
        sampleRate: Int = SAMPLE_RATE_HZ,
        channels: Int = CHANNELS,
        bitsPerSample: Int = BITS_PER_SAMPLE
    ): ByteArray {
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val dataSize = pcmData.size
        val chunkSize = 36 + dataSize

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(chunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM subchunk size
            putShort(1.toShort()) // PCM format
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()

        val result = ByteArray(header.size + dataSize)
        System.arraycopy(header, 0, result, 0, header.size)
        System.arraycopy(pcmData, 0, result, header.size, dataSize)
        return result
    }
}

/**
 * Stateful frame-by-frame speech segmenter. Returns a complete PCM16 utterance ByteArray
 * once speech ends (or hits max length), or null while still collecting/idle.
 */
class SpeechSegmentTracker(
    private val minSpeechRms: Double = VoiceVadHelper.MIN_SPEECH_RMS,
    private val noiseMultiplier: Double = VoiceVadHelper.NOISE_MULTIPLIER,
    private val speechStartFrames: Int = VoiceVadHelper.SPEECH_START_FRAMES,
    private val silenceEndFrames: Int = VoiceVadHelper.SILENCE_END_FRAMES,
    private val preRollFrames: Int = VoiceVadHelper.PRE_ROLL_FRAMES,
    private val minUtteranceBytes: Int = VoiceVadHelper.MIN_UTTERANCE_BYTES,
    private val maxUtteranceBytes: Int = VoiceVadHelper.MAX_UTTERANCE_BYTES
) {
    private val preRoll = ArrayDeque<ByteArray>()
    private val buffer = ByteArrayOutputStream()
    private var noiseFloor = 220.0
    private var loudFrames = 0
    private var silentFrames = 0
    private var inSpeech = false

    val isCapturingSpeech: Boolean get() = inSpeech

    fun reset() {
        preRoll.clear()
        buffer.reset()
        loudFrames = 0
        silentFrames = 0
        inSpeech = false
    }

    fun feedFrame(frameBytes: ByteArray, rms: Double): ByteArray? {
        val threshold = maxOf(minSpeechRms, noiseFloor * noiseMultiplier)
        val isLoud = rms >= threshold

        if (!inSpeech) {
            // Track gentle ambient noise floor while quiet
            noiseFloor = (noiseFloor * 0.96 + rms.coerceAtMost(900.0) * 0.04).coerceIn(80.0, 500.0)
            preRoll.addLast(frameBytes)
            val maxPreRoll = preRollFrames + speechStartFrames
            while (preRoll.size > maxPreRoll) preRoll.removeFirst()

            if (isLoud) {
                loudFrames++
                if (loudFrames >= speechStartFrames) {
                    inSpeech = true
                    silentFrames = 0
                    buffer.reset()
                    preRoll.forEach { buffer.write(it) }
                    preRoll.clear()
                }
            } else {
                loudFrames = 0
            }
            return null
        }

        // Currently capturing speech
        buffer.write(frameBytes)
        if (isLoud) {
            silentFrames = 0
        } else {
            silentFrames++
        }

        val reachedSilence = silentFrames >= silenceEndFrames
        val reachedMax = buffer.size() >= maxUtteranceBytes
        if (reachedSilence || reachedMax) {
            val captured = buffer.toByteArray()
            reset()
            return captured.takeIf { it.size >= minUtteranceBytes }
        }
        return null
    }
}

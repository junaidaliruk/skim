package com.example

import com.example.ai.AiModelProfile
import com.example.ai.AiProfileSerializer
import com.example.ai.AiProviderKind
import com.example.ai.BUILTIN_DEEP_PROFILE
import com.example.ai.BUILTIN_FAST_PROFILE
import com.example.ai.CustomHttpAiClient
import com.example.ai.SkimAiRepository
import com.example.data.SkimSettings
import com.example.ui.AgentActionType
import com.example.ui.AiMode
import com.example.voice.SpeechSegmentTracker
import com.example.voice.VoiceListenService
import com.example.voice.VoiceVadHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class SkimLogicTest {

    @Test
    fun extractJsonObject_handlesRawFencedAndEmbeddedJson() {
        val raw = CustomHttpAiClient.extractJsonObject("""{"action":"TAP","target":"Send"}""")
        assertEquals("TAP", raw.getString("action"))
        assertEquals("Send", raw.getString("target"))

        val fenced = CustomHttpAiClient.extractJsonObject(
            """
            ```json
            {"action":"SCROLL","direction":"down"}
            ```
            """.trimIndent()
        )
        assertEquals("SCROLL", fenced.getString("action"))
        assertEquals("down", fenced.getString("direction"))

        val embedded = CustomHttpAiClient.extractJsonObject(
            """Sure, here is the decision: {"action":"DONE","reason":"Finished"} hope that helps."""
        )
        assertEquals("DONE", embedded.getString("action"))
        assertEquals("Finished", embedded.getString("reason"))
        val withThinkBlock = CustomHttpAiClient.extractJsonObject(
            """
            <think>
            First inspect {not: json} and choose tap.
            </think>
            {"thought":"Tap search icon","action":"TAP","targetId":3}
            """.trimIndent()
        )
        assertEquals("TAP", withThinkBlock.getString("action"))
        assertEquals(3, withThinkBlock.getInt("targetId"))
        assertEquals("Tap search icon", withThinkBlock.getString("thought"))
    }

    @Test
    fun extractJsonObject_throwsOnInvalidText() {
        try {
            CustomHttpAiClient.extractJsonObject("No JSON payload here at all")
            fail("Expected IllegalStateException for invalid JSON input")
        } catch (_: IllegalStateException) {
            // Expected
        }
    }

    @Test
    fun profileSerializer_roundTripsCustomProfilesWithoutBuiltInsOrApiKeys() {
        val custom = AiModelProfile(
            id = "custom_groq_1",
            name = "Groq Fast",
            kind = AiProviderKind.OPENAI_COMPAT,
            baseUrl = "https://api.groq.com/openai/v1",
            modelId = "llama-3.3-70b-versatile",
            customHeaderName = "X-Client",
            customHeaderValue = "Skim",
            temperature = 0.4f,
            maxTokens = 1024,
            timeoutSec = 25,
            supportsVision = false,
            hasApiKey = true
        )

        val encoded = AiProfileSerializer.encode(listOf(BUILTIN_FAST_PROFILE, custom, BUILTIN_DEEP_PROFILE))
        assertFalse("Built-in profiles must not be serialized", encoded.contains("builtin_fast"))
        assertFalse("API key flags must not be serialized", encoded.contains("hasApiKey"))

        val decoded = AiProfileSerializer.decode(encoded)
        assertEquals(1, decoded.size)
        val roundTripped = decoded.first()
        assertEquals("custom_groq_1", roundTripped.id)
        assertEquals("Groq Fast", roundTripped.name)
        assertEquals(AiProviderKind.OPENAI_COMPAT, roundTripped.kind)
        assertEquals("https://api.groq.com/openai/v1", roundTripped.baseUrl)
        assertEquals("llama-3.3-70b-versatile", roundTripped.modelId)
        assertEquals("X-Client", roundTripped.customHeaderName)
        assertEquals("Skim", roundTripped.customHeaderValue)
        assertEquals(0.4f, roundTripped.temperature, 0.001f)
        assertEquals(1024, roundTripped.maxTokens)
        assertEquals(25, roundTripped.timeoutSec)
        assertFalse(roundTripped.supportsVision)
        assertFalse("Decoded profile must not assume key is present", roundTripped.hasApiKey)
    }

    @Test
    fun profileSerializer_handlesMalformedOrEmptyJsonGracefully() {
        assertTrue(AiProfileSerializer.decode(null).isEmpty())
        assertTrue(AiProfileSerializer.decode("").isEmpty())
        assertTrue(AiProfileSerializer.decode("{not-an-array").isEmpty())
    }

    @Test
    fun skimSettings_resolvesActiveAndDistinctFallbackProfiles() {
        val custom = AiModelProfile(
            id = "custom_1",
            name = "My OpenAI",
            kind = AiProviderKind.OPENAI_COMPAT,
            baseUrl = "https://api.openai.com/v1",
            modelId = "gpt-4o-mini"
        )

        val defaults = SkimSettings()
        assertEquals(BUILTIN_DEEP_PROFILE.id, defaults.activeProfile.id)
        assertEquals(BUILTIN_FAST_PROFILE.id, defaults.fallbackProfile?.id)
        assertEquals(90, defaults.maxScreenNodes)

        val deepFallback = SkimSettings(
            aiMode = AiMode.DEEP,
            activeProfileId = "missing_id",
            fallbackProfileId = "builtin_fast",
            customProfiles = listOf(custom)
        )
        assertEquals(BUILTIN_DEEP_PROFILE.id, deepFallback.activeProfile.id)
        assertEquals(BUILTIN_FAST_PROFILE.id, deepFallback.fallbackProfile?.id)

        val sameFallback = SkimSettings(
            activeProfileId = "custom_1",
            fallbackProfileId = "custom_1",
            customProfiles = listOf(custom)
        )
        assertEquals("custom_1", sameFallback.activeProfile.id)
        assertNull("Fallback must not equal active profile", sameFallback.fallbackProfile)
    }

    @Test
    fun vadHelper_computesRmsAndValidWavHeader() {
        val silence = ShortArray(640) { 0 }
        assertEquals(0.0, VoiceVadHelper.computeRms(silence, silence.size), 0.001)

        val tone = ShortArray(640) { 1000 }
        assertEquals(1000.0, VoiceVadHelper.computeRms(tone, tone.size), 0.001)

        val pcm = VoiceVadHelper.pcm16ToLittleEndianBytes(tone, tone.size)
        val wav = VoiceVadHelper.buildWavBytes(pcm)
        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
    }

    @Test
    fun speechSegmentTracker_capturesUtteranceAfterSilenceAndIgnoresShortSpikes() {
        val tracker = SpeechSegmentTracker(
            minSpeechRms = 600.0,
            speechStartFrames = 2,
            silenceEndFrames = 3,
            preRollFrames = 1,
            minUtteranceBytes = 100,
            maxUtteranceBytes = 10_000
        )
        val loudFrame = ByteArray(40) { 1 }
        val quietFrame = ByteArray(40) { 0 }

        // Quiet baseline
        assertNull(tracker.feedFrame(quietFrame, 100.0))
        // Two loud frames trigger speech capture (pre-roll + 2 loud = 120 bytes)
        assertNull(tracker.feedFrame(loudFrame, 1200.0))
        assertNull(tracker.feedFrame(loudFrame, 1200.0))
        assertTrue(tracker.isCapturingSpeech)

        // Three quiet frames end capture and emit utterance (120 + 120 = 240 bytes)
        assertNull(tracker.feedFrame(quietFrame, 100.0))
        assertNull(tracker.feedFrame(quietFrame, 100.0))
        val captured = tracker.feedFrame(quietFrame, 100.0)
        assertFalse(tracker.isCapturingSpeech)
        assertEquals(240, captured?.size)

        // Very short spike below minUtteranceBytes should be discarded
        val strictTracker = SpeechSegmentTracker(
            minSpeechRms = 600.0,
            speechStartFrames = 2,
            silenceEndFrames = 2,
            preRollFrames = 0,
            minUtteranceBytes = 500,
            maxUtteranceBytes = 10_000
        )
        assertNull(strictTracker.feedFrame(loudFrame, 1200.0))
        assertNull(strictTracker.feedFrame(loudFrame, 1200.0))
        assertNull(strictTracker.feedFrame(quietFrame, 100.0))
        assertNull(strictTracker.feedFrame(quietFrame, 100.0))
    }

    @Test
    fun duplicateTranscriptGuardAndDefaultAutoListen() {
        assertTrue("Auto-listen in background should default to true", SkimSettings().alwaysListenInBg)

        assertTrue(VoiceListenService.isDuplicateTranscript("turn on flashlight", "turn on flashlight", 1_000L, 2_500L, 3_500L))
        assertFalse(VoiceListenService.isDuplicateTranscript("turn on flashlight", "turn on flashlight", 1_000L, 5_000L, 3_500L))
        assertFalse(VoiceListenService.isDuplicateTranscript("open camera", "turn on flashlight", 1_000L, 1_500L, 3_500L))
        assertFalse(VoiceListenService.isDuplicateTranscript("", "", 1_000L, 1_200L, 3_500L))
    }

    @Test
    fun normalizeActionType_mapsCommonModelAliases() {
        val repo = SkimAiRepository()
        assertEquals(AgentActionType.TAP_NODE, repo.normalizeActionType("TAP", targetId = 5))
        assertEquals(AgentActionType.TAP_COORDS, repo.normalizeActionType("TAP", targetId = 0))
        assertEquals(AgentActionType.TAP_NODE, repo.normalizeActionType("click", targetId = 2))
        assertEquals(AgentActionType.TYPE_TEXT, repo.normalizeActionType("INPUT", targetId = 1))
        assertEquals(AgentActionType.PRESS_ENTER, repo.normalizeActionType("search", targetId = 0))
        assertEquals(AgentActionType.OPEN_APP, repo.normalizeActionType("launch_app", targetId = 0))
        assertEquals(AgentActionType.SCROLL_DOWN, repo.normalizeActionType("scroll", targetId = 0))
        assertEquals(AgentActionType.DONE, repo.normalizeActionType("finish", targetId = 0))
        assertEquals(AgentActionType.ASK_USER, repo.normalizeActionType("ask", targetId = 0))
        assertNull(repo.normalizeActionType("unknown_action_xyz", targetId = 0))
    }
}

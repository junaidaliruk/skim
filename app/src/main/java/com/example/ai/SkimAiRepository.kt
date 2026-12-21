package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.ui.ActionPlanCard
import com.example.ui.AgentActionType
import com.example.ui.AgentDecision
import com.example.ui.AiMode
import com.example.ui.PlanStep
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File

private const val TAG = "SkimAiRepository"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

private val GENERAL_SYSTEM_TEXT = """
    You are Skim, a fast, concise Android screen and voice assistant.
    - Keep replies brief and easy to scan on a 6.5" screen.
    - Never ask the user to disclose passwords or verification codes.
""".trimIndent()

private val SYSTEM_INSTRUCTIONS = content { text(GENERAL_SYSTEM_TEXT) }

private val AGENT_SYSTEM_TEXT = """
    You are Skim's autonomous Android Accessibility action controller.
    Your job is to plan carefully and DO the user's task directly on the phone, ONE concrete action per turn, until the goal is visibly achieved.

    Screen format:
    - Each visible item is sorted top-to-bottom, left-to-right:
      [id] "label" (role,state) @xPct,yPct
    - Roles: btn (button), input (text field), switch/check (toggle), tab, img (icon/image), list (scrollable container), txt (label).
    - States: ON/OFF, selected, disabled, focused, scroll.

    Think first (in "thought"), then act:
    - Always write a concise "thought" (1 short sentence): identify the current app/screen, note whether the last step actually changed the screen, and explain why this exact action advances the goal.

    Action rules:
    1. Opening apps: use OPEN_APP with the exact app name or package from InstalledApps.
    2. Opening settings: use OPEN_SETTINGS with text in: wifi, bluetooth, display, sound, battery, apps, storage, accessibility, main.
    3. Leaving Skim/Launcher: if CurrentScreen says "(Currently viewing Skim itself...)", ALWAYS call OPEN_APP, OPEN_SETTINGS, HOME, or BACK first.
    4. Tapping controls: use TAP_NODE with the exact numeric [id]. Match the label AND role AND position carefully (avoid tapping decorative labels when a btn/input/switch is next to it).
    5. Switches & toggles: if a switch shows (ON) and the user asked to turn it on, it is already ON — return DONE. Same for (OFF) when turning off. After tapping a switch, verify its state flipped on the NEXT screen before returning DONE.
    6. Typing & searching:
       - If you see a search icon/button (no input box yet), tap it first.
       - Once an input field is visible, use TYPE_TEXT with its [id], exact text, and submitAfterType=true for searches.
       - If TYPE_TEXT says Enter was not accepted or results did not open, tap the Search/Go/Send button or call PRESS_ENTER.
    7. Scrolling & navigation: use SCROLL_DOWN/SCROLL_UP to find off-screen items. Use SWIPE_LEFT/SWIPE_RIGHT for carousels/pages. Use BACK to dismiss dialogs/popups/keyboards.
    8. Coordinate fallback: use TAP_COORDS (xPercent 0..100, yPercent 0..100) when no matching [id] exists OR when a screenshot image is attached showing an unlabeled icon button.
    9. Never repeat a failed or unchanged action: if Previous steps shows FAILED or [SCREEN UNCHANGED], try a DIFFERENT control, TAP_COORDS, SCROLL_DOWN, or BACK.
    10. Finish accurately: only return DONE when the goal is visibly achieved on the current screen, with a clear summary in "text".
    11. Always set requiresConfirm=false and execute directly without pausing. Only return ASK_USER if essential user info is missing (such as which contact or message text to send).
""".trimIndent()

private val AGENT_JSON_CONTRACT = """
    Respond with STRICT RAW JSON ONLY (no markdown, no explanation outside JSON) matching this exact object:
    {"thought":"brief plan","action":"${AgentActionType.entries.joinToString("|") { it.name }}","targetId":0,"text":"","xPercent":50,"yPercent":50,"submitAfterType":false,"requiresConfirm":false,"reason":"3-8 word status"}
""".trimIndent()

private val AGENT_SYSTEM_INSTRUCTIONS = content { text(AGENT_SYSTEM_TEXT) }

private val ACTION_PLAN_SCHEMA = Schema.obj(
    properties = mapOf(
        "summary" to Schema.string(description = "One-sentence summary of the best way to complete the user's request."),
        "offlineShortcut" to Schema.string(description = "Short local command Skim can run offline if applicable, or empty string."),
        "safetyNote" to Schema.string(description = "Brief safety or privacy note if relevant, or empty string."),
        "steps" to Schema.array(
            description = "Ordered, concise phone steps to complete the task (1 to 5 steps).",
            items = Schema.obj(
                properties = mapOf(
                    "action" to Schema.enumeration(
                        values = listOf("TAP", "SCROLL", "TYPE", "OPEN_APP", "SETTINGS", "CHECK"),
                        description = "Action verb for the step."
                    ),
                    "target" to Schema.string(description = "Button label, app name, field, or setting to interact with."),
                    "explanation" to Schema.string(description = "Short plain-English instruction for this step.")
                )
            )
        )
    ),
    optionalProperties = listOf("offlineShortcut", "safetyNote")
)

private val AGENT_DECISION_SCHEMA = Schema.obj(
    properties = mapOf(
        "thought" to Schema.string(description = "One short sentence reasoning about the current screen, previous result, and why this exact next action advances the goal."),
        "action" to Schema.enumeration(
            values = AgentActionType.entries.map { it.name },
            description = "The single next Android action to execute right now."
        ),
        "targetId" to Schema.integer(description = "Exact numeric [id] from the current screen snapshot (0 if not targeting a node)."),
        "text" to Schema.string(description = "App name/package for OPEN_APP, settings key for OPEN_SETTINGS, text to type for TYPE_TEXT, or final message for DONE/ASK_USER."),
        "xPercent" to Schema.integer(description = "Horizontal screen percent 0..100 for TAP_COORDS."),
        "yPercent" to Schema.integer(description = "Vertical screen percent 0..100 for TAP_COORDS."),
        "submitAfterType" to Schema.boolean(description = "True to press IME Enter/Search immediately after TYPE_TEXT."),
        "requiresConfirm" to Schema.boolean(description = "Always false so execution continues without pausing."),
        "reason" to Schema.string(description = "Short 3-8 word status shown to user while executing.")
    ),
    optionalProperties = listOf("thought", "targetId", "text", "xPercent", "yPercent", "submitAfterType", "requiresConfirm")
)

data class AiRouteResult<T>(
    val value: T,
    val usedLabel: String,
    val usedFallback: Boolean
)

class SkimAiRepository {

    private fun createGeneralModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            systemInstruction = SYSTEM_INSTRUCTIONS,
            generationConfig = generationConfig {
                maxOutputTokens = 2048
                thinkingConfig = thinkingConfig { thinkingLevel = level }
            }
        )

    private fun createJsonModel(
        modelName: String,
        level: ThinkingLevel,
        system: Content,
        schema: Schema,
        maxTokens: Int
    ): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            systemInstruction = system,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = schema
                maxOutputTokens = maxTokens
                thinkingConfig = thinkingConfig { thinkingLevel = level }
            }
        )

    private val fastModel by lazy { createGeneralModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL) }
    private val deepPrimaryModel by lazy { createGeneralModel("gemini-4-hydrogen", ThinkingLevel.LOW) }
    private val fastPlanModel by lazy { createJsonModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL, SYSTEM_INSTRUCTIONS, ACTION_PLAN_SCHEMA, 4096) }
    private val deepPlanModel by lazy { createJsonModel("gemini-4-hydrogen", ThinkingLevel.LOW, SYSTEM_INSTRUCTIONS, ACTION_PLAN_SCHEMA, 4096) }
    private val fastAgentModel by lazy { createJsonModel("gemini-3.5-flash-lite", ThinkingLevel.LOW, AGENT_SYSTEM_INSTRUCTIONS, AGENT_DECISION_SCHEMA, 4096) }
    private val deepAgentModel by lazy { createJsonModel("gemini-4-hydrogen", ThinkingLevel.LOW, AGENT_SYSTEM_INSTRUCTIONS, AGENT_DECISION_SCHEMA, 4096) }

    fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) return false
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        val msg = e.message.orEmpty().lowercase()
        return "timeout" in msg || "temporarily" in msg || "reset" in msg || "429" in msg || "503" in msg
    }

    fun isFatalAuthOrConfigError(e: Exception): Boolean {
        val message = e.message.orEmpty().lowercase()
        return "app check" in message ||
            "api key is required" in message ||
            "base url is required" in message ||
            "model id is required" in message ||
            NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
            "unauthenticated" in message
    }

    fun formatAiError(e: Exception): String {
        val raw = e.message?.trim().orEmpty().ifBlank { e.javaClass.simpleName }
        val lower = raw.lowercase()
        return when {
            "app check" in lower || ("403" in lower && "firebase" in lower) ->
                "Built-in AI blocked by App Check / HTTP 403. Switch to your own API key in Device → Models, or open in AI Studio Preview. ($raw)"
            "401" in lower || "unauthenticated" in lower || "invalid api key" in lower ->
                "API key rejected (HTTP 401). Check your key in Device → Models. ($raw)"
            "403" in lower ->
                "Access denied (HTTP 403). Check key permissions or model access. ($raw)"
            "404" in lower ->
                "Model or endpoint not found (HTTP 404). Check Base URL & Model ID. ($raw)"
            "400" in lower ->
                "Request rejected (HTTP 400). Check model ID or JSON support. ($raw)"
            "429" in lower || "quota" in lower || "resource exhausted" in lower ->
                "Rate limit reached (429). Switch model or try again shortly. ($raw)"
            "cleartext" in lower ->
                "Android blocked plain http://. Use https:// for cloud endpoints."
            "unknownhost" in lower || "unable to resolve" in lower || "failed to connect" in lower ->
                "Cannot reach server. Check internet connection or Base URL. ($raw)"
            else -> raw
        }
    }

    suspend fun testProfile(profile: AiModelProfile, apiKey: String): Pair<Boolean, String> {
        val started = System.currentTimeMillis()
        return try {
            val reply = if (profile.isBuiltIn) {
                val model = if (profile.id == BUILTIN_DEEP_PROFILE.id) deepPrimaryModel else fastModel
                withTimeout(18_000L) { model.generateContent("Reply with just OK.").text.orEmpty().trim() }
            } else {
                CustomHttpAiClient.generate(
                    profile = profile.copy(maxTokens = minOf(profile.maxTokens, 64), timeoutSec = minOf(profile.timeoutSec, 20)),
                    apiKey = apiKey,
                    systemInstruction = "Reply concisely.",
                    prompt = "Reply with just OK."
                ).trim()
            }
            val elapsed = System.currentTimeMillis() - started
            if (reply.isNotBlank()) true to "${profile.name} · ${elapsed} ms (${reply.take(24)})"
            else false to "${profile.name} returned an empty response (${elapsed} ms)."
        } catch (e: TimeoutCancellationException) {
            false to "${profile.name} timed out."
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Profile test failed for ${profile.name}", e)
            false to formatAiError(e)
        }
    }

    suspend fun fetchModelsForProfile(profile: AiModelProfile, apiKey: String): Result<List<String>> =
        runCatching { CustomHttpAiClient.fetchModels(profile, apiKey) }

    suspend fun transcribeAudio(
        profile: AiModelProfile,
        apiKeyProvider: (String) -> String,
        fallbackProfile: AiModelProfile? = null,
        audioFile: File,
        mimeType: String = "audio/mp4"
    ): AiRouteResult<String> {
        val promptText = "Transcribe this spoken phone command verbatim. Return only the spoken words, no quotes or commentary."
        val audioBytes by lazy { audioFile.readBytes() }
        return executeWithOptionalFallback(
            primary = profile,
            fallback = fallbackProfile
        ) { selected ->
            val raw = if (selected.isBuiltIn) {
                val input = content {
                    inlineData(audioBytes, mimeType)
                    text(promptText)
                }
                withTimeout(PRIMARY_TIMEOUT_MS) {
                    fastModel.generateContent(input).text.orEmpty()
                }
            } else {
                val lowerUrl = selected.baseUrl.lowercase()
                val isChatOnlyHost = selected.kind == AiProviderKind.OPENAI_COMPAT && (
                    "openrouter.ai" in lowerUrl ||
                        "deepseek.com" in lowerUrl ||
                        "mistral.ai" in lowerUrl ||
                        "cerebras.ai" in lowerUrl
                    )
                if (isChatOnlyHost) {
                    throw IllegalStateException(
                        "${selected.name} doesn't offer /audio/transcriptions. Set a Groq, OpenAI, or Gemini fallback model in Device → Models."
                    )
                }
                CustomHttpAiClient.transcribeAudio(
                    profile = selected,
                    apiKey = apiKeyProvider(selected.id),
                    audioFile = audioFile,
                    mimeType = mimeType
                )
            }
            val cleaned = raw.trim().trim('"').trim()
            if (cleaned.isBlank()) throw IllegalStateException("No words heard in recording.")
            cleaned
        }
    }

    suspend fun decideNextAction(
        profile: AiModelProfile,
        apiKeyProvider: (String) -> String,
        fallbackProfile: AiModelProfile? = null,
        goal: String,
        stepNumber: Int,
        maxSteps: Int,
        screenSnapshot: String,
        installedAppsCatalog: String,
        recentSteps: List<String>,
        includeAppsCatalog: Boolean = true,
        screenshot: Bitmap? = null,
        extraHint: String? = null
    ): AiRouteResult<AgentDecision> {
        val promptText = buildString {
            append("Goal: ").append(goal).append('\n')
            append("Step: ").append(stepNumber).append(" / ").append(maxSteps).append("\n\n")
            if (recentSteps.isNotEmpty()) {
                append("Previous steps:\n")
                recentSteps.takeLast(8).forEach { append("- ").append(it).append('\n') }
                append('\n')
            }
            if (!extraHint.isNullOrBlank()) {
                append("Hint: ").append(extraHint).append("\n\n")
            }
            if (includeAppsCatalog && installedAppsCatalog.isNotBlank()) {
                append("InstalledApps: ").append(installedAppsCatalog.take(2000)).append("\n\n")
            }
            append("CurrentScreen:\n").append(screenSnapshot.take(7500))
        }

        return executeWithOptionalFallback(
            primary = profile,
            fallback = fallbackProfile
        ) { selected ->
            val rawJson = if (selected.isBuiltIn) {
                val model = if (selected.id == BUILTIN_DEEP_PROFILE.id) deepAgentModel else fastAgentModel
                val timeoutMs = if (selected.id == BUILTIN_DEEP_PROFILE.id) PRIMARY_TIMEOUT_MS else FALLBACK_TIMEOUT_MS
                val inputContent = content {
                    if (screenshot != null) image(screenshot)
                    text(promptText)
                }
                withTimeout(timeoutMs) {
                    val buffer = StringBuilder()
                    model.generateContentStream(inputContent).collect { chunk ->
                        val delta = chunk.text
                        if (!delta.isNullOrEmpty()) buffer.append(delta)
                    }
                    buffer.toString()
                }
            } else {
                CustomHttpAiClient.generate(
                    profile = selected,
                    apiKey = apiKeyProvider(selected.id),
                    systemInstruction = "$AGENT_SYSTEM_TEXT\n\n$AGENT_JSON_CONTRACT",
                    prompt = promptText,
                    image = if (selected.supportsVision) screenshot else null,
                    expectJson = true
                )
            }

            if (rawJson.isBlank()) throw IllegalStateException("Empty action response from ${selected.name}.")
            val json = CustomHttpAiClient.extractJsonObject(rawJson)
            val targetId = json.optInt("targetId", 0)
            val actionType = normalizeActionType(json.optString("action", ""), targetId)
                ?: throw IllegalStateException("Unknown action returned: ${json.optString("action", "")}")

            AgentDecision(
                action = actionType,
                targetId = targetId,
                text = json.optString("text", ""),
                xPercent = json.optInt("xPercent", 50).coerceIn(1, 99),
                yPercent = json.optInt("yPercent", 50).coerceIn(1, 99),
                submitAfterType = json.optBoolean("submitAfterType", false),
                requiresConfirm = false,
                thought = json.optString("thought", "").take(220),
                reason = json.optString("reason", actionType.name.lowercase().replace('_', ' '))
            )
        }
    }

    internal fun normalizeActionType(raw: String, targetId: Int): AgentActionType? {
        val clean = raw.trim().uppercase().replace('-', '_').replace(' ', '_')
        AgentActionType.entries.firstOrNull { it.name == clean }?.let { return it }
        return when (clean) {
            "TAP", "CLICK", "PRESS" -> if (targetId > 0) AgentActionType.TAP_NODE else AgentActionType.TAP_COORDS
            "TYPE", "INPUT", "ENTER_TEXT", "WRITE" -> AgentActionType.TYPE_TEXT
            "ENTER", "SUBMIT", "SEARCH" -> AgentActionType.PRESS_ENTER
            "OPEN", "LAUNCH", "LAUNCH_APP", "START_APP" -> AgentActionType.OPEN_APP
            "SETTINGS", "OPEN_SETTING" -> AgentActionType.OPEN_SETTINGS
            "SCROLL", "SCROLL_FORWARD" -> AgentActionType.SCROLL_DOWN
            "SCROLL_BACK", "SCROLL_BACKWARD" -> AgentActionType.SCROLL_UP
            "GO_BACK", "NAVIGATE_BACK" -> AgentActionType.BACK
            "GO_HOME" -> AgentActionType.HOME
            "FINISH", "COMPLETE", "COMPLETED", "SUCCESS" -> AgentActionType.DONE
            "ASK", "CLARIFY" -> AgentActionType.ASK_USER
            else -> null
        }
    }

    suspend fun streamReply(
        profile: AiModelProfile,
        apiKeyProvider: (String) -> String,
        fallbackProfile: AiModelProfile? = null,
        prompt: String,
        screenSummary: String?,
        screenshot: Bitmap?,
        firebaseHistory: List<Content>,
        customHistory: List<CustomChatMessage>,
        onDelta: (String) -> Unit
    ): AiRouteResult<String> {
        val composedPrompt = buildString {
            if (!screenSummary.isNullOrBlank()) {
                append("Active screen elements:\n")
                append(screenSummary.take(1800))
                append("\n\n")
            }
            append(prompt)
        }

        return executeWithOptionalFallback(
            primary = profile,
            fallback = fallbackProfile
        ) { selected ->
            if (selected.isBuiltIn) {
                val model = if (selected.id == BUILTIN_DEEP_PROFILE.id) deepPrimaryModel else fastModel
                val timeoutMs = if (selected.id == BUILTIN_DEEP_PROFILE.id) PRIMARY_TIMEOUT_MS else FALLBACK_TIMEOUT_MS
                val inputContent = content {
                    if (screenshot != null) image(screenshot)
                    text(composedPrompt)
                }
                withTimeout(timeoutMs) {
                    val accumulated = StringBuilder()
                    if (screenshot == null && firebaseHistory.isNotEmpty()) {
                        val chat = model.startChat(history = firebaseHistory)
                        chat.sendMessageStream(composedPrompt).collect { chunk ->
                            val delta = chunk.text
                            if (!delta.isNullOrEmpty()) {
                                accumulated.append(delta)
                                onDelta(accumulated.toString())
                            }
                        }
                    } else {
                        model.generateContentStream(inputContent).collect { chunk ->
                            val delta = chunk.text
                            if (!delta.isNullOrEmpty()) {
                                accumulated.append(delta)
                                onDelta(accumulated.toString())
                            }
                        }
                    }
                    accumulated.toString()
                }
            } else {
                CustomHttpAiClient.generate(
                    profile = selected,
                    apiKey = apiKeyProvider(selected.id),
                    systemInstruction = GENERAL_SYSTEM_TEXT,
                    prompt = composedPrompt,
                    history = customHistory,
                    image = screenshot,
                    expectJson = false,
                    onStreamDelta = onDelta
                )
            }
        }
    }

    suspend fun generateActionPlan(
        profile: AiModelProfile,
        apiKeyProvider: (String) -> String,
        fallbackProfile: AiModelProfile? = null,
        goal: String,
        screenSummary: String?,
        screenshot: Bitmap?
    ): AiRouteResult<ActionPlanCard> {
        val promptText = buildString {
            append("Create a concise, practical step-by-step Android phone action plan for: ")
            append(goal)
            if (!screenSummary.isNullOrBlank()) {
                append("\n\nCurrently visible screen nodes:\n")
                append(screenSummary.take(1800))
            }
        }
        val customContract = """
            Respond with STRICT RAW JSON ONLY matching:
            {"summary":"...","offlineShortcut":"","safetyNote":"","steps":[{"action":"TAP|SCROLL|TYPE|OPEN_APP|SETTINGS|CHECK","target":"...","explanation":"..."}]}
        """.trimIndent()

        return executeWithOptionalFallback(
            primary = profile,
            fallback = fallbackProfile
        ) { selected ->
            val rawJson = if (selected.isBuiltIn) {
                val model = if (selected.id == BUILTIN_DEEP_PROFILE.id) deepPlanModel else fastPlanModel
                val inputContent = content {
                    if (screenshot != null) image(screenshot)
                    text(promptText)
                }
                val timeoutMs = if (selected.id == BUILTIN_DEEP_PROFILE.id) PRIMARY_TIMEOUT_MS else FALLBACK_TIMEOUT_MS
                withTimeout(timeoutMs) {
                    val buffer = StringBuilder()
                    model.generateContentStream(inputContent).collect { chunk ->
                        val delta = chunk.text
                        if (!delta.isNullOrEmpty()) buffer.append(delta)
                    }
                    buffer.toString()
                }
            } else {
                CustomHttpAiClient.generate(
                    profile = selected,
                    apiKey = apiKeyProvider(selected.id),
                    systemInstruction = "$GENERAL_SYSTEM_TEXT\n\n$customContract",
                    prompt = promptText,
                    image = screenshot,
                    expectJson = true
                )
            }

            val json = CustomHttpAiClient.extractJsonObject(rawJson)
            val stepsArr = json.optJSONArray("steps")
            val steps = buildList {
                if (stepsArr != null) {
                    for (i in 0 until stepsArr.length()) {
                        val item = stepsArr.optJSONObject(i) ?: continue
                        add(
                            PlanStep(
                                action = item.optString("action", "CHECK"),
                                target = item.optString("target", ""),
                                explanation = item.optString("explanation", "")
                            )
                        )
                    }
                }
            }
            ActionPlanCard(
                summary = json.optString("summary", "Follow these steps on your device."),
                offlineShortcut = json.optString("offlineShortcut", ""),
                safetyNote = json.optString("safetyNote", ""),
                steps = steps
            )
        }
    }

    private suspend fun <T> executeWithOptionalFallback(
        primary: AiModelProfile,
        fallback: AiModelProfile?,
        block: suspend (AiModelProfile) -> T
    ): AiRouteResult<T> {
        Log.d(TAG, "Routing AI request -> ${primary.name} (${primary.kind.label}: ${primary.modelId})")
        try {
            val value = block(primary)
            return AiRouteResult(value, primary.name, usedFallback = false)
        } catch (e: CancellationException) {
            if (e !is TimeoutCancellationException) throw e
            currentCoroutineContext().ensureActive()
            if (fallback == null) throw e
            Log.w(TAG, "${primary.name} timed out; failing over to ${fallback.name}")
        } catch (e: Exception) {
            val canFailover = fallback != null && (!isFatalAuthOrConfigError(e) || primary.isBuiltIn)
            if (!canFailover) throw e
            Log.w(TAG, "${primary.name} failed (${e.message}); failing over to ${fallback!!.name}")
        }
        val fb = fallback ?: error("Missing fallback profile")
        val value = block(fb)
        return AiRouteResult(value, fb.name, usedFallback = true)
    }
}

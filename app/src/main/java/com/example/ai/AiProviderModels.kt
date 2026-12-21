package com.example.ai

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class AiProviderKind(
    val label: String,
    val needsApiKey: Boolean,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val supportsModelFetch: Boolean
) {
    BUILTIN(
        label = "Built-in",
        needsApiKey = false,
        defaultBaseUrl = "",
        defaultModel = "gemini-3.5-flash-lite",
        supportsModelFetch = false
    ),
    OPENAI_COMPAT(
        label = "OpenAI-Compatible",
        needsApiKey = false,
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4o-mini",
        supportsModelFetch = true
    ),
    GEMINI_REST(
        label = "Gemini API",
        needsApiKey = true,
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
        defaultModel = "gemini-2.5-flash",
        supportsModelFetch = true
    ),
    ANTHROPIC(
        label = "Anthropic",
        needsApiKey = true,
        defaultBaseUrl = "https://api.anthropic.com/v1",
        defaultModel = "claude-3-5-haiku-latest",
        supportsModelFetch = false
    )
}

data class AiModelProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val kind: AiProviderKind,
    val baseUrl: String = kind.defaultBaseUrl,
    val modelId: String = kind.defaultModel,
    val customHeaderName: String = "",
    val customHeaderValue: String = "",
    val temperature: Float = 0.2f,
    val maxTokens: Int = 2048,
    val timeoutSec: Int = 30,
    val supportsVision: Boolean = true,
    val hasApiKey: Boolean = false
) {
    val isBuiltIn: Boolean get() = kind == AiProviderKind.BUILTIN
}

data class ProviderPreset(
    val label: String,
    val kind: AiProviderKind,
    val baseUrl: String,
    val defaultModel: String,
    val customHeaderName: String = "",
    val customHeaderValue: String = "",
    val requiresKey: Boolean = true
)

val BUILTIN_FAST_PROFILE = AiModelProfile(
    id = "builtin_fast",
    name = "Built-in Fast",
    kind = AiProviderKind.BUILTIN,
    baseUrl = "",
    modelId = "gemini-3.5-flash-lite",
    temperature = 0.2f,
    maxTokens = 4096,
    timeoutSec = 35,
    supportsVision = true,
    hasApiKey = false
)

val BUILTIN_DEEP_PROFILE = AiModelProfile(
    id = "builtin_deep",
    name = "Built-in Deep",
    kind = AiProviderKind.BUILTIN,
    baseUrl = "",
    modelId = "gemini-4-hydrogen",
    temperature = 0.2f,
    maxTokens = 4096,
    timeoutSec = 25,
    supportsVision = true,
    hasApiKey = false
)

val BUILTIN_PROFILES = listOf(BUILTIN_FAST_PROFILE, BUILTIN_DEEP_PROFILE)

val PROVIDER_PRESETS = listOf(
    ProviderPreset("OpenRouter", AiProviderKind.OPENAI_COMPAT, "https://openrouter.ai/api/v1", "google/gemini-2.5-flash-lite", "X-Title", "Skim"),
    ProviderPreset("Groq", AiProviderKind.OPENAI_COMPAT, "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile"),
    ProviderPreset("OpenAI", AiProviderKind.OPENAI_COMPAT, "https://api.openai.com/v1", "gpt-4o-mini"),
    ProviderPreset("Gemini Key", AiProviderKind.GEMINI_REST, "https://generativelanguage.googleapis.com/v1beta", "gemini-2.5-flash"),
    ProviderPreset("DeepSeek", AiProviderKind.OPENAI_COMPAT, "https://api.deepseek.com/v1", "deepseek-chat"),
    ProviderPreset("Anthropic", AiProviderKind.ANTHROPIC, "https://api.anthropic.com/v1", "claude-3-5-haiku-latest"),
    ProviderPreset("Mistral", AiProviderKind.OPENAI_COMPAT, "https://api.mistral.ai/v1", "mistral-small-latest"),
    ProviderPreset("Cerebras", AiProviderKind.OPENAI_COMPAT, "https://api.cerebras.ai/v1", "llama-3.3-70b"),
    ProviderPreset("Ollama", AiProviderKind.OPENAI_COMPAT, "https://your-host:11434/v1", "qwen2.5:3b", requiresKey = false),
    ProviderPreset("Custom", AiProviderKind.OPENAI_COMPAT, "https://", "", requiresKey = false)
)

object AiProfileSerializer {
    fun encode(profiles: List<AiModelProfile>): String {
        val arr = JSONArray()
        profiles.filterNot { it.isBuiltIn }.forEach { p ->
            arr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("kind", p.kind.name)
                    put("baseUrl", p.baseUrl)
                    put("modelId", p.modelId)
                    put("customHeaderName", p.customHeaderName)
                    put("customHeaderValue", p.customHeaderValue)
                    put("temperature", p.temperature.toDouble())
                    put("maxTokens", p.maxTokens)
                    put("timeoutSec", p.timeoutSec)
                    put("supportsVision", p.supportsVision)
                }
            )
        }
        return arr.toString()
    }

    fun decode(raw: String?): List<AiModelProfile> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val kind = AiProviderKind.entries.firstOrNull { it.name == o.optString("kind") }
                        ?: AiProviderKind.OPENAI_COMPAT
                    add(
                        AiModelProfile(
                            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                            name = o.optString("name").ifBlank { kind.label },
                            kind = kind,
                            baseUrl = o.optString("baseUrl", kind.defaultBaseUrl),
                            modelId = o.optString("modelId", kind.defaultModel),
                            customHeaderName = o.optString("customHeaderName", ""),
                            customHeaderValue = o.optString("customHeaderValue", ""),
                            temperature = o.optDouble("temperature", 0.2).toFloat().coerceIn(0f, 2f),
                            maxTokens = o.optInt("maxTokens", 2048).coerceIn(128, 32768),
                            timeoutSec = o.optInt("timeoutSec", 30).coerceIn(5, 180),
                            supportsVision = o.optBoolean("supportsVision", true)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}

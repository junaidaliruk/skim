package com.example.ai

import android.graphics.Bitmap
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class CustomChatMessage(
    val role: String, // "user" or "assistant"
    val text: String
)

/**
 * Dependency-free HTTP client supporting OpenAI-compatible APIs (OpenAI, Groq, OpenRouter,
 * DeepSeek, Mistral, Cerebras, Ollama, LM Studio, custom proxies), Gemini REST API, and Anthropic Messages.
 */
object CustomHttpAiClient {

    suspend fun generate(
        profile: AiModelProfile,
        apiKey: String,
        systemInstruction: String,
        prompt: String,
        history: List<CustomChatMessage> = emptyList(),
        image: Bitmap? = null,
        expectJson: Boolean = false,
        onStreamDelta: ((String) -> Unit)? = null
    ): String = withContext(Dispatchers.IO) {
        require(profile.baseUrl.isNotBlank()) { "Base URL is required for ${profile.name}." }
        require(profile.modelId.isNotBlank()) { "Model ID is required for ${profile.name}." }
        if (profile.kind.needsApiKey && apiKey.isBlank()) {
            throw IllegalStateException("API key is required for ${profile.name}.")
        }
        val useImage = if (profile.supportsVision) image else null

        when (profile.kind) {
            AiProviderKind.OPENAI_COMPAT -> callOpenAiCompatible(
                profile = profile,
                apiKey = apiKey,
                systemInstruction = systemInstruction,
                prompt = prompt,
                history = history,
                image = useImage,
                expectJson = expectJson,
                onStreamDelta = onStreamDelta
            )
            AiProviderKind.GEMINI_REST -> callGeminiRest(
                profile = profile,
                apiKey = apiKey,
                systemInstruction = systemInstruction,
                prompt = prompt,
                history = history,
                image = useImage,
                expectJson = expectJson
            )
            AiProviderKind.ANTHROPIC -> callAnthropic(
                profile = profile,
                apiKey = apiKey,
                systemInstruction = systemInstruction,
                prompt = prompt,
                history = history,
                image = useImage
            )
            AiProviderKind.BUILTIN -> throw IllegalStateException("Use Firebase AI Logic for built-in profiles.")
        }
    }

    suspend fun fetchModels(profile: AiModelProfile, apiKey: String): List<String> =
        withContext(Dispatchers.IO) {
            val base = profile.baseUrl.trim().trimEnd('/')
            require(base.startsWith("https://") || base.startsWith("http://")) {
                "Base URL must start with https:// or http://"
            }
            val url = when (profile.kind) {
                AiProviderKind.OPENAI_COMPAT -> "$base/models"
                AiProviderKind.GEMINI_REST -> "$base/models"
                else -> return@withContext emptyList()
            }
            val conn = openConnection(url, "GET", profile, apiKey)
            try {
                val code = conn.responseCode
                val body = readBody(conn, code)
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code: ${extractServerMessage(body)}")
                }
                val json = JSONObject(body)
                when (profile.kind) {
                    AiProviderKind.OPENAI_COMPAT -> {
                        val arr = json.optJSONArray("data") ?: JSONArray()
                        buildList {
                            for (i in 0 until arr.length()) {
                                val id = arr.optJSONObject(i)?.optString("id").orEmpty()
                                if (id.isNotBlank()) add(id)
                            }
                        }.sorted().take(120)
                    }
                    AiProviderKind.GEMINI_REST -> {
                        val arr = json.optJSONArray("models") ?: JSONArray()
                        buildList {
                            for (i in 0 until arr.length()) {
                                val name = arr.optJSONObject(i)?.optString("name").orEmpty()
                                    .removePrefix("models/")
                                if (name.isNotBlank()) add(name)
                            }
                        }.sorted().take(120)
                    }
                    else -> emptyList()
                }
            } finally {
                conn.disconnect()
            }
        }

    suspend fun transcribeAudio(
        profile: AiModelProfile,
        apiKey: String,
        audioFile: File,
        mimeType: String = "audio/mp4"
    ): String = withContext(Dispatchers.IO) {
        val bytes = audioFile.readBytes()
        when (profile.kind) {
            AiProviderKind.GEMINI_REST -> {
                val base = profile.baseUrl.trim().trimEnd('/')
                val cleanModel = profile.modelId.trim().removePrefix("models/")
                val endpoint = "$base/models/$cleanModel:generateContent"
                val parts = JSONArray()
                    .put(JSONObject().put("text", "Transcribe this spoken command verbatim. Return only the spoken words, no quotes or extra text."))
                    .put(
                        JSONObject().put(
                            "inlineData",
                            JSONObject()
                                .put("mimeType", mimeType)
                                .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
                        )
                    )
                val payload = JSONObject()
                    .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                    .put("generationConfig", JSONObject().put("temperature", 0.0).put("maxOutputTokens", 256))
                val conn = openConnection(endpoint, "POST", profile, apiKey)
                try {
                    writeJsonBody(conn, payload.toString())
                    val code = conn.responseCode
                    val body = readBody(conn, code)
                    if (code !in 200..299) {
                        throw IllegalStateException("HTTP $code: ${extractServerMessage(body)}")
                    }
                    val respParts = JSONObject(body)
                        .optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                    val out = StringBuilder()
                    if (respParts != null) {
                        for (i in 0 until respParts.length()) {
                            val t = respParts.optJSONObject(i)?.optString("text").orEmpty()
                            if (t.isNotEmpty() && t != "null") out.append(t)
                        }
                    }
                    out.toString().trim()
                } finally {
                    conn.disconnect()
                }
            }
            AiProviderKind.OPENAI_COMPAT -> {
                val base = profile.baseUrl.trim().trimEnd('/')
                val rootBase = base.removeSuffix("/chat/completions")
                val endpoint = if (rootBase.endsWith("/audio/transcriptions")) rootBase else "$rootBase/audio/transcriptions"
                val whisperModel = when {
                    profile.modelId.contains("whisper", ignoreCase = true) ||
                        profile.modelId.contains("transcribe", ignoreCase = true) -> profile.modelId.trim()
                    rootBase.contains("groq.com", ignoreCase = true) -> "whisper-large-v3-turbo"
                    else -> "whisper-1"
                }
                val boundary = "----SkimBoundary${System.currentTimeMillis()}"
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15_000
                    readTimeout = (profile.timeoutSec.coerceIn(10, 60)) * 1000
                    doOutput = true
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                    if (apiKey.isNotBlank()) setRequestProperty("Authorization", "Bearer $apiKey")
                    if (profile.customHeaderName.isNotBlank() && profile.customHeaderValue.isNotBlank()) {
                        setRequestProperty(profile.customHeaderName.trim(), profile.customHeaderValue.trim())
                    }
                }
                try {
                    DataOutputStream(conn.outputStream).use { dos ->
                        dos.writeBytes("--$boundary\r\n")
                        dos.writeBytes("Content-Disposition: form-data; name=\"model\"\r\n\r\n")
                        dos.writeBytes("$whisperModel\r\n")
                        dos.writeBytes("--$boundary\r\n")
                        dos.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"voice.m4a\"\r\n")
                        dos.writeBytes("Content-Type: $mimeType\r\n\r\n")
                        dos.write(bytes)
                        dos.writeBytes("\r\n--$boundary--\r\n")
                        dos.flush()
                    }
                    val code = conn.responseCode
                    val body = readBody(conn, code)
                    if (code !in 200..299) {
                        throw IllegalStateException("HTTP $code: ${extractServerMessage(body)}")
                    }
                    val json = JSONObject(body)
                    if (json.isNull("text")) "" else json.optString("text").trim()
                } finally {
                    conn.disconnect()
                }
            }
            AiProviderKind.ANTHROPIC -> throw IllegalStateException("${profile.name} does not support direct audio transcription.")
            AiProviderKind.BUILTIN -> throw IllegalStateException("Use Firebase AI Logic for built-in transcription.")
        }
    }

    fun extractJsonObject(raw: String): JSONObject {
        val withoutThink = raw
            .replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), "")
            .trim()
        runCatching { return JSONObject(withoutThink) }
        val unfenced = withoutThink
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        runCatching { return JSONObject(unfenced) }
        val start = withoutThink.indexOf('{')
        val end = withoutThink.lastIndexOf('}')
        if (start >= 0 && end > start) {
            return JSONObject(withoutThink.substring(start, end + 1))
        }
        throw IllegalStateException("Model did not return valid JSON: ${withoutThink.take(140)}")
    }

    private fun callOpenAiCompatible(
        profile: AiModelProfile,
        apiKey: String,
        systemInstruction: String,
        prompt: String,
        history: List<CustomChatMessage>,
        image: Bitmap?,
        expectJson: Boolean,
        onStreamDelta: ((String) -> Unit)?
    ): String {
        val base = profile.baseUrl.trim().trimEnd('/')
        val endpoint = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"

        val messages = JSONArray()
        if (systemInstruction.isNotBlank()) {
            messages.put(JSONObject().put("role", "system").put("content", systemInstruction))
        }
        history.forEach { msg ->
            messages.put(JSONObject().put("role", msg.role).put("content", msg.text))
        }
        if (image != null) {
            val contentArr = JSONArray()
            contentArr.put(JSONObject().put("type", "text").put("text", prompt))
            val b64 = bitmapToJpegBase64(image)
            contentArr.put(
                JSONObject()
                    .put("type", "image_url")
                    .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64"))
            )
            messages.put(JSONObject().put("role", "user").put("content", contentArr))
        } else {
            messages.put(JSONObject().put("role", "user").put("content", prompt))
        }

        val stream = onStreamDelta != null && !expectJson
        val payload = JSONObject().apply {
            put("model", profile.modelId.trim())
            put("messages", messages)
            put("temperature", profile.temperature.toDouble())
            put("max_tokens", profile.maxTokens)
            put("stream", stream)
            if (expectJson) {
                put("response_format", JSONObject().put("type", "json_object"))
            }
        }

        val conn = openConnection(endpoint, "POST", profile, apiKey)
        try {
            writeJsonBody(conn, payload.toString())
            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = readBody(conn, code)
                // If provider rejects response_format json_object with HTTP 400, retry once without it
                if (expectJson && code == 400 && errBody.contains("response_format", ignoreCase = true)) {
                    conn.disconnect()
                    payload.remove("response_format")
                    return sendOpenAiNonStream(endpoint, profile, apiKey, payload)
                }
                throw IllegalStateException("HTTP $code: ${extractServerMessage(errBody)}")
            }

            if (!stream) {
                val body = readBody(conn, code)
                val json = JSONObject(body)
                val msg = json.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                return if (msg == null || msg.isNull("content")) "" else msg.optString("content")
            }

            val accumulated = StringBuilder()
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                var line = reader.readLine()
                while (line != null) {
                    if (line.startsWith("data:")) {
                        val data = line.removePrefix("data:").trim()
                        if (data == "[DONE]") break
                        if (data.startsWith("{")) {
                            val obj = runCatching { JSONObject(data) }.getOrNull()
                            val deltaObj = obj?.optJSONArray("choices")
                                ?.optJSONObject(0)
                                ?.optJSONObject("delta")
                            val delta = if (deltaObj == null || deltaObj.isNull("content")) {
                                ""
                            } else {
                                deltaObj.optString("content")
                            }
                            if (delta.isNotEmpty()) {
                                accumulated.append(delta)
                                onStreamDelta?.invoke(accumulated.toString())
                            }
                        }
                    }
                    line = reader.readLine()
                }
            }
            return accumulated.toString()
        } finally {
            conn.disconnect()
        }
    }

    private fun sendOpenAiNonStream(
        endpoint: String,
        profile: AiModelProfile,
        apiKey: String,
        payload: JSONObject
    ): String {
        val conn = openConnection(endpoint, "POST", profile, apiKey)
        try {
            writeJsonBody(conn, payload.toString())
            val code = conn.responseCode
            val body = readBody(conn, code)
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code: ${extractServerMessage(body)}")
            }
            val msg = JSONObject(body)
                .optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
            return if (msg == null || msg.isNull("content")) "" else msg.optString("content")
        } finally {
            conn.disconnect()
        }
    }

    private fun callGeminiRest(
        profile: AiModelProfile,
        apiKey: String,
        systemInstruction: String,
        prompt: String,
        history: List<CustomChatMessage>,
        image: Bitmap?,
        expectJson: Boolean
    ): String {
        val base = profile.baseUrl.trim().trimEnd('/')
        val cleanModel = profile.modelId.trim().removePrefix("models/")
        val endpoint = "$base/models/$cleanModel:generateContent"

        val contents = JSONArray()
        history.forEach { msg ->
            val role = if (msg.role == "assistant") "model" else "user"
            contents.put(
                JSONObject()
                    .put("role", role)
                    .put("parts", JSONArray().put(JSONObject().put("text", msg.text)))
            )
        }
        val userParts = JSONArray().put(JSONObject().put("text", prompt))
        if (image != null) {
            userParts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", bitmapToJpegBase64(image))
                )
            )
        }
        contents.put(JSONObject().put("role", "user").put("parts", userParts))

        val genCfg = JSONObject()
            .put("temperature", profile.temperature.toDouble())
            .put("maxOutputTokens", profile.maxTokens)
        if (expectJson) genCfg.put("responseMimeType", "application/json")

        val payload = JSONObject().apply {
            put("contents", contents)
            put("generationConfig", genCfg)
            if (systemInstruction.isNotBlank()) {
                put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
                )
            }
        }

        val conn = openConnection(endpoint, "POST", profile, apiKey)
        try {
            writeJsonBody(conn, payload.toString())
            val code = conn.responseCode
            val body = readBody(conn, code)
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code: ${extractServerMessage(body)}")
            }
            val parts = JSONObject(body)
                .optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
            val out = StringBuilder()
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val t = parts.optJSONObject(i)?.optString("text").orEmpty()
                    if (t.isNotEmpty()) out.append(t)
                }
            }
            return out.toString()
        } finally {
            conn.disconnect()
        }
    }

    private fun callAnthropic(
        profile: AiModelProfile,
        apiKey: String,
        systemInstruction: String,
        prompt: String,
        history: List<CustomChatMessage>,
        image: Bitmap?
    ): String {
        val base = profile.baseUrl.trim().trimEnd('/')
        val endpoint = if (base.endsWith("/messages")) base else "$base/messages"

        val messages = JSONArray()
        history.forEach { msg ->
            messages.put(JSONObject().put("role", msg.role).put("content", msg.text))
        }
        if (image != null) {
            val contentArr = JSONArray()
            contentArr.put(
                JSONObject()
                    .put("type", "image")
                    .put(
                        "source",
                        JSONObject()
                            .put("type", "base64")
                            .put("media_type", "image/jpeg")
                            .put("data", bitmapToJpegBase64(image))
                    )
            )
            contentArr.put(JSONObject().put("type", "text").put("text", prompt))
            messages.put(JSONObject().put("role", "user").put("content", contentArr))
        } else {
            messages.put(JSONObject().put("role", "user").put("content", prompt))
        }

        val payload = JSONObject().apply {
            put("model", profile.modelId.trim())
            put("max_tokens", profile.maxTokens)
            put("temperature", profile.temperature.toDouble())
            if (systemInstruction.isNotBlank()) put("system", systemInstruction)
            put("messages", messages)
        }

        val conn = openConnection(endpoint, "POST", profile, apiKey)
        try {
            writeJsonBody(conn, payload.toString())
            val code = conn.responseCode
            val body = readBody(conn, code)
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code: ${extractServerMessage(body)}")
            }
            val blocks = JSONObject(body).optJSONArray("content")
            val out = StringBuilder()
            if (blocks != null) {
                for (i in 0 until blocks.length()) {
                    val b = blocks.optJSONObject(i) ?: continue
                    if (b.optString("type") == "text") out.append(b.optString("text"))
                }
            }
            return out.toString()
        } finally {
            conn.disconnect()
        }
    }

    private fun openConnection(
        endpoint: String,
        method: String,
        profile: AiModelProfile,
        apiKey: String
    ): HttpURLConnection {
        val timeoutMs = (profile.timeoutSec.coerceIn(5, 180)) * 1000
        return (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = minOf(timeoutMs, 20_000)
            readTimeout = timeoutMs
            setRequestProperty("Accept", "application/json, text/event-stream")
            if (method == "POST") {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            when (profile.kind) {
                AiProviderKind.OPENAI_COMPAT -> {
                    if (apiKey.isNotBlank()) setRequestProperty("Authorization", "Bearer $apiKey")
                }
                AiProviderKind.GEMINI_REST -> {
                    if (apiKey.isNotBlank()) setRequestProperty("x-goog-api-key", apiKey)
                }
                AiProviderKind.ANTHROPIC -> {
                    if (apiKey.isNotBlank()) setRequestProperty("x-api-key", apiKey)
                    setRequestProperty("anthropic-version", "2023-06-01")
                }
                AiProviderKind.BUILTIN -> Unit
            }
            if (profile.customHeaderName.isNotBlank() && profile.customHeaderValue.isNotBlank()) {
                setRequestProperty(profile.customHeaderName.trim(), profile.customHeaderValue.trim())
            }
        }
    }

    private fun writeJsonBody(conn: HttpURLConnection, body: String) {
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
            writer.write(body)
            writer.flush()
        }
    }

    private fun readBody(conn: HttpURLConnection, code: Int): String {
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        return stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
    }

    private fun extractServerMessage(body: String): String {
        if (body.isBlank()) return "Empty error response"
        val parsed = runCatching {
            val json = JSONObject(body)
            val errObj = json.optJSONObject("error")
            errObj?.optString("message")
                ?.takeIf { it.isNotBlank() }
                ?: json.optString("message").takeIf { it.isNotBlank() }
                ?: body
        }.getOrDefault(body)
        return parsed.replace("\n", " ").take(200)
    }

    private fun bitmapToJpegBase64(bitmap: Bitmap): String {
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 78, baos)
        return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }
}

package com.example.ai

import com.example.data.AgentActionStep
import com.example.data.AgentToolCall
import com.example.data.AiProviderConfig
import com.example.data.PrunedScreenSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

sealed class ProviderCallResult {
    data class Success(
        val provider: AiProviderConfig,
        val toolCall: AgentToolCall,
        val rawAssistantText: String? = null
    ) : ProviderCallResult()

    /**
     * Strictly emitted ONLY for explicit HTTP 429 (Rate Limit) or HTTP 503 (Service Unavailable).
     */
    data class CooldownError(
        val provider: AiProviderConfig,
        val statusCode: Int,
        val retryAfterSeconds: Long,
        val reason: String
    ) : ProviderCallResult()

    /**
     * Emitted for 400, 401, 403, 404, network timeouts, IO failures, or JSON parse errors.
     * Must NEVER trigger provider cooldown.
     */
    data class NonCooldownError(
        val provider: AiProviderConfig,
        val httpCode: Int?,
        val reason: String
    ) : ProviderCallResult()
}

sealed class ConnectionTestResult {
    data class Connected(val httpCode: Int, val latencyMs: Long, val replyPreview: String) : ConnectionTestResult()
    data class Failed(
        val httpCode: Int?,
        val reason: String,
        val isRateLimitOrUnavailable: Boolean,
        val retryAfterSeconds: Long = 60L
    ) : ConnectionTestResult()
}

sealed class WhisperTranscriptionResult {
    data class Success(val transcript: String) : WhisperTranscriptionResult()
    data class Failure(val httpCode: Int?, val reason: String) : WhisperTranscriptionResult()
}

class OpenAiCompatibleClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(35, TimeUnit.SECONDS)
        .build()
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val wavMediaType = "audio/wav".toMediaType()

    suspend fun requestNextToolCall(
        provider: AiProviderConfig,
        userGoal: String,
        screenSnapshot: PrunedScreenSnapshot,
        recentSteps: List<AgentActionStep>,
        screenshotBase64Jpeg: String? = null
    ): ProviderCallResult = withContext(Dispatchers.IO) {
        val endpoint = resolveChatEndpoint(provider.baseUrl)
        val payload = buildRequestPayload(
            modelId = provider.modelId,
            userGoal = userGoal,
            screenSnapshot = screenSnapshot,
            recentSteps = recentSteps.takeLast(MAX_SLIDING_WINDOW_STEPS),
            screenshotBase64Jpeg = if (provider.supportsVision) screenshotBase64Jpeg else null
        )

        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer ${provider.apiKey}")
            .header("Content-Type", "application/json")
            .header("HTTP-Referer", "https://voice-ai.android.local")
            .header("X-Title", "Voice AI Accessibility Assistant")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        try {
            httpClient.newCall(request).execute().use { response ->
                val code = response.code
                val bodyString = response.body?.string().orEmpty()

                if (shouldTriggerCooldown(code)) {
                    val retryAfter = parseRetryAfterSeconds(response.header("retry-after"))
                    val parsedMsg = extractErrorMessage(bodyString)
                    val reason = parsedMsg.ifBlank {
                        if (code == 429) "Rate limited (429)" else "Service unavailable (503)"
                    }
                    return@withContext ProviderCallResult.CooldownError(
                        provider = provider,
                        statusCode = code,
                        retryAfterSeconds = retryAfter,
                        reason = reason
                    )
                }

                if (!response.isSuccessful) {
                    val detail = extractErrorMessage(bodyString).ifBlank { response.message.ifBlank { "Request failed" } }
                    return@withContext ProviderCallResult.NonCooldownError(
                        provider = provider,
                        httpCode = code,
                        reason = detail
                    )
                }

                val parsed = parseToolCallResponse(bodyString)
                if (parsed != null) {
                    ProviderCallResult.Success(
                        provider = provider,
                        toolCall = parsed.first,
                        rawAssistantText = parsed.second
                    )
                } else {
                    ProviderCallResult.NonCooldownError(
                        provider = provider,
                        httpCode = code,
                        reason = "Empty response from model (no choices/message)"
                    )
                }
            }
        } catch (e: SocketTimeoutException) {
            ProviderCallResult.NonCooldownError(
                provider = provider,
                httpCode = null,
                reason = "Network timeout: ${e.message ?: "server did not respond in time"}"
            )
        } catch (e: IOException) {
            ProviderCallResult.NonCooldownError(
                provider = provider,
                httpCode = null,
                reason = "Network error: ${e.message ?: "connection failed"}"
            )
        } catch (e: Exception) {
            ProviderCallResult.NonCooldownError(
                provider = provider,
                httpCode = null,
                reason = "Client error: ${e.message ?: "unexpected failure"}"
            )
        }
    }

    /**
     * Sends a simple non-tool chat prompt ("Reply with OK") with max_tokens >= 1024 so
     * reasoning models (gpt-oss-120b, nemotron, etc.) never exhaust tokens.
     * Marks provider Active as soon as HTTP 200 returns a valid choices array.
     */
    suspend fun testConnection(provider: AiProviderConfig): ConnectionTestResult = withContext(Dispatchers.IO) {
        if (provider.apiKey.isBlank()) {
            return@withContext ConnectionTestResult.Failed(null, "API key is empty", false)
        }
        val endpoint = resolveChatEndpoint(provider.baseUrl)
        val payload = JSONObject().apply {
            put("model", provider.modelId)
            put("max_tokens", MIN_MAX_TOKENS)
            put("temperature", 0)
            put(
                "messages",
                JSONArray().put(
                    JSONObject().apply {
                        put("role", "user")
                        put("content", "Reply with OK")
                    }
                )
            )
        }

        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer ${provider.apiKey}")
            .header("Content-Type", "application/json")
            .header("HTTP-Referer", "https://voice-ai.android.local")
            .header("X-Title", "Voice AI Accessibility Assistant")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        val startMs = System.currentTimeMillis()
        try {
            httpClient.newCall(request).execute().use { response ->
                val elapsed = System.currentTimeMillis() - startMs
                val code = response.code
                val body = response.body?.string().orEmpty()

                if (shouldTriggerCooldown(code)) {
                    val retryAfter = parseRetryAfterSeconds(response.header("retry-after"))
                    val detail = extractErrorMessage(body).ifBlank {
                        if (code == 429) "Rate limited" else "Service unavailable"
                    }
                    return@withContext ConnectionTestResult.Failed(
                        httpCode = code,
                        reason = detail,
                        isRateLimitOrUnavailable = true,
                        retryAfterSeconds = retryAfter
                    )
                }

                if (!response.isSuccessful) {
                    val detail = extractErrorMessage(body).ifBlank { response.message.ifBlank { "Request rejected" } }
                    return@withContext ConnectionTestResult.Failed(
                        httpCode = code,
                        reason = detail,
                        isRateLimitOrUnavailable = false
                    )
                }

                if (!hasValidChoicesArray(body)) {
                    return@withContext ConnectionTestResult.Failed(
                        httpCode = code,
                        reason = "HTTP $code returned no choices array",
                        isRateLimitOrUnavailable = false
                    )
                }

                val preview = extractAssistantPreview(body).ifBlank { "OK" }
                ConnectionTestResult.Connected(
                    httpCode = code,
                    latencyMs = elapsed,
                    replyPreview = preview
                )
            }
        } catch (e: SocketTimeoutException) {
            ConnectionTestResult.Failed(null, "Network timeout (no cooldown)", false)
        } catch (e: IOException) {
            ConnectionTestResult.Failed(null, "Network error: ${e.message ?: "unreachable"}", false)
        } catch (e: Exception) {
            ConnectionTestResult.Failed(null, e.message ?: "Unexpected error", false)
        }
    }

    /**
     * Transcribes raw 16kHz mono WAV bytes silently via Groq Whisper API
     * (POST https://api.groq.com/openai/v1/audio/transcriptions with model="whisper-large-v3-turbo").
     */
    suspend fun transcribeAudioWithWhisper(
        apiKey: String,
        baseUrl: String = DEFAULT_GROQ_BASE_URL,
        wavAudioBytes: ByteArray,
        whisperModel: String = DEFAULT_GROQ_WHISPER_MODEL
    ): WhisperTranscriptionResult = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext WhisperTranscriptionResult.Failure(null, "Groq API key not configured")
        }
        val normalizedBase = baseUrl.trim().trimEnd('/')
        val endpoint = when {
            normalizedBase.endsWith("/audio/transcriptions") -> normalizedBase
            normalizedBase.endsWith("/chat/completions") ->
                normalizedBase.removeSuffix("/chat/completions") + "/audio/transcriptions"
            else -> "$normalizedBase/audio/transcriptions"
        }

        val multipartBody = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file",
                "speech.wav",
                wavAudioBytes.toRequestBody(wavMediaType)
            )
            .addFormDataPart("model", whisperModel)
            .addFormDataPart("response_format", "json")
            .addFormDataPart("language", "en")
            .build()

        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $apiKey")
            .post(multipartBody)
            .build()

        try {
            httpClient.newCall(request).execute().use { response ->
                val code = response.code
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val detail = extractErrorMessage(body).ifBlank { "HTTP $code" }
                    return@withContext WhisperTranscriptionResult.Failure(code, detail)
                }
                val text = runCatching { JSONObject(body).optString("text", "").trim() }.getOrDefault("")
                WhisperTranscriptionResult.Success(text)
            }
        } catch (e: Exception) {
            WhisperTranscriptionResult.Failure(null, e.message ?: "Whisper STT failed")
        }
    }

    internal fun resolveChatEndpoint(baseUrl: String): String {
        val normalized = baseUrl.trim().trimEnd('/')
        return if (normalized.endsWith("/chat/completions")) {
            normalized
        } else {
            "$normalized/chat/completions"
        }
    }

    internal fun buildRequestPayload(
        modelId: String,
        userGoal: String,
        screenSnapshot: PrunedScreenSnapshot,
        recentSteps: List<AgentActionStep>,
        screenshotBase64Jpeg: String?
    ): JSONObject {
        val systemPrompt = buildString {
            append("You are an Android hands-free accessibility agent. Execute ONE safe tool call per step to accomplish the user's goal. ")
            append("EXECUTE IMMEDIATELY WITHOUT CONFIRMATION: typing text (type_text) in YouTube, Chrome, Google, Play Store, WhatsApp, or any search/input box; searching; opening apps; scrolling; clicking videos; playing music; navigating screens; sending normal WhatsApp/SMS messages; and making regular calls. ")
            append("ONLY call ask_user_confirmation before genuinely HIGH-RISK actions: (1) Financial/Payments (Pay, Send Money, Transfer, Buy Now, Place Order, UPI/banking confirmation), (2) Destructive actions (Delete, Delete Account, Clear Data, Uninstall, Format, Factory Reset), or (3) Security changes (changing passwords/PINs or disabling device security). ")
            append("NEVER bypass Android PIN/password lock screens. If UI nodes lack useful labels, call take_screenshot. When finished, call task_complete with a brief summary.")
        }

        val userStateText = buildString {
            append("GOAL: ").append(userGoal).append("\n")
            if (recentSteps.isNotEmpty()) {
                append("RECENT STEPS (max 3):\n")
                recentSteps.forEach { step ->
                    append("#${step.stepNumber} ${step.toolName}(${step.argsSummary}) -> ${step.outcome}\n")
                }
            }
            append("SCREEN (${screenSnapshot.packageName}):\n")
            append(screenSnapshot.compactRepresentation)
        }

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt)
            })
            if (screenshotBase64Jpeg != null) {
                val contentParts = JSONArray().apply {
                    put(JSONObject().apply {
                        put("type", "text")
                        put("text", userStateText)
                    })
                    put(JSONObject().apply {
                        put("type", "image_url")
                        put("image_url", JSONObject().apply {
                            put("url", "data:image/jpeg;base64,$screenshotBase64Jpeg")
                        })
                    })
                }
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", contentParts)
                })
            } else {
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", userStateText)
                })
            }
        }

        return JSONObject().apply {
            put("model", modelId)
            put("temperature", 0.1)
            put("max_tokens", MIN_MAX_TOKENS)
            put("messages", messages)
            put("tools", buildToolDefinitions())
            put("tool_choice", "auto")
        }
    }

    internal fun buildToolDefinitions(): JSONArray {
        fun functionTool(
            name: String,
            description: String,
            properties: JSONObject = JSONObject(),
            required: List<String> = emptyList()
        ): JSONObject = JSONObject().apply {
            put("type", "function")
            put("function", JSONObject().apply {
                put("name", name)
                put("description", description)
                put("parameters", JSONObject().apply {
                    put("type", "object")
                    put("properties", properties)
                    if (required.isNotEmpty()) {
                        put("required", JSONArray(required))
                    }
                })
            })
        }

        return JSONArray().apply {
            put(
                functionTool(
                    name = "click_node",
                    description = "Click a visible UI node by its numeric ID from the pruned screen snapshot.",
                    properties = JSONObject().put("id", JSONObject().put("type", "integer")),
                    required = listOf("id")
                )
            )
            put(
                functionTool(
                    name = "tap_coordinates",
                    description = "Tap screen coordinates (x, y) in pixels when no node ID is available.",
                    properties = JSONObject()
                        .put("x", JSONObject().put("type", "integer"))
                        .put("y", JSONObject().put("type", "integer")),
                    required = listOf("x", "y")
                )
            )
            put(
                functionTool(
                    name = "type_text",
                    description = "Enter text into the currently focused editable field.",
                    properties = JSONObject().put("text", JSONObject().put("type", "string")),
                    required = listOf("text")
                )
            )
            put(
                functionTool(
                    name = "scroll",
                    description = "Scroll the screen in direction: up, down, left, or right.",
                    properties = JSONObject().put(
                        "direction",
                        JSONObject()
                            .put("type", "string")
                            .put("enum", JSONArray(listOf("up", "down", "left", "right")))
                    ),
                    required = listOf("direction")
                )
            )
            put(
                functionTool(
                    name = "open_app",
                    description = "Launch an installed Android app by display name or package name.",
                    properties = JSONObject().put("app_name_or_package", JSONObject().put("type", "string")),
                    required = listOf("app_name_or_package")
                )
            )
            put(
                functionTool(
                    name = "global_action",
                    description = "Perform system action: back, home, recents, notifications, lock_screen.",
                    properties = JSONObject().put(
                        "action",
                        JSONObject()
                            .put("type", "string")
                            .put("enum", JSONArray(listOf("back", "home", "recents", "notifications", "lock_screen")))
                    ),
                    required = listOf("action")
                )
            )
            put(
                functionTool(
                    name = "take_screenshot",
                    description = "Request a visual screenshot when UI tree nodes are unlabeled or ambiguous."
                )
            )
            put(
                functionTool(
                    name = "ask_user_confirmation",
                    description = "Prompt the user for spoken Yes/Cancel confirmation ONLY before high-risk actions: Financial/Payments (Pay, Send Money, Transfer, Buy Now, Place Order, UPI/banking), Destructive actions (Delete, Clear Data, Uninstall, Format, Factory Reset), or Security changes (passwords/PINs/device lock). NEVER call for typing, searching, opening apps, clicking videos, normal messages, or calls.",
                    properties = JSONObject().put("message", JSONObject().put("type", "string")),
                    required = listOf("message")
                )
            )
            put(
                functionTool(
                    name = "task_complete",
                    description = "Finish the user request with a short spoken summary.",
                    properties = JSONObject().put("summary", JSONObject().put("type", "string")),
                    required = listOf("summary")
                )
            )
        }
    }

    /**
     * Parses OpenAI-compatible responses including reasoning models (gpt-oss-120b, nemotron, etc.):
     * 1. Native `tool_calls`
     * 2. JSON tool action embedded inside `content` (after stripping `<think>...</think>`)
     * 3. Non-empty cleaned `content` -> TaskComplete
     * 4. Non-empty `reasoning_content` or `reasoning` -> JSON action fallback or TaskComplete
     */
    internal fun parseToolCallResponse(bodyString: String): Pair<AgentToolCall, String?>? {
        return try {
            val root = JSONObject(bodyString)
            val choices = root.optJSONArray("choices") ?: return null
            if (choices.length() == 0) return null
            val message = choices.getJSONObject(0).optJSONObject("message") ?: return null

            val rawContent = optNullableString(message, "content")
            val cleanedContent = rawContent?.let { stripThinkBlocks(it) }?.takeIf { it.isNotBlank() }
            val reasoningText = (
                optNullableString(message, "reasoning_content")
                    ?: optNullableString(message, "reasoning")
                )?.let { stripThinkBlocks(it) }?.takeIf { it.isNotBlank() }

            // 1. Native tool_calls array
            val toolCalls = message.optJSONArray("tool_calls")
            if (toolCalls != null && toolCalls.length() > 0) {
                for (i in 0 until toolCalls.length()) {
                    val callObj = toolCalls.optJSONObject(i) ?: continue
                    val functionObj = callObj.optJSONObject("function") ?: continue
                    val name = functionObj.optString("name", "").trim()
                    val argsRaw = functionObj.optString("arguments", "{}")
                    val args = parseJsonObjectLenient(argsRaw)
                    val parsedTool = mapFunctionToToolCall(name, args)
                    if (parsedTool != null) {
                        return parsedTool to (cleanedContent ?: reasoningText)
                    }
                }
            }

            // 2. Fallback: JSON tool action inside `content` text (e.g., ```json {"name": "open_app", ...} ```)
            if (cleanedContent != null) {
                parseEmbeddedJsonAction(cleanedContent)?.let { fallbackTool ->
                    return fallbackTool to cleanedContent
                }
                return AgentToolCall.TaskComplete(cleanedContent.take(160)) to cleanedContent
            }

            // 3. Fallback: reasoning_content / reasoning field from reasoning models
            if (reasoningText != null) {
                parseEmbeddedJsonAction(reasoningText)?.let { fallbackTool ->
                    return fallbackTool to reasoningText
                }
                return AgentToolCall.TaskComplete(reasoningText.take(160)) to reasoningText
            }

            // 4. Fallback: raw content even if only think block existed
            if (!rawContent.isNullOrBlank()) {
                val fallback = rawContent.replace(THINK_TAG_OPEN_CLOSE, "").trim().take(160)
                if (fallback.isNotBlank()) {
                    return AgentToolCall.TaskComplete(fallback) to fallback
                }
            }

            null
        } catch (_: Exception) {
            null
        }
    }

    internal fun parseEmbeddedJsonAction(text: String): AgentToolCall? {
        val candidateJson = extractFirstJsonObject(text) ?: return null
        val obj = runCatching { JSONObject(candidateJson) }.getOrNull() ?: return null

        // Pattern A: {"name": "open_app", "arguments": {...}} or {"tool": "scroll", "args": {...}}
        val toolName = (
            optNullableString(obj, "name")
                ?: optNullableString(obj, "tool")
                ?: optNullableString(obj, "function")
                ?: optNullableString(obj, "action_type")
                ?: optNullableString(obj, "action")
            )?.trim() ?: return null

        val argsObj = when {
            obj.optJSONObject("arguments") != null -> obj.getJSONObject("arguments")
            obj.optJSONObject("args") != null -> obj.getJSONObject("args")
            obj.optJSONObject("parameters") != null -> obj.getJSONObject("parameters")
            obj.optString("arguments").startsWith("{") -> parseJsonObjectLenient(obj.optString("arguments"))
            else -> obj
        }

        return mapFunctionToToolCall(toolName, argsObj)
    }

    private fun extractFirstJsonObject(text: String): String? {
        val start = text.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (c == '\\' && inString) {
                escaped = true
                continue
            }
            if (c == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (c == '{') depth++
                else if (c == '}') {
                    depth--
                    if (depth == 0) {
                        return text.substring(start, i + 1)
                    }
                }
            }
        }
        return null
    }

    private fun parseJsonObjectLenient(raw: String): JSONObject {
        val trimmed = stripThinkBlocks(raw).trim()
        if (trimmed.isEmpty()) return JSONObject()
        return runCatching { JSONObject(trimmed) }.getOrElse {
            extractFirstJsonObject(trimmed)?.let { inner ->
                runCatching { JSONObject(inner) }.getOrNull()
            } ?: JSONObject()
        }
    }

    internal fun hasValidChoicesArray(body: String): Boolean {
        return try {
            val root = JSONObject(body)
            val choices = root.optJSONArray("choices")
            choices != null && choices.length() > 0
        } catch (_: Exception) {
            false
        }
    }

    internal fun stripThinkBlocks(text: String): String {
        var result = THINK_BLOCK_REGEX.replace(text, "")
        // Handle unclosed <think> tag if model stopped mid-thought
        val openIdx = result.indexOf("<think>", ignoreCase = true)
        if (openIdx >= 0) {
            result = result.substring(0, openIdx)
        }
        return result.trim()
    }

    private fun optNullableString(obj: JSONObject, key: String): String? {
        if (obj.isNull(key)) return null
        val value = obj.optString(key, "")
        return value.takeIf { it.isNotBlank() && it != "null" }
    }

    private fun mapFunctionToToolCall(name: String, args: JSONObject): AgentToolCall? {
        return when (name.lowercase(Locale.US)) {
            "click_node" -> AgentToolCall.ClickNode(args.optInt("id", -1))
            "tap_coordinates" -> AgentToolCall.TapCoordinates(
                x = args.optInt("x", 0),
                y = args.optInt("y", 0)
            )
            "type_text" -> AgentToolCall.TypeText(args.optString("text", ""))
            "scroll" -> AgentToolCall.Scroll(args.optString("direction", "down"))
            "open_app" -> AgentToolCall.OpenApp(
                args.optString("app_name_or_package").ifBlank { args.optString("app", "") }
            )
            "global_action" -> AgentToolCall.GlobalAction(args.optString("action", "back"))
            "take_screenshot" -> AgentToolCall.TakeScreenshot
            "ask_user_confirmation" -> AgentToolCall.AskUserConfirmation(
                args.optString("message", "Proceed with this action? Say Yes or Cancel")
            )
            "task_complete" -> AgentToolCall.TaskComplete(
                args.optString("summary", "Done")
            )
            else -> null
        }
    }

    internal fun parseRetryAfterSeconds(headerValue: String?): Long {
        if (headerValue.isNullOrBlank()) return DEFAULT_COOLDOWN_SECONDS
        val trimmed = headerValue.trim()
        trimmed.toLongOrNull()?.let { seconds ->
            return seconds.coerceIn(5L, 3600L)
        }
        return try {
            val format = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT")
            }
            val parsedDate = format.parse(trimmed)
            val diffSeconds = ((parsedDate?.time ?: 0L) - System.currentTimeMillis()) / 1000L
            diffSeconds.coerceIn(5L, 3600L)
        } catch (_: Exception) {
            DEFAULT_COOLDOWN_SECONDS
        }
    }

    private fun extractErrorMessage(body: String): String {
        return try {
            val json = JSONObject(body)
            val errObj = json.optJSONObject("error")
            errObj?.optString("message")?.take(160)
                ?: json.optString("message").take(160)
        } catch (_: Exception) {
            body.trim().take(160)
        }
    }

    private fun extractAssistantPreview(body: String): String {
        return try {
            val root = JSONObject(body)
            val choices = root.optJSONArray("choices") ?: return ""
            if (choices.length() == 0) return ""
            val message = choices.getJSONObject(0).optJSONObject("message") ?: return ""
            val content = optNullableString(message, "content")?.let { stripThinkBlocks(it) }
            val reasoning = (
                optNullableString(message, "reasoning_content")
                    ?: optNullableString(message, "reasoning")
                )?.let { stripThinkBlocks(it) }
            (content?.takeIf { it.isNotBlank() } ?: reasoning ?: "OK").take(48)
        } catch (_: Exception) {
            "OK"
        }
    }

    companion object {
        const val MIN_MAX_TOKENS = 1024
        const val DEFAULT_COOLDOWN_SECONDS = 60L
        const val MAX_SLIDING_WINDOW_STEPS = 3
        const val DEFAULT_GROQ_BASE_URL = "https://api.groq.com/openai/v1"
        const val DEFAULT_GROQ_WHISPER_MODEL = "whisper-large-v3-turbo"

        private val THINK_BLOCK_REGEX = Regex("(?is)<think>.*?</think>")
        private val THINK_TAG_OPEN_CLOSE = Regex("(?i)</?think>")

        /**
         * Strict rule: ONLY HTTP 429 (Rate Limit) and HTTP 503 (Service Unavailable)
         * may place a provider on cooldown.
         */
        fun shouldTriggerCooldown(httpCode: Int): Boolean = httpCode == 429 || httpCode == 503
    }
}

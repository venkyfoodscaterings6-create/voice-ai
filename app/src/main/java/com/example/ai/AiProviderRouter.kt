package com.example.ai

import com.example.data.AgentActionStep
import com.example.data.AgentToolCall
import com.example.data.AiProviderConfig
import com.example.data.ProviderErrorInfo
import com.example.data.ProviderRuntimeStatus
import com.example.data.ProviderStatusItem
import com.example.data.PrunedScreenSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

sealed class RouterOutcome {
    data class ToolSelected(
        val provider: AiProviderConfig,
        val toolCall: AgentToolCall
    ) : RouterOutcome()

    data class AllProvidersExhausted(
        val reason: String
    ) : RouterOutcome()
}

class AiProviderRouter(
    val client: OpenAiCompatibleClient = OpenAiCompatibleClient(),
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val cooldownUntilByProviderId = ConcurrentHashMap<String, Long>()
    private val errorsByProviderId = ConcurrentHashMap<String, ProviderErrorInfo>()
    private val testNotesByProviderId = ConcurrentHashMap<String, String>()

    private val _stateVersion = MutableStateFlow(0L)
    val stateVersion: StateFlow<Long> = _stateVersion.asStateFlow()

    fun getCooldownRemainingSeconds(providerId: String): Long {
        val now = nowProvider()
        val expiresAt = cooldownUntilByProviderId[providerId] ?: return 0L
        val remainingMs = expiresAt - now
        if (remainingMs <= 0L) {
            cooldownUntilByProviderId.remove(providerId)
            bumpVersion()
            return 0L
        }
        return ceil(remainingMs / 1000.0).toLong()
    }

    /**
     * ONLY called for explicit HTTP 429 or HTTP 503 responses.
     */
    fun markProviderCooldown(providerId: String, cooldownSeconds: Long) {
        val safeSeconds = cooldownSeconds.coerceIn(5L, 3600L)
        cooldownUntilByProviderId[providerId] = nowProvider() + (safeSeconds * 1000L)
        bumpVersion()
    }

    /**
     * Records non-cooldown errors (400, 401, 403, 404, timeout, JSON parse) WITHOUT setting cooldown.
     */
    fun recordNonCooldownError(providerId: String, httpCode: Int?, message: String) {
        errorsByProviderId[providerId] = ProviderErrorInfo(
            httpCode = httpCode,
            message = message,
            timestampMs = nowProvider()
        )
        testNotesByProviderId.remove(providerId)
        bumpVersion()
    }

    fun clearProviderErrorAndCooldown(providerId: String, testNote: String? = null) {
        cooldownUntilByProviderId.remove(providerId)
        errorsByProviderId.remove(providerId)
        if (testNote != null) {
            testNotesByProviderId[providerId] = testNote
        }
        bumpVersion()
    }

    fun clearAllCooldowns() {
        cooldownUntilByProviderId.clear()
        errorsByProviderId.clear()
        bumpVersion()
    }

    fun computeStatuses(providers: List<AiProviderConfig>): List<ProviderStatusItem> {
        val now = nowProvider()
        var foundActive = false
        return providers.map { provider ->
            val expiresAt = cooldownUntilByProviderId[provider.id]
            val remainingMs = if (expiresAt != null) expiresAt - now else 0L
            val errorInfo = errorsByProviderId[provider.id]
            val testNote = testNotesByProviderId[provider.id]

            when {
                !provider.enabled -> ProviderStatusItem(
                    config = provider,
                    status = ProviderRuntimeStatus.DISABLED,
                    lastError = errorInfo,
                    lastTestNote = testNote
                )
                provider.apiKey.isBlank() -> ProviderStatusItem(
                    config = provider,
                    status = ProviderRuntimeStatus.NO_KEY,
                    lastError = errorInfo,
                    lastTestNote = testNote
                )
                remainingMs > 0L -> ProviderStatusItem(
                    config = provider,
                    status = ProviderRuntimeStatus.COOLDOWN,
                    cooldownRemainingSeconds = ceil(remainingMs / 1000.0).toLong(),
                    lastError = errorInfo,
                    lastTestNote = testNote
                )
                errorInfo != null -> ProviderStatusItem(
                    config = provider,
                    status = ProviderRuntimeStatus.ERROR,
                    lastError = errorInfo,
                    lastTestNote = testNote
                )
                !foundActive -> {
                    foundActive = true
                    ProviderStatusItem(
                        config = provider,
                        status = ProviderRuntimeStatus.ACTIVE,
                        lastTestNote = testNote
                    )
                }
                else -> ProviderStatusItem(
                    config = provider,
                    status = ProviderRuntimeStatus.STANDBY,
                    lastTestNote = testNote
                )
            }
        }
    }

    suspend fun testProviderConnection(provider: AiProviderConfig): ConnectionTestResult {
        val result = client.testConnection(provider)
        when (result) {
            is ConnectionTestResult.Connected -> {
                clearProviderErrorAndCooldown(
                    providerId = provider.id,
                    testNote = "OK · HTTP ${result.httpCode} (${result.latencyMs}ms)"
                )
            }
            is ConnectionTestResult.Failed -> {
                if (result.isRateLimitOrUnavailable && result.httpCode != null) {
                    markProviderCooldown(provider.id, result.retryAfterSeconds)
                    errorsByProviderId[provider.id] = ProviderErrorInfo(
                        httpCode = result.httpCode,
                        message = result.reason,
                        timestampMs = nowProvider()
                    )
                    bumpVersion()
                } else {
                    // Explicitly DO NOT put into cooldown on 400/401/403/404/timeout/parse
                    recordNonCooldownError(provider.id, result.httpCode, result.reason)
                }
            }
        }
        return result
    }

    suspend fun routeStep(
        providers: List<AiProviderConfig>,
        userGoal: String,
        screenSnapshot: PrunedScreenSnapshot,
        recentSteps: List<AgentActionStep>,
        screenshotBase64Jpeg: String? = null,
        requireVision: Boolean = screenshotBase64Jpeg != null,
        onFailover: (fromProvider: AiProviderConfig, toProvider: AiProviderConfig?, reason: String, cooldownSec: Long?) -> Unit = { _, _, _, _ -> }
    ): RouterOutcome {
        val eligible = providers.filter { p ->
            p.enabled &&
                p.apiKey.isNotBlank() &&
                p.baseUrl.isNotBlank() &&
                p.modelId.isNotBlank() &&
                (!requireVision || p.supportsVision)
        }

        if (eligible.isEmpty()) {
            val msg = if (requireVision) {
                "No enabled Vision provider with an API key configured"
            } else {
                "No enabled AI provider with an API key configured"
            }
            return RouterOutcome.AllProvidersExhausted(msg)
        }

        // Only skip providers explicitly on 429/503 cooldown
        val readyProviders = eligible.filter { getCooldownRemainingSeconds(it.id) == 0L }
        if (readyProviders.isEmpty()) {
            val soonest = eligible.minOf { getCooldownRemainingSeconds(it.id) }
            return RouterOutcome.AllProvidersExhausted(
                "All providers rate-limited (${soonest}s cooldown remaining)"
            )
        }

        var lastError = "No providers responded"
        for (i in readyProviders.indices) {
            val provider = readyProviders[i]
            val nextProvider = readyProviders.getOrNull(i + 1)

            when (
                val result = client.requestNextToolCall(
                    provider = provider,
                    userGoal = userGoal,
                    screenSnapshot = screenSnapshot,
                    recentSteps = recentSteps,
                    screenshotBase64Jpeg = screenshotBase64Jpeg
                )
            ) {
                is ProviderCallResult.Success -> {
                    clearProviderErrorAndCooldown(provider.id)
                    return RouterOutcome.ToolSelected(
                        provider = result.provider,
                        toolCall = result.toolCall
                    )
                }
                is ProviderCallResult.CooldownError -> {
                    // Strictly 429 or 503 -> apply cooldown and failover
                    markProviderCooldown(provider.id, result.retryAfterSeconds)
                    errorsByProviderId[provider.id] = ProviderErrorInfo(
                        httpCode = result.statusCode,
                        message = result.reason,
                        timestampMs = nowProvider()
                    )
                    bumpVersion()
                    lastError = "${provider.name} HTTP ${result.statusCode}: ${result.reason}"
                    onFailover(provider, nextProvider, "HTTP ${result.statusCode}: ${result.reason}", result.retryAfterSeconds)
                }
                is ProviderCallResult.NonCooldownError -> {
                    // 400, 401, 403, 404, timeout, JSON parse -> NEVER trigger cooldown; record exact error
                    recordNonCooldownError(provider.id, result.httpCode, result.reason)
                    val prefix = result.httpCode?.let { "HTTP $it" } ?: "Error"
                    lastError = "${provider.name} $prefix: ${result.reason}"
                    onFailover(provider, nextProvider, "$prefix: ${result.reason}", null)
                }
            }
        }

        return RouterOutcome.AllProvidersExhausted(lastError)
    }

    private fun bumpVersion() {
        _stateVersion.value = _stateVersion.value + 1L
    }
}

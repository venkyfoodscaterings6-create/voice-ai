package com.example.data

import android.graphics.Rect

enum class PillVisualState {
    IDLE,
    LISTENING,
    ACTION_CONFIRMATION,
    WARNING_ERROR
}

enum class SttEngineMode {
    SILENT_AUDIO_WHISPER,
    ANDROID_SPEECH_MUTED
}

enum class SmartListeningMode {
    NORMAL,
    MEDIA_QUIET,
    USER_SLEEP,
    CALL_PAUSED,
    STOPPED
}

data class OverlayPillUiState(
    val state: PillVisualState = PillVisualState.IDLE,
    val text: String = "",
    val awaitingConfirmation: Boolean = false,
    val autoHideDelayMs: Long? = null,
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class UiNodeSnapshot(
    val id: Int,
    val label: String,
    val role: String,
    val clickable: Boolean,
    val editable: Boolean,
    val boundsLeft: Int,
    val boundsTop: Int,
    val boundsRight: Int,
    val boundsBottom: Int,
    val isPassword: Boolean = false
) {
    val centerX: Int get() = (boundsLeft + boundsRight) / 2
    val centerY: Int get() = (boundsTop + boundsBottom) / 2

    fun toRect(): Rect = Rect(boundsLeft, boundsTop, boundsRight, boundsBottom)
}

data class PrunedScreenSnapshot(
    val packageName: String,
    val isProtectedScreen: Boolean,
    val protectedReason: String? = null,
    val nodes: List<UiNodeSnapshot>,
    val compactRepresentation: String,
    val estimatedTokens: Int
) {
    val hasUsefulLabels: Boolean
        get() = nodes.any { it.label.isNotBlank() && it.label != "unlabeled" }
}

data class AiProviderConfig(
    val id: String,
    val name: String,
    val baseUrl: String,
    val apiKey: String,
    val modelId: String,
    val supportsVision: Boolean,
    val enabled: Boolean = true,
    val isPreset: Boolean = false
)

enum class ProviderRuntimeStatus {
    ACTIVE,
    STANDBY,
    COOLDOWN,
    ERROR,
    NO_KEY,
    DISABLED
}

data class ProviderErrorInfo(
    val httpCode: Int?,
    val message: String,
    val timestampMs: Long = System.currentTimeMillis()
) {
    val formattedSummary: String
        get() = if (httpCode != null) "HTTP $httpCode: $message" else message
}

data class ProviderStatusItem(
    val config: AiProviderConfig,
    val status: ProviderRuntimeStatus,
    val cooldownRemainingSeconds: Long = 0L,
    val lastError: ProviderErrorInfo? = null,
    val lastTestNote: String? = null
)

data class AgentActionStep(
    val stepNumber: Int,
    val toolName: String,
    val argsSummary: String,
    val outcome: String
)

sealed class AgentToolCall {
    data class ClickNode(val id: Int) : AgentToolCall()
    data class TapCoordinates(val x: Int, val y: Int) : AgentToolCall()
    data class TypeText(val text: String) : AgentToolCall()
    data class Scroll(val direction: String) : AgentToolCall()
    data class OpenApp(val appNameOrPackage: String) : AgentToolCall()
    data class GlobalAction(val action: String) : AgentToolCall()
    data object TakeScreenshot : AgentToolCall()
    data class AskUserConfirmation(val message: String) : AgentToolCall()
    data class TaskComplete(val summary: String) : AgentToolCall()
}

data class PendingConfirmation(
    val prompt: String,
    val plannedToolCall: AgentToolCall?,
    val createdAtMs: Long = System.currentTimeMillis()
)

enum class ExecutionTier {
    KILL_SWITCH,
    TIER_1_OFFLINE,
    TIER_2_AI,
    SAFETY_GUARDRAIL,
    FAILOVER
}

data class ExecutionLogEntry(
    val id: Long,
    val timestamp: String,
    val tier: ExecutionTier,
    val title: String,
    val detail: String,
    val isWarning: Boolean = false
)

data class AppSettingsPreferences(
    val wakePhrase: String = "Hey Assistant",
    val wakePhraseRequired: Boolean = false,
    val continuousListeningEnabled: Boolean = true,
    val autoPauseDuringCalls: Boolean = true,
    val wakePhraseOnlyDuringVideos: Boolean = true,
    val zeroBeepSilentMode: Boolean = true,
    val confirmHighRiskActionsOnly: Boolean = true,
    val sttEngineMode: SttEngineMode = SttEngineMode.SILENT_AUDIO_WHISPER
)

object ModelPresets {
    val GROQ_MODELS = listOf(
        "openai/gpt-oss-120b",
        "llama-3.3-70b-versatile",
        "llama-3.1-8b-instant"
    )

    val OPENROUTER_MODELS = listOf(
        "google/gemini-2.0-flash-exp:free",
        "meta-llama/llama-3.3-70b-instruct:free"
    )

    val NVIDIA_NIM_MODELS = listOf(
        "meta/llama-3.3-70b-instruct"
    )

    fun presetsForProvider(name: String, baseUrl: String): List<String> {
        val combined = "$name $baseUrl".lowercase()
        return when {
            combined.contains("groq") -> GROQ_MODELS
            combined.contains("openrouter") -> OPENROUTER_MODELS
            combined.contains("nvidia") -> NVIDIA_NIM_MODELS
            else -> emptyList()
        }
    }
}

package com.example.engine

import com.example.ai.AiProviderRouter
import com.example.data.ExecutionLogEntry
import com.example.data.ExecutionTier
import com.example.data.OverlayPillUiState
import com.example.data.PendingConfirmation
import com.example.data.PillVisualState
import com.example.data.SmartListeningMode
import com.example.data.UiNodeSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

interface ServiceActionBridge {
    fun runCommand(text: String)
    fun triggerKillSwitch()
    fun respondToConfirmation(approved: Boolean)
    fun setListeningEnabled(enabled: Boolean)
    fun showPillPreview(state: PillVisualState, text: String, autoHideMs: Long?)
    fun onPartialSpeechFromMic(partialText: String)
    fun onFinalTranscriptFromMic(finalText: String, smartMode: SmartListeningMode)
    fun onMicEngineError(message: String)
}

interface ForegroundVoiceControlBridge {
    fun startListening()
    fun stopListening()
    fun setSleepMode(sleeping: Boolean)
    fun speak(text: String)
    fun stopSpeaking()
}

/**
 * Shared singleton state bus connecting VoiceListenerForegroundService,
 * VoiceAgentAccessibilityService, AgentOrchestrator, and MainActivity Compose UI.
 */
object VoiceAgentRuntimeHub {

    val router: AiProviderRouter = AiProviderRouter()

    private val _isServiceConnected = MutableStateFlow(false)
    val isServiceConnected: StateFlow<Boolean> = _isServiceConnected.asStateFlow()

    private val _isForegroundMicRunning = MutableStateFlow(false)
    val isForegroundMicRunning: StateFlow<Boolean> = _isForegroundMicRunning.asStateFlow()

    private val _isListeningActive = MutableStateFlow(false)
    val isListeningActive: StateFlow<Boolean> = _isListeningActive.asStateFlow()

    private val _smartListeningMode = MutableStateFlow(SmartListeningMode.STOPPED)
    val smartListeningMode: StateFlow<SmartListeningMode> = _smartListeningMode.asStateFlow()

    // Live Mic Diagnostics for Setup UI
    private val _micLevelNormalized = MutableStateFlow(0f)
    val micLevelNormalized: StateFlow<Float> = _micLevelNormalized.asStateFlow()

    private val _micRms = MutableStateFlow(0)
    val micRms: StateFlow<Int> = _micRms.asStateFlow()

    private val _isSpeechDetected = MutableStateFlow(false)
    val isSpeechDetected: StateFlow<Boolean> = _isSpeechDetected.asStateFlow()

    private val _lastHeardText = MutableStateFlow("")
    val lastHeardText: StateFlow<String> = _lastHeardText.asStateFlow()

    private val _numbersModeEnabled = MutableStateFlow(false)
    val numbersModeEnabled: StateFlow<Boolean> = _numbersModeEnabled.asStateFlow()

    private val _numberedNodes = MutableStateFlow<List<UiNodeSnapshot>>(emptyList())
    val numberedNodes: StateFlow<List<UiNodeSnapshot>> = _numberedNodes.asStateFlow()

    private val _pillState = MutableStateFlow(OverlayPillUiState())
    val pillState: StateFlow<OverlayPillUiState> = _pillState.asStateFlow()

    private val _pendingConfirmation = MutableStateFlow<PendingConfirmation?>(null)
    val pendingConfirmation: StateFlow<PendingConfirmation?> = _pendingConfirmation.asStateFlow()

    private val _executionLogs = MutableStateFlow<List<ExecutionLogEntry>>(emptyList())
    val executionLogs: StateFlow<List<ExecutionLogEntry>> = _executionLogs.asStateFlow()

    @Volatile
    var serviceBridge: ServiceActionBridge? = null

    @Volatile
    var voiceControlBridge: ForegroundVoiceControlBridge? = null

    private val logIdGen = AtomicLong(1L)
    private val timeFormatter = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun setServiceConnected(connected: Boolean) {
        _isServiceConnected.value = connected
        if (!connected) {
            _numbersModeEnabled.value = false
            _numberedNodes.value = emptyList()
            _pillState.value = OverlayPillUiState(state = PillVisualState.IDLE, text = "")
        }
    }

    fun setForegroundMicRunning(running: Boolean) {
        _isForegroundMicRunning.value = running
        if (!running) {
            _micLevelNormalized.value = 0f
            _micRms.value = 0
            _isSpeechDetected.value = false
        }
    }

    fun setListeningActive(active: Boolean) {
        _isListeningActive.value = active
        if (!active) {
            _micLevelNormalized.value = 0f
            _micRms.value = 0
            _isSpeechDetected.value = false
        }
    }

    fun setSmartListeningMode(mode: SmartListeningMode) {
        _smartListeningMode.value = mode
    }

    fun updateMicDiagnostics(rms: Int, normalized: Float, speechActive: Boolean) {
        _micRms.value = rms
        _micLevelNormalized.value = normalized.coerceIn(0f, 1f)
        _isSpeechDetected.value = speechActive
    }

    fun setLastHeardText(text: String) {
        _lastHeardText.value = text
    }

    fun setNumbersMode(enabled: Boolean, nodes: List<UiNodeSnapshot> = emptyList()) {
        _numbersModeEnabled.value = enabled
        _numberedNodes.value = if (enabled) nodes else emptyList()
    }

    fun updatePill(
        state: PillVisualState,
        text: String = "",
        awaitingConfirmation: Boolean = false,
        autoHideDelayMs: Long? = null
    ) {
        _pillState.value = OverlayPillUiState(
            state = state,
            text = text,
            awaitingConfirmation = awaitingConfirmation,
            autoHideDelayMs = autoHideDelayMs,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    fun setPendingConfirmation(confirmation: PendingConfirmation?) {
        _pendingConfirmation.value = confirmation
    }

    fun appendLog(
        tier: ExecutionTier,
        title: String,
        detail: String,
        isWarning: Boolean = false
    ) {
        val entry = ExecutionLogEntry(
            id = logIdGen.getAndIncrement(),
            timestamp = timeFormatter.format(Date()),
            tier = tier,
            title = title,
            detail = detail,
            isWarning = isWarning
        )
        _executionLogs.update { current ->
            (listOf(entry) + current).take(40)
        }
    }

    fun clearLogs() {
        _executionLogs.value = emptyList()
    }
}

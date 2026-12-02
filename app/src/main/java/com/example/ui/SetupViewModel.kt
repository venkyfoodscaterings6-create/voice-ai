package com.example.ui

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.ConnectionTestResult
import com.example.data.AiProviderConfig
import com.example.data.AppSettingsPreferences
import com.example.data.ExecutionLogEntry
import com.example.data.ExecutionTier
import com.example.data.OverlayPillUiState
import com.example.data.PendingConfirmation
import com.example.data.PillVisualState
import com.example.data.ProviderRepository
import com.example.data.ProviderStatusItem
import com.example.data.PrunedScreenSnapshot
import com.example.data.SmartListeningMode
import com.example.data.SttEngineMode
import com.example.data.UiNodeSnapshot
import com.example.engine.AccessibilityDeviceExecutor
import com.example.engine.AgentOrchestrator
import com.example.engine.UiTreePruner
import com.example.engine.VoiceAgentRuntimeHub
import com.example.service.VoiceAgentAccessibilityService
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class SetupUiState(
    val isAccessibilityEnabled: Boolean = false,
    val isMicrophoneGranted: Boolean = false,
    val isListeningActive: Boolean = false,
    val smartListeningMode: SmartListeningMode = SmartListeningMode.STOPPED,
    val micLevelNormalized: Float = 0f,
    val micRms: Int = 0,
    val isSpeechDetected: Boolean = false,
    val lastHeardText: String = "",
    val numbersModeEnabled: Boolean = false,
    val settings: AppSettingsPreferences = AppSettingsPreferences(),
    val providerStatuses: List<ProviderStatusItem> = emptyList(),
    val testingProviderIds: Set<String> = emptySet(),
    val pillState: OverlayPillUiState = OverlayPillUiState(),
    val pendingConfirmation: PendingConfirmation? = null,
    val executionLogs: List<ExecutionLogEntry> = emptyList(),
    val simulatorInput: String = ""
)

class SetupViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = ProviderRepository(application)
    private val router = VoiceAgentRuntimeHub.router

    private val _uiState = MutableStateFlow(SetupUiState())
    val uiState: StateFlow<SetupUiState> = _uiState.asStateFlow()

    private val _tickerFlow = MutableStateFlow(0L)
    private val _permissionSnapshot = MutableStateFlow(readSystemPermissions())
    private val _testingProviderIds = MutableStateFlow<Set<String>>(emptySet())

    private var previewAutoHideJob: Job? = null

    private val localSimulatorExecutor = object : AccessibilityDeviceExecutor {
        override fun capturePrunedScreen(): PrunedScreenSnapshot {
            val sampleNodes = listOf(
                UiNodeSnapshot(1, "Search", "inp", clickable = true, editable = true, 48, 180, 1032, 310),
                UiNodeSnapshot(2, "Messages", "btn", clickable = true, editable = false, 48, 360, 510, 500),
                UiNodeSnapshot(3, "Send to Mom", "btn", clickable = true, editable = false, 540, 360, 1032, 500),
                UiNodeSnapshot(4, "Pay Now", "btn", clickable = true, editable = false, 48, 540, 1032, 680),
                UiNodeSnapshot(5, "Delete Draft", "btn", clickable = true, editable = false, 48, 720, 1032, 860)
            )
            val compact = UiTreePruner.buildCompactRepresentation(sampleNodes)
            return PrunedScreenSnapshot(
                packageName = "com.example.simulator",
                isProtectedScreen = false,
                nodes = sampleNodes,
                compactRepresentation = compact,
                estimatedTokens = (compact.length / 4).coerceAtLeast(1)
            )
        }

        override fun performSystemAction(actionName: String): Boolean = true
        override fun performScroll(direction: String): Boolean = true
        override fun adjustVolume(directionUp: Boolean): Boolean {
            val am = getApplication<Application>().getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                if (directionUp) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
                AudioManager.FLAG_SHOW_UI
            )
            return true
        }

        override fun clickNodeById(nodeId: Int): Boolean = nodeId in 1..5
        override fun tapCoordinates(x: Int, y: Int): Boolean = true
        override fun typeTextIntoFocused(text: String): Boolean = true
        override fun openApp(appNameOrPackage: String): Boolean = true
        override suspend fun captureCompressedScreenshotBase64(): String? = null

        override fun showNumbersOverlay(snapshot: PrunedScreenSnapshot) {
            VoiceAgentRuntimeHub.setNumbersMode(true, snapshot.nodes)
        }

        override fun hideNumbersOverlay() {
            VoiceAgentRuntimeHub.setNumbersMode(false, emptyList())
        }

        override fun pauseVoiceListening() {
            VoiceAgentRuntimeHub.setListeningActive(false)
            VoiceAgentRuntimeHub.setSmartListeningMode(SmartListeningMode.STOPPED)
        }

        override fun setSleepMode(sleeping: Boolean) {
            VoiceAgentRuntimeHub.setSmartListeningMode(
                if (sleeping) SmartListeningMode.USER_SLEEP else SmartListeningMode.NORMAL
            )
        }

        override fun showPill(
            state: PillVisualState,
            text: String,
            awaitingConfirmation: Boolean,
            autoHideMs: Long?
        ) {
            previewAutoHideJob?.cancel()
            VoiceAgentRuntimeHub.updatePill(state, text, awaitingConfirmation, autoHideMs)
            if (autoHideMs != null && autoHideMs > 0L) {
                previewAutoHideJob = viewModelScope.launch {
                    delay(autoHideMs)
                    VoiceAgentRuntimeHub.updatePill(PillVisualState.IDLE, "", false, null)
                }
            }
        }

        override fun hidePill() {
            previewAutoHideJob?.cancel()
            VoiceAgentRuntimeHub.updatePill(PillVisualState.IDLE, "", false, null)
        }

        override fun speakFeedback(text: String) = Unit
        override fun stopSpeaking() = Unit
    }

    private val simulatorOrchestrator = AgentOrchestrator(
        providerRepository = repository,
        router = router,
        executor = localSimulatorExecutor,
        scope = viewModelScope
    )

    init {
        startCooldownTicker()
        observeState()
    }

    private fun startCooldownTicker() {
        viewModelScope.launch {
            while (isActive) {
                _tickerFlow.value = System.currentTimeMillis()
                delay(1000L)
            }
        }
    }

    private fun observeState() {
        viewModelScope.launch {
            val configFlow = combine(
                repository.providersFlow,
                repository.settingsFlow,
                router.stateVersion,
                _tickerFlow,
                _permissionSnapshot
            ) { providers, settings, _, _, perms ->
                ConfigSlice(router.computeStatuses(providers), settings, perms)
            }

            val runtimeFlow = combine(
                VoiceAgentRuntimeHub.isServiceConnected,
                VoiceAgentRuntimeHub.isListeningActive,
                VoiceAgentRuntimeHub.smartListeningMode,
                VoiceAgentRuntimeHub.numbersModeEnabled,
                VoiceAgentRuntimeHub.pillState
            ) { serviceConnected, listening, smartMode, numbersOn, pill ->
                RuntimeSlice(serviceConnected, listening, smartMode, numbersOn, pill)
            }

            val micDiagnosticsFlow = combine(
                VoiceAgentRuntimeHub.micLevelNormalized,
                VoiceAgentRuntimeHub.micRms,
                VoiceAgentRuntimeHub.isSpeechDetected,
                VoiceAgentRuntimeHub.lastHeardText
            ) { level, rms, speaking, lastHeard ->
                MicDiagnosticsSlice(level, rms, speaking, lastHeard)
            }

            combine(
                configFlow,
                runtimeFlow,
                micDiagnosticsFlow,
                combine(
                    VoiceAgentRuntimeHub.pendingConfirmation,
                    VoiceAgentRuntimeHub.executionLogs,
                    _testingProviderIds
                ) { pending, logs, testingIds ->
                    Triple(pending, logs, testingIds)
                }
            ) { cfg, rt, mic, extra ->
                val (pending, logs, testingIds) = extra
                SetupUiState(
                    isAccessibilityEnabled = rt.serviceConnected || cfg.perms.first,
                    isMicrophoneGranted = cfg.perms.second,
                    isListeningActive = rt.listening,
                    smartListeningMode = rt.smartMode,
                    micLevelNormalized = mic.level,
                    micRms = mic.rms,
                    isSpeechDetected = mic.speaking,
                    lastHeardText = mic.lastHeard,
                    numbersModeEnabled = rt.numbersOn,
                    settings = cfg.settings,
                    providerStatuses = cfg.statuses,
                    testingProviderIds = testingIds,
                    pillState = rt.pill,
                    pendingConfirmation = pending,
                    executionLogs = logs,
                    simulatorInput = _uiState.value.simulatorInput
                )
            }.collect { next ->
                _uiState.value = next
            }
        }
    }

    fun refreshPermissions() {
        val perms = readSystemPermissions()
        _permissionSnapshot.value = perms
        if (perms.second) {
            com.example.service.VoiceListenerForegroundService.startIfPermitted(getApplication())
        }
    }

    fun updateSimulatorInput(text: String) {
        _uiState.update { it.copy(simulatorInput = text) }
    }

    fun updateWakePhrase(phrase: String) {
        viewModelScope.launch {
            repository.setWakePhrase(phrase)
        }
    }

    fun setAutoPauseDuringCalls(enabled: Boolean) {
        viewModelScope.launch {
            repository.setAutoPauseDuringCalls(enabled)
        }
    }

    fun setWakePhraseOnlyDuringVideos(enabled: Boolean) {
        viewModelScope.launch {
            repository.setWakePhraseOnlyDuringVideos(enabled)
        }
    }

    fun setZeroBeepSilentMode(enabled: Boolean) {
        viewModelScope.launch {
            repository.setZeroBeepSilentMode(enabled)
        }
    }

    fun setConfirmHighRiskActionsOnly(enabled: Boolean) {
        viewModelScope.launch {
            repository.setConfirmHighRiskActionsOnly(enabled)
        }
    }

    fun setSttEngineMode(mode: SttEngineMode) {
        viewModelScope.launch {
            repository.setSttEngineMode(mode)
        }
    }

    fun upsertProvider(provider: AiProviderConfig) {
        viewModelScope.launch {
            repository.upsertProvider(provider)
            router.clearProviderErrorAndCooldown(provider.id)
        }
    }

    fun updateProviderModel(providerId: String, newModelId: String) {
        viewModelScope.launch {
            repository.updateProviderModel(providerId, newModelId)
            router.clearProviderErrorAndCooldown(providerId)
        }
    }

    fun deleteProvider(providerId: String) {
        viewModelScope.launch {
            repository.deleteProvider(providerId)
        }
    }

    fun moveProviderUp(providerId: String) {
        viewModelScope.launch {
            repository.moveProvider(providerId, -1)
        }
    }

    fun moveProviderDown(providerId: String) {
        viewModelScope.launch {
            repository.moveProvider(providerId, +1)
        }
    }

    fun toggleProviderEnabled(providerId: String, enabled: Boolean) {
        viewModelScope.launch {
            repository.toggleProviderEnabled(providerId, enabled)
        }
    }

    fun clearAllCooldowns() {
        router.clearAllCooldowns()
        VoiceAgentRuntimeHub.appendLog(
            tier = ExecutionTier.FAILOVER,
            title = "Cooldowns & Errors Reset",
            detail = "Cleared all provider cooldown timers and error flags."
        )
    }

    fun testProviderConnection(provider: AiProviderConfig) {
        if (provider.id in _testingProviderIds.value) return
        viewModelScope.launch {
            _testingProviderIds.update { it + provider.id }
            try {
                when (val result = router.testProviderConnection(provider)) {
                    is ConnectionTestResult.Connected -> {
                        VoiceAgentRuntimeHub.appendLog(
                            tier = ExecutionTier.TIER_2_AI,
                            title = "${provider.name} Connected (HTTP ${result.httpCode})",
                            detail = "Model: ${provider.modelId} · ${result.latencyMs}ms · Reply: \"${result.replyPreview}\""
                        )
                    }
                    is ConnectionTestResult.Failed -> {
                        val codePrefix = result.httpCode?.let { "HTTP $it" } ?: "Network/Client Error"
                        val cooldownHint = if (result.isRateLimitOrUnavailable) {
                            " · Cooldown ${result.retryAfterSeconds}s applied (429/503)"
                        } else {
                            " · No cooldown applied"
                        }
                        VoiceAgentRuntimeHub.appendLog(
                            tier = ExecutionTier.FAILOVER,
                            title = "${provider.name} Test Failed ($codePrefix)",
                            detail = "${result.reason}$cooldownHint",
                            isWarning = true
                        )
                    }
                }
            } finally {
                _testingProviderIds.update { it - provider.id }
            }
        }
    }

    fun runSimulatedCommand(explicitCommand: String? = null) {
        val command = (explicitCommand ?: _uiState.value.simulatorInput).trim()
        if (command.isEmpty()) return
        if (explicitCommand != null) {
            _uiState.update { it.copy(simulatorInput = command) }
        }

        val bridge = VoiceAgentRuntimeHub.serviceBridge
        if (bridge != null) {
            bridge.showPillPreview(PillVisualState.LISTENING, command, 900L)
            bridge.runCommand(command)
        } else {
            simulatorOrchestrator.onPartialSpeech(command)
            viewModelScope.launch {
                delay(240L)
                simulatorOrchestrator.handleSpokenOrSimulatedCommand(
                    rawCommand = command,
                    enforceWakePhrase = false,
                    smartMode = SmartListeningMode.NORMAL
                )
            }
        }
    }

    fun triggerKillSwitch() {
        val bridge = VoiceAgentRuntimeHub.serviceBridge
        if (bridge != null) {
            bridge.triggerKillSwitch()
        } else {
            simulatorOrchestrator.triggerKillSwitch()
        }
    }

    fun respondToConfirmation(approved: Boolean) {
        val bridge = VoiceAgentRuntimeHub.serviceBridge
        if (bridge != null) {
            bridge.respondToConfirmation(approved)
        } else {
            simulatorOrchestrator.respondToConfirmation(approved)
        }
    }

    fun clearLogs() {
        VoiceAgentRuntimeHub.clearLogs()
    }

    private fun readSystemPermissions(): Pair<Boolean, Boolean> {
        val ctx = getApplication<Application>()
        val micGranted = ContextCompat.checkSelfPermission(
            ctx,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val a11yEnabled = isAccessibilityServiceEnabledInSettings(ctx)
        return a11yEnabled to micGranted
    }

    private fun isAccessibilityServiceEnabledInSettings(context: Context): Boolean {
        val expectedComponent = ComponentName(context, VoiceAgentAccessibilityService::class.java)
            .flattenToString()
        val enabledServices = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabledServices.split(':').any { entry ->
            entry.equals(expectedComponent, ignoreCase = true) ||
                entry.endsWith("/${VoiceAgentAccessibilityService::class.java.name}", ignoreCase = true)
        }
    }

    override fun onCleared() {
        simulatorOrchestrator.release()
        super.onCleared()
    }

    private data class ConfigSlice(
        val statuses: List<ProviderStatusItem>,
        val settings: AppSettingsPreferences,
        val perms: Pair<Boolean, Boolean>
    )

    private data class RuntimeSlice(
        val serviceConnected: Boolean,
        val listening: Boolean,
        val smartMode: SmartListeningMode,
        val numbersOn: Boolean,
        val pill: OverlayPillUiState
    )

    private data class MicDiagnosticsSlice(
        val level: Float,
        val rms: Int,
        val speaking: Boolean,
        val lastHeard: String
    )
}

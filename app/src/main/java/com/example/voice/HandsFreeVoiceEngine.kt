package com.example.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import com.example.ai.OpenAiCompatibleClient
import com.example.ai.WhisperTranscriptionResult
import com.example.data.AppSettingsPreferences
import com.example.data.ExecutionTier
import com.example.data.ProviderRepository
import com.example.data.SmartListeningMode
import com.example.data.SttEngineMode
import com.example.engine.VoiceAgentRuntimeHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

interface VoiceEngineListener {
    fun onPartialTranscript(partialText: String)
    fun onFinalTranscript(finalText: String, smartMode: SmartListeningMode)
    fun onListeningError(message: String)
}

/**
 * 100% silent hands-free voice engine running inside VoiceListenerForegroundService:
 * - Sensitive AudioRecord VAD (16kHz MONO PCM_16BIT, RMS > 400 to start, 1.2s silence to end)
 * - Immediately displays "Listening..." in the top dark pill when voice starts
 * - Transcribes WAV audio silently via Groq Whisper API (whisper-large-v3-turbo) or muted one-shot SpeechRecognizer
 * - Auto-pauses microphone during calls and switches to wake-phrase-only during media playback
 */
class HandsFreeVoiceEngine(
    private val context: Context,
    private val providerRepository: ProviderRepository,
    private val aiClient: OpenAiCompatibleClient,
    private val listener: VoiceEngineListener
) {
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val beepSuppressor = AudioBeepSuppressor(context)
    private val vadRecorder = SilentAudioVadRecorder(engineScope)
    private val audioContextMonitor = AudioContextMonitor(context, engineScope)

    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    @Volatile
    private var userEnabledListening = false

    @Volatile
    private var manualSleepMode = false

    @Volatile
    private var isSpeaking = false

    @Volatile
    private var oneShotRecognizerActive = false

    @Volatile
    private var currentSettings: AppSettingsPreferences = AppSettingsPreferences()

    @Volatile
    private var currentSmartMode: SmartListeningMode = SmartListeningMode.STOPPED

    private var contextObserverJob: Job? = null
    private var pendingVadResumeRunnable: Runnable? = null

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.US
                tts?.setSpeechRate(1.08f)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        isSpeaking = true
                    }

                    override fun onDone(utteranceId: String?) {
                        isSpeaking = false
                        scheduleVadResume(220L)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        isSpeaking = false
                        scheduleVadResume(280L)
                    }
                })
                ttsReady = true
            }
        }

        audioContextMonitor.start()
        observeAudioContextAndSettings()
    }

    private fun observeAudioContextAndSettings() {
        contextObserverJob = engineScope.launch {
            combine(
                providerRepository.settingsFlow,
                audioContextMonitor.isCallActive,
                audioContextMonitor.isMediaPlaying
            ) { settings, callActive, mediaPlaying ->
                Triple(settings, callActive, mediaPlaying)
            }.collect { (settings, callActive, mediaPlaying) ->
                val engineModeChanged = currentSettings.sttEngineMode != settings.sttEngineMode
                currentSettings = settings
                if (engineModeChanged && vadRecorder.isRunning()) {
                    vadRecorder.stopAndRelease()
                }
                reconcileListeningState(callActive, mediaPlaying)
            }
        }
    }

    fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun startContinuousListening() {
        mainHandler.post {
            if (!hasRecordAudioPermission()) {
                userEnabledListening = false
                updateSmartMode(SmartListeningMode.STOPPED)
                VoiceAgentRuntimeHub.setListeningActive(false)
                listener.onListeningError("Microphone permission required")
                return@post
            }
            userEnabledListening = true
            manualSleepMode = false
            reconcileListeningState(
                callActive = audioContextMonitor.isCallActive.value,
                mediaPlaying = audioContextMonitor.isMediaPlaying.value
            )
        }
    }

    fun stopListening() {
        mainHandler.post {
            userEnabledListening = false
            cancelPendingResume()
            stopAllMicCapture()
            updateSmartMode(SmartListeningMode.STOPPED)
            VoiceAgentRuntimeHub.setListeningActive(false)
        }
    }

    fun setManualSleep(sleeping: Boolean) {
        mainHandler.post {
            manualSleepMode = sleeping
            reconcileListeningState(
                callActive = audioContextMonitor.isCallActive.value,
                mediaPlaying = audioContextMonitor.isMediaPlaying.value
            )
        }
    }

    fun speak(message: String) {
        if (message.isBlank()) return
        mainHandler.post {
            if (!ttsReady) return@post
            isSpeaking = true
            cancelPendingResume()
            stopAllMicCapture()
            val utteranceId = UUID.randomUUID().toString()
            tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        }
    }

    fun stopSpeaking() {
        mainHandler.post {
            isSpeaking = false
            runCatching { tts?.stop() }
            scheduleVadResume(220L)
        }
    }

    fun shutdown() {
        contextObserverJob?.cancel()
        audioContextMonitor.stop()
        stopListening()
        beepSuppressor.restoreVolumes()
        mainHandler.post {
            runCatching { tts?.stop() }
            runCatching { tts?.shutdown() }
            tts = null
            ttsReady = false
        }
        engineScope.cancel()
    }

    private fun reconcileListeningState(callActive: Boolean, mediaPlaying: Boolean) {
        if (!userEnabledListening || !hasRecordAudioPermission()) {
            stopAllMicCapture()
            updateSmartMode(SmartListeningMode.STOPPED)
            VoiceAgentRuntimeHub.setListeningActive(false)
            return
        }

        if (callActive && currentSettings.autoPauseDuringCalls) {
            cancelPendingResume()
            stopAllMicCapture()
            updateSmartMode(SmartListeningMode.CALL_PAUSED)
            VoiceAgentRuntimeHub.setListeningActive(false)
            return
        }

        val targetMode = when {
            manualSleepMode -> SmartListeningMode.USER_SLEEP
            mediaPlaying && currentSettings.wakePhraseOnlyDuringVideos -> SmartListeningMode.MEDIA_QUIET
            else -> SmartListeningMode.NORMAL
        }
        updateSmartMode(targetMode)
        VoiceAgentRuntimeHub.setListeningActive(true)

        if (!isSpeaking && !oneShotRecognizerActive && !vadRecorder.isRunning()) {
            startSilentVadLoop()
        }
    }

    private fun startSilentVadLoop() {
        if (!userEnabledListening || isSpeaking || oneShotRecognizerActive) return
        if (currentSmartMode == SmartListeningMode.CALL_PAUSED || currentSmartMode == SmartListeningMode.STOPPED) {
            return
        }

        val useWhisper = currentSettings.sttEngineMode == SttEngineMode.SILENT_AUDIO_WHISPER

        vadRecorder.startMonitoring(
            captureFullUtteranceWav = useWhisper,
            onAudioLevel = { rms, normalized, speechActive ->
                VoiceAgentRuntimeHub.updateMicDiagnostics(rms, normalized, speechActive)
            },
            onSpeechStarted = {
                // Immediately show "Listening..." in the top black pill so user knows it hears them
                if (currentSmartMode == SmartListeningMode.NORMAL) {
                    mainHandler.post {
                        listener.onPartialTranscript("Listening...")
                    }
                }
            },
            onUtteranceWavCaptured = { wavBytes ->
                engineScope.launch {
                    handleWhisperWavCapture(wavBytes)
                }
            },
            onSpeechDetectedHandoff = {
                mainHandler.post {
                    runOneShotMutedSpeechRecognizer()
                }
            },
            onRecorderError = { errMsg ->
                mainHandler.post {
                    if (userEnabledListening && currentSmartMode != SmartListeningMode.CALL_PAUSED) {
                        listener.onListeningError(errMsg)
                    }
                }
            }
        )
    }

    private suspend fun handleWhisperWavCapture(wavBytes: ByteArray) {
        val providers = providerRepository.getProviders()
        val groqProvider = providers.firstOrNull {
            it.apiKey.isNotBlank() &&
                (it.name.contains("groq", ignoreCase = true) || it.baseUrl.contains("groq", ignoreCase = true))
        }

        if (groqProvider == null) {
            VoiceAgentRuntimeHub.appendLog(
                tier = ExecutionTier.TIER_1_OFFLINE,
                title = "Whisper STT needs Groq API key",
                detail = "Falling back to muted Android SpeechRecognizer for this utterance.",
                isWarning = true
            )
            mainHandler.post {
                vadRecorder.stopAndRelease()
                runOneShotMutedSpeechRecognizer()
            }
            return
        }

        val result = aiClient.transcribeAudioWithWhisper(
            apiKey = groqProvider.apiKey,
            baseUrl = groqProvider.baseUrl.ifBlank { OpenAiCompatibleClient.DEFAULT_GROQ_BASE_URL },
            wavAudioBytes = wavBytes,
            whisperModel = OpenAiCompatibleClient.DEFAULT_GROQ_WHISPER_MODEL
        )

        when (result) {
            is WhisperTranscriptionResult.Success -> {
                val text = result.transcript.trim()
                if (text.isNotEmpty() && !isWhisperSilenceHallucination(text)) {
                    VoiceAgentRuntimeHub.setLastHeardText(text)
                    mainHandler.post {
                        listener.onFinalTranscript(text, currentSmartMode)
                    }
                }
            }
            is WhisperTranscriptionResult.Failure -> {
                val errText = result.httpCode?.let { "HTTP $it: ${result.reason}" } ?: result.reason
                VoiceAgentRuntimeHub.appendLog(
                    tier = ExecutionTier.FAILOVER,
                    title = "Groq Whisper STT Error",
                    detail = errText,
                    isWarning = true
                )
                if (currentSmartMode == SmartListeningMode.NORMAL) {
                    mainHandler.post {
                        listener.onListeningError("Whisper error: ${result.reason.take(48)}")
                    }
                }
            }
        }
    }

    private fun runOneShotMutedSpeechRecognizer() {
        if (!userEnabledListening || isSpeaking || oneShotRecognizerActive) return
        if (currentSmartMode == SmartListeningMode.CALL_PAUSED || currentSmartMode == SmartListeningMode.STOPPED) {
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            listener.onListeningError("SpeechRecognizer unavailable")
            scheduleVadResume(1000L)
            return
        }

        oneShotRecognizerActive = true
        if (currentSettings.zeroBeepSilentMode) {
            beepSuppressor.suppressBeeps()
        }

        runCatching { recognizer?.destroy() }
        val instance = SpeechRecognizer.createSpeechRecognizer(context.applicationContext)
        recognizer = instance
        instance.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) {
                val norm = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                VoiceAgentRuntimeHub.updateMicDiagnostics((norm * 2000).toInt(), norm, true)
            }

            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit

            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (text.isNotEmpty() && currentSmartMode == SmartListeningMode.NORMAL) {
                    listener.onPartialTranscript(text)
                }
            }

            override fun onResults(results: Bundle?) {
                finishOneShotRecognizer()
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (text.isNotEmpty()) {
                    VoiceAgentRuntimeHub.setLastHeardText(text)
                    listener.onFinalTranscript(text, currentSmartMode)
                }
                scheduleVadResume(260L)
            }

            override fun onError(error: Int) {
                finishOneShotRecognizer()
                if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    stopListening()
                    listener.onListeningError("Microphone permission denied")
                    return
                }
                scheduleVadResume(350L)
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
        }

        runCatching {
            instance.startListening(intent)
        }.onFailure {
            finishOneShotRecognizer()
            scheduleVadResume(600L)
        }
    }

    private fun finishOneShotRecognizer() {
        oneShotRecognizerActive = false
        runCatching { recognizer?.destroy() }
        recognizer = null
        beepSuppressor.restoreVolumes()
    }

    private fun stopAllMicCapture() {
        vadRecorder.stopAndRelease()
        if (oneShotRecognizerActive || recognizer != null) {
            oneShotRecognizerActive = false
            runCatching { recognizer?.cancel() }
            runCatching { recognizer?.destroy() }
            recognizer = null
        }
        beepSuppressor.restoreVolumes()
    }

    private fun scheduleVadResume(delayMs: Long) {
        cancelPendingResume()
        if (!userEnabledListening || isSpeaking || oneShotRecognizerActive) return
        if (currentSmartMode == SmartListeningMode.CALL_PAUSED || currentSmartMode == SmartListeningMode.STOPPED) {
            return
        }
        val task = Runnable { startSilentVadLoop() }
        pendingVadResumeRunnable = task
        mainHandler.postDelayed(task, delayMs)
    }

    private fun cancelPendingResume() {
        pendingVadResumeRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingVadResumeRunnable = null
    }

    private fun updateSmartMode(mode: SmartListeningMode) {
        currentSmartMode = mode
        VoiceAgentRuntimeHub.setSmartListeningMode(mode)
    }

    private fun isWhisperSilenceHallucination(text: String): Boolean {
        val norm = text.lowercase(Locale.US).replace(Regex("[^a-z\\s]"), "").trim()
        return norm.isEmpty() || norm in setOf(
            "thank you", "thanks for watching", "you", "bye", "subtitles by", "mbc"
        )
    }
}

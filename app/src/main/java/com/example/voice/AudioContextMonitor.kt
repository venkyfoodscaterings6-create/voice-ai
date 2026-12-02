package com.example.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Monitors active phone/VoIP calls (AudioManager.mode + TelephonyManager) and active media/video
 * playback (AudioManager.registerAudioPlaybackCallback for USAGE_MEDIA) so the voice assistant
 * can automatically pause mic access during calls and switch to wake-phrase-only during videos.
 */
class AudioContextMonitor(
    private val context: Context,
    private val scope: CoroutineScope
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _isCallActive = MutableStateFlow(false)
    val isCallActive: StateFlow<Boolean> = _isCallActive.asStateFlow()

    private val _isMediaPlaying = MutableStateFlow(false)
    val isMediaPlaying: StateFlow<Boolean> = _isMediaPlaying.asStateFlow()

    private var playbackCallback: AudioManager.AudioPlaybackCallback? = null
    private var modeChangedListener: AudioManager.OnModeChangedListener? = null
    private var pollJob: Job? = null
    private var started = false

    fun start() {
        if (started) return
        started = true
        refreshSnapshots()

        val am = audioManager

        // 1. Register AudioPlaybackCallback (API 26+) to detect USAGE_MEDIA (YouTube, Instagram, Netflix, etc.)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && am != null) {
            val cb = object : AudioManager.AudioPlaybackCallback() {
                override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
                    _isMediaPlaying.value = hasActiveMediaPlayback(configs.orEmpty())
                }
            }
            playbackCallback = cb
            runCatching {
                am.registerAudioPlaybackCallback(cb, mainHandler)
            }
        }

        // 2. Register OnModeChangedListener (API 31+) to catch calls immediately
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && am != null) {
            val listener = AudioManager.OnModeChangedListener { mode ->
                _isCallActive.value = isCallAudioMode(mode) || isTelephonyInCall()
            }
            modeChangedListener = listener
            runCatching {
                am.addOnModeChangedListener(context.mainExecutor, listener)
            }
        }

        // 3. Lightweight 1-second safety poll covering API 24-30 mode changes & call-end detection
        pollJob = scope.launch {
            while (isActive) {
                refreshSnapshots()
                delay(1000L)
            }
        }
    }

    fun stop() {
        if (!started) return
        started = false
        pollJob?.cancel()
        pollJob = null

        val am = audioManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && am != null) {
            playbackCallback?.let { cb ->
                runCatching { am.unregisterAudioPlaybackCallback(cb) }
            }
            playbackCallback = null
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && am != null) {
            modeChangedListener?.let { listener ->
                runCatching { am.removeOnModeChangedListener(listener) }
            }
            modeChangedListener = null
        }
    }

    private fun refreshSnapshots() {
        val am = audioManager ?: return
        _isCallActive.value = isCallAudioMode(am.mode) || isTelephonyInCall()

        _isMediaPlaying.value = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val configs = runCatching { am.activePlaybackConfigurations }.getOrDefault(emptyList())
            hasActiveMediaPlayback(configs) || am.isMusicActive
        } else {
            am.isMusicActive
        }
    }

    private fun hasActiveMediaPlayback(configs: List<AudioPlaybackConfiguration>): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return configs.any { cfg ->
            val usage = cfg.audioAttributes.usage
            usage == AudioAttributes.USAGE_MEDIA || usage == AudioAttributes.USAGE_GAME
        }
    }

    private fun isTelephonyInCall(): Boolean {
        val tm = telephonyManager ?: return false
        val hasPhoneStatePerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPhoneStatePerm) return false

        return runCatching {
            @Suppress("DEPRECATION")
            val state = tm.callState
            state == TelephonyManager.CALL_STATE_OFFHOOK || state == TelephonyManager.CALL_STATE_RINGING
        }.getOrDefault(false)
    }

    companion object {
        fun isCallAudioMode(mode: Int): Boolean {
            return mode == AudioManager.MODE_IN_CALL ||
                mode == AudioManager.MODE_IN_COMMUNICATION ||
                mode == AudioManager.MODE_RINGTONE
        }
    }
}

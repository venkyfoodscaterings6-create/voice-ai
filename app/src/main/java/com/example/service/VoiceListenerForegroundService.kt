package com.example.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.ProviderRepository
import com.example.data.SmartListeningMode
import com.example.engine.ForegroundVoiceControlBridge
import com.example.engine.VoiceAgentRuntimeHub
import com.example.voice.HandsFreeVoiceEngine
import com.example.voice.VoiceEngineListener

/**
 * Lightweight Android 14+ microphone Foreground Service (foregroundServiceType="microphone")
 * keeping the silent AudioRecord VAD + Groq Whisper pipeline alive reliably in the background
 * with a silent, low-priority notification so Android never kills or mutes the microphone.
 */
class VoiceListenerForegroundService : Service() {

    private lateinit var providerRepository: ProviderRepository
    private lateinit var voiceEngine: HandsFreeVoiceEngine

    override fun onCreate() {
        super.onCreate()
        providerRepository = ProviderRepository(applicationContext)
        ensureSilentChannel()
        promoteToMicrophoneForeground()

        voiceEngine = HandsFreeVoiceEngine(
            context = this,
            providerRepository = providerRepository,
            aiClient = VoiceAgentRuntimeHub.router.client,
            listener = object : VoiceEngineListener {
                override fun onPartialTranscript(partialText: String) {
                    VoiceAgentRuntimeHub.serviceBridge?.onPartialSpeechFromMic(partialText)
                }

                override fun onFinalTranscript(finalText: String, smartMode: SmartListeningMode) {
                    VoiceAgentRuntimeHub.serviceBridge?.onFinalTranscriptFromMic(finalText, smartMode)
                }

                override fun onListeningError(message: String) {
                    VoiceAgentRuntimeHub.serviceBridge?.onMicEngineError(message)
                }
            }
        )

        VoiceAgentRuntimeHub.voiceControlBridge = object : ForegroundVoiceControlBridge {
            override fun startListening() {
                voiceEngine.startContinuousListening()
            }

            override fun stopListening() {
                voiceEngine.stopListening()
            }

            override fun setSleepMode(sleeping: Boolean) {
                voiceEngine.setManualSleep(sleeping)
            }

            override fun speak(text: String) {
                voiceEngine.speak(text)
            }

            override fun stopSpeaking() {
                voiceEngine.stopSpeaking()
            }
        }

        VoiceAgentRuntimeHub.setForegroundMicRunning(true)
        if (voiceEngine.hasRecordAudioPermission()) {
            voiceEngine.startContinuousListening()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        promoteToMicrophoneForeground()
        if (::voiceEngine.isInitialized && voiceEngine.hasRecordAudioPermission()) {
            voiceEngine.startContinuousListening()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        VoiceAgentRuntimeHub.voiceControlBridge = null
        VoiceAgentRuntimeHub.setForegroundMicRunning(false)
        if (::voiceEngine.isInitialized) {
            voiceEngine.shutdown()
        }
        super.onDestroy()
    }

    private fun promoteToMicrophoneForeground() {
        val notification = buildSilentNotification()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        }.onFailure {
            runCatching { startForeground(NOTIFICATION_ID, notification) }
        }
    }

    private fun ensureSilentChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Hands-Free Microphone Listener",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "Keeps silent hands-free voice detection active in the background"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildSilentNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val pendingOpen = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Voice AI Ready")
            .setContentText("Silent hands-free listening active")
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pendingOpen)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "voice_ai_silent_mic_channel"
        private const val NOTIFICATION_ID = 4109
        private const val ACTION_STOP = "com.example.service.ACTION_STOP_MIC_FGS"

        fun startIfPermitted(context: Context) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return

            val intent = Intent(context.applicationContext, VoiceListenerForegroundService::class.java)
            runCatching {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context.applicationContext, VoiceListenerForegroundService::class.java)
            runCatching {
                context.applicationContext.stopService(intent)
            }
        }
    }
}

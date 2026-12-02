package com.example.voice

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager

/**
 * Safely mutes STREAM_NOTIFICATION and STREAM_SYSTEM during one-shot Android SpeechRecognizer
 * sessions and restores the user's exact previous volume afterward without crashing on DND.
 */
class AudioBeepSuppressor(context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

    private var savedNotificationVolume: Int? = null
    private var savedSystemVolume: Int? = null
    private var isSuppressed = false

    @Synchronized
    fun suppressBeeps() {
        if (isSuppressed) return
        val am = audioManager ?: return

        // Avoid SecurityException when Do Not Disturb blocks ringer/notification volume changes
        val isDndActive = runCatching {
            val filter = notificationManager?.currentInterruptionFilter
            filter != null && filter != NotificationManager.INTERRUPTION_FILTER_ALL
        }.getOrDefault(false)
        if (isDndActive) return

        runCatching {
            val prevNotif = am.getStreamVolume(AudioManager.STREAM_NOTIFICATION)
            val prevSys = am.getStreamVolume(AudioManager.STREAM_SYSTEM)
            savedNotificationVolume = prevNotif
            savedSystemVolume = prevSys

            if (prevNotif > 0) {
                am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 0, 0)
            }
            if (prevSys > 0) {
                am.setStreamVolume(AudioManager.STREAM_SYSTEM, 0, 0)
            }
            isSuppressed = true
        }.onFailure {
            // Silently ignore SecurityException or OEM volume lock restrictions
            savedNotificationVolume = null
            savedSystemVolume = null
            isSuppressed = false
        }
    }

    @Synchronized
    fun restoreVolumes() {
        if (!isSuppressed) return
        val am = audioManager
        val prevNotif = savedNotificationVolume
        val prevSys = savedSystemVolume
        savedNotificationVolume = null
        savedSystemVolume = null
        isSuppressed = false

        if (am == null) return
        runCatching {
            if (prevNotif != null) {
                am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, prevNotif, 0)
            }
            if (prevSys != null) {
                am.setStreamVolume(AudioManager.STREAM_SYSTEM, prevSys, 0)
            }
        }
    }
}

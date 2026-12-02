package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.data.PillVisualState
import com.example.data.ProviderRepository
import com.example.data.PrunedScreenSnapshot
import com.example.data.SmartListeningMode
import com.example.data.UiNodeSnapshot
import com.example.engine.AccessibilityDeviceExecutor
import com.example.engine.AgentOrchestrator
import com.example.engine.ServiceActionBridge
import com.example.engine.UiTreePruner
import com.example.engine.VoiceAgentRuntimeHub
import com.example.overlay.AccessibilityOverlayManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

class VoiceAgentAccessibilityService : AccessibilityService(), AccessibilityDeviceExecutor {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var providerRepository: ProviderRepository
    private lateinit var overlayManager: AccessibilityOverlayManager
    private lateinit var orchestrator: AgentOrchestrator

    @Volatile
    private var lastPrunedNodes: List<UiNodeSnapshot> = emptyList()
    private var pendingNumbersRefresh: Runnable? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        providerRepository = ProviderRepository(applicationContext)
        overlayManager = AccessibilityOverlayManager(this)
        orchestrator = AgentOrchestrator(
            providerRepository = providerRepository,
            router = VoiceAgentRuntimeHub.router,
            executor = this,
            scope = serviceScope
        )

        VoiceAgentRuntimeHub.setServiceConnected(true)
        VoiceAgentRuntimeHub.serviceBridge = object : ServiceActionBridge {
            override fun runCommand(text: String) {
                orchestrator.handleSpokenOrSimulatedCommand(
                    rawCommand = text,
                    enforceWakePhrase = false,
                    smartMode = SmartListeningMode.NORMAL
                )
            }

            override fun triggerKillSwitch() {
                orchestrator.triggerKillSwitch()
            }

            override fun respondToConfirmation(approved: Boolean) {
                orchestrator.respondToConfirmation(approved)
            }

            override fun setListeningEnabled(enabled: Boolean) {
                if (enabled) {
                    VoiceListenerForegroundService.startIfPermitted(this@VoiceAgentAccessibilityService)
                    VoiceAgentRuntimeHub.voiceControlBridge?.startListening()
                } else {
                    VoiceAgentRuntimeHub.voiceControlBridge?.stopListening()
                }
            }

            override fun showPillPreview(state: PillVisualState, text: String, autoHideMs: Long?) {
                overlayManager.showPill(state = state, text = text, autoHideDelayMs = autoHideMs)
            }

            override fun onPartialSpeechFromMic(partialText: String) {
                orchestrator.onPartialSpeech(partialText)
            }

            override fun onFinalTranscriptFromMic(finalText: String, smartMode: SmartListeningMode) {
                // Immediately show transcribed text in the black top pill ("Heard: <text>")
                if (smartMode == SmartListeningMode.NORMAL) {
                    overlayManager.showPill(
                        state = PillVisualState.LISTENING,
                        text = "Heard: $finalText",
                        autoHideDelayMs = 2_500L
                    )
                }
                orchestrator.handleSpokenOrSimulatedCommand(
                    rawCommand = finalText,
                    enforceWakePhrase = false,
                    smartMode = smartMode
                )
            }

            override fun onMicEngineError(message: String) {
                overlayManager.showPill(
                    state = PillVisualState.WARNING_ERROR,
                    text = message,
                    autoHideDelayMs = 3_000L
                )
            }
        }

        // Start in IDLE (100% invisible overlay)
        overlayManager.hidePill()
        overlayManager.hideNumbers()

        // Automatically launch Android 14+ microphone foreground service so mic stays alive in background
        VoiceListenerForegroundService.startIfPermitted(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!VoiceAgentRuntimeHub.numbersModeEnabled.value) return
        val type = event?.eventType ?: return
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            type == AccessibilityEvent.TYPE_VIEW_SCROLLED
        ) {
            scheduleNumbersRefresh()
        }
    }

    override fun onInterrupt() {
        orchestrator.triggerKillSwitch()
    }

    override fun onDestroy() {
        pendingNumbersRefresh?.let { mainHandler.removeCallbacks(it) }
        VoiceAgentRuntimeHub.serviceBridge = null
        VoiceAgentRuntimeHub.setServiceConnected(false)
        if (::orchestrator.isInitialized) orchestrator.release()
        if (::overlayManager.isInitialized) overlayManager.releaseAll()
        VoiceListenerForegroundService.stop(this)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun scheduleNumbersRefresh() {
        pendingNumbersRefresh?.let { mainHandler.removeCallbacks(it) }
        val task = Runnable {
            if (!VoiceAgentRuntimeHub.numbersModeEnabled.value) return@Runnable
            val snapshot = capturePrunedScreen()
            if (snapshot.isProtectedScreen) {
                overlayManager.hideNumbers()
            } else {
                overlayManager.showNumbers(snapshot.nodes)
            }
        }
        pendingNumbersRefresh = task
        mainHandler.postDelayed(task, 240L)
    }

    override fun capturePrunedScreen(): PrunedScreenSnapshot {
        val metrics = resources.displayMetrics
        val snapshot = UiTreePruner.captureAndPrune(
            context = this,
            rootNode = rootInActiveWindow,
            screenWidth = metrics.widthPixels,
            screenHeight = metrics.heightPixels
        )
        lastPrunedNodes = snapshot.nodes
        return snapshot
    }

    override fun performSystemAction(actionName: String): Boolean {
        return when (actionName.lowercase()) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "lock_screen" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
                } else {
                    false
                }
            }
            else -> false
        }
    }

    override fun performScroll(direction: String): Boolean {
        val width = resources.displayMetrics.widthPixels.toFloat()
        val height = resources.displayMetrics.heightPixels.toFloat()
        val centerX = width * 0.5f
        val centerY = height * 0.5f

        val (startX, startY, endX, endY) = when (direction.lowercase()) {
            "down" -> arrayOf(centerX, height * 0.76f, centerX, height * 0.24f)
            "up" -> arrayOf(centerX, height * 0.26f, centerX, height * 0.76f)
            "left" -> arrayOf(width * 0.80f, centerY, width * 0.20f, centerY)
            "right" -> arrayOf(width * 0.20f, centerY, width * 0.80f, centerY)
            else -> arrayOf(centerX, height * 0.76f, centerX, height * 0.24f)
        }

        val swipePath = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(swipePath, 0L, 280L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    override fun adjustVolume(directionUp: Boolean): Boolean {
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        val direction = if (directionUp) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        audioManager.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            direction,
            AudioManager.FLAG_SHOW_UI
        )
        return true
    }

    override fun clickNodeById(nodeId: Int): Boolean {
        val activeNodes = VoiceAgentRuntimeHub.numberedNodes.value.ifEmpty { lastPrunedNodes }
        val target = activeNodes.firstOrNull { it.id == nodeId } ?: return false
        return tapCoordinates(target.centerX, target.centerY)
    }

    override fun tapCoordinates(x: Int, y: Int): Boolean {
        val safeX = x.coerceIn(1, resources.displayMetrics.widthPixels - 1).toFloat()
        val safeY = y.coerceIn(1, resources.displayMetrics.heightPixels - 1).toFloat()
        val tapPath = Path().apply { moveTo(safeX, safeY) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(tapPath, 0L, 45L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    override fun typeTextIntoFocused(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findFirstEditable(root)
            ?: return false
        if (focused.isPassword) return false

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isVisibleToUser && node.isEditable && !node.isPassword) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val match = findFirstEditable(child)
            if (match != null) return match
        }
        return null
    }

    override fun openApp(appNameOrPackage: String): Boolean {
        val query = appNameOrPackage.trim()
        if (query.isEmpty()) return false

        packageManager.getLaunchIntentForPackage(query)?.let { directIntent ->
            directIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(directIntent)
            return true
        }

        val launcherIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = packageManager.queryIntentActivities(launcherIntent, 0)
        val exactMatch = apps.firstOrNull {
            it.loadLabel(packageManager).toString().equals(query, ignoreCase = true)
        } ?: apps.firstOrNull {
            it.loadLabel(packageManager).toString().contains(query, ignoreCase = true)
        } ?: return false

        val launch = packageManager.getLaunchIntentForPackage(exactMatch.activityInfo.packageName)
            ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launch)
        return true
    }

    override suspend fun captureCompressedScreenshotBase64(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null

        return suspendCancellableCoroutine { cont ->
            try {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            val hardwareBuffer = screenshot.hardwareBuffer
                            try {
                                val rawBitmap = Bitmap.wrapHardwareBuffer(
                                    hardwareBuffer,
                                    screenshot.colorSpace
                                )
                                if (rawBitmap == null) {
                                    if (cont.isActive) cont.resume(null)
                                    return
                                }
                                val softwareBitmap = rawBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                rawBitmap.recycle()

                                val maxDim = 720
                                val scale = minOf(
                                    1f,
                                    maxDim.toFloat() / maxOf(softwareBitmap.width, softwareBitmap.height)
                                )
                                val scaled = if (scale < 1f) {
                                    Bitmap.createScaledBitmap(
                                        softwareBitmap,
                                        (softwareBitmap.width * scale).toInt().coerceAtLeast(1),
                                        (softwareBitmap.height * scale).toInt().coerceAtLeast(1),
                                        true
                                    ).also { softwareBitmap.recycle() }
                                } else {
                                    softwareBitmap
                                }

                                val out = ByteArrayOutputStream()
                                scaled.compress(Bitmap.CompressFormat.JPEG, 65, out)
                                scaled.recycle()

                                val encoded = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                                if (cont.isActive) cont.resume(encoded)
                            } catch (_: Exception) {
                                if (cont.isActive) cont.resume(null)
                            } finally {
                                hardwareBuffer.close()
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                )
            } catch (_: Exception) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    override fun showNumbersOverlay(snapshot: PrunedScreenSnapshot) {
        overlayManager.showNumbers(snapshot.nodes)
    }

    override fun hideNumbersOverlay() {
        overlayManager.hideNumbers()
    }

    override fun pauseVoiceListening() {
        VoiceAgentRuntimeHub.voiceControlBridge?.stopListening()
    }

    override fun setSleepMode(sleeping: Boolean) {
        VoiceAgentRuntimeHub.voiceControlBridge?.setSleepMode(sleeping)
    }

    override fun showPill(
        state: PillVisualState,
        text: String,
        awaitingConfirmation: Boolean,
        autoHideMs: Long?
    ) {
        overlayManager.showPill(
            state = state,
            text = text,
            awaitingConfirmation = awaitingConfirmation,
            autoHideDelayMs = autoHideMs
        )
    }

    override fun hidePill() {
        overlayManager.hidePill()
    }

    override fun speakFeedback(text: String) {
        VoiceAgentRuntimeHub.voiceControlBridge?.speak(text)
    }

    override fun stopSpeaking() {
        VoiceAgentRuntimeHub.voiceControlBridge?.stopSpeaking()
    }
}

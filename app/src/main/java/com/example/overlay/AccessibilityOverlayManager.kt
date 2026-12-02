package com.example.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import com.example.data.PillVisualState
import com.example.data.UiNodeSnapshot
import com.example.engine.VoiceAgentRuntimeHub

class AccessibilityOverlayManager(
    private val context: Context
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val uiHandler = Handler(Looper.getMainLooper())

    private var pillOverlay: VoicePillOverlayView? = null
    private var pillAttached = false

    private var numbersOverlay: NumbersOverlayView? = null
    private var numbersAttached = false

    private var hideCallback: Runnable? = null

    fun showPill(
        state: PillVisualState,
        text: String,
        awaitingConfirmation: Boolean = false,
        autoHideDelayMs: Long? = null
    ) {
        uiHandler.post {
            clearScheduledHide()

            if (state == PillVisualState.IDLE || text.isBlank()) {
                detachPillView()
                VoiceAgentRuntimeHub.updatePill(PillVisualState.IDLE, "", false, null)
                return@post
            }

            VoiceAgentRuntimeHub.updatePill(state, text, awaitingConfirmation, autoHideDelayMs)

            val targetView = pillOverlay ?: VoicePillOverlayView(context).also { pillOverlay = it }
            targetView.updateState(state, text)

            val params = buildPillWindowParams()
            if (!pillAttached) {
                runCatching {
                    windowManager.addView(targetView, params)
                    pillAttached = true
                }
            } else {
                runCatching {
                    windowManager.updateViewLayout(targetView, params)
                }
            }

            if (autoHideDelayMs != null && autoHideDelayMs > 0L) {
                val task = Runnable {
                    detachPillView()
                    VoiceAgentRuntimeHub.updatePill(PillVisualState.IDLE, "", false, null)
                }
                hideCallback = task
                uiHandler.postDelayed(task, autoHideDelayMs)
            }
        }
    }

    fun hidePill() {
        uiHandler.post {
            clearScheduledHide()
            detachPillView()
            VoiceAgentRuntimeHub.updatePill(PillVisualState.IDLE, "", false, null)
        }
    }

    fun showNumbers(nodes: List<UiNodeSnapshot>) {
        uiHandler.post {
            VoiceAgentRuntimeHub.setNumbersMode(true, nodes)
            val targetView = numbersOverlay ?: NumbersOverlayView(context).also { numbersOverlay = it }
            targetView.setNodes(nodes)

            if (!numbersAttached) {
                runCatching {
                    windowManager.addView(targetView, buildNumbersWindowParams())
                    numbersAttached = true
                }
            }
        }
    }

    fun hideNumbers() {
        uiHandler.post {
            VoiceAgentRuntimeHub.setNumbersMode(false, emptyList())
            detachNumbersView()
        }
    }

    fun releaseAll() {
        uiHandler.post {
            clearScheduledHide()
            detachPillView()
            detachNumbersView()
            pillOverlay = null
            numbersOverlay = null
        }
    }

    private fun detachPillView() {
        val current = pillOverlay
        if (pillAttached && current != null) {
            runCatching { windowManager.removeViewImmediate(current) }
            pillAttached = false
        }
    }

    private fun detachNumbersView() {
        val current = numbersOverlay
        if (numbersAttached && current != null) {
            runCatching { windowManager.removeViewImmediate(current) }
            numbersAttached = false
        }
    }

    private fun clearScheduledHide() {
        hideCallback?.let { uiHandler.removeCallbacks(it) }
        hideCallback = null
    }

    private fun buildPillWindowParams(): WindowManager.LayoutParams {
        val marginTopPx = (4f * context.resources.displayMetrics.density).toInt()
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = marginTopPx
        }
    }

    private fun buildNumbersWindowParams(): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
    }
}

package com.example.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import androidx.core.content.res.ResourcesCompat
import com.example.R
import com.example.data.PillVisualState
import kotlin.math.ceil
import kotlin.math.min

/**
 * Pixel-accurate Google Voice Access Dark Pill overlay view:
 * - Pure black (#000000) rounded pill (14dp corner radius)
 * - Crisp 1.5dp solid white (#FFFFFF) border
 * - NO microphone icon inside the bar
 * - Wraps tightly around text (compact for short words, expanding smoothly up to 2 lines)
 * - Centered, medium-bold crisp white (#FFFFFF) sans-serif text
 * - LISTENING adds a subtle soft white outer glow
 * - WARNING_ERROR adds a small outlined white warning triangle icon on the left of the text
 */
class VoicePillOverlayView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private val cornerRadiusPx = dp(14f)
    private val borderWidthPx = dp(1.5f)
    private val glowPadPx = dp(10f)
    private val horizPaddingPx = dp(16f)
    private val vertPaddingPx = dp(9f)
    private val warningIconSizePx = dp(16f)
    private val warningIconGapPx = dp(8f)

    private var currentState: PillVisualState = PillVisualState.IDLE
    private var displayText: String = ""
    private var textLayout: StaticLayout? = null
    private var measuredPillWidthPx: Float = 0f
    private var measuredPillHeightPx: Float = 0f

    private val pillRect = RectF()
    private val trianglePath = Path()

    private val customTypeface: Typeface = try {
        val loaded = ResourcesCompat.getFont(context, R.font.plus_jakarta_sans)
        if (loaded != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                Typeface.create(loaded, 600, false)
            } else {
                Typeface.create(loaded, Typeface.BOLD)
            }
        } else {
            Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
    } catch (_: Exception) {
        Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = sp(14.5f)
        typeface = customTypeface
        letterSpacing = 0.01f
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.BLACK
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = borderWidthPx
        color = Color.WHITE
    }

    private val outerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.BLACK
        setShadowLayer(dp(8.5f), 0f, 0f, Color.argb(145, 255, 255, 255))
    }

    private val warningStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeWidth = dp(1.5f)
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    private val warningDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }

    init {
        // Software layer ensures crisp ShadowLayer outer glow on all Android GPUs
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        isClickable = false
        isFocusable = false
    }

    fun updateState(state: PillVisualState, text: String) {
        if (currentState == state && displayText == text) return
        currentState = state
        displayText = text.trim()
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (currentState == PillVisualState.IDLE || displayText.isEmpty()) {
            measuredPillWidthPx = 0f
            measuredPillHeightPx = 0f
            textLayout = null
            setMeasuredDimension(0, 0)
            return
        }

        val screenWidth = resources.displayMetrics.widthPixels
        val maxPillWidth = (screenWidth * 0.86f).toInt().coerceAtLeast(dp(120f).toInt())
        val iconExtra = if (currentState == PillVisualState.WARNING_ERROR) {
            warningIconSizePx + warningIconGapPx
        } else {
            0f
        }

        val maxTextWidth = (maxPillWidth - (horizPaddingPx * 2f) - iconExtra)
            .toInt()
            .coerceAtLeast(dp(64f).toInt())

        val singleLineWidth = ceil(textPaint.measureText(displayText)).toInt()
        val targetTextWidth = min(singleLineWidth, maxTextWidth).coerceAtLeast(dp(24f).toInt())

        val alignment = if (currentState == PillVisualState.WARNING_ERROR) {
            Layout.Alignment.ALIGN_NORMAL
        } else {
            Layout.Alignment.ALIGN_CENTER
        }

        val layout = StaticLayout.Builder
            .obtain(displayText, 0, displayText.length, textPaint, targetTextWidth)
            .setAlignment(alignment)
            .setMaxLines(2)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(false)
            .setLineSpacing(dp(2f), 1.0f)
            .build()

        var actualMaxLineWidth = 0f
        for (line in 0 until layout.lineCount) {
            actualMaxLineWidth = maxOf(actualMaxLineWidth, layout.getLineWidth(line))
        }

        // Rebuild tightly centered layout if wrapped to 2 lines so pill hugs actual text width
        val tightTextWidth = ceil(actualMaxLineWidth).toInt().coerceAtLeast(dp(24f).toInt())
        val finalLayout = if (tightTextWidth < targetTextWidth) {
            StaticLayout.Builder
                .obtain(displayText, 0, displayText.length, textPaint, tightTextWidth)
                .setAlignment(alignment)
                .setMaxLines(2)
                .setEllipsize(TextUtils.TruncateAt.END)
                .setIncludePad(false)
                .setLineSpacing(dp(2f), 1.0f)
                .build()
        } else {
            layout
        }

        textLayout = finalLayout
        measuredPillWidthPx = tightTextWidth + (horizPaddingPx * 2f) + iconExtra
        measuredPillHeightPx = maxOf(finalLayout.height.toFloat(), warningIconSizePx) + (vertPaddingPx * 2f)

        val totalWidth = ceil(measuredPillWidthPx + (glowPadPx * 2f)).toInt()
        val totalHeight = ceil(measuredPillHeightPx + (glowPadPx * 2f)).toInt()
        setMeasuredDimension(totalWidth, totalHeight)
    }

    override fun onDraw(canvas: Canvas) {
        if (currentState == PillVisualState.IDLE) return
        val layout = textLayout ?: return

        pillRect.set(
            glowPadPx,
            glowPadPx,
            glowPadPx + measuredPillWidthPx,
            glowPadPx + measuredPillHeightPx
        )

        // 1. Soft white outer glow strictly in LISTENING state
        if (currentState == PillVisualState.LISTENING) {
            canvas.drawRoundRect(pillRect, cornerRadiusPx, cornerRadiusPx, outerGlowPaint)
        }

        // 2. Pure black (#000000) pill body
        canvas.drawRoundRect(pillRect, cornerRadiusPx, cornerRadiusPx, fillPaint)

        // 3. Crisp 1.5dp solid white (#FFFFFF) border
        canvas.drawRoundRect(pillRect, cornerRadiusPx, cornerRadiusPx, borderPaint)

        // 4. Optional small outlined white warning triangle icon on left in WARNING_ERROR state
        var textStartX = pillRect.left + horizPaddingPx
        if (currentState == PillVisualState.WARNING_ERROR) {
            val iconLeft = pillRect.left + horizPaddingPx
            val iconCenterY = pillRect.centerY()
            drawWarningTriangle(canvas, iconLeft, iconCenterY, warningIconSizePx)
            textStartX += warningIconSizePx + warningIconGapPx
        }

        // 5. Crisp white medium-bold text
        val textStartY = pillRect.centerY() - (layout.height / 2f)
        canvas.save()
        canvas.translate(textStartX, textStartY)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun drawWarningTriangle(canvas: Canvas, left: Float, centerY: Float, size: Float) {
        val half = size / 2f
        val top = centerY - half + dp(0.8f)
        val bottom = centerY + half - dp(1f)
        val centerX = left + half

        trianglePath.reset()
        trianglePath.moveTo(centerX, top)
        trianglePath.lineTo(left + size - dp(0.6f), bottom)
        trianglePath.lineTo(left + dp(0.6f), bottom)
        trianglePath.close()
        canvas.drawPath(trianglePath, warningStrokePaint)

        // Exclamation mark stem
        canvas.drawLine(
            centerX,
            top + size * 0.36f,
            centerX,
            top + size * 0.62f,
            warningStrokePaint
        )
        // Exclamation dot
        canvas.drawCircle(
            centerX,
            top + size * 0.77f,
            dp(1.0f),
            warningDotPaint
        )
    }

    private fun dp(value: Float): Float = value * density

    private fun sp(value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP,
        value,
        resources.displayMetrics
    )
}

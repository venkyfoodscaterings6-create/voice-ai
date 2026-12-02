package com.example.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import androidx.core.content.res.ResourcesCompat
import com.example.R
import com.example.data.UiNodeSnapshot

/**
 * Optional Numbers Mode overlay:
 * Hidden by default. Draws small dark translucent circular badges with crisp thin white borders
 * and centered white numbers over clickable UI elements when user says "Show numbers".
 */
class NumbersOverlayView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private val badgeRadiusPx = dp(11.5f)
    private var nodes: List<UiNodeSnapshot> = emptyList()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(212, 0, 0, 0) // dark translucent badge
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.25f)
        color = Color.WHITE
    }

    private val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            11.5f,
            resources.displayMetrics
        )
        typeface = try {
            val loaded = ResourcesCompat.getFont(context, R.font.plus_jakarta_sans)
            if (loaded != null) Typeface.create(loaded, Typeface.BOLD)
            else Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        } catch (_: Exception) {
            Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
    }

    init {
        isClickable = false
        isFocusable = false
    }

    fun setNodes(newNodes: List<UiNodeSnapshot>) {
        nodes = newNodes
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (nodes.isEmpty()) return

        val fontMetrics = numberPaint.fontMetrics
        val textOffsetY = -(fontMetrics.ascent + fontMetrics.descent) / 2f

        for (node in nodes) {
            val cx = (node.boundsLeft + badgeRadiusPx + dp(2f))
                .coerceIn(badgeRadiusPx + dp(4f), width - badgeRadiusPx - dp(4f))
            val cy = (node.boundsTop + badgeRadiusPx + dp(2f))
                .coerceIn(badgeRadiusPx + dp(4f), height - badgeRadiusPx - dp(4f))

            val label = node.id.toString()
            val radius = if (label.length >= 2) badgeRadiusPx + dp(2f) else badgeRadiusPx

            canvas.drawCircle(cx, cy, radius, fillPaint)
            canvas.drawCircle(cx, cy, radius, borderPaint)
            canvas.drawText(label, cx, cy + textOffsetY, numberPaint)
        }
    }

    private fun dp(value: Float): Float = value * density
}

package com.example.razornav.phone

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import androidx.core.graphics.toColorInt
import com.example.razornav.map.LaneArrowRenderer
import com.example.razornav.routing.LaneArrow
import com.example.razornav.routing.LaneGuideline
import com.example.razornav.routing.LaneUse
import kotlin.math.min

/** Compact vector lane-arrow cell inside the phone turn banner. */
class LaneArrowView(context: Context) : View(context) {
    private var guideline: LaneGuideline? = null
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        setWillNotDraw(false)
    }

    fun setGuideline(value: LaneGuideline) {
        guideline = value
        contentDescription = when (value.use) {
            LaneUse.ACTIVE -> "Recommended lane"
            LaneUse.VALID -> "Allowed lane"
            LaneUse.OFF -> "Closed lane"
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val lane = guideline ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val inset = 2f
        val rect = RectF(inset, inset, w - inset, h - inset)
        val radius = h * 0.22f

        when (lane.use) {
            LaneUse.ACTIVE -> {
                backgroundPaint.color = PhoneUi.COLOR_BLUE.toColorInt()
                borderPaint.color = PhoneUi.COLOR_BLUE_LIGHT.toColorInt()
                arrowPaint.color = Color.WHITE
            }
            LaneUse.VALID -> {
                backgroundPaint.color = PhoneUi.COLOR_CARD_RAISED.toColorInt()
                borderPaint.color = PhoneUi.COLOR_BLUE_BRIGHT.toColorInt()
                arrowPaint.color = PhoneUi.COLOR_BLUE_LIGHT.toColorInt()
            }
            LaneUse.OFF -> {
                backgroundPaint.color = "#0F0F0F".toColorInt()
                borderPaint.color = PhoneUi.COLOR_STROKE.toColorInt()
                arrowPaint.color = "#64748B".toColorInt()
                arrowPaint.alpha = 75
            }
        }
        borderPaint.style = Paint.Style.STROKE
        borderPaint.strokeWidth = 1.5f
        canvas.drawRoundRect(rect, radius, radius, backgroundPaint)
        canvas.drawRoundRect(rect, radius, radius, borderPaint)

        val arrows = lane.arrows.take(2).ifEmpty { listOf(LaneArrow.NONE) }
        if (arrowPaint.color == Color.WHITE) arrowPaint.alpha = 255
        if (arrows.size == 1) {
            val size = min(w, h) * 0.34f
            LaneArrowRenderer.drawArrow(canvas, arrows[0], w / 2f, h / 2f, size, arrowPaint)
        } else {
            val size = min(w / 2.3f, h * 0.30f)
            LaneArrowRenderer.drawArrow(canvas, arrows[0], w * 0.29f, h / 2f, size, arrowPaint)
            LaneArrowRenderer.drawArrow(canvas, arrows[1], w * 0.71f, h / 2f, size, arrowPaint)
        }
    }
}

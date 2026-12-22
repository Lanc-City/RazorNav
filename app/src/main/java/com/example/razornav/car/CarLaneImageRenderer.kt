package com.example.razornav.car

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.car.app.model.CarIcon
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import com.example.razornav.map.LaneArrowRenderer
import com.example.razornav.routing.LaneArrow
import com.example.razornav.routing.LaneGuideline
import com.example.razornav.routing.LaneUse

/** Builds the bitmap lane strip paired with Android Auto lane shapes. */
object CarLaneImageRenderer {
    fun build(lanes: List<LaneGuideline>): CarIcon? {
        val shown = lanes.take(8)
        if (shown.isEmpty()) return null
        return runCatching {
            val cellSize = 48
            val width = cellSize * shown.size
            val height = cellSize
            val bitmap = createBitmap(width, height)
            val canvas = Canvas(bitmap)
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
            }
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f
            }
            val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            for ((index, lane) in shown.withIndex()) {
                val left = index * cellSize + 3f
                val right = (index + 1) * cellSize - 3f
                val top = 3f
                val bottom = height - 3f
                fillPaint.color = Color.parseColor("#121212")
                canvas.drawRoundRect(left, top, right, bottom, 8f, 8f, fillPaint)
                when (lane.use) {
                    LaneUse.ACTIVE -> {
                        fillPaint.color = Color.parseColor("#2563EB")
                        canvas.drawRoundRect(left, top, right, bottom, 8f, 8f, fillPaint)
                        strokePaint.color = Color.parseColor("#60A5FA")
                        canvas.drawRoundRect(left, top, right, bottom, 8f, 8f, strokePaint)
                        arrowPaint.color = Color.WHITE
                        arrowPaint.alpha = 255
                    }
                    LaneUse.VALID -> {
                        strokePaint.color = Color.parseColor("#3B82F6")
                        canvas.drawRoundRect(left, top, right, bottom, 8f, 8f, strokePaint)
                        arrowPaint.color = Color.parseColor("#60A5FA")
                        arrowPaint.alpha = 255
                    }
                    LaneUse.OFF -> {
                        arrowPaint.color = Color.parseColor("#64748B")
                        arrowPaint.alpha = 75
                    }
                }
                val arrows = lane.arrows.take(2).ifEmpty { listOf(LaneArrow.NONE) }
                val cx = (index + 0.5f) * cellSize
                if (arrows.size == 1) {
                    LaneArrowRenderer.drawArrow(
                        canvas,
                        arrows[0],
                        cx,
                        height / 2f,
                        18f,
                        arrowPaint
                    )
                } else {
                    LaneArrowRenderer.drawArrow(
                        canvas,
                        arrows[0],
                        cx - 8f,
                        height / 2f,
                        13f,
                        arrowPaint
                    )
                    LaneArrowRenderer.drawArrow(
                        canvas,
                        arrows[1],
                        cx + 8f,
                        height / 2f,
                        13f,
                        arrowPaint
                    )
                }
            }
            CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()
        }.getOrNull()
    }
}

package com.example.razornav.map

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import com.example.razornav.routing.LaneArrow

/** Draws the shared normalized lane arrows on a Canvas. */
object LaneArrowRenderer {
    fun drawArrow(
        canvas: Canvas,
        arrow: LaneArrow,
        cx: Float,
        cy: Float,
        size: Float,
        paint: Paint
    ) {
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = size * 0.20f
        val s = size
        val path = Path()
        var tipX = cx
        var tipY = cy - s * 0.85f
        var dirX = 0f
        var dirY = -1f

        when (arrow) {
            LaneArrow.NONE, LaneArrow.THROUGH -> {
                path.moveTo(cx, cy + s * 0.95f)
                path.lineTo(cx, cy - s * 0.45f)
            }
            LaneArrow.SLIGHT_LEFT -> {
                path.moveTo(cx, cy + s * 0.95f)
                path.lineTo(cx, cy - s * 0.05f)
                path.lineTo(cx - s * 0.48f, cy - s * 0.52f)
                tipX = cx - s * 0.68f
                tipY = cy - s * 0.72f
                dirX = -0.707f
                dirY = -0.707f
            }
            LaneArrow.LEFT -> {
                path.moveTo(cx + s * 0.20f, cy + s * 0.95f)
                path.lineTo(cx + s * 0.20f, cy)
                path.lineTo(cx - s * 0.50f, cy)
                tipX = cx - s * 0.88f
                tipY = cy
                dirX = -1f
                dirY = 0f
            }
            LaneArrow.SHARP_LEFT -> {
                path.moveTo(cx + s * 0.28f, cy + s * 0.95f)
                path.lineTo(cx + s * 0.28f, cy - s * 0.28f)
                path.lineTo(cx - s * 0.45f, cy - s * 0.28f)
                tipX = cx - s * 0.85f
                tipY = cy - s * 0.28f
                dirX = -1f
                dirY = 0f
            }
            LaneArrow.SLIGHT_RIGHT -> {
                path.moveTo(cx, cy + s * 0.95f)
                path.lineTo(cx, cy - s * 0.05f)
                path.lineTo(cx + s * 0.48f, cy - s * 0.52f)
                tipX = cx + s * 0.68f
                tipY = cy - s * 0.72f
                dirX = 0.707f
                dirY = -0.707f
            }
            LaneArrow.RIGHT -> {
                path.moveTo(cx - s * 0.20f, cy + s * 0.95f)
                path.lineTo(cx - s * 0.20f, cy)
                path.lineTo(cx + s * 0.50f, cy)
                tipX = cx + s * 0.88f
                tipY = cy
                dirX = 1f
                dirY = 0f
            }
            LaneArrow.SHARP_RIGHT -> {
                path.moveTo(cx - s * 0.28f, cy + s * 0.95f)
                path.lineTo(cx - s * 0.28f, cy - s * 0.28f)
                path.lineTo(cx + s * 0.45f, cy - s * 0.28f)
                tipX = cx + s * 0.85f
                tipY = cy - s * 0.28f
                dirX = 1f
                dirY = 0f
            }
            LaneArrow.REVERSE -> {
                path.moveTo(cx + s * 0.36f, cy + s * 0.95f)
                path.lineTo(cx + s * 0.36f, cy - s * 0.42f)
                path.quadTo(cx + s * 0.36f, cy - s * 0.82f, cx, cy - s * 0.82f)
                path.quadTo(cx - s * 0.36f, cy - s * 0.82f, cx - s * 0.36f, cy - s * 0.42f)
                path.lineTo(cx - s * 0.36f, cy + s * 0.12f)
                tipX = cx - s * 0.36f
                tipY = cy + s * 0.50f
                dirX = 0f
                dirY = 1f
            }
            LaneArrow.MERGE_LEFT -> {
                path.moveTo(cx + s * 0.26f, cy + s * 0.95f)
                path.lineTo(cx + s * 0.26f, cy + s * 0.12f)
                path.lineTo(cx - s * 0.46f, cy - s * 0.38f)
                tipX = cx - s * 0.66f
                tipY = cy - s * 0.56f
                dirX = -0.707f
                dirY = -0.707f
            }
            LaneArrow.MERGE_RIGHT -> {
                path.moveTo(cx - s * 0.26f, cy + s * 0.95f)
                path.lineTo(cx - s * 0.26f, cy + s * 0.12f)
                path.lineTo(cx + s * 0.46f, cy - s * 0.38f)
                tipX = cx + s * 0.66f
                tipY = cy - s * 0.56f
                dirX = 0.707f
                dirY = -0.707f
            }
        }

        canvas.drawPath(path, paint)
        paint.style = Paint.Style.FILL
        drawHead(canvas, tipX, tipY, dirX, dirY, s, paint)
    }

    private fun drawHead(
        canvas: Canvas,
        tipX: Float,
        tipY: Float,
        dirX: Float,
        dirY: Float,
        size: Float,
        paint: Paint
    ) {
        val headLength = size * 0.42f
        val headHalfWidth = size * 0.30f
        val baseX = tipX - dirX * headLength
        val baseY = tipY - dirY * headLength
        val perpX = -dirY * headHalfWidth
        val perpY = dirX * headHalfWidth
        val head = Path().apply {
            moveTo(tipX, tipY)
            lineTo(baseX + perpX, baseY + perpY)
            lineTo(baseX - perpX, baseY - perpY)
            close()
        }
        canvas.drawPath(head, paint)
    }
}

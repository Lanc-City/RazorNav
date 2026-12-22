package com.example.razornav.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.graphics.toColorInt

/**
 * Waze-style 3D navigation puck bitmap: a rounded teal arrow with a thick
 * white outline, a soft blue halo and shadow. The phone uses it directly.
 * Android Auto uses it when the car puck switch is on.
 */
object WazePuckRenderer {
    fun createPuckBitmap(): Bitmap {
        val size = 200
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cx = size / 2f
        val arrowTop = 24f
        val arrowBottom = 170f

        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(58, 56, 189, 248)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, 132f, 72f, haloPaint)

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(110, 0, 0, 0)
            style = Paint.Style.FILL
        }
        canvas.drawOval(RectF(cx - 42f, 142f, cx + 42f, 176f), shadowPaint)

        val arrow = Path().apply {
            moveTo(cx, arrowTop)
            cubicTo(cx + 15f, arrowTop, cx + 25f, arrowTop + 13f, cx + 29f, arrowTop + 25f)
            lineTo(cx + 54f, arrowBottom - 20f)
            quadTo(cx + 60f, arrowBottom, cx + 42f, arrowBottom - 5f)
            lineTo(cx, arrowBottom - 19f)
            lineTo(cx - 42f, arrowBottom - 5f)
            quadTo(cx - 60f, arrowBottom, cx - 54f, arrowBottom - 20f)
            lineTo(cx - 29f, arrowTop + 25f)
            cubicTo(cx - 25f, arrowTop + 13f, cx - 15f, arrowTop, cx, arrowTop)
            close()
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                cx, arrowTop, cx, arrowBottom,
                "#2DD4BF".toColorInt(),
                "#0D9488".toColorInt(),
                Shader.TileMode.CLAMP
            )
            style = Paint.Style.FILL
        }
        val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 7f
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        val bevelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(95, 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = 4f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawPath(arrow, fillPaint)
        canvas.drawLine(cx - 34f, arrowBottom - 30f, cx - 10f, arrowTop + 28f, bevelPaint)
        canvas.drawPath(arrow, outlinePaint)
        return bitmap
    }
}

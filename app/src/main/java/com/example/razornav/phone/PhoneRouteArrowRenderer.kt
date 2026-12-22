package com.example.razornav.phone

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.toColorInt

/**
 * Phone route turn arrow bitmap. It matches the big white arrow on the Waze
 * route line: a thick white arrow with a dark teal outline and soft shadow.
 * Android Auto keeps its smaller arrow.
 */
object PhoneRouteArrowRenderer {
    fun createArrowBitmap(): Bitmap {
        val size = 128
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val cx = size / 2f
        val cy = size / 2f

        val path = Path().apply {
            moveTo(cx, cy + 34f)
            lineTo(cx, cy - 26f)
            moveTo(cx - 26f, cy - 2f)
            lineTo(cx, cy - 28f)
            lineTo(cx + 26f, cy - 2f)
        }

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#0B4A5E".toColorInt()
            style = Paint.Style.STROKE
            strokeWidth = 22f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 14f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawPath(path, shadowPaint)
        canvas.drawPath(path, arrowPaint)
        return bitmap
    }
}

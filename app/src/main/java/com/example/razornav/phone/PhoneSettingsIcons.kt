package com.example.razornav.phone

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.widget.LinearLayout
import androidx.core.graphics.toColorInt

/** Outlined icons used by the Material 3 phone settings screen. */
enum class PhoneSettingsIcon {
    BACK,
    SEARCH,
    PALETTE,
    MAP,
    PLACES,
    NAVIGATION,
    VOICE,
    CAR,
    INFO
}

/**
 * Small Canvas view that draws one Material-style outlined settings icon.
 * It uses no icon library, so the app stays on its current dependencies.
 */
class PhoneSettingsIconView(
    context: Context,
    private val icon: PhoneSettingsIcon,
    sizeDp: Int,
    colorHex: String
) : View(context) {

    private val sizePx: Float = PhoneUi.dp(context, sizeDp).toFloat()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorHex.toColorInt()
        style = Paint.Style.STROKE
        strokeWidth = sizePx * (1.9f / 24f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    init {
        layoutParams = LinearLayout.LayoutParams(sizePx.toInt(), sizePx.toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val scale = width.coerceAtMost(height) / 24f
        if (scale <= 0f) return
        canvas.save()
        canvas.translate((width - 24f * scale) / 2f, (height - 24f * scale) / 2f)
        canvas.scale(scale, scale)
        when (icon) {
            PhoneSettingsIcon.BACK -> drawBack(canvas)
            PhoneSettingsIcon.SEARCH -> drawSearch(canvas)
            PhoneSettingsIcon.PALETTE -> drawPalette(canvas)
            PhoneSettingsIcon.MAP -> drawMap(canvas)
            PhoneSettingsIcon.PLACES -> drawPlaces(canvas)
            PhoneSettingsIcon.NAVIGATION -> drawNavigation(canvas)
            PhoneSettingsIcon.VOICE -> drawVoice(canvas)
            PhoneSettingsIcon.CAR -> drawCar(canvas)
            PhoneSettingsIcon.INFO -> drawInfo(canvas)
        }
        canvas.restore()
    }

    private fun drawBack(canvas: Canvas) {
        canvas.drawLine(19f, 12f, 5f, 12f, paint)
        val head = Path().apply {
            moveTo(11f, 6f)
            lineTo(5f, 12f)
            lineTo(11f, 18f)
        }
        canvas.drawPath(head, paint)
    }

    private fun drawSearch(canvas: Canvas) {
        canvas.drawCircle(10.5f, 10.5f, 6.2f, paint)
        canvas.drawLine(15.2f, 15.2f, 20f, 20f, paint)
    }

    private fun drawPalette(canvas: Canvas) {
        canvas.drawCircle(12f, 12f, 8.6f, paint)
        canvas.drawCircle(8.4f, 10f, 1.15f, paint)
        canvas.drawCircle(12f, 7.8f, 1.15f, paint)
        canvas.drawCircle(15.6f, 10f, 1.15f, paint)
        canvas.drawCircle(8.2f, 14f, 1.15f, paint)
        canvas.drawCircle(15f, 14.8f, 2.2f, paint)
    }

    private fun drawMap(canvas: Canvas) {
        val outline = Path().apply {
            moveTo(3f, 6f)
            lineTo(9f, 4f)
            lineTo(15f, 6f)
            lineTo(21f, 4f)
            lineTo(21f, 18f)
            lineTo(15f, 20f)
            lineTo(9f, 18f)
            lineTo(3f, 20f)
            close()
        }
        canvas.drawPath(outline, paint)
        canvas.drawLine(9f, 4f, 9f, 18f, paint)
        canvas.drawLine(15f, 6f, 15f, 20f, paint)
    }

    private fun drawPlaces(canvas: Canvas) {
        val awning = Path().apply {
            moveTo(4f, 9f)
            lineTo(5.6f, 4.5f)
            lineTo(18.4f, 4.5f)
            lineTo(20f, 9f)
            close()
        }
        canvas.drawPath(awning, paint)
        val body = Path().apply {
            moveTo(5.5f, 9f)
            lineTo(5.5f, 20f)
            lineTo(18.5f, 20f)
            lineTo(18.5f, 9f)
        }
        canvas.drawPath(body, paint)
        val door = Path().apply {
            moveTo(10f, 20f)
            lineTo(10f, 14.5f)
            lineTo(14f, 14.5f)
            lineTo(14f, 20f)
        }
        canvas.drawPath(door, paint)
    }

    private fun drawNavigation(canvas: Canvas) {
        val arrow = Path().apply {
            moveTo(12f, 3f)
            lineTo(19f, 21f)
            lineTo(12f, 17f)
            lineTo(5f, 21f)
            close()
        }
        canvas.drawPath(arrow, paint)
    }

    private fun drawVoice(canvas: Canvas) {
        val speaker = Path().apply {
            moveTo(3.5f, 9.2f)
            lineTo(7.5f, 9.2f)
            lineTo(12f, 5f)
            lineTo(12f, 19f)
            lineTo(7.5f, 14.8f)
            lineTo(3.5f, 14.8f)
            close()
        }
        canvas.drawPath(speaker, paint)
        val wave = Path().apply {
            moveTo(15.2f, 9.5f)
            cubicTo(17f, 10.4f, 17f, 13.6f, 15.2f, 14.5f)
        }
        canvas.drawPath(wave, paint)
        val wave2 = Path().apply {
            moveTo(17.8f, 7f)
            cubicTo(21.2f, 9.2f, 21.2f, 14.8f, 17.8f, 17f)
        }
        canvas.drawPath(wave2, paint)
    }

    private fun drawCar(canvas: Canvas) {
        val roof = Path().apply {
            moveTo(5f, 13f)
            lineTo(6.8f, 8f)
            lineTo(17.2f, 8f)
            lineTo(19f, 13f)
        }
        canvas.drawPath(roof, paint)
        val body = Path().apply {
            moveTo(4f, 13f)
            lineTo(20f, 13f)
            lineTo(20f, 18f)
            lineTo(17f, 18f)
            lineTo(17f, 16f)
            lineTo(7f, 16f)
            lineTo(7f, 18f)
            lineTo(4f, 18f)
            close()
        }
        canvas.drawPath(body, paint)
        canvas.drawCircle(7.5f, 11f, 0.9f, paint)
        canvas.drawCircle(16.5f, 11f, 0.9f, paint)
    }

    private fun drawInfo(canvas: Canvas) {
        canvas.drawCircle(12f, 12f, 8.6f, paint)
        canvas.drawLine(12f, 11f, 12f, 16.5f, paint)
        canvas.drawCircle(12f, 7.8f, 1f, paint)
    }
}

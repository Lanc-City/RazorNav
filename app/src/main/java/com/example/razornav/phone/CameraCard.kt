package com.example.razornav.phone

import android.content.Context
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.toColorInt
import com.example.razornav.routing.CameraKind
import com.example.razornav.routing.SpeedCamera
import java.util.Locale

/**
 * Compact phone warning card for an upcoming OSM speed or red-light camera.
 * It shows the parsed maxspeed when OpenStreetMap has one and hides itself
 * after a short time. Android Auto does not use this card.
 */
class CameraCard(context: Context) {
    val view: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = PhoneUi.roundedBackground(
            context,
            PhoneUi.COLOR_CARD,
            18,
            PhoneUi.COLOR_DANGER
        )
        setPadding(
            PhoneUi.dp(context, 14),
            PhoneUi.dp(context, 10),
            PhoneUi.dp(context, 14),
            PhoneUi.dp(context, 10)
        )
        elevation = PhoneUi.dp(context, 6).toFloat()
        visibility = View.GONE
    }

    private val titleView: TextView = TextView(context).apply {
        text = "Speed camera"
        setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        includeFontPadding = false
    }

    private val detailView: TextView = TextView(context).apply {
        setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        includeFontPadding = false
        setPadding(0, PhoneUi.dp(context, 3), 0, 0)
    }

    private val handler = Handler(Looper.getMainLooper())
    private val hideRunnable = Runnable { hide() }

    init {
        view.addView(titleView)
        view.addView(detailView)
    }

    fun show(camera: SpeedCamera, distanceMeters: Double, combined: Boolean = false) {
        titleView.text = when {
            combined -> "Speed and red-light cameras"
            camera.kind == CameraKind.RED_LIGHT -> "Red-light camera"
            camera.kind == CameraKind.ALPR -> "License plate reader"
            else -> "Speed camera"
        }
        val distanceText = formatDistance(distanceMeters)
        detailView.text = when {
            combined || camera.kind == CameraKind.SPEED -> camera.maxSpeedMph?.let { mph ->
                String.format(Locale.US, "%d mph limit • %s ahead", mph, distanceText)
            } ?: "$distanceText ahead"
            camera.kind == CameraKind.ALPR -> camera.operatorName?.let { operator ->
                "$operator • $distanceText ahead"
            } ?: "$distanceText ahead"
            else -> "$distanceText ahead"
        }
        view.visibility = View.VISIBLE
        handler.removeCallbacks(hideRunnable)
        handler.postDelayed(hideRunnable, CARD_VISIBLE_MS)
    }

    fun hide() {
        handler.removeCallbacks(hideRunnable)
        view.visibility = View.GONE
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
    }

    private fun formatDistance(meters: Double): String {
        val feet = meters * 3.28084
        return if (feet < 1000.0) {
            "${feet.toInt().coerceAtLeast(10)} ft"
        } else {
            String.format(Locale.US, "%.1f mi", meters / 1609.344)
        }
    }

    companion object {
        private const val CARD_VISIBLE_MS = 7_000L
    }
}

package com.example.razornav.phone

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.toColorInt
import com.example.razornav.R
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Phone speed cluster. It mirrors the Android Auto speed pill and speed
 * limit sign with the phone dark/blue styling: a circular MPH readout, a
 * circular SPEED LIMIT sign that hides when no limit is known, and a red
 * over-speed pill state. All speeds are in mph.
 */
class PhoneSpeedCluster(private val context: Context) {
    val view: LinearLayout

    private val speedPillBg: GradientDrawable
    private val speedValueView: TextView
    private val limitSignView: LinearLayout
    private val limitValueView: TextView
    private var renderedLimitMph: Int? = null

    init {
        val dp = { value: Int -> PhoneUi.dp(context, value) }
        val circleDiameter = dp(68)

        speedPillBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor("#121212".toColorInt())
            setStroke(dp(2), "#3B82F6".toColorInt())
        }
        speedValueView = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
        }
        val mphLabel = TextView(context).apply {
            text = context.getString(R.string.hud_mph)
            setTextColor("#60A5FA".toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
        }
        val speedPill = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = speedPillBg
            minimumWidth = circleDiameter
            minimumHeight = circleDiameter
            setPadding(dp(6), dp(6), dp(6), dp(6))
            addView(speedValueView)
            addView(
                mphLabel,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(1) }
            )
        }

        val signBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor("#121212".toColorInt())
            setStroke(dp(2), "#3B82F6".toColorInt())
        }
        val signHeader = TextView(context).apply {
            text = context.getString(R.string.hud_speed_limit_label)
            setTextColor("#60A5FA".toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 2
            includeFontPadding = false
            setLineSpacing(0f, 0.9f)
        }
        limitValueView = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
        }
        limitSignView = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = signBg
            minimumWidth = circleDiameter
            minimumHeight = circleDiameter
            setPadding(dp(6), dp(4), dp(6), dp(4))
            addView(signHeader)
            addView(
                limitValueView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }

        view = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                speedPill,
                LinearLayout.LayoutParams(circleDiameter, circleDiameter)
            )
            addView(
                limitSignView,
                LinearLayout.LayoutParams(circleDiameter, circleDiameter).apply {
                    leftMargin = dp(8)
                }
            )
        }
    }

    fun render(state: PhoneHudState) {
        val speedMph = if (state.speedMph >= 0) state.speedMph.toDouble() else null
        speedValueView.text = context.getString(
            R.string.hud_speed_value,
            state.speedMph.coerceAtLeast(0)
        )

        val limitMph = state.speedLimitMph?.takeIf { it > 0 }
        renderedLimitMph = limitMph
        val normalFill = "#121212"
        val normalStroke = "#3B82F6"
        if (limitMph != null) {
            limitValueView.text = context.getString(R.string.hud_speed_limit_value, limitMph)
            limitSignView.visibility = View.VISIBLE
            val speeding = state.speedAlertEnabled && speedMph != null &&
                    speedMph > (limitMph + state.speedAlertThresholdMph.toDouble())
            if (speeding) {
                speedPillBg.setColor("#7F1D1D".toColorInt())
                speedPillBg.setStroke(PhoneUi.dp(context, 2), "#EF4444".toColorInt())
                speedValueView.setTextColor("#FEF2F2".toColorInt())
            } else {
                speedPillBg.setColor(normalFill.toColorInt())
                speedPillBg.setStroke(PhoneUi.dp(context, 2), normalStroke.toColorInt())
                speedValueView.setTextColor(Color.WHITE)
            }
        } else {
            limitSignView.visibility = View.GONE
            speedPillBg.setColor(normalFill.toColorInt())
            speedPillBg.setStroke(PhoneUi.dp(context, 2), normalStroke.toColorInt())
            speedValueView.setTextColor(Color.WHITE)
        }
    }

}

/**
 * Idle phone map speed readout. It is the round MPH dial at the lower-left
 * corner of the map, like the photo. It always shows the live speed in mph,
 * even when no route is active.
 */
class PhoneIdleSpeedReadout(private val context: Context) {
    val view: LinearLayout

    private val ringBg: GradientDrawable
    private val speedValueView: TextView
    private val limitSignView: LinearLayout
    private val limitValueView: TextView

    init {
        val dp = { value: Int -> PhoneUi.dp(context, value) }
        val diameter = dp(104)
        val signDiameter = dp(70)

        ringBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor("#121212".toColorInt())
            setStroke(dp(5), "#4B5563".toColorInt())
        }
        speedValueView = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
        }
        val mphLabel = TextView(context).apply {
            text = context.getString(R.string.hud_mph)
            setTextColor("#E5E7EB".toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
        }

        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = ringBg
            setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(speedValueView)
            addView(
                mphLabel,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(2) }
            )
        }

        val signBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor("#121212".toColorInt())
            setStroke(dp(3), "#DC2626".toColorInt())
        }
        val signHeader = TextView(context).apply {
            text = context.getString(R.string.hud_speed_limit_label)
            setTextColor("#FCA5A5".toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 2
            includeFontPadding = false
            setLineSpacing(0f, 0.9f)
        }
        limitValueView = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
        }
        limitSignView = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = signBg
            minimumWidth = signDiameter
            minimumHeight = signDiameter
            setPadding(dp(5), dp(4), dp(5), dp(4))
            visibility = View.GONE
            addView(signHeader)
            addView(
                limitValueView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }

        view = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(inner, LinearLayout.LayoutParams(diameter, diameter))
            addView(
                limitSignView,
                LinearLayout.LayoutParams(signDiameter, signDiameter).apply {
                    leftMargin = dp(8)
                }
            )
        }
        render(PhoneHudState())
    }

    fun render(state: PhoneHudState) {
        speedValueView.text = context.getString(
            R.string.hud_speed_value,
            state.speedMph.coerceAtLeast(0)
        )
        val limit = state.speedLimitMph?.takeIf { it > 0 }
        if (limit != null) {
            limitValueView.text = context.getString(R.string.hud_speed_limit_value, limit)
            limitSignView.visibility = View.VISIBLE
        } else {
            limitSignView.visibility = View.GONE
        }
        val speeding = state.speedAlertEnabled && limit != null &&
                state.speedMph > limit + state.speedAlertThresholdMph
        if (speeding) {
            ringBg.setColor("#7F1D1D".toColorInt())
            ringBg.setStroke(PhoneUi.dp(context, 5), "#EF4444".toColorInt())
            speedValueView.setTextColor("#FEF2F2".toColorInt())
        } else {
            ringBg.setColor("#121212".toColorInt())
            ringBg.setStroke(PhoneUi.dp(context, 5), "#4B5563".toColorInt())
            speedValueView.setTextColor(Color.WHITE)
        }
    }
}
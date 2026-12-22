package com.example.razornav.phone

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.toColorInt
import java.util.Locale

/** Shared look and simple view builders for the phone screens. */
object PhoneUi {
    const val COLOR_BG = "#000000"
    const val COLOR_CARD = "#121212"
    const val COLOR_CARD_SELECTED = "#121212"
    const val COLOR_CARD_RAISED = "#1A1A1A"
    const val COLOR_TEXT = "#F8FAFC"
    const val COLOR_MUTED = "#94A3B8"
    const val COLOR_ACCENT = "#60A5FA"
    const val COLOR_BLUE = "#2563EB"
    const val COLOR_BLUE_BRIGHT = "#3B82F6"
    const val COLOR_BLUE_LIGHT = "#60A5FA"
    const val COLOR_STROKE = "#2A2A2A"
    const val COLOR_DANGER = "#EF4444"

    fun dp(context: Context, value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()

    fun roundedBackground(
        context: Context,
        fillHex: String,
        radiusDp: Int,
        strokeHex: String? = null,
        strokeDp: Int = 1
    ): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(context, radiusDp).toFloat()
        setColor(fillHex.toColorInt())
        if (strokeHex != null) setStroke(dp(context, strokeDp), strokeHex.toColorInt())
    }

    /** Dark card with rounded top corners for bottom sheets. */
    fun bottomSheetBackground(context: Context): GradientDrawable = GradientDrawable().apply {
        val radius = dp(context, 24).toFloat()
        cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
        setColor(COLOR_CARD.toColorInt())
        setStroke(dp(context, 1), COLOR_STROKE.toColorInt())
    }

    fun bottomSheetCard(context: Context): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = bottomSheetBackground(context)
            setPadding(dp(context, 16), dp(context, 8), dp(context, 16), dp(context, 16))
        }

    fun handleView(context: Context): View =
        View(context).apply {
            background = roundedBackground(context, "#3A3A3A", 2)
            layoutParams = LinearLayout.LayoutParams(dp(context, 36), dp(context, 4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(context, 4)
                bottomMargin = dp(context, 6)
            }
        }

    fun sectionLabel(context: Context, text: String): TextView =
        TextView(context).apply {
            this.text = text
            setTextColor(COLOR_BLUE_LIGHT.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(0, dp(context, 10), 0, dp(context, 6))
        }

    fun applyChipStyle(view: TextView, selected: Boolean) {
        val context = view.context
        view.background = roundedBackground(
            context,
            if (selected) COLOR_BLUE else COLOR_CARD,
            18,
            if (selected) COLOR_BLUE_LIGHT else COLOR_STROKE
        )
        view.setTextColor(if (selected) "#FFFFFF".toColorInt() else COLOR_TEXT.toColorInt())
    }

    fun applyCircleStyle(view: TextView, selected: Boolean) {
        val context = view.context
        view.background = roundedBackground(
            context,
            if (selected) "#16243D" else COLOR_CARD,
            24,
            if (selected) COLOR_BLUE_LIGHT else COLOR_STROKE
        )
        view.setTextColor(if (selected) COLOR_BLUE_LIGHT.toColorInt() else COLOR_TEXT.toColorInt())
    }

    fun circleButton(
        context: Context,
        label: String,
        selected: Boolean = false,
        sizeDp: Int = 42,
        textSizeSp: Float = 15f
    ): TextView =
        TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
            applyCircleStyle(this, selected)
            layoutParams = LinearLayout.LayoutParams(
                dp(context, sizeDp),
                dp(context, sizeDp)
            )
        }

    fun chipButton(context: Context, label: String, selected: Boolean = false): TextView =
        TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
            setPadding(dp(context, 14), dp(context, 7), dp(context, 14), dp(context, 7))
            applyChipStyle(this, selected)
        }

    fun pillButton(context: Context, label: String, accent: Boolean = false): TextView =
        TextView(context).apply {
            text = label
            setTextColor("#FFFFFF".toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
            setPadding(dp(context, 16), dp(context, 10), dp(context, 16), dp(context, 10))
            background = roundedBackground(
                context,
                if (accent) COLOR_BLUE else COLOR_CARD_RAISED,
                24,
                if (accent) COLOR_BLUE_LIGHT else COLOR_STROKE
            )
        }

    fun rowTitle(context: Context, text: String): TextView =
        TextView(context).apply {
            this.text = text
            setTextColor(COLOR_TEXT.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            maxLines = 1
            includeFontPadding = false
        }

    fun rowSubtitle(context: Context, text: String): TextView =
        TextView(context).apply {
            this.text = text
            setTextColor(COLOR_MUTED.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            maxLines = 1
            includeFontPadding = false
            setPadding(0, dp(context, 2), 0, 0)
        }

    fun listRow(
        context: Context,
        title: String,
        subtitle: String,
        actionLabel: String? = null,
        selected: Boolean = false,
        onAction: (() -> Unit)? = null,
        onClick: (() -> Unit)? = null
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBackground(
                context,
                if (selected) COLOR_CARD_SELECTED else COLOR_CARD,
                14,
                if (selected) COLOR_BLUE_BRIGHT else COLOR_STROKE
            )
            setPadding(dp(context, 14), dp(context, 12), dp(context, 12), dp(context, 12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(context, 8) }
            if (onClick != null) {
                isClickable = true
                setOnClickListener { onClick() }
            }
        }
        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(rowTitle(context, title))
            if (subtitle.isNotBlank()) addView(rowSubtitle(context, subtitle))
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
        }
        row.addView(texts)
        if (actionLabel != null && onAction != null) {
            row.addView(
                pillButton(context, actionLabel).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { leftMargin = dp(context, 8) }
                    setOnClickListener { onAction() }
                }
            )
        }
        return row
    }

    fun formatCoords(latitude: Double, longitude: Double): String =
        String.format(Locale.US, "%.5f, %.5f", latitude, longitude)
}

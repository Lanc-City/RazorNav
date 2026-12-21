package com.example.razornav.map

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.graphics.toColorInt
import androidx.core.view.isVisible
import kotlin.math.roundToInt

class CurrentStreetBannerOverlay(
    private val context: Context
) {

    private var bannerView: TextView? = null
    private var bannerBackground: GradientDrawable? = null
    private var surfaceWidthPx: Int = 0
    private var surfaceHeightPx: Int = 0
    private var visibleArea: Rect? = null
    private var puckScreenX: Float? = null
    private var puckScreenY: Float? = null
    private var active: Boolean = false
    private var streetText: String? = null
    private var isDarkMode: Boolean = true

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()

    fun createView(): View {
        val bg = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor("#E60F172A".toColorInt())
            setStroke(dp(1), "#475569".toColorInt())
        }
        bannerBackground = bg

        val view = TextView(context).apply {
            background = bg
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setPadding(dp(10), dp(4), dp(10), dp(4))
            isVisible = false
        }
        bannerView = view
        return view
    }

    fun updateMetrics(widthPx: Int, heightPx: Int, rect: Rect?) {
        surfaceWidthPx = widthPx
        surfaceHeightPx = heightPx
        visibleArea = rect?.let { Rect(it) }
    }

    fun updatePuckScreenPosition(x: Float?, y: Float?) {
        puckScreenX = x
        puckScreenY = y
    }

    fun setDarkMode(dark: Boolean) {
        isDarkMode = dark
        val bg = bannerBackground ?: return
        if (dark) {
            bg.setColor("#E60F172A".toColorInt())
            bg.setStroke(dp(1), "#475569".toColorInt())
            bannerView?.setTextColor(Color.WHITE)
        } else {
            bg.setColor("#F21E293B".toColorInt())
            bg.setStroke(dp(1), "#64748B".toColorInt())
            bannerView?.setTextColor(Color.WHITE)
        }
    }

    fun updateStreet(active: Boolean, street: String?) {
        val normalized = normalizeStreetName(street)
        this.active = active && !normalized.isNullOrBlank()
        this.streetText = normalized
        val view = bannerView ?: return
        if (this.active) {
            view.text = normalized
            view.isVisible = true
        } else {
            view.isVisible = false
        }
    }

    fun applyPlacement(reservedRightWidthPx: Int = dp(96)) {
        val view = bannerView ?: return
        val lp = view.layoutParams as? FrameLayout.LayoutParams ?: return
        if (!active || streetText.isNullOrBlank() || surfaceWidthPx <= 0 || surfaceHeightPx <= 0) {
            view.isVisible = false
            return
        }

        val maxBadgeWidth = (surfaceWidthPx * 0.42f).toInt().coerceAtLeast(dp(80))
        view.maxWidth = maxBadgeWidth
        view.measure(
            View.MeasureSpec.makeMeasureSpec(maxBadgeWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(surfaceHeightPx, View.MeasureSpec.AT_MOST)
        )
        val badgeW = view.measuredWidth.coerceAtLeast(dp(48))
        val badgeH = view.measuredHeight.coerceAtLeast(dp(22))

        val rect = visibleArea
        val hasRect = rect != null && rect.width() > badgeW && rect.height() > badgeH
        val safeLeft = if (hasRect) rect.left + dp(8) else dp(12)
        val safeTop = if (hasRect) rect.top + dp(8) else dp(12)
        val safeRight = if (hasRect) rect.right - dp(8) else surfaceWidthPx - dp(12)
        val safeBottom = if (hasRect) rect.bottom - dp(8) else surfaceHeightPx - dp(12)

        val anchorX = puckScreenX ?: (surfaceWidthPx * 0.5f)

        val desiredLeft = (anchorX - badgeW * 0.5f).roundToInt()
        val maxAllowedRight = (safeRight - reservedRightWidthPx).coerceAtLeast(safeLeft + badgeW)
        val clampedLeft = desiredLeft.coerceIn(
            safeLeft,
            (maxAllowedRight - badgeW).coerceAtLeast(safeLeft)
        )

        // Anchor street pill at bottom center of safe map viewport (above trip banner),
        // ensuring it never overlaps or buries the navigation puck
        val desiredTop = safeBottom - badgeH - dp(6)
        val clampedTop = desiredTop.coerceIn(
            safeTop,
            (safeBottom - badgeH).coerceAtLeast(safeTop)
        )

        if (
            lp.gravity != (Gravity.TOP or Gravity.START) ||
            lp.leftMargin != clampedLeft ||
            lp.topMargin != clampedTop
        ) {
            lp.gravity = Gravity.TOP or Gravity.START
            lp.leftMargin = clampedLeft
            lp.topMargin = clampedTop
            view.layoutParams = lp
        }
        view.isVisible = true
    }

    fun clear() {
        bannerView = null
        bannerBackground = null
        puckScreenX = null
        puckScreenY = null
        streetText = null
        active = false
    }

    companion object {
        fun normalizeStreetName(raw: String?): String? {
            val cleaned = raw?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
            if (cleaned.isBlank()) return null
            if (cleaned.equals("Unnamed Road", ignoreCase = true) ||
                cleaned.equals("Unnamed Street", ignoreCase = true) ||
                cleaned.equals("Road", ignoreCase = true)
            ) {
                return null
            }
            return cleaned
        }
    }
}

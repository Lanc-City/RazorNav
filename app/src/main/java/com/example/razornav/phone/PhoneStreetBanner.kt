package com.example.razornav.phone

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.example.razornav.map.StreetNameFormatter

/**
 * Phone current street banner. It is the black rounded pill with the street
 * name that sits underneath the puck on the phone map. It updates from the
 * map engine street name and follows the puck screen position. The full
 * screen host passes touches through to the map.
 */
class PhoneStreetBanner(context: Context) {
    val view: FrameLayout = PhonePassThroughFrameLayout(context)

    private val pill: TextView
    private val offsetBelowPuckPx = PhoneUi.dp(context, 48)
    private val edgeMarginPx = PhoneUi.dp(context, 10)
    private var bottomReservePx = edgeMarginPx

    private var anchorX: Float = 0f
    private var anchorY: Float = 0f
    private var hasAnchor: Boolean = false
    private var streetName: String? = null

    init {
        pill = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            maxWidth = (context.resources.displayMetrics.widthPixels * 0.68f).toInt()
            setPadding(
                PhoneUi.dp(context, 13),
                PhoneUi.dp(context, 5),
                PhoneUi.dp(context, 13),
                PhoneUi.dp(context, 5)
            )
            background = PhoneUi.roundedBackground(context, "#000000", 20, "#2A2A2A")
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            )
        }
        view.addView(pill)
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> positionPill() }
    }

    /** Shows the street name, or hides the pill when the name is blank. */
    fun updateStreet(street: String?) {
        val clean = StreetNameFormatter.shortName(street).orEmpty()
        if (clean == streetName) return
        streetName = clean
        if (clean.isBlank()) {
            pill.visibility = View.GONE
            return
        }
        pill.text = clean
        pill.visibility = View.VISIBLE
        pill.post { positionPill() }
    }

    /** Keeps the pill above a bottom area, such as the route HUD bar. */
    fun setBottomReservePx(px: Int) {
        bottomReservePx = px.coerceAtLeast(edgeMarginPx)
        positionPill()
    }

    /** Moves the pill so it stays centered underneath the puck anchor. */
    fun placeAt(x: Float, y: Float) {
        anchorX = x
        anchorY = y
        hasAnchor = true
        positionPill()
    }

    private fun positionPill() {
        if (!hasAnchor || pill.visibility != View.VISIBLE) return
        val hostW = view.width
        val hostH = view.height
        if (hostW <= 0 || hostH <= 0) return
        if (pill.width <= 0 || pill.height <= 0) {
            pill.post { positionPill() }
            return
        }
        val minX = edgeMarginPx.toFloat()
        val maxX = (hostW - pill.width - edgeMarginPx).coerceAtLeast(edgeMarginPx).toFloat()
        val minY = edgeMarginPx.toFloat()
        val maxY = (hostH - pill.height - bottomReservePx).coerceAtLeast(edgeMarginPx).toFloat()
        pill.translationX = (anchorX - pill.width / 2f).coerceIn(minX, maxX)
        pill.translationY = (anchorY + offsetBelowPuckPx).coerceIn(minY, maxY)
    }
}

package com.example.razornav.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import androidx.core.view.isVisible

class TripBannerOverlay(private val displayContext: Context) {

    private var bannerContainer: LinearLayout? = null
    private var summaryView: TextView? = null
    private var etaView: TextView? = null
    private var destinationView: TextView? = null
    private var actionRowContainer: LinearLayout? = null
    private var cancelButtonView: ImageView? = null

    private var isActive: Boolean = false
    private var pendingSummary: String? = null
    private var pendingEta: String? = null
    private var pendingDestination: String? = null
    private var onCancelClick: (() -> Unit)? = null

    private var surfaceWidthPx: Int = 0
    private var surfaceHeightPx: Int = 0
    private var lastVisibleArea: Rect? = null

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            displayContext.resources.displayMetrics
        ).toInt()

    fun setOnCancelListener(listener: (() -> Unit)?) {
        onCancelClick = listener
    }

    fun setOnSecondaryActionListener(listener: (() -> Unit)?) {
        // Secondary quick actions intentionally omitted for now.
    }

    fun createView(): LinearLayout {
        val cardBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(20).toFloat()
            setColor("#F416191E".toColorInt())
            setStroke(dp(1), "#2F3642".toColorInt())
        }

        val actionChipBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor("#26FFFFFF".toColorInt())
        }

        val summaryTv = TextView(displayContext).apply {
            setTextColor("#4ADE80".toColorInt())
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }

        val etaTv = TextView(displayContext).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            includeFontPadding = false
        }

        val destTv = TextView(displayContext).apply {
            setTextColor("#CBD5E1".toColorInt())
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }

        val metaRow = LinearLayout(displayContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                etaTv,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                destTv,
                LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    leftMargin = dp(6)
                }
            )
        }

        val textColumn = LinearLayout(displayContext).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                summaryTv,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                metaRow,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(3)
                }
            )
        }

        val cancelBtn = ImageView(displayContext).apply {
            background = actionChipBg
            setImageBitmap(createCloseBitmap())
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener { onCancelClick?.invoke() }
        }

        val actionRow = LinearLayout(displayContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(cancelBtn, LinearLayout.LayoutParams(dp(34), dp(34)))
        }

        val card = LinearLayout(displayContext).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = false
            isFocusable = false
            isVisible = false
            addView(
                textColumn,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                actionRow,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(10)
                }
            )
        }

        bannerContainer = card
        summaryView = summaryTv
        etaView = etaTv
        destinationView = destTv
        actionRowContainer = actionRow
        cancelButtonView = cancelBtn
        applyState()
        return card
    }

    fun updateTrip(
        active: Boolean,
        etaText: String?,
        summaryText: String?,
        destinationText: String?
    ) {
        val hasContent = !summaryText.isNullOrBlank() || !etaText.isNullOrBlank() || !destinationText.isNullOrBlank()
        isActive = active && hasContent
        pendingEta = etaText
        pendingSummary = summaryText
        pendingDestination = destinationText
        applyState()
    }

    fun updateMetrics(surfaceWidth: Int, surfaceHeight: Int, visibleArea: Rect?) {
        surfaceWidthPx = surfaceWidth
        surfaceHeightPx = surfaceHeight
        lastVisibleArea = visibleArea?.let { Rect(it) }
        applyPlacement()
    }

    fun applyState() {
        val card = bannerContainer ?: return
        val sumTv = summaryView ?: return
        val etaTv = etaView ?: return
        val destTv = destinationView ?: return

        if (!isActive) {
            card.isVisible = false
            return
        }

        val summary = pendingSummary.orEmpty()
        sumTv.text = summary
        sumTv.isVisible = summary.isNotBlank()

        val eta = pendingEta.orEmpty()
        etaTv.text = eta
        etaTv.isVisible = eta.isNotBlank()

        val dest = pendingDestination.orEmpty()
        destTv.text = if (eta.isNotBlank() && dest.isNotBlank()) "• $dest" else dest
        destTv.isVisible = dest.isNotBlank()

        card.isVisible = sumTv.isVisible || etaTv.isVisible || destTv.isVisible
        applyPlacement()
    }

    fun applyPlacement(reservedRightWidthPx: Int = dp(68)) {
        val card = bannerContainer ?: return
        if (!card.isVisible) return
        val lp = card.layoutParams as? FrameLayout.LayoutParams ?: return
        if (surfaceWidthPx <= 0 || surfaceHeightPx <= 0) return

        val rect = lastVisibleArea
        val hasValidRect = rect != null && rect.width() > dp(64) && rect.height() > dp(32)
        val isLandscape = surfaceWidthPx >= surfaceHeightPx

        val safeLeft = if (hasValidRect) rect.left else 0
        val safeTop = if (hasValidRect) rect.top else dp(12)
        val safeRight = if (hasValidRect) rect.right else surfaceWidthPx
        val safeBottom = if (hasValidRect) rect.bottom else surfaceHeightPx
        val visibleWidth = if (hasValidRect) rect.width() else surfaceWidthPx

        val targetLeft = if (hasValidRect) {
            safeLeft + dp(12)
        } else if (isLandscape) {
            dp(96)
        } else {
            dp(16)
        }

        val showActionRow = visibleWidth >= dp(170)
        actionRowContainer?.isVisible = showActionRow

        val maxBannerRight = (safeRight - reservedRightWidthPx)
            .coerceAtLeast(targetLeft + dp(165))
        val desiredMaxWidth = (surfaceWidthPx * 0.86f).toInt().coerceAtLeast(dp(165))
        val maxAvailableWidth = (maxBannerRight - targetLeft)
            .coerceIn(dp(160), desiredMaxWidth)

        card.measure(
            View.MeasureSpec.makeMeasureSpec(maxAvailableWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(surfaceHeightPx, View.MeasureSpec.AT_MOST)
        )
        val bannerW = card.measuredWidth.coerceAtLeast(dp(160))
        val bannerH = card.measuredHeight.coerceAtLeast(dp(44))

        val clampedLeft = targetLeft
            .coerceAtLeast(safeLeft + dp(8))
            .coerceAtMost((maxBannerRight - bannerW).coerceAtLeast(safeLeft + dp(8)))
        val targetTop = (safeBottom - dp(24) - bannerH)
            .coerceAtLeast(safeTop + dp(10))
            .coerceAtMost((surfaceHeightPx - bannerH - dp(20)).coerceAtLeast(safeTop + dp(10)))

        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = clampedLeft
        lp.topMargin = targetTop
        lp.rightMargin = 0
        lp.bottomMargin = 0
        card.layoutParams = lp
    }

    fun handleSurfaceClick(x: Float, y: Float): Boolean {
        val card = bannerContainer ?: return false
        if (!isActive || !card.isVisible) return false

        val hitSlop = dp(10)
        val actionRow = actionRowContainer
        if (actionRow != null && actionRow.isVisible) {
            val rowLeft = card.left + actionRow.left
            val rowTop = card.top + actionRow.top
            val cancelBtn = cancelButtonView
            if (cancelBtn != null && cancelBtn.isVisible) {
                val cLeft = rowLeft + cancelBtn.left - hitSlop
                val cTop = rowTop + cancelBtn.top - hitSlop
                val cRight = rowLeft + cancelBtn.right + hitSlop
                val cBottom = rowTop + cancelBtn.bottom + hitSlop
                if (x >= cLeft && x <= cRight && y >= cTop && y <= cBottom) {
                    onCancelClick?.invoke()
                    return true
                }
            }
        }
        return false
    }

    fun clear() {
        bannerContainer = null
        summaryView = null
        etaView = null
        destinationView = null
        actionRowContainer = null
        cancelButtonView = null
        isActive = false
        pendingSummary = null
        pendingEta = null
        pendingDestination = null
        onCancelClick = null
        lastVisibleArea = null
    }

    private fun createCloseBitmap(): Bitmap {
        val size = 48
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 5f
            strokeCap = Paint.Cap.ROUND
        }
        val inset = 13f
        canvas.drawLine(inset, inset, size - inset, size - inset, paint)
        canvas.drawLine(size - inset, inset, inset, size - inset, paint)
        return bitmap
    }
}
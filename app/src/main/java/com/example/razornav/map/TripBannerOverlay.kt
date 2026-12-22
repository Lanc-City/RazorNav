@file:Suppress("SpellCheckingInspection")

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

class TripBannerOverlay(
    private val displayContext: Context,
    private val phoneTheme: Boolean = false
) {

    private enum class SizeTier {
        COMPACT_PILL,
        MEDIUM_CARD,
        FULL_CARD
    }

    private var bannerContainer: LinearLayout? = null
    private var summaryView: TextView? = null
    private var etaView: TextView? = null
    private var actionRowContainer: LinearLayout? = null
    private var cancelButtonView: ImageView? = null

    private var isActive: Boolean = false
    private var pendingSummary: String? = null
    private var pendingEta: String? = null
    private var pendingDestination: String? = null
    private var onCancelClick: (() -> Unit)? = null
    private var onSecondaryActionClick: (() -> Unit)? = null

    private var surfaceWidthPx: Int = 0
    private var surfaceHeightPx: Int = 0
    private var lastVisibleArea: Rect? = null
    private var lastReservedRightWidthPx: Int = -1
    private var activeTier: SizeTier = SizeTier.MEDIUM_CARD
    private var closeBitmap: Bitmap? = null

    private fun dp(value: Float): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            displayContext.resources.displayMetrics
        ).toInt()

    private fun dp(value: Int): Int = dp(value.toFloat())

    fun setOnCancelListener(listener: (() -> Unit)?) {
        onCancelClick = listener
        val clickable = listener != null
        cancelButtonView?.apply {
            isClickable = clickable
            isFocusable = clickable
            setOnClickListener(if (clickable) View.OnClickListener { onCancelClick?.invoke() } else null)
        }
    }

    fun setOnSecondaryActionListener(listener: (() -> Unit)?) {
        onSecondaryActionClick = listener
        val clickable = listener != null
        bannerContainer?.apply {
            isClickable = clickable
            isFocusable = clickable
            setOnClickListener(if (clickable) View.OnClickListener { onSecondaryActionClick?.invoke() } else null)
        }
    }

    fun createView(): LinearLayout {
        val closeIcon = closeBitmap ?: createCloseBitmap().also { closeBitmap = it }

        val summaryTv = TextView(displayContext).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }

        val etaTv = TextView(displayContext).apply {
            setTextColor("#E6E8EB".toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }

        val textColumn = LinearLayout(displayContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                summaryTv,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                etaTv,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(2)
                }
            )
        }

        val cancelBtn = ImageView(displayContext).apply {
            setImageBitmap(closeIcon)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(6), dp(6), dp(6), dp(6))
            contentDescription = "Cancel route"
        }

        val actionRow = LinearLayout(displayContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(cancelBtn, LinearLayout.LayoutParams(dp(32), dp(32)))
        }

        val card = LinearLayout(displayContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isVisible = false
            addView(
                actionRow,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    rightMargin = dp(12)
                }
            )
            addView(
                textColumn,
                LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            )
        }

        bannerContainer = card
        summaryView = summaryTv
        etaView = etaTv
        actionRowContainer = actionRow
        cancelButtonView = cancelBtn

        applyTheme()
        applyTierStyle(SizeTier.MEDIUM_CARD)
        setOnCancelListener(onCancelClick)
        setOnSecondaryActionListener(onSecondaryActionClick)
        applyState()
        return card
    }

    private fun applyTheme() {
        val card = bannerContainer ?: return
        val closeBtn = cancelButtonView
        val sumTv = summaryView
        val etaTv = etaView

        val cardFill = (if (phoneTheme) "#F2121212" else "#E61C1E21").toColorInt()
        val cardStroke = (if (phoneTheme) "#3B82F6" else "#33FFFFFF").toColorInt()
        val closeFill = (if (phoneTheme) "#2563EB" else "#262A30").toColorInt()
        val metaColor = (if (phoneTheme) "#60A5FA" else "#E6E8EB").toColorInt()

        card.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(28).toFloat()
            setColor(cardFill)
            setStroke(dp(1), cardStroke)
        }

        closeBtn?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(closeFill)
        }

        sumTv?.setTextColor(Color.WHITE)
        etaTv?.setTextColor(metaColor)
    }

    private fun applyTierStyle(tier: SizeTier) {
        val card = bannerContainer ?: return
        val sumTv = summaryView ?: return
        val etaTv = etaView ?: return
        val actionRow = actionRowContainer ?: return
        val cancelBtn = cancelButtonView ?: return

        activeTier = tier
        when (tier) {
            SizeTier.FULL_CARD -> {
                card.minimumHeight = dp(64)
                card.setPadding(dp(16), dp(14), dp(22), dp(14))
                actionRow.isVisible = true
                val btnLp = cancelBtn.layoutParams as? LinearLayout.LayoutParams
                if (btnLp != null) {
                    btnLp.width = dp(36)
                    btnLp.height = dp(36)
                    cancelBtn.layoutParams = btnLp
                }
                val rowLp = actionRow.layoutParams as? LinearLayout.LayoutParams
                if (rowLp != null) {
                    rowLp.rightMargin = dp(14)
                    actionRow.layoutParams = rowLp
                }
                sumTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                etaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            }

            SizeTier.MEDIUM_CARD -> {
                card.minimumHeight = dp(56)
                card.setPadding(dp(14), dp(12), dp(18), dp(12))
                actionRow.isVisible = true
                val btnLp = cancelBtn.layoutParams as? LinearLayout.LayoutParams
                if (btnLp != null) {
                    btnLp.width = dp(32)
                    btnLp.height = dp(32)
                    cancelBtn.layoutParams = btnLp
                }
                val rowLp = actionRow.layoutParams as? LinearLayout.LayoutParams
                if (rowLp != null) {
                    rowLp.rightMargin = dp(12)
                    actionRow.layoutParams = rowLp
                }
                sumTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                etaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            }

            SizeTier.COMPACT_PILL -> {
                card.minimumHeight = dp(40)
                card.setPadding(dp(14), dp(8), dp(14), dp(8))
                actionRow.isVisible = false
                sumTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                etaTv.isVisible = false
            }
        }
    }

    private fun resolveSizeTier(visibleWidthPx: Int, reservedRightWidthPx: Int): SizeTier {
        if (surfaceWidthPx <= 0 || visibleWidthPx <= 0) return SizeTier.MEDIUM_CARD
        val usableWidth = visibleWidthPx - reservedRightWidthPx
        val isCompactPane = visibleWidthPx < (surfaceWidthPx * 0.48f).toInt() || usableWidth < dp(235)
        if (isCompactPane) return SizeTier.COMPACT_PILL
        val isFullPane = visibleWidthPx >= (surfaceWidthPx * 0.78f).toInt() && visibleWidthPx >= dp(460)
        return if (isFullPane) SizeTier.FULL_CARD else SizeTier.MEDIUM_CARD
    }

    fun updateTrip(
        active: Boolean,
        etaText: String?,
        summaryText: String?,
        destinationText: String?
    ) {
        val cleanSummary = summaryText?.trim()?.takeIf { it.isNotBlank() }
        val cleanEta = etaText?.trim()?.takeIf { it.isNotBlank() }
        val cleanDest = destinationText?.trim()?.takeIf { it.isNotBlank() }

        val hasContent = cleanSummary != null || cleanEta != null || cleanDest != null
        isActive = active && hasContent
        pendingSummary = cleanSummary
        pendingEta = cleanEta
        pendingDestination = cleanDest
        applyState()
    }

    fun updateMetrics(surfaceWidth: Int, surfaceHeight: Int, visibleArea: Rect?) {
        surfaceWidthPx = surfaceWidth
        surfaceHeightPx = surfaceHeight
        lastVisibleArea = visibleArea?.let { Rect(it) }
        val reserved = if (lastReservedRightWidthPx >= 0) lastReservedRightWidthPx else dp(72)
        applyPlacement(reserved)
    }

    fun applyState() {
        val card = bannerContainer ?: return
        val sumTv = summaryView ?: return
        val etaTv = etaView ?: return

        if (!isActive) {
            card.isVisible = false
            return
        }

        val summary = pendingSummary.orEmpty()
        val eta = pendingEta.orEmpty()
        val dest = pendingDestination.orEmpty()

        val primaryText = if (activeTier == SizeTier.COMPACT_PILL) {
            when {
                summary.isNotBlank() && eta.isNotBlank() -> "$summary • $eta"
                summary.isNotBlank() -> summary
                else -> eta
            }
        } else {
            summary.ifBlank { eta }
        }
        sumTv.text = primaryText
        sumTv.isVisible = primaryText.isNotBlank()

        val secondLine = when {
            eta.isNotBlank() && dest.isNotBlank() -> "$eta • $dest"
            eta.isNotBlank() -> eta
            dest.isNotBlank() && summary.isNotBlank() -> dest
            else -> ""
        }
        etaTv.text = secondLine
        etaTv.isVisible = activeTier != SizeTier.COMPACT_PILL && secondLine.isNotBlank()

        card.isVisible = sumTv.isVisible || etaTv.isVisible
        val reserved = if (lastReservedRightWidthPx >= 0) lastReservedRightWidthPx else dp(72)
        applyPlacement(reserved)
    }

    fun applyPlacement(reservedRightWidthPx: Int = dp(72)) {
        lastReservedRightWidthPx = reservedRightWidthPx
        val card = bannerContainer ?: return
        val sumTv = summaryView ?: return
        val etaTv = etaView ?: return
        if (!isActive) {
            card.isVisible = false
            return
        }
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

        val targetTier = resolveSizeTier(visibleWidth, reservedRightWidthPx)
        if (targetTier != activeTier) {
            applyTierStyle(targetTier)
        }

        val summary = pendingSummary.orEmpty()
        val eta = pendingEta.orEmpty()
        val dest = pendingDestination.orEmpty()

        val primaryText = if (activeTier == SizeTier.COMPACT_PILL) {
            when {
                summary.isNotBlank() && eta.isNotBlank() -> "$summary • $eta"
                summary.isNotBlank() -> summary
                else -> eta
            }
        } else {
            summary.ifBlank { eta }
        }
        sumTv.text = primaryText
        sumTv.isVisible = primaryText.isNotBlank()

        val secondLine = when {
            eta.isNotBlank() && dest.isNotBlank() -> "$eta • $dest"
            eta.isNotBlank() -> eta
            dest.isNotBlank() && summary.isNotBlank() -> dest
            else -> ""
        }
        etaTv.text = secondLine
        etaTv.isVisible = activeTier != SizeTier.COMPACT_PILL && secondLine.isNotBlank()

        card.isVisible = sumTv.isVisible || etaTv.isVisible
        if (!card.isVisible) return

        val extraInset = if (hasValidRect && rect.left > dp(180)) dp(16) else dp(12)
        val targetLeft = if (hasValidRect) {
            safeLeft + extraInset
        } else if (isLandscape) {
            dp(96)
        } else {
            dp(16)
        }

        val minBannerWidth = when (activeTier) {
            SizeTier.FULL_CARD -> dp(240)
            SizeTier.MEDIUM_CARD -> dp(180)
            SizeTier.COMPACT_PILL -> dp(120)
        }
        val maxBannerRight = (safeRight - reservedRightWidthPx)
            .coerceAtLeast(targetLeft + minBannerWidth)
        val maxAvailableWidth = (maxBannerRight - targetLeft)
            .coerceIn(minBannerWidth, (visibleWidth * 0.88f).toInt().coerceAtLeast(minBannerWidth))
        val minBannerHeight = when (activeTier) {
            SizeTier.FULL_CARD -> dp(64)
            SizeTier.MEDIUM_CARD -> dp(56)
            SizeTier.COMPACT_PILL -> dp(40)
        }
        val maxBannerHeight = when (activeTier) {
            SizeTier.FULL_CARD -> dp(74)
            SizeTier.MEDIUM_CARD -> dp(64)
            SizeTier.COMPACT_PILL -> dp(46)
        }

        card.measure(
            View.MeasureSpec.makeMeasureSpec(maxAvailableWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(maxBannerHeight, View.MeasureSpec.AT_MOST)
        )
        val bannerW = card.measuredWidth.coerceAtLeast(minBannerWidth)
        val bannerH = card.measuredHeight.coerceIn(minBannerHeight, maxBannerHeight)

        val clampedLeft = targetLeft
            .coerceAtLeast(safeLeft + dp(10))
            .coerceAtMost((maxBannerRight - bannerW).coerceAtLeast(safeLeft + dp(10)))
        val targetTop = (safeBottom - dp(18) - bannerH)
            .coerceAtLeast(safeTop + dp(10))
            .coerceAtMost((surfaceHeightPx - bannerH - dp(14)).coerceAtLeast(safeTop + dp(10)))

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

        if (onSecondaryActionClick != null) {
            val cardRect = Rect()
            if (card.getGlobalVisibleRect(cardRect) && cardRect.contains(x.toInt(), y.toInt())) {
                onSecondaryActionClick?.invoke()
                return true
            }
        }
        return false
    }

    fun clear() {
        bannerContainer = null
        summaryView = null
        etaView = null
        actionRowContainer = null
        cancelButtonView = null
        isActive = false
        pendingSummary = null
        pendingEta = null
        pendingDestination = null
        onCancelClick = null
        onSecondaryActionClick = null
        lastVisibleArea = null
        lastReservedRightWidthPx = -1
        activeTier = SizeTier.MEDIUM_CARD
        closeBitmap?.let { if (!it.isRecycled) it.recycle() }
        closeBitmap = null
    }

    private fun createCloseBitmap(): Bitmap {
        val size = 48
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 4.5f
            strokeCap = Paint.Cap.ROUND
        }
        val inset = 14f
        canvas.drawLine(inset, inset, size - inset, size - inset, paint)
        canvas.drawLine(size - inset, inset, inset, size - inset, paint)
        return bitmap
    }
}
@file:Suppress("SpellCheckingInspection")

package com.example.razornav.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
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
import androidx.car.app.navigation.model.Maneuver
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import androidx.core.view.isVisible

class TurnBannerOverlay(
    private val displayContext: Context,
    private val phoneTheme: Boolean = false
) {

    private enum class SizeTier {
        COMPACT_PILL,
        MEDIUM_CARD,
        FULL_CARD
    }

    private var overlayRoot: FrameLayout? = null
    private var standardCard: LinearLayout? = null
    private var compactPill: LinearLayout? = null

    private var standardIconView: ImageView? = null
    private var distanceView: TextView? = null
    private var instructionView: TextView? = null
    private var secondaryView: TextView? = null

    private var compactIconView: ImageView? = null
    private var compactTextView: TextView? = null

    private var isActive: Boolean = false
    private var pendingInstruction: String? = null
    private var pendingDistanceText: String? = null
    private var pendingSecondaryText: String? = null
    private var pendingManeuverType: Int = Maneuver.TYPE_STRAIGHT

    private var surfaceWidthPx: Int = 0
    private var surfaceHeightPx: Int = 0
    private var lastVisibleArea: Rect? = null
    private var activeTier: SizeTier = SizeTier.MEDIUM_CARD
    private var onBannerClickListener: (() -> Unit)? = null

    private val bitmapCache = HashMap<Int, Bitmap>()

    private fun dp(value: Float): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            displayContext.resources.displayMetrics
        ).toInt()

    private fun dp(value: Int): Int = dp(value.toFloat())

    fun setOnBannerClickListener(listener: (() -> Unit)?) {
        onBannerClickListener = listener
        val clickable = listener != null
        standardCard?.apply {
            isClickable = clickable
            isFocusable = clickable
            setOnClickListener(if (clickable) View.OnClickListener { onBannerClickListener?.invoke() } else null)
        }
        compactPill?.apply {
            isClickable = clickable
            isFocusable = clickable
            setOnClickListener(if (clickable) View.OnClickListener { onBannerClickListener?.invoke() } else null)
        }
    }

    fun createView(): FrameLayout {
        val wrapper = FrameLayout(displayContext).apply {
            isVisible = false
            clipChildren = false
            clipToPadding = false
        }

        val stdIcon = ImageView(displayContext).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val distText = TextView(displayContext).apply {
            setTextColor(Color.WHITE)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        val instrText = TextView(displayContext).apply {
            setTextColor(Color.WHITE)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        val secText = TextView(displayContext).apply {
            setTextColor("#E6E8EB".toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            isVisible = false
        }

        val headerRow = LinearLayout(displayContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                stdIcon,
                LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                    rightMargin = dp(10)
                }
            )
            addView(
                distText,
                LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            )
        }

        val stdCard = LinearLayout(displayContext).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                headerRow,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                instrText,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(3)
                }
            )
            addView(
                secText,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(2)
                }
            )
        }

        val cmpIcon = ImageView(displayContext).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val cmpText = TextView(displayContext).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        val cmpPill = LinearLayout(displayContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(40)
            setPadding(dp(11), dp(7), dp(14), dp(7))
            isVisible = false
            addView(
                cmpIcon,
                LinearLayout.LayoutParams(dp(17), dp(17)).apply {
                    rightMargin = dp(6)
                }
            )
            addView(
                cmpText,
                LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            )
        }

        wrapper.addView(
            stdCard,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )
        wrapper.addView(
            cmpPill,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )

        overlayRoot = wrapper
        standardCard = stdCard
        compactPill = cmpPill
        standardIconView = stdIcon
        distanceView = distText
        instructionView = instrText
        secondaryView = secText
        compactIconView = cmpIcon
        compactTextView = cmpText

        applyTheme()
        applyStandardTierStyle(SizeTier.MEDIUM_CARD)
        setOnBannerClickListener(onBannerClickListener)
        applyState()
        return wrapper
    }

    private fun applyTheme() {
        val fillColor = (if (phoneTheme) "#F2121212" else "#E61C1E21").toColorInt()
        val strokeColor = (if (phoneTheme) "#3B82F6" else "#33FFFFFF").toColorInt()
        distanceView?.setTextColor(if (phoneTheme) "#60A5FA".toColorInt() else Color.WHITE)
        secondaryView?.setTextColor(
            if (phoneTheme) "#60A5FA".toColorInt() else "#E6E8EB".toColorInt()
        )

        standardCard?.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(24).toFloat()
            setColor(fillColor)
            setStroke(dp(1), strokeColor)
        }

        compactPill?.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(20).toFloat()
            setColor(fillColor)
            setStroke(dp(1), strokeColor)
        }
    }

    private fun applyStandardTierStyle(tier: SizeTier) {
        val stdCard = standardCard ?: return
        val stdIcon = standardIconView ?: return
        val distView = distanceView ?: return
        val instrView = instructionView ?: return

        when (tier) {
            SizeTier.FULL_CARD -> {
                stdCard.minimumHeight = dp(64)
                stdCard.setPadding(dp(18), dp(13), dp(22), dp(13))
                val iconLp = stdIcon.layoutParams as? LinearLayout.LayoutParams
                if (iconLp != null) {
                    iconLp.width = dp(28)
                    iconLp.height = dp(28)
                    iconLp.rightMargin = dp(12)
                    stdIcon.layoutParams = iconLp
                }
                distView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23f)
                instrView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f)
            }

            SizeTier.MEDIUM_CARD -> {
                stdCard.minimumHeight = dp(56)
                stdCard.setPadding(dp(14), dp(11), dp(18), dp(11))
                val iconLp = stdIcon.layoutParams as? LinearLayout.LayoutParams
                if (iconLp != null) {
                    iconLp.width = dp(24)
                    iconLp.height = dp(24)
                    iconLp.rightMargin = dp(10)
                    stdIcon.layoutParams = iconLp
                }
                distView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                instrView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            }

            SizeTier.COMPACT_PILL -> {
                stdCard.minimumHeight = dp(48)
                stdCard.setPadding(dp(12), dp(8), dp(14), dp(8))
            }
        }
    }

    private fun resolveSizeTier(visibleWidthPx: Int): SizeTier {
        if (surfaceWidthPx <= 0 || visibleWidthPx <= 0) return SizeTier.MEDIUM_CARD
        val isFullPane = visibleWidthPx >= (surfaceWidthPx * 0.78f).toInt() && visibleWidthPx >= dp(460)
        if (isFullPane) return SizeTier.FULL_CARD
        val isCompactPane = visibleWidthPx < (surfaceWidthPx * 0.48f).toInt() || visibleWidthPx < dp(245)
        return if (isCompactPane) SizeTier.COMPACT_PILL else SizeTier.MEDIUM_CARD
    }

    fun updateGuidance(
        active: Boolean,
        instruction: String?,
        distanceText: String?,
        maneuverType: Int = Maneuver.TYPE_STRAIGHT,
        secondaryText: String? = null
    ) {
        val cleanInstr = instruction?.trim()?.takeIf { it.isNotBlank() }
        val cleanDist = distanceText?.trim()?.takeIf { it.isNotBlank() }
        val cleanSec = secondaryText?.trim()?.takeIf { it.isNotBlank() }

        isActive = active && (cleanInstr != null || cleanDist != null)
        pendingInstruction = cleanInstr
        pendingDistanceText = cleanDist
        pendingSecondaryText = cleanSec
        pendingManeuverType = maneuverType
        applyState()
    }

    fun updateMetrics(surfaceWidth: Int, surfaceHeight: Int, visibleArea: Rect?) {
        surfaceWidthPx = surfaceWidth
        surfaceHeightPx = surfaceHeight
        lastVisibleArea = visibleArea?.let { Rect(it) }
        applyState()
    }

    fun applyState() {
        val wrapper = overlayRoot ?: return
        val stdCard = standardCard ?: return
        val cmpPill = compactPill ?: return
        val distView = distanceView ?: return
        val instrView = instructionView ?: return
        val secView = secondaryView ?: return
        val stdIcon = standardIconView ?: return
        val cmpIcon = compactIconView ?: return
        val cmpText = compactTextView ?: return

        if (!isActive) {
            wrapper.isVisible = false
            return
        }

        val dist = pendingDistanceText.orEmpty()
        val instr = pendingInstruction.orEmpty()
        val sec = pendingSecondaryText.orEmpty()
        val maneuverBitmap = getCachedManeuverBitmap(pendingManeuverType)

        val rect = lastVisibleArea
        val hasValidRect = rect != null && rect.width() > dp(80) && rect.height() > dp(60)
        val visibleWidth = if (hasValidRect) rect.width() else surfaceWidthPx
        val tier = resolveSizeTier(visibleWidth)
        activeTier = tier

        if (tier == SizeTier.COMPACT_PILL) {
            stdCard.isVisible = false
            cmpPill.isVisible = true
            cmpIcon.setImageBitmap(maneuverBitmap)

            val combined = when {
                dist.isNotBlank() && instr.isNotBlank() -> "$dist • $instr"
                dist.isNotBlank() -> dist
                else -> instr
            }
            cmpText.text = combined
            cmpText.isVisible = combined.isNotBlank()
            wrapper.isVisible = cmpText.isVisible
        } else {
            cmpPill.isVisible = false
            stdCard.isVisible = true
            applyStandardTierStyle(tier)
            stdIcon.setImageBitmap(maneuverBitmap)

            distView.text = dist
            distView.isVisible = dist.isNotBlank()

            instrView.text = instr
            instrView.isVisible = instr.isNotBlank()

            secView.text = sec
            secView.isVisible = sec.isNotBlank() && (!hasValidRect || rect.height() >= dp(230))

            wrapper.isVisible = distView.isVisible || instrView.isVisible
        }

        applyPlacement()
    }

    fun applyPlacement() {
        val wrapper = overlayRoot ?: return
        if (!wrapper.isVisible || surfaceWidthPx <= 0 || surfaceHeightPx <= 0) return
        val lp = wrapper.layoutParams as? FrameLayout.LayoutParams ?: return

        val rect = lastVisibleArea
        val hasValidRect = rect != null && rect.width() > dp(80) && rect.height() > dp(60)
        val safeLeft = if (hasValidRect) rect.left else dp(8)
        val effectiveTop = if (hasValidRect) minOf(rect.top, dp(12)) else dp(2)
        val safeRight = if (hasValidRect) rect.right else surfaceWidthPx

        val targetLeft = (safeLeft + dp(12))
            .coerceAtLeast(dp(8))
            .coerceAtMost((surfaceWidthPx - dp(120)).coerceAtLeast(dp(8)))

        val widthFraction = when (activeTier) {
            SizeTier.FULL_CARD -> 0.56f
            SizeTier.MEDIUM_CARD -> 0.68f
            SizeTier.COMPACT_PILL -> 0.90f
        }
        val maxAllowedWidth = (safeRight - targetLeft - dp(14))
            .coerceIn(dp(110), (surfaceWidthPx * widthFraction).toInt().coerceAtLeast(dp(110)))

        wrapper.measure(
            View.MeasureSpec.makeMeasureSpec(maxAllowedWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(surfaceHeightPx, View.MeasureSpec.AT_MOST)
        )
        val measuredW = wrapper.measuredWidth.coerceAtLeast(dp(110))
        val measuredH = wrapper.measuredHeight.coerceAtLeast(
            when (activeTier) {
                SizeTier.FULL_CARD -> dp(64)
                SizeTier.MEDIUM_CARD -> dp(56)
                SizeTier.COMPACT_PILL -> dp(40)
            }
        )

        val clampedLeft = targetLeft.coerceAtMost((safeRight - measuredW - dp(8)).coerceAtLeast(dp(8)))
        val targetTop = (effectiveTop + dp(6))
            .coerceAtLeast(dp(4))
            .coerceAtMost((surfaceHeightPx - measuredH - dp(4)).coerceAtLeast(dp(4)))

        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = clampedLeft
        lp.topMargin = targetTop
        lp.rightMargin = 0
        lp.bottomMargin = 0
        wrapper.layoutParams = lp
    }

    fun clear() {
        overlayRoot = null
        standardCard = null
        compactPill = null
        standardIconView = null
        distanceView = null
        instructionView = null
        secondaryView = null
        compactIconView = null
        compactTextView = null
        isActive = false
        pendingInstruction = null
        pendingDistanceText = null
        pendingSecondaryText = null
        pendingManeuverType = Maneuver.TYPE_STRAIGHT
        lastVisibleArea = null
        activeTier = SizeTier.MEDIUM_CARD
        bitmapCache.values.forEach { if (!it.isRecycled) it.recycle() }
        bitmapCache.clear()
    }

    private fun getCachedManeuverBitmap(maneuverType: Int): Bitmap =
        bitmapCache.getOrPut(maneuverType) { createManeuverBitmap(maneuverType) }

    private fun createManeuverBitmap(maneuverType: Int): Bitmap {
        val size = 72
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 8.5f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val cx = size / 2f
        val cy = size / 2f
        val path = Path()

        when (maneuverType) {
            Maneuver.TYPE_TURN_NORMAL_LEFT,
            Maneuver.TYPE_TURN_SHARP_LEFT,
            Maneuver.TYPE_TURN_SLIGHT_LEFT -> {
                path.moveTo(cx + 12f, cy + 18f)
                path.lineTo(cx + 12f, cy - 4f)
                path.lineTo(cx - 16f, cy - 4f)
                canvas.drawPath(path, paint)
                canvas.drawLine(cx - 16f, cy - 4f, cx - 7f, cy - 13f, paint)
                canvas.drawLine(cx - 16f, cy - 4f, cx - 7f, cy + 5f, paint)
            }

            Maneuver.TYPE_U_TURN_LEFT -> {
                path.moveTo(cx + 14f, cy + 20f)
                path.lineTo(cx + 14f, cy - 6f)
                path.quadTo(cx + 14f, cy - 20f, cx, cy - 20f)
                path.quadTo(cx - 14f, cy - 20f, cx - 14f, cy - 6f)
                path.lineTo(cx - 14f, cy + 12f)
                canvas.drawPath(path, paint)
                canvas.drawLine(cx - 14f, cy + 12f, cx - 22f, cy + 3f, paint)
                canvas.drawLine(cx - 14f, cy + 12f, cx - 6f, cy + 3f, paint)
            }

            Maneuver.TYPE_TURN_NORMAL_RIGHT,
            Maneuver.TYPE_TURN_SHARP_RIGHT,
            Maneuver.TYPE_TURN_SLIGHT_RIGHT,
            Maneuver.TYPE_OFF_RAMP_NORMAL_RIGHT -> {
                path.moveTo(cx - 12f, cy + 18f)
                path.lineTo(cx - 12f, cy - 4f)
                path.lineTo(cx + 16f, cy - 4f)
                canvas.drawPath(path, paint)
                canvas.drawLine(cx + 16f, cy - 4f, cx + 7f, cy - 13f, paint)
                canvas.drawLine(cx + 16f, cy - 4f, cx + 7f, cy + 5f, paint)
            }

            Maneuver.TYPE_DESTINATION -> {
                canvas.drawCircle(cx, cy - 6f, 12f, paint)
                canvas.drawLine(cx, cy + 6f, cx, cy + 20f, paint)
            }

            else -> {
                path.moveTo(cx, cy + 18f)
                path.lineTo(cx, cy - 18f)
                canvas.drawPath(path, paint)
                canvas.drawLine(cx, cy - 18f, cx - 10f, cy - 8f, paint)
                canvas.drawLine(cx, cy - 18f, cx + 10f, cy - 8f, paint)
            }
        }
        return bitmap
    }
}
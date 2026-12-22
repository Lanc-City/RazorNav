@file:Suppress("SpellCheckingInspection")

package com.example.razornav.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ImageSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.car.app.navigation.model.Maneuver
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import androidx.core.view.isVisible
import com.example.razornav.routing.LaneArrow
import com.example.razornav.routing.LaneGuideline
import com.example.razornav.routing.LaneUse
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Map turn-by-turn banner. The top tier is a teal primary maneuver card with
 * the arrow, distance, optional exit pill, instruction, and lane strip. A
 * darker attached tab below it shows the next maneuver as "Then [arrow] ...".
 */
class TurnBannerOverlay(
    private val displayContext: Context,
    private val phoneTheme: Boolean = false
) {

    private enum class SizeTier {
        COMPACT_PILL,
        MEDIUM_CARD,
        FULL_CARD
    }

    private inner class BannerRoot(context: Context) : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val maxWidth = MeasureSpec.getSize(widthMeasureSpec)
            val maxHeight = MeasureSpec.getSize(heightMeasureSpec)
            val primary = when {
                compactPill?.isVisible == true -> compactPill
                standardCard?.isVisible == true -> standardCard
                else -> null
            }
            var primaryW = 0
            var primaryH = 0
            if (primary != null) {
                primary.measure(
                    MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.AT_MOST),
                    MeasureSpec.makeMeasureSpec(maxHeight.coerceAtLeast(0), MeasureSpec.AT_MOST)
                )
                primaryW = primary.measuredWidth
                primaryH = primary.measuredHeight
            }
            val tab = thenTab
            if (tab != null && tab.isVisible) {
                val capWidth = if (primaryW > 0) minOf(maxWidth, primaryW) else maxWidth
                tab.measure(
                    MeasureSpec.makeMeasureSpec(capWidth, MeasureSpec.AT_MOST),
                    MeasureSpec.makeMeasureSpec(maxHeight.coerceAtLeast(0), MeasureSpec.AT_MOST)
                )
            }
            val tabW = if (tab != null && tab.isVisible) tab.measuredWidth else 0
            val tabH = if (tab != null && tab.isVisible) tab.measuredHeight else 0
            setMeasuredDimension(
                resolveSize(maxOf(primaryW, tabW), widthMeasureSpec),
                resolveSize(primaryH + tabH, heightMeasureSpec)
            )
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            val primary = when {
                compactPill?.isVisible == true -> compactPill
                standardCard?.isVisible == true -> standardCard
                else -> null
            }
            val primaryH = primary?.measuredHeight ?: 0
            primary?.layout(0, 0, primary.measuredWidth, primaryH)
            val tab = thenTab
            if (tab != null && tab.isVisible) {
                tab.layout(0, primaryH, tab.measuredWidth, primaryH + tab.measuredHeight)
            }
        }
    }

    private var overlayRoot: FrameLayout? = null
    private var standardCard: LinearLayout? = null
    private var compactPill: LinearLayout? = null
    private var thenTab: TextView? = null

    private var iconBox: FrameLayout? = null
    private var standardIconView: ImageView? = null
    private var roundaboutBadgeView: TextView? = null
    private var distanceView: TextView? = null
    private var exitPillView: TextView? = null
    private var instructionView: TextView? = null
    private var laneScroll: HorizontalScrollView? = null
    private var laneRow: LinearLayout? = null

    private var compactIconView: ImageView? = null
    private var compactTextView: TextView? = null

    private var isActive: Boolean = false
    private var pendingInstruction: String? = null
    private var pendingDistanceText: String? = null
    private var pendingSecondaryText: String? = null
    private var pendingManeuverType: Int = Maneuver.TYPE_STRAIGHT
    private var pendingExitNumber: String? = null
    private var pendingRoundaboutExitCount: Int = 0
    private var pendingLanes: List<LaneGuideline> = emptyList()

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
        val clickListener = if (clickable) {
            View.OnClickListener { onBannerClickListener?.invoke() }
        } else {
            null
        }
        standardCard?.apply {
            isClickable = clickable
            isFocusable = clickable
            setOnClickListener(clickListener)
        }
        compactPill?.apply {
            isClickable = clickable
            isFocusable = clickable
            setOnClickListener(clickListener)
        }
        thenTab?.apply {
            isClickable = clickable
            isFocusable = clickable
            setOnClickListener(clickListener)
        }
    }

    fun createView(): FrameLayout {
        val wrapper = BannerRoot(displayContext).apply {
            isVisible = false
            clipChildren = false
            clipToPadding = false
        }

        val iconHolder = FrameLayout(displayContext)
        val stdIcon = ImageView(displayContext).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        iconHolder.addView(
            stdIcon,
            FrameLayout.LayoutParams(dp(38), dp(38), Gravity.CENTER)
        )
        val badge = TextView(displayContext).apply {
            setTextColor("#23484E".toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            includeFontPadding = false
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
            isVisible = false
        }
        iconHolder.addView(
            badge,
            FrameLayout.LayoutParams(dp(19), dp(19), Gravity.BOTTOM or Gravity.END)
        )

        val distText = TextView(displayContext).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        val exitPill = TextView(displayContext).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(96)
            includeFontPadding = false
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor("#2D5258".toColorInt())
                setStroke(dp(1), "#66FFFFFF".toColorInt())
            }
            isVisible = false
        }
        val distanceRow = LinearLayout(displayContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                distText,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                exitPill,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = dp(8) }
            )
        }
        val instrText = TextView(displayContext).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        val rightColumn = LinearLayout(displayContext).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
            addView(
                distanceRow,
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
                ).apply { topMargin = dp(2) }
            )
        }
        val mainRow = LinearLayout(displayContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                iconHolder,
                LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                    rightMargin = dp(12)
                }
            )
            addView(rightColumn)
        }

        val laneHolder = HorizontalScrollView(displayContext).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isFillViewport = false
            isVisible = false
        }
        val lanes = LinearLayout(displayContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        laneHolder.addView(
            lanes,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val stdCard = LinearLayout(displayContext).apply {
            orientation = LinearLayout.VERTICAL
            clipToPadding = false
            addView(
                mainRow,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                laneHolder,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(34)
                ).apply { topMargin = dp(8) }
            )
        }

        val cmpIcon = ImageView(displayContext).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val cmpText = TextView(displayContext).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        val cmpPill = LinearLayout(displayContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(40)
            setPadding(dp(10), dp(7), dp(14), dp(7))
            isVisible = false
            addView(
                cmpIcon,
                LinearLayout.LayoutParams(dp(29), dp(29)).apply {
                    rightMargin = dp(7)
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

        val thenView = TextView(displayContext).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(7), dp(14), dp(7))
            isVisible = false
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
        wrapper.addView(
            thenView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )

        overlayRoot = wrapper
        standardCard = stdCard
        compactPill = cmpPill
        thenTab = thenView
        iconBox = iconHolder
        standardIconView = stdIcon
        roundaboutBadgeView = badge
        distanceView = distText
        exitPillView = exitPill
        instructionView = instrText
        laneScroll = laneHolder
        laneRow = lanes
        compactIconView = cmpIcon
        compactTextView = cmpText

        applyTheme()
        applyStandardTierStyle(SizeTier.MEDIUM_CARD)
        setOnBannerClickListener(onBannerClickListener)
        applyState()
        return wrapper
    }

    private fun applyTheme() {
        val radius = dp(20).toFloat()
        standardCard?.apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radius
                setColor("#3E6B72".toColorInt())
                setStroke(dp(1), "#33FFFFFF".toColorInt())
            }
            elevation = dp(if (phoneTheme) 5 else 4).toFloat()
        }
        compactPill?.apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor("#3E6B72".toColorInt())
                setStroke(dp(1), "#33FFFFFF".toColorInt())
            }
            elevation = dp(if (phoneTheme) 4 else 3).toFloat()
        }
        val tabRadius = dp(13).toFloat()
        thenTab?.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = floatArrayOf(
                0f, 0f, 0f, 0f,
                tabRadius, tabRadius, tabRadius, tabRadius
            )
            setColor("#2D5258".toColorInt())
        }
        thenTab?.setTextColor(Color.WHITE)
        distanceView?.setTextColor(Color.WHITE)
        instructionView?.setTextColor(Color.WHITE)
        compactTextView?.setTextColor(Color.WHITE)
    }

    private fun applyStandardTierStyle(tier: SizeTier) {
        val stdCard = standardCard ?: return
        val iconHolder = iconBox ?: return
        val stdIcon = standardIconView ?: return
        val distView = distanceView ?: return
        val instrView = instructionView ?: return

        when (tier) {
            SizeTier.FULL_CARD -> {
                stdCard.minimumHeight = dp(80)
                stdCard.setPadding(dp(16), dp(12), dp(16), dp(12))
                val holderLp = iconHolder.layoutParams as? LinearLayout.LayoutParams
                if (holderLp != null) {
                    holderLp.width = dp(40)
                    holderLp.height = dp(40)
                    holderLp.rightMargin = dp(12)
                    iconHolder.layoutParams = holderLp
                }
                val iconLp = stdIcon.layoutParams as? FrameLayout.LayoutParams
                if (iconLp != null) {
                    iconLp.width = dp(40)
                    iconLp.height = dp(40)
                    iconLp.gravity = Gravity.CENTER
                    stdIcon.layoutParams = iconLp
                }
                distView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                instrView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            }

            SizeTier.MEDIUM_CARD -> {
                stdCard.minimumHeight = dp(74)
                stdCard.setPadding(dp(14), dp(11), dp(14), dp(11))
                val holderLp = iconHolder.layoutParams as? LinearLayout.LayoutParams
                if (holderLp != null) {
                    holderLp.width = dp(38)
                    holderLp.height = dp(38)
                    holderLp.rightMargin = dp(10)
                    iconHolder.layoutParams = holderLp
                }
                val iconLp = stdIcon.layoutParams as? FrameLayout.LayoutParams
                if (iconLp != null) {
                    iconLp.width = dp(38)
                    iconLp.height = dp(38)
                    iconLp.gravity = Gravity.CENTER
                    stdIcon.layoutParams = iconLp
                }
                distView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
                instrView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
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
        secondaryText: String? = null,
        exitNumber: String? = null,
        roundaboutExitCount: Int = 0,
        lanes: List<LaneGuideline> = emptyList()
    ) {
        val cleanInstr = StreetNameFormatter.formatManeuver(instruction)
        val cleanDist = distanceText?.trim()?.takeIf { it.isNotBlank() }
        val cleanSec = secondaryText?.trim()?.takeIf { it.isNotBlank() }
        val cleanExit = exitNumber?.trim()?.takeIf { it.isNotBlank() }

        isActive = active && (cleanInstr != null || cleanDist != null)
        pendingInstruction = cleanInstr
        pendingDistanceText = cleanDist
        pendingSecondaryText = cleanSec
        pendingManeuverType = maneuverType
        pendingExitNumber = cleanExit
        pendingRoundaboutExitCount = roundaboutExitCount.coerceAtLeast(0)
        pendingLanes = lanes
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
        val exitText = normalizeExitNumber(
            pendingExitNumber ?: deriveExitNumber(instr)
        )
        val roundaboutCount = pendingRoundaboutExitCount.takeIf { it > 0 }
            ?: deriveRoundaboutExitCount(instr)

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
            renderThenTab(sec)
            wrapper.isVisible = cmpPill.isVisible || thenTab?.isVisible == true
        } else {
            cmpPill.isVisible = false
            stdCard.isVisible = true
            applyStandardTierStyle(tier)
            stdIcon.setImageBitmap(maneuverBitmap)

            roundaboutBadgeView?.apply {
                text = if (roundaboutCount > 0) roundaboutCount.toString() else ""
                isVisible = roundaboutCount > 0
            }

            distView.text = dist
            distView.isVisible = dist.isNotBlank()

            exitPillView?.apply {
                text = exitText.orEmpty()
                isVisible = !exitText.isNullOrBlank()
            }

            instrView.text = instr
            instrView.isVisible = instr.isNotBlank()

            renderLaneStrip(pendingLanes)
            renderThenTab(sec)
            wrapper.isVisible = distView.isVisible || instrView.isVisible ||
                thenTab?.isVisible == true
        }

        applyPlacement()
    }

    private fun renderLaneStrip(lanes: List<LaneGuideline>) {
        val scroll = laneScroll ?: return
        val row = laneRow ?: return
        row.removeAllViews()
        if (lanes.isEmpty()) {
            scroll.isVisible = false
            return
        }
        scroll.isVisible = true
        lanes.take(12).forEach { guideline ->
            val cell = LaneCellView(displayContext).apply {
                setGuideline(guideline)
            }
            row.addView(
                cell,
                LinearLayout.LayoutParams(dp(27), LinearLayout.LayoutParams.MATCH_PARENT).apply {
                    rightMargin = dp(4)
                }
            )
        }
    }

    private fun renderThenTab(secondaryText: String) {
        val tab = thenTab ?: return
        val nextInstruction = extractThenInstruction(secondaryText)
        if (nextInstruction.isBlank()) {
            tab.isVisible = false
            tab.text = ""
            return
        }
        val formattedNext = StreetNameFormatter.formatManeuver(nextInstruction) ?: nextInstruction
        val nextType = inferManeuverType(nextInstruction)
        val arrowBitmap = getCachedManeuverBitmap(nextType)
        val arrowDrawable = BitmapDrawable(displayContext.resources, arrowBitmap).apply {
            setBounds(0, 0, dp(16), dp(16))
        }
        val text = SpannableStringBuilder()
        text.append("Then  ")
        val spanStart = text.length
        text.append(" ")
        text.setSpan(
            ImageSpan(arrowDrawable, ImageSpan.ALIGN_BOTTOM),
            spanStart,
            spanStart + 1,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        text.append("  ").append(formattedNext)
        tab.text = text
        tab.isVisible = true
    }

    private fun extractThenInstruction(raw: String?): String {
        var value = raw?.trim().orEmpty()
        if (value.startsWith("Then:", ignoreCase = true)) {
            value = value.substring(5).trim()
        } else if (value.startsWith("Then ", ignoreCase = true)) {
            value = value.substring(5).trim()
        }
        return value
    }

    private fun normalizeExitNumber(raw: String?): String? {
        val clean = raw?.trim().orEmpty()
        if (clean.isBlank()) return null
        return if (clean.startsWith("Exit ", ignoreCase = true)) clean else "Exit $clean"
    }

    private fun deriveExitNumber(instruction: String): String? {
        val match = Regex("(?i)\\bExit\\s+([A-Za-z0-9-]+)").find(instruction) ?: return null
        return match.groupValues.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun deriveRoundaboutExitCount(instruction: String): Int {
        val match = Regex("(?i)\\b(\\d+)(?:st|nd|rd|th)?\\s+exit\\b")
            .find(instruction) ?: return 0
        return match.groupValues.getOrNull(1)?.toIntOrNull()?.takeIf { it >= 1 } ?: 0
    }

    private fun inferManeuverType(instruction: String): Int {
        val lower = instruction.lowercase()
        return when {
            lower.contains("arrive") || lower.contains("destination") ->
                Maneuver.TYPE_DESTINATION
            lower.contains("u-turn") || lower.contains("uturn") ->
                Maneuver.TYPE_U_TURN_LEFT
            lower.contains("roundabout") || lower.contains("rotary") ->
                Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
            lower.contains("sharp left") ->
                Maneuver.TYPE_TURN_SHARP_LEFT
            lower.contains("slight left") || lower.contains("keep left") ->
                Maneuver.TYPE_TURN_SLIGHT_LEFT
            lower.contains("left") ->
                Maneuver.TYPE_TURN_NORMAL_LEFT
            lower.contains("sharp right") ->
                Maneuver.TYPE_TURN_SHARP_RIGHT
            lower.contains("slight right") || lower.contains("keep right") ->
                Maneuver.TYPE_TURN_SLIGHT_RIGHT
            lower.contains("right") ->
                Maneuver.TYPE_TURN_NORMAL_RIGHT
            else -> Maneuver.TYPE_STRAIGHT
        }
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
                SizeTier.FULL_CARD -> dp(74)
                SizeTier.MEDIUM_CARD -> dp(64)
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
        thenTab = null
        iconBox = null
        standardIconView = null
        roundaboutBadgeView = null
        distanceView = null
        exitPillView = null
        instructionView = null
        laneScroll = null
        laneRow = null
        compactIconView = null
        compactTextView = null
        isActive = false
        pendingInstruction = null
        pendingDistanceText = null
        pendingSecondaryText = null
        pendingExitNumber = null
        pendingRoundaboutExitCount = 0
        pendingLanes = emptyList()
        pendingManeuverType = Maneuver.TYPE_STRAIGHT
        lastVisibleArea = null
        activeTier = SizeTier.MEDIUM_CARD
        bitmapCache.values.forEach { if (!it.isRecycled) it.recycle() }
        bitmapCache.clear()
    }

    private fun getCachedManeuverBitmap(maneuverType: Int): Bitmap =
        bitmapCache.getOrPut(maneuverType) { createManeuverBitmap(maneuverType) }

    private fun createManeuverBitmap(maneuverType: Int): Bitmap {
        val size = 128
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val u = size / 72f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 8.5f * u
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
                path.moveTo(cx + 12f * u, cy + 18f * u)
                path.lineTo(cx + 11f * u, cy - 4f * u)
                path.lineTo(cx - 16f * u, cy - 4f * u)
                canvas.drawPath(path, paint)
                canvas.drawLine(cx - 16f * u, cy - 4f * u, cx - 7f * u, cy - 13f * u, paint)
                canvas.drawLine(cx - 16f * u, cy - 4f * u, cx - 7f * u, cy + 5f * u, paint)
            }

            Maneuver.TYPE_U_TURN_LEFT -> {
                path.moveTo(cx + 14f * u, cy + 20f * u)
                path.lineTo(cx + 14f * u, cy - 6f * u)
                path.quadTo(cx + 14f * u, cy - 20f * u, cx, cy - 20f * u)
                path.quadTo(cx - 14f * u, cy - 20f * u, cx - 14f * u, cy - 6f * u)
                path.lineTo(cx - 14f * u, cy + 12f * u)
                canvas.drawPath(path, paint)
                canvas.drawLine(cx - 14f * u, cy + 12f * u, cx - 22f * u, cy + 3f * u, paint)
                canvas.drawLine(cx - 14f * u, cy + 12f * u, cx - 6f * u, cy + 3f * u, paint)
            }

            Maneuver.TYPE_TURN_NORMAL_RIGHT,
            Maneuver.TYPE_TURN_SHARP_RIGHT,
            Maneuver.TYPE_TURN_SLIGHT_RIGHT,
            Maneuver.TYPE_OFF_RAMP_NORMAL_RIGHT -> {
                path.moveTo(cx - 12f * u, cy + 18f * u)
                path.lineTo(cx - 11f * u, cy - 4f * u)
                path.lineTo(cx + 16f * u, cy - 4f * u)
                canvas.drawPath(path, paint)
                canvas.drawLine(cx + 16f * u, cy - 4f * u, cx + 7f * u, cy - 13f * u, paint)
                canvas.drawLine(cx + 16f * u, cy - 4f * u, cx + 7f * u, cy + 5f * u, paint)
            }

            Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW,
            Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW -> {
                val counterClockwise = maneuverType == Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
                val radius = 22f * u
                val oval = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
                val startAngle = if (counterClockwise) -55f else 35f
                val sweep = if (counterClockwise) -285f else 285f
                canvas.drawArc(oval, startAngle, sweep, false, paint)
                val endRad = Math.toRadians((startAngle + sweep).toDouble())
                val tipX = cx + cos(endRad).toFloat() * radius
                val tipY = cy + sin(endRad).toFloat() * radius
                val direction = if (sweep > 0f) 1f else -1f
                val tangentX = -sin(endRad).toFloat() * direction
                val tangentY = cos(endRad).toFloat() * direction
                val head = 11f * u
                val baseX = tipX - tangentX * head
                val baseY = tipY - tangentY * head
                val perpX = -tangentY
                val perpY = tangentX
                val wing = 7.5f * u
                canvas.drawLine(tipX, tipY, baseX + perpX * wing, baseY + perpY * wing, paint)
                canvas.drawLine(tipX, tipY, baseX - perpX * wing, baseY - perpY * wing, paint)
            }

            Maneuver.TYPE_MERGE_SIDE_UNSPECIFIED -> {
                path.moveTo(cx - 8f * u, cy + 20f * u)
                path.lineTo(cx - 8f * u, cy + 2f * u)
                path.lineTo(cx + 12f * u, cy - 12f * u)
                canvas.drawPath(path, paint)
                canvas.drawLine(cx + 12f * u, cy - 12f * u, cx + 3f * u, cy - 14f * u, paint)
                canvas.drawLine(cx + 12f * u, cy - 12f * u, cx + 10f * u, cy - 3f * u, paint)
            }

            Maneuver.TYPE_DESTINATION -> {
                canvas.drawCircle(cx, cy - 6f * u, 12f * u, paint)
                canvas.drawLine(cx, cy + 6f * u, cx, cy + 20f * u, paint)
            }

            else -> {
                path.moveTo(cx, cy + 18f * u)
                path.lineTo(cx, cy - 18f * u)
                canvas.drawPath(path, paint)
                canvas.drawLine(cx, cy - 18f * u, cx - 10f * u, cy - 8f * u, paint)
                canvas.drawLine(cx, cy - 18f * u, cx + 10f * u, cy - 8f * u, paint)
            }
        }
        return bitmap
    }

    private class LaneCellView(context: Context) : View(context) {
        private var guideline: LaneGuideline? = null
        private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        init {
            setWillNotDraw(false)
        }

        fun setGuideline(value: LaneGuideline) {
            guideline = value
            contentDescription = when (value.use) {
                LaneUse.ACTIVE -> "Recommended lane"
                LaneUse.VALID -> "Allowed lane"
                LaneUse.OFF -> "Closed lane"
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val lane = guideline ?: return
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val rect = RectF(1.5f, 1.5f, w - 1.5f, h - 1.5f)
            val radius = h * 0.22f
            when (lane.use) {
                LaneUse.ACTIVE -> {
                    backgroundPaint.color = Color.WHITE
                    borderPaint.color = Color.WHITE
                    arrowPaint.color = "#2D5258".toColorInt()
                    arrowPaint.alpha = 255
                }
                LaneUse.VALID -> {
                    backgroundPaint.color = "#1FFFFFFF".toColorInt()
                    borderPaint.color = Color.WHITE
                    arrowPaint.color = Color.WHITE
                    arrowPaint.alpha = 255
                }
                LaneUse.OFF -> {
                    backgroundPaint.color = "#14000000".toColorInt()
                    borderPaint.color = "#4DFFFFFF".toColorInt()
                    arrowPaint.color = Color.WHITE
                    arrowPaint.alpha = 85
                }
            }
            borderPaint.style = Paint.Style.STROKE
            borderPaint.strokeWidth = 1.5f
            canvas.drawRoundRect(rect, radius, radius, backgroundPaint)
            canvas.drawRoundRect(rect, radius, radius, borderPaint)

            val arrows = lane.arrows.take(2).ifEmpty { listOf(LaneArrow.NONE) }
            if (arrows.size == 1) {
                val size = min(w, h) * 0.34f
                LaneArrowRenderer.drawArrow(canvas, arrows[0], w / 2f, h / 2f, size, arrowPaint)
            } else {
                val size = min(w / 2.3f, h * 0.30f)
                LaneArrowRenderer.drawArrow(canvas, arrows[0], w * 0.29f, h / 2f, size, arrowPaint)
                LaneArrowRenderer.drawArrow(canvas, arrows[1], w * 0.71f, h / 2f, size, arrowPaint)
            }
        }
    }
}

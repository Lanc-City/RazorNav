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

class TurnBannerOverlay(private val displayContext: Context) {

    private var bannerContainer: LinearLayout? = null
    private var iconView: ImageView? = null
    private var distanceView: TextView? = null
    private var instructionView: TextView? = null
    private var secondaryView: TextView? = null

    private var isActive: Boolean = false
    private var pendingInstruction: String? = null
    private var pendingDistanceText: String? = null
    private var pendingSecondaryText: String? = null
    private var pendingManeuverType: Int = Maneuver.TYPE_STRAIGHT

    private var surfaceWidthPx: Int = 0
    private var surfaceHeightPx: Int = 0
    private var lastVisibleArea: Rect? = null

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            displayContext.resources.displayMetrics
        ).toInt()

    fun createView(): LinearLayout {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(16).toFloat()
            setColor("#F2111827".toColorInt())
            setStroke(dp(1), "#2E3A4E".toColorInt())
        }

        val arrowIcon = ImageView(displayContext).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }

        val distText = TextView(displayContext).apply {
            setTextColor("#38BDF8".toColorInt())
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            includeFontPadding = false
        }

        val instrText = TextView(displayContext).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }

        val secText = TextView(displayContext).apply {
            setTextColor("#9AA4B2".toColorInt())
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            isVisible = false
        }

        val textColumn = LinearLayout(displayContext).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                distText,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                instrText,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(1)
                }
            )
            addView(
                secText,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(1)
                }
            )
        }

        val card = LinearLayout(displayContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = bg
            setPadding(dp(14), dp(8), dp(14), dp(8))
            isClickable = false
            isFocusable = false
            isVisible = false
            addView(
                arrowIcon,
                LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                    rightMargin = dp(12)
                }
            )
            addView(
                textColumn,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }

        bannerContainer = card
        iconView = arrowIcon
        distanceView = distText
        instructionView = instrText
        secondaryView = secText
        applyState()
        return card
    }

    fun updateGuidance(
        active: Boolean,
        instruction: String?,
        distanceText: String?,
        maneuverType: Int = Maneuver.TYPE_STRAIGHT,
        secondaryText: String? = null
    ) {
        isActive = active && (!instruction.isNullOrBlank() || !distanceText.isNullOrBlank())
        pendingInstruction = instruction
        pendingDistanceText = distanceText
        pendingManeuverType = maneuverType
        pendingSecondaryText = secondaryText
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
        val distView = distanceView ?: return
        val instrView = instructionView ?: return
        val secView = secondaryView ?: return
        val arrowView = iconView ?: return

        if (!isActive) {
            card.isVisible = false
            return
        }

        val dist = pendingDistanceText.orEmpty()
        distView.text = dist
        distView.isVisible = dist.isNotBlank()

        val instr = pendingInstruction.orEmpty()
        instrView.text = instr
        instrView.isVisible = instr.isNotBlank()

        val sec = pendingSecondaryText.orEmpty()
        secView.text = sec
        secView.isVisible = sec.isNotBlank()

        arrowView.setImageBitmap(createManeuverBitmap(pendingManeuverType))
        card.isVisible = distView.isVisible || instrView.isVisible
        applyPlacement()
    }

    fun applyPlacement() {
        val card = bannerContainer ?: return
        if (!card.isVisible || surfaceWidthPx <= 0 || surfaceHeightPx <= 0) return
        val lp = card.layoutParams as? FrameLayout.LayoutParams ?: return

        val rect = lastVisibleArea
        val hasValidRect = rect != null && rect.width() > dp(80) && rect.height() > dp(60)
        val safeLeft = if (hasValidRect) rect.left else dp(8)
        // Host visibleArea.top can sit well below the top of the surface; cap how far it pulls us down
        val effectiveTop = if (hasValidRect) minOf(rect.top, dp(12)) else dp(2)
        val safeRight = if (hasValidRect) rect.right else surfaceWidthPx

        val targetLeft = (safeLeft + dp(10))
            .coerceAtLeast(dp(4))
            .coerceAtMost((surfaceWidthPx - dp(120)).coerceAtLeast(dp(4)))
        val maxWidth = (safeRight - targetLeft - dp(10))
            .coerceIn(dp(110), (surfaceWidthPx * 0.74f).toInt().coerceAtLeast(dp(110)))

        secondaryView?.isVisible = !pendingSecondaryText.isNullOrBlank() &&
                (!hasValidRect || rect.height() >= dp(220))

        card.measure(
            View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(surfaceHeightPx, View.MeasureSpec.AT_MOST)
        )
        val cardW = card.measuredWidth.coerceAtLeast(dp(90))
        val cardH = card.measuredHeight.coerceAtLeast(dp(42))

        val clampedLeft = targetLeft.coerceAtMost((safeRight - cardW - dp(4)).coerceAtLeast(dp(4)))
        val targetTop = (effectiveTop + dp(2))
            .coerceAtLeast(dp(0))
            .coerceAtMost((surfaceHeightPx - cardH - dp(2)).coerceAtLeast(dp(0)))

        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = clampedLeft
        lp.topMargin = targetTop
        lp.rightMargin = 0
        lp.bottomMargin = 0
        card.layoutParams = lp
    }

    fun clear() {
        bannerContainer = null
        iconView = null
        distanceView = null
        instructionView = null
        secondaryView = null
        isActive = false
        pendingInstruction = null
        pendingDistanceText = null
        pendingSecondaryText = null
        pendingManeuverType = Maneuver.TYPE_STRAIGHT
        lastVisibleArea = null
    }

    private fun createManeuverBitmap(maneuverType: Int): Bitmap {
        val size = 72
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 8f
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
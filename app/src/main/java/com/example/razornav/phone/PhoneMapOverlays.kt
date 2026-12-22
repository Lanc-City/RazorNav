package com.example.razornav.phone

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.car.app.navigation.model.Maneuver
import androidx.core.graphics.toColorInt
import com.example.razornav.routing.LaneGuideline

/**
 * Overlay layer that never takes map touches by itself. Only its interactive
 * children (buttons, cards, sheets) consume touches. The map below gets every
 * touch on empty map space.
 */
class PhonePassThroughFrameLayout(context: Context) : FrameLayout(context) {
    init {
        isClickable = false
        isFocusable = false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = false
}

/**
 * Idle phone map chrome: a clean Where to? search bar at the top with a
 * Settings icon inside it, plus compact circular map buttons on the right
 * edge. The bottom of the map stays open. It is phone only and it does not
 * touch Android Auto.
 */
class PhoneIdleChrome(
    private val context: Context,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onSearchClicked()
        fun onSettingsClicked()
        fun onLocateClicked()
        fun onParkedClicked()
        fun onWalkBackClicked()
        fun onMapModeToggled()
    }

    val view: FrameLayout = PhonePassThroughFrameLayout(context)

    private lateinit var modeButton: TextView
    private lateinit var walkBackButton: TextView

    init {
        val dp = { value: Int -> PhoneUi.dp(context, value) }

        val topArea = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            ).apply {
                leftMargin = dp(12)
                rightMargin = dp(12)
                topMargin = dp(10)
            }
        }

        val searchBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = PhoneUi.roundedBackground(
                context,
                PhoneUi.COLOR_CARD,
                26,
                PhoneUi.COLOR_STROKE
            )
            setPadding(dp(16), 0, dp(8), 0)
            isClickable = true
            contentDescription = "Where to?"
            setOnClickListener { callbacks.onSearchClicked() }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(52)
            )
        }
        val searchIcon = TextView(context).apply {
            text = "🔍"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(10) }
        }
        searchBar.addView(searchIcon)
        val whereTo = TextView(context).apply {
            text = "Where to?"
            setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            maxLines = 1
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        searchBar.addView(whereTo)

        val settingsButton = PhoneUi.circleButton(context, "⚙", sizeDp = 36, textSizeSp = 16f).apply {
            contentDescription = "Settings"
            setOnClickListener { callbacks.onSettingsClicked() }
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply {
                leftMargin = dp(4)
            }
        }
        searchBar.addView(settingsButton)
        topArea.addView(searchBar)

        walkBackButton = TextView(context).apply {
            text = "Walk back to parked car"
            setTextColor("#FFFFFF".toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
            isClickable = true
            contentDescription = "Walk back to parked car"
            setPadding(dp(16), 0, dp(16), 0)
            background = PhoneUi.roundedBackground(
                context,
                PhoneUi.COLOR_BLUE,
                20,
                PhoneUi.COLOR_BLUE_LIGHT
            )
            setOnClickListener { callbacks.onWalkBackClicked() }
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(40)
            ).apply { topMargin = dp(8) }
        }
        topArea.addView(walkBackButton)
        view.addView(topArea)

        val rightColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply {
                topMargin = dp(86)
                rightMargin = dp(12)
            }
        }
        modeButton = PhoneUi.circleButton(context, "3D", sizeDp = 44, textSizeSp = 12f).apply {
            contentDescription = "Toggle 2D or 3D map"
            setOnClickListener { callbacks.onMapModeToggled() }
        }
        rightColumn.addView(modeButton)
        val locateButton = PhoneUi.circleButton(context, "◎", sizeDp = 44).apply {
            contentDescription = "Recenter map"
            setOnClickListener { callbacks.onLocateClicked() }
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply {
                topMargin = dp(10)
            }
        }
        rightColumn.addView(locateButton)
        val parkedButton = PhoneUi.circleButton(context, "P", sizeDp = 44).apply {
            contentDescription = "Parked car"
            setOnClickListener { callbacks.onParkedClicked() }
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply {
                topMargin = dp(10)
            }
        }
        rightColumn.addView(parkedButton)
        view.addView(rightColumn)

        setMapMode(true)
    }

    fun setMapMode(is3D: Boolean) {
        modeButton.text = if (is3D) "3D" else "2D"
        PhoneUi.applyCircleStyle(modeButton, is3D)
    }

    fun setParkedCarAvailable(available: Boolean) {
        walkBackButton.visibility = if (available) View.VISIBLE else View.GONE
    }
}

/**
 * Active phone turn-by-turn HUD: a top maneuver card, compact compass and
 * recenter circles on the right, and a slim bottom bar with cancel, ETA,
 * time, miles remaining and the same MPH and speed limit sign cluster used
 * on Android Auto.
 */
class PhoneNavigationHud(
    private val context: Context,
    private val onCancel: () -> Unit,
    private val onCompass: () -> Unit,
    private val onRecenter: () -> Unit,
    private val onMapModeToggled: () -> Unit = {}
) {
    val view: FrameLayout = PhonePassThroughFrameLayout(context)

    private lateinit var arrowView: TextView
    private lateinit var distanceView: TextView
    private lateinit var instructionView: TextView
    private lateinit var exitRow: LinearLayout
    private lateinit var exitPill: TextView
    private lateinit var exitTextView: TextView
    private lateinit var laneScroll: HorizontalScrollView
    private lateinit var laneRow: LinearLayout
    private lateinit var thenView: TextView
    private lateinit var infoPrimary: TextView
    private lateinit var infoSecondary: TextView
    private lateinit var modeButton: TextView
    private val speedCluster = PhoneSpeedCluster(context)

    init {
        val dp = { value: Int -> PhoneUi.dp(context, value) }

        val maneuverCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            background = PhoneUi.roundedBackground(
                context,
                PhoneUi.COLOR_CARD,
                20,
                PhoneUi.COLOR_BLUE_BRIGHT
            )
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            ).apply {
                leftMargin = dp(10)
                rightMargin = dp(10)
                topMargin = dp(8)
            }
        }
        val distanceRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        arrowView = TextView(context).apply {
            text = "↑"
            setTextColor(PhoneUi.COLOR_BLUE_LIGHT.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(8) }
        }
        distanceRow.addView(arrowView)
        distanceView = TextView(context).apply {
            setTextColor(PhoneUi.COLOR_BLUE_LIGHT.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            includeFontPadding = false
        }
        distanceRow.addView(distanceView)
        maneuverCard.addView(distanceRow)

        instructionView = TextView(context).apply {
            setTextColor("#FFFFFF".toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
            setPadding(0, dp(3), 0, 0)
        }
        maneuverCard.addView(instructionView)

        exitRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        exitPill = TextView(context).apply {
            setTextColor("#FFFFFF".toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = dp(110)
            includeFontPadding = false
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = PhoneUi.roundedBackground(
                context,
                PhoneUi.COLOR_BLUE,
                10,
                PhoneUi.COLOR_BLUE_LIGHT
            )
            visibility = View.GONE
        }
        exitRow.addView(
            exitPill,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(8) }
        )
        exitTextView = TextView(context).apply {
            setTextColor("#FFFFFF".toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
            visibility = View.GONE
        }
        exitRow.addView(
            exitTextView,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        maneuverCard.addView(
            exitRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(26)
            ).apply { topMargin = dp(4) }
        )

        thenView = TextView(context).apply {
            setTextColor(PhoneUi.COLOR_BLUE_LIGHT.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
            setPadding(0, dp(3), 0, 0)
            visibility = View.GONE
        }
        maneuverCard.addView(thenView)
        laneScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isFillViewport = true
            visibility = View.GONE
        }
        laneRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        laneScroll.addView(
            laneRow,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        maneuverCard.addView(
            laneScroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(36)
            ).apply { topMargin = dp(6) }
        )
        view.addView(maneuverCard)

        val sideColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply {
                topMargin = dp(112)
                rightMargin = dp(10)
            }
        }
        modeButton = PhoneUi.circleButton(
            context,
            "3D",
            sizeDp = 42,
            textSizeSp = 12f
        ).apply {
            contentDescription = "Toggle 2D or 3D map"
            setOnClickListener { onMapModeToggled() }
        }
        sideColumn.addView(modeButton)
        val compassButton = PhoneUi.circleButton(
            context,
            "N",
            selected = true,
            sizeDp = 42,
            textSizeSp = 15f
        ).apply {
            contentDescription = "Compass, north up"
            setOnClickListener { onCompass() }
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply {
                topMargin = dp(8)
            }
        }
        sideColumn.addView(compassButton)
        val recenterButton = PhoneUi.circleButton(
            context,
            "◎",
            sizeDp = 42,
            textSizeSp = 16f
        ).apply {
            contentDescription = "Recenter"
            setOnClickListener { onRecenter() }
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply {
                topMargin = dp(8)
            }
        }
        sideColumn.addView(recenterButton)
        view.addView(sideColumn)

        val bottomBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            minimumHeight = dp(58)
            background = PhoneUi.roundedBackground(
                context,
                PhoneUi.COLOR_CARD,
                28,
                PhoneUi.COLOR_BLUE_BRIGHT
            )
            setPadding(dp(5), dp(4), dp(4), dp(4))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply {
                leftMargin = dp(10)
                rightMargin = dp(10)
                bottomMargin = dp(8)
            }
        }
        val cancelButton = PhoneUi.circleButton(
            context,
            "✕",
            selected = true,
            sizeDp = 36,
            textSizeSp = 13f
        ).apply {
            contentDescription = "End trip"
            setOnClickListener { onCancel() }
        }
        bottomBar.addView(cancelButton)

        val infoColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
        }
        infoPrimary = TextView(context).apply {
            setTextColor("#FFFFFF".toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        infoColumn.addView(infoPrimary)
        infoSecondary = TextView(context).apply {
            setTextColor(PhoneUi.COLOR_BLUE_LIGHT.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
            setPadding(0, dp(2), 0, 0)
        }
        infoColumn.addView(infoSecondary)
        bottomBar.addView(infoColumn)

        view.addView(bottomBar)

        // Speed readout sits on the side above the bottom bar, like Waze.
        view.addView(
            speedCluster.view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.START
            ).apply {
                leftMargin = dp(12)
                bottomMargin = dp(108)
            }
        )

        view.visibility = View.GONE
    }

    fun setMapMode(is3D: Boolean) {
        modeButton.text = if (is3D) "3D" else "2D"
        PhoneUi.applyCircleStyle(modeButton, is3D)
    }

    fun render(state: PhoneHudState) {
        if (!state.navigating) {
            view.visibility = View.GONE
            return
        }
        view.visibility = View.VISIBLE
        arrowView.text = if (state.roundaboutExitCount > 0) {
            "↻${state.roundaboutExitCount}"
        } else {
            maneuverGlyph(state.maneuverType)
        }
        distanceView.text = state.maneuverDistanceText
        instructionView.text = state.maneuverInstruction.ifBlank { "Continue on route" }
        renderExitAndLanes(state)
        thenView.text = state.thenText
        thenView.visibility = if (state.thenText.isBlank()) View.GONE else View.VISIBLE

        val primary = listOf(state.timeRemainingText, state.etaClock)
            .filter { it.isNotBlank() }
            .joinToString(" • ")
        infoPrimary.text = primary.ifBlank { "On route" }
        infoSecondary.text = if (state.distanceRemainingText.isBlank()) {
            ""
        } else {
            "${state.distanceRemainingText} remaining"
        }
        infoSecondary.visibility = if (infoSecondary.text.isBlank()) View.GONE else View.VISIBLE
        speedCluster.render(state)
    }

    private fun renderExitAndLanes(state: PhoneHudState) {
        val exitNumber = state.exitNumber.trim()
        val exitText = state.exitText.trim()
        if (exitNumber.isBlank() && exitText.isBlank()) {
            exitRow.visibility = View.GONE
        } else {
            exitRow.visibility = View.VISIBLE
            if (exitNumber.isNotBlank()) {
                exitPill.text = if (exitNumber.startsWith("Exit ", ignoreCase = true)) {
                    exitNumber
                } else {
                    "Exit $exitNumber"
                }
                exitPill.visibility = View.VISIBLE
            } else {
                exitPill.visibility = View.GONE
            }
            exitTextView.text = exitText
            exitTextView.visibility = if (exitText.isNotBlank()) View.VISIBLE else View.GONE
        }
        renderLanes(state.laneGuidelines)
    }

    private fun renderLanes(lanes: List<LaneGuideline>) {
        laneRow.removeAllViews()
        if (lanes.isEmpty()) {
            laneScroll.visibility = View.GONE
            return
        }
        laneScroll.visibility = View.VISIBLE
        val dp = { value: Int -> PhoneUi.dp(context, value) }
        val scrollable = lanes.size > 8
        laneScroll.isEnabled = scrollable
        laneScroll.isFillViewport = !scrollable
        laneRow.gravity = if (scrollable) {
            Gravity.START or Gravity.CENTER_VERTICAL
        } else {
            Gravity.CENTER_VERTICAL
        }
        laneRow.layoutParams = FrameLayout.LayoutParams(
            if (scrollable) FrameLayout.LayoutParams.WRAP_CONTENT else FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        for (guideline in lanes) {
            val laneView = LaneArrowView(context).apply {
                setGuideline(guideline)
            }
            laneRow.addView(
                laneView,
                LinearLayout.LayoutParams(dp(30), LinearLayout.LayoutParams.MATCH_PARENT).apply {
                    rightMargin = dp(4)
                }
            )
        }
    }

    private fun maneuverGlyph(maneuverType: Int): String = when (maneuverType) {
        Maneuver.TYPE_TURN_NORMAL_LEFT,
        Maneuver.TYPE_TURN_SHARP_LEFT,
        Maneuver.TYPE_TURN_SLIGHT_LEFT -> "↰"

        Maneuver.TYPE_TURN_NORMAL_RIGHT,
        Maneuver.TYPE_TURN_SHARP_RIGHT,
        Maneuver.TYPE_TURN_SLIGHT_RIGHT,
        Maneuver.TYPE_OFF_RAMP_NORMAL_RIGHT -> "↱"

        Maneuver.TYPE_U_TURN_LEFT -> "↺"
        Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW -> "↻"
        Maneuver.TYPE_MERGE_SIDE_UNSPECIFIED -> "⤴"
        Maneuver.TYPE_DESTINATION -> "◉"
        else -> "↑"
    }
}

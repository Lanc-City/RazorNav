package com.example.razornav.phone

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.toColorInt
import com.example.razornav.routing.AlternativeRoutesHelper
import kotlin.math.roundToInt

/**
 * Phone route-preview UI. It builds the floating endpoint card and the bottom
 * sheet with the mode strip, route summary, and Start / Add stops actions.
 */
class RoutePreviewSheet(private val context: Context) {

    data class OverflowItem(
        val label: String,
        val checked: Boolean = false,
        val onSelect: () -> Unit
    )

    data class ModeItem(
        val label: String,
        val value: String
    )

    data class StopItem(
        val title: String,
        val subtitle: String
    )

    fun buildTopCard(
        originTitle: String,
        originSubtitle: String,
        destinationTitle: String,
        destinationSubtitle: String,
        onBack: () -> Unit,
        onSwap: () -> Unit,
        onOverflow: (View) -> Unit,
        stops: List<StopItem> = emptyList()
    ): LinearLayout {
        val dp = { value: Int -> PhoneUi.dp(context, value) }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = PhoneUi.roundedBackground(
                context,
                PhoneUi.COLOR_CARD,
                22,
                PhoneUi.COLOR_BLUE_BRIGHT
            )
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        card.addView(
            PhoneUi.circleButton(context, "‹", sizeDp = 38, textSizeSp = 22f).apply {
                contentDescription = "Back from route preview"
                setOnClickListener { onBack() }
            }
        )
        val rows = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply { leftMargin = dp(6) }
        }
        rows.addView(
            endpointRow(
                marker = "●",
                markerColor = PhoneUi.COLOR_BLUE_LIGHT,
                title = originTitle,
                subtitle = originSubtitle
            )
        )
        stops.forEachIndexed { index, stop ->
            rows.addView(divider(dp))
            rows.addView(
                endpointRow(
                    marker = "${index + 1}",
                    markerColor = PhoneUi.COLOR_BLUE_LIGHT,
                    title = stop.title,
                    subtitle = stop.subtitle
                )
            )
        }
        rows.addView(divider(dp))
        rows.addView(
            endpointRow(
                marker = "◆",
                markerColor = PhoneUi.COLOR_TEXT,
                title = destinationTitle,
                subtitle = destinationSubtitle
            )
        )
        card.addView(rows)
        card.addView(
            PhoneUi.circleButton(context, "⇅", sizeDp = 38, textSizeSp = 16f).apply {
                contentDescription = "Swap endpoints"
                setOnClickListener { onSwap() }
                layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply {
                    leftMargin = dp(4)
                }
            }
        )
        card.addView(
            PhoneUi.circleButton(context, "⋮", sizeDp = 38, textSizeSp = 19f).apply {
                contentDescription = "Route preview menu"
                setOnClickListener { onOverflow(this) }
                layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply {
                    leftMargin = dp(4)
                }
            }
        )
        return card
    }

    fun buildBottomSheet(
        modes: List<ModeItem>,
        selectedMode: String,
        options: List<PhoneRouteOption>,
        selectedIndex: Int,
        loading: Boolean,
        error: String?,
        onModeSelected: (String) -> Unit,
        onSelectRoute: (Int) -> Unit,
        onClose: () -> Unit,
        onStart: () -> Unit,
        onAddStops: () -> Unit
    ): LinearLayout {
        val dp = { value: Int -> PhoneUi.dp(context, value) }
        val sheet = PhoneUi.bottomSheetCard(context).apply { isClickable = true }
        sheet.addView(PhoneUi.handleView(context))

        val activeModeLabel = modes.firstOrNull { it.value == selectedMode }?.label
            ?: selectedMode
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, 0)
        }
        header.addView(
            TextView(context).apply {
                text = activeModeLabel
                setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD))
                includeFontPadding = false
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            }
        )
        header.addView(
            PhoneUi.circleButton(context, "✕", sizeDp = 34, textSizeSp = 12f).apply {
                contentDescription = "Close route preview"
                setOnClickListener { onClose() }
            }
        )
        sheet.addView(header)

        val modeScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        val modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        modes.forEach { mode ->
            val chip = PhoneUi.chipButton(
                context,
                mode.label,
                selected = mode.value == selectedMode
            ).apply {
                setOnClickListener {
                    if (mode.value != selectedMode) onModeSelected(mode.value)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(8) }
            }
            modeRow.addView(chip)
        }
        modeScroll.addView(modeRow)
        sheet.addView(modeScroll)

        val selectedRoute = options.getOrNull(selectedIndex) ?: options.firstOrNull()
        if (loading && options.isEmpty()) {
            sheet.addView(
                PhoneUi.listRow(
                    context,
                    "Finding route...",
                    "Checking the best way there"
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(10) }
                }
            )
        } else if (selectedRoute == null) {
            sheet.addView(
                PhoneUi.listRow(
                    context,
                    "No route found",
                    error ?: "Try again"
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(10) }
                }
            )
        } else {
            val etaText = selectedRoute.durationText.ifBlank { selectedRoute.etaText }
            val summaryText = if (selectedRoute.distanceText.isNotBlank()) {
                "$etaText (${selectedRoute.distanceText})"
            } else {
                etaText
            }
            sheet.addView(
                TextView(context).apply {
                    text = summaryText
                    setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                    setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD))
                    includeFontPadding = false
                    setPadding(0, dp(12), 0, 0)
                }
            )
            sheet.addView(
                TextView(context).apply {
                    text = "via ${AlternativeRoutesHelper.viaRoad(selectedRoute.steps, selectedRoute.title)}"
                    setTextColor(PhoneUi.COLOR_BLUE_LIGHT.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    includeFontPadding = false
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, dp(4), 0, 0)
                }
            )
            sheet.addView(
                TextView(context).apply {
                    text = routeCountNote(options.size)
                    setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    includeFontPadding = false
                    setPadding(0, dp(4), 0, 0)
                }
            )
            if (options.size > 1) {
                val routeScroll = HorizontalScrollView(context).apply {
                    isHorizontalScrollBarEnabled = false
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(10) }
                }
                val routeRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val activeIndex = if (selectedIndex in options.indices) selectedIndex else 0
                val fastestSeconds = options.minOfOrNull { optionDurationSeconds(it) } ?: 0.0
                options.forEachIndexed { index, option ->
                    val duration = option.durationText.ifBlank { option.etaText }
                    val viaRoad = AlternativeRoutesHelper.viaRoad(option.steps, option.title)
                    val deltaText = routeDeltaText(option, fastestSeconds)
                    val label = listOf(duration, "via $viaRoad", deltaText)
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                    routeRow.addView(
                        PhoneUi.chipButton(
                            context,
                            label.ifBlank { option.title },
                            selected = index == activeIndex
                        ).apply {
                            contentDescription = option.title
                            setOnClickListener { onSelectRoute(index) }
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { rightMargin = dp(8) }
                        }
                    )
                }
                routeScroll.addView(routeRow)
                sheet.addView(routeScroll)
            }
        }

        val actionRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        }
        val hasRoutes = options.isNotEmpty() && !loading
        val startButton = PhoneUi.pillButton(context, "Start", accent = true).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            isEnabled = hasRoutes
            alpha = if (hasRoutes) 1f else 0.45f
            setOnClickListener { if (hasRoutes) onStart() }
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
        }
        val addStopsButton = PhoneUi.pillButton(context, "Add stops").apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setOnClickListener { onAddStops() }
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                leftMargin = dp(8)
            }
        }
        actionRow.addView(startButton)
        actionRow.addView(addStopsButton)
        sheet.addView(actionRow)
        return sheet
    }

    private fun endpointRow(
        marker: String,
        markerColor: String,
        title: String,
        subtitle: String
    ): LinearLayout {
        val dp = { value: Int -> PhoneUi.dp(context, value) }
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
            addView(
                TextView(context).apply {
                    text = marker
                    setTextColor(markerColor.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    layoutParams = LinearLayout.LayoutParams(dp(18), dp(22))
                }
            )
            val texts = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            }
            texts.addView(
                TextView(context).apply {
                    text = title.ifBlank { "Your location" }
                    setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    includeFontPadding = false
                }
            )
            if (subtitle.isNotBlank()) {
                texts.addView(
                    TextView(context).apply {
                        text = subtitle
                        setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        includeFontPadding = false
                    }
                )
            }
            addView(texts)
        }
    }

    private fun divider(dp: (Int) -> Int): View =
        View(context).apply {
            setBackgroundColor(PhoneUi.COLOR_STROKE.toColorInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(1)
            ).apply {
                leftMargin = dp(18)
                topMargin = dp(2)
                bottomMargin = dp(2)
            }
        }

    private fun routeCountNote(count: Int): String = when {
        count <= 1 -> "Only one route"
        else -> "$count routes"
    }

    private fun optionDurationSeconds(option: PhoneRouteOption): Double =
        if (option.durationSeconds > 0.0) option.durationSeconds else 0.0

    private fun routeDeltaText(option: PhoneRouteOption, fastestSeconds: Double): String {
        val minutes = ((optionDurationSeconds(option) - fastestSeconds) / 60.0).roundToInt()
        return if (minutes <= 0) "Same ETA" else "+$minutes min"
    }
}

package com.example.razornav.phone

import android.content.Context
import android.content.Intent
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.toColorInt
import com.example.razornav.data.SettingsManager
import com.example.razornav.routing.PlaceCandidate

/**
 * Anchored phone bottom sheet for a place, a POI or a dropped pin. It shows
 * the name, category, address, coordinates, tile metadata in Details, a blue
 * Go button, Directions, save and share actions, and the Set as home / Set as
 * work actions. It uses the shared settings, so saved places sync with the
 * Android Auto side.
 */
class PhonePlaceSheet(
    private val context: Context,
    private val settingsManager: SettingsManager
) {

    fun build(
        candidate: PlaceCandidate,
        onDirections: () -> Unit,
        onClose: () -> Unit,
        onGo: (() -> Unit)? = null,
        category: String? = null,
        metadata: Map<String, String> = emptyMap(),
        startWithDetails: Boolean = false
    ): View {
        val dp = { value: Int -> PhoneUi.dp(context, value) }
        val sheet = PhoneUi.bottomSheetCard(context)
        sheet.isClickable = true
        sheet.addView(PhoneUi.handleView(context))

        val address = candidate.subtitle.ifBlank {
            PhoneUi.formatCoords(candidate.location.latitude, candidate.location.longitude)
        }
        val coordsText = PhoneUi.formatCoords(
            candidate.location.latitude,
            candidate.location.longitude
        )
        val cleanCategory = category?.trim().orEmpty()

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        val titleView = TextView(context).apply {
            text = candidate.title.ifBlank { "Place" }
            setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        header.addView(titleView)

        val bookmarkButton = PhoneUi.circleButton(
            context,
            if (settingsManager.isFavorite(candidate)) "★" else "☆",
            selected = settingsManager.isFavorite(candidate),
            sizeDp = 40
        ).apply {
            contentDescription = "Save place"
            setOnClickListener {
                val nowFavorite = settingsManager.toggleFavorite(candidate)
                text = if (nowFavorite) "★" else "☆"
                PhoneUi.applyCircleStyle(this, nowFavorite)
                Toast.makeText(
                    context,
                    if (nowFavorite) "Saved to favorites" else "Removed from favorites",
                    Toast.LENGTH_SHORT
                ).show()
            }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                leftMargin = dp(8)
            }
        }
        header.addView(bookmarkButton)

        val shareButton = PhoneUi.circleButton(context, "↗", sizeDp = 40, textSizeSp = 16f).apply {
            contentDescription = "Share place"
            setOnClickListener {
                sharePlace(candidate.title.ifBlank { "Place" }, address, coordsText, candidate)
            }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                leftMargin = dp(8)
            }
        }
        header.addView(shareButton)

        val closeButton = PhoneUi.circleButton(context, "✕", sizeDp = 36, textSizeSp = 13f).apply {
            contentDescription = "Close"
            setOnClickListener { onClose() }
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply {
                leftMargin = dp(8)
            }
        }
        header.addView(closeButton)
        sheet.addView(header)

        if (cleanCategory.isNotBlank()) {
            val categoryView = TextView(context).apply {
                text = cleanCategory
                setTextColor(PhoneUi.COLOR_BLUE_LIGHT.toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                setPadding(0, dp(4), 0, 0)
            }
            sheet.addView(categoryView)
        }

        val addressView = TextView(context).apply {
            text = address
            setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(0, dp(4), 0, 0)
        }
        sheet.addView(addressView)

        val coordsView = TextView(context).apply {
            text = "Coordinates: $coordsText"
            setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(3), 0, 0)
        }
        sheet.addView(coordsView)

        val detailLines = buildList {
            add("Address: $address")
            if (cleanCategory.isNotBlank()) add("Category: $cleanCategory")
            add("Coordinates: $coordsText")
            metadata.forEach { (key, value) ->
                if (value.isNotBlank() && value != address && key != "Address") {
                    add("$key: $value")
                }
            }
        }.joinToString("\n")

        val detailsView = TextView(context).apply {
            text = detailLines
            setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(8), 0, 0)
            visibility = if (startWithDetails) View.VISIBLE else View.GONE
        }
        sheet.addView(detailsView)

        val actionRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        if (onGo != null) {
            val goButton = PhoneUi.pillButton(context, "Go", accent = true).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setOnClickListener { onGo() }
                layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f)
            }
            actionRow.addView(goButton)
        }
        val directionsButton = PhoneUi.pillButton(
            context,
            "Directions",
            accent = onGo == null
        ).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (onGo == null) 15f else 13.5f)
            setOnClickListener { onDirections() }
            layoutParams = LinearLayout.LayoutParams(
                if (onGo == null) 0 else LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(46),
                if (onGo == null) 1f else 0f
            ).apply { leftMargin = if (onGo == null) 0 else dp(8) }
        }
        actionRow.addView(directionsButton)
        val detailsButton = PhoneUi.pillButton(context, "Details").apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener {
                detailsView.visibility =
                    if (detailsView.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(46)
            ).apply { leftMargin = dp(8) }
        }
        actionRow.addView(detailsButton)
        sheet.addView(actionRow)

        val savedRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val homeButton = PhoneUi.pillButton(context, "Set as home").apply {
            setOnClickListener {
                settingsManager.homeLocation = PlaceCandidate(
                    id = "home",
                    title = candidate.title.ifBlank { "Home" },
                    subtitle = address,
                    location = candidate.location
                )
                Toast.makeText(context, "Saved as Home", Toast.LENGTH_SHORT).show()
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
        }
        homeButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        val workButton = PhoneUi.pillButton(context, "Set as work").apply {
            setOnClickListener {
                settingsManager.workLocation = PlaceCandidate(
                    id = "work",
                    title = candidate.title.ifBlank { "Work" },
                    subtitle = address,
                    location = candidate.location
                )
                Toast.makeText(context, "Saved as Work", Toast.LENGTH_SHORT).show()
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                leftMargin = dp(8)
            }
        }
        workButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        savedRow.addView(homeButton)
        savedRow.addView(workButton)
        sheet.addView(savedRow)

        return sheet
    }

    private fun sharePlace(
        title: String,
        address: String,
        coords: String,
        candidate: PlaceCandidate
    ) {
        val geoUri = "geo:${candidate.location.latitude},${candidate.location.longitude}" +
            "?q=${candidate.location.latitude},${candidate.location.longitude}(${title})"
        val body = buildString {
            append(title)
            if (address.isNotBlank() && address != coords) {
                append("\n").append(address)
            }
            append("\nCoordinates: ").append(coords)
            append("\n").append(geoUri)
        }
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, body)
        }
        runCatching {
            context.startActivity(Intent.createChooser(shareIntent, "Share place"))
        }.onFailure {
            Toast.makeText(context, "Could not share place", Toast.LENGTH_SHORT).show()
        }
    }
}

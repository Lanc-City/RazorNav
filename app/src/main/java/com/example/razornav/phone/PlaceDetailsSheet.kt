package com.example.razornav.phone

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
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
 * Phone place and dropped-pin details card. The top stays compact: title,
 * source line, three primary actions, and a Details toggle. Address pieces
 * and coordinates appear only once inside the expanded details list.
 */
class PlaceDetailsSheet(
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

        val coordsText = PhoneUi.formatCoords(
            candidate.location.latitude,
            candidate.location.longitude
        )
        val rawAddress = candidate.subtitle.trim()
        val address = rawAddress.takeIf {
            it.isNotBlank() && !looksLikeCoordinates(it, coordsText)
        } ?: ""
        val addressDisplay = address.ifBlank { "Address not listed" }
        val title = candidate.title.ifBlank { "Dropped pin" }
        val cleanCategory = category?.trim().orEmpty()
        val source = metadataValue(metadata, "Source", "source")
            ?: "OpenStreetMap"
        val subtitle = listOf(cleanCategory, source)
            .filter { it.isNotBlank() }
            .joinToString(" • ")

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        val titleBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            )
        }
        titleBox.addView(
            TextView(context).apply {
                text = title
                setTextColor(PhoneUi.COLOR_TEXT.toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD))
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                includeFontPadding = false
            }
        )
        if (subtitle.isNotBlank()) {
            titleBox.addView(
                TextView(context).apply {
                    text = subtitle
                    setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    includeFontPadding = false
                    setPadding(0, dp(3), 0, 0)
                }
            )
        }
        header.addView(titleBox)
        header.addView(
            PhoneUi.circleButton(context, "✕", sizeDp = 36, textSizeSp = 13f).apply {
                contentDescription = "Close place details"
                setOnClickListener { onClose() }
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply {
                    leftMargin = dp(8)
                }
            }
        )
        sheet.addView(header)

        val phone = metadataValue(metadata, "Phone", "phone", "Telephone", "telephone")
        val website = metadataValue(metadata, "Website", "website", "url", "Url")
        val hours = metadataValue(metadata, "Open hours", "opening_hours", "Hours", "hours")

        val actionRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        actionRow.addView(
            PhoneUi.pillButton(context, "Directions", accent = true).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setOnClickListener { onDirections() }
                layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
            }
        )
        actionRow.addView(
            PhoneUi.pillButton(context, "Start").apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setOnClickListener { (onGo ?: onDirections).invoke() }
                layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                    leftMargin = dp(8)
                }
            }
        )
        if (!phone.isNullOrBlank()) {
            actionRow.addView(
                PhoneUi.pillButton(context, "Call").apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    setOnClickListener { dialPhone(phone) }
                    layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                        leftMargin = dp(8)
                    }
                }
            )
        } else {
            val saveButton = PhoneUi.pillButton(
                context,
                if (settingsManager.isFavorite(candidate)) "Saved" else "Save"
            ).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setOnClickListener {
                    val nowFavorite = settingsManager.toggleFavorite(candidate)
                    text = if (nowFavorite) "Saved" else "Save"
                    Toast.makeText(
                        context,
                        if (nowFavorite) "Saved to favorites" else "Removed from favorites",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                    leftMargin = dp(8)
                }
            }
            actionRow.addView(saveButton)
        }
        sheet.addView(actionRow)

        val detailsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (startWithDetails) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }
        val detailsToggle = TextView(context).apply {
            text = if (startWithDetails) "Details  ▴" else "Details  ▾"
            setTextColor(PhoneUi.COLOR_BLUE_LIGHT.toColorInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD))
            includeFontPadding = false
            isClickable = true
            contentDescription = "Details"
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(4))
            setOnClickListener {
                val show = detailsContainer.visibility != View.VISIBLE
                detailsContainer.visibility = if (show) View.VISIBLE else View.GONE
                text = if (show) "Details  ▴" else "Details  ▾"
            }
        }
        sheet.addView(detailsToggle)
        sheet.addView(detailsContainer)

        detailsContainer.addView(
            detailRow(
                icon = "📍",
                title = addressDisplay,
                value = "",
                clickable = false,
                trailing = {
                    PhoneUi.circleButton(context, "⧉", sizeDp = 32, textSizeSp = 13f).apply {
                        contentDescription = "Copy address"
                        setOnClickListener {
                            copyText(
                                label = if (address.isNotBlank()) "Address" else "Coordinates",
                                value = address.ifBlank { coordsText }
                            )
                        }
                    }
                }
            )
        )
        detailsContainer.addView(
            detailRow(
                icon = "🕒",
                title = hours?.takeIf { it.isNotBlank() } ?: "Hours not listed",
                value = "",
                clickable = false
            )
        )
        if (!phone.isNullOrBlank()) {
            detailsContainer.addView(
                detailRow(
                    icon = "📞",
                    title = phone,
                    value = "",
                    clickable = true,
                    accent = true,
                    onClick = { dialPhone(phone) }
                )
            )
        }
        if (!website.isNullOrBlank()) {
            detailsContainer.addView(
                detailRow(
                    icon = "🌐",
                    title = website,
                    value = "",
                    clickable = true,
                    accent = true,
                    onClick = { openWebsite(website) }
                )
            )
        }
        val knownKeys = setOf(
            "address", "street", "house number", "housenumber", "city", "town",
            "village", "state", "postcode", "postal code", "country", "phone",
            "telephone", "open hours", "opening_hours", "hours", "website",
            "url", "source", "coordinates", "coordinate"
        )
        val extraRows = metadata.entries
            .filter { (key, value) ->
                val cleanKey = key.trim().lowercase()
                val cleanValue = value.trim()
                cleanValue.isNotBlank() &&
                    !knownKeys.contains(cleanKey) &&
                    !cleanValue.equals(address, ignoreCase = true) &&
                    !cleanValue.equals(coordsText, ignoreCase = true) &&
                    !cleanValue.equals(title, ignoreCase = true) &&
                    !cleanValue.equals(cleanCategory, ignoreCase = true) &&
                    !looksLikeCoordinates(cleanValue, coordsText)
            }
            .sortedBy { it.key.lowercase() }
        extraRows.forEach { (key, value) ->
            detailsContainer.addView(
                detailRow(
                    icon = "•",
                    title = key,
                    value = value.trim(),
                    clickable = false
                )
            )
        }
        detailsContainer.addView(
            TextView(context).apply {
                text = "Coordinates: $coordsText"
                setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                includeFontPadding = false
                setPadding(dp(28), dp(4), 0, dp(2))
            }
        )

        val savedRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        val homeChip = PhoneUi.chipButton(context, "Set as home", selected = false).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener {
                settingsManager.homeLocation = PlaceCandidate(
                    id = "home",
                    title = title.ifBlank { "Home" },
                    subtitle = address.ifBlank { coordsText },
                    location = candidate.location
                )
                Toast.makeText(context, "Saved as Home", Toast.LENGTH_SHORT).show()
            }
        }
        val workChip = PhoneUi.chipButton(context, "Set as work", selected = false).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener {
                settingsManager.workLocation = PlaceCandidate(
                    id = "work",
                    title = title.ifBlank { "Work" },
                    subtitle = address.ifBlank { coordsText },
                    location = candidate.location
                )
                Toast.makeText(context, "Saved as Work", Toast.LENGTH_SHORT).show()
            }
        }
        savedRow.addView(homeChip)
        savedRow.addView(
            workChip,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(8) }
        )
        sheet.addView(savedRow)

        return sheet
    }

    private fun detailRow(
        icon: String,
        title: String,
        value: String,
        clickable: Boolean,
        accent: Boolean = false,
        onClick: (() -> Unit)? = null,
        trailing: (() -> View?)? = null
    ): LinearLayout {
        val dp = { asValue: Int -> PhoneUi.dp(context, asValue) }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
            if (clickable && onClick != null) {
                isClickable = true
                setOnClickListener { onClick() }
            }
        }
        row.addView(
            TextView(context).apply {
                text = icon
                setTextColor(
                    if (accent) PhoneUi.COLOR_BLUE_LIGHT.toColorInt()
                    else PhoneUi.COLOR_MUTED.toColorInt()
                )
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                gravity = Gravity.CENTER
                includeFontPadding = false
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
            }
        )
        val textColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f
            ).apply { leftMargin = dp(6) }
        }
        textColumn.addView(
            TextView(context).apply {
                text = title
                setTextColor(
                    if (accent) PhoneUi.COLOR_BLUE_LIGHT.toColorInt()
                    else PhoneUi.COLOR_TEXT.toColorInt()
                )
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.create(
                    Typeface.SANS_SERIF,
                    if (value.isBlank()) Typeface.NORMAL else Typeface.BOLD
                )
                includeFontPadding = false
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
        )
        if (value.isNotBlank()) {
            textColumn.addView(
                TextView(context).apply {
                    text = value
                    setTextColor(PhoneUi.COLOR_MUTED.toColorInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    includeFontPadding = false
                    setPadding(0, dp(2), 0, 0)
                    maxLines = 3
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
            )
        }
        row.addView(textColumn)
        trailing?.invoke()?.let { trailingView ->
            row.addView(
                trailingView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = dp(8) }
            )
        }
        return row
    }

    private fun metadataValue(metadata: Map<String, String>, vararg keys: String): String? {
        for (key in keys) {
            val direct = metadata[key]
            if (!direct.isNullOrBlank()) return direct.trim()
            val match = metadata.entries.firstOrNull {
                it.key.equals(key, ignoreCase = true) && it.value.isNotBlank()
            }
            if (match != null) return match.value.trim()
        }
        return null
    }

    private fun looksLikeCoordinates(text: String, coords: String): Boolean {
        if (text.equals(coords, ignoreCase = true)) return true
        return Regex("""^\s*-?\d+(?:\.\d+)?\s*,\s*-?\d+(?:\.\d+)?\s*$""").matches(text)
    }

    private fun copyText(label: String, value: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard == null) {
            Toast.makeText(context, "Could not copy $label", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
        }.onSuccess {
            Toast.makeText(context, "$label copied", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(context, "Could not copy $label", Toast.LENGTH_SHORT).show()
        }
    }

    private fun dialPhone(phone: String) {
        val uri = Uri.parse("tel:${Uri.encode(phone.trim())}")
        openIntent(Intent(Intent.ACTION_DIAL, uri), "Could not open phone")
    }

    private fun openWebsite(website: String) {
        val clean = website.trim()
        val url = if (clean.startsWith("http://", ignoreCase = true) ||
            clean.startsWith("https://", ignoreCase = true)
        ) {
            clean
        } else {
            "https://$clean"
        }
        openIntent(Intent(Intent.ACTION_VIEW, Uri.parse(url)), "Could not open website")
    }

    private fun openIntent(intent: Intent, errorMessage: String) {
        runCatching {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            Toast.makeText(context, errorMessage, Toast.LENGTH_SHORT).show()
        }
    }
}

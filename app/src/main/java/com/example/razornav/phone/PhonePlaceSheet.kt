package com.example.razornav.phone

import android.content.Context
import android.view.View
import com.example.razornav.data.SettingsManager
import com.example.razornav.routing.PlaceCandidate

/**
 * Compatibility wrapper for the new place details card. New phone screens use
 * [PlaceDetailsSheet] directly.
 */
@Deprecated("Use PlaceDetailsSheet")
class PhonePlaceSheet(
    context: Context,
    settingsManager: SettingsManager
) {
    private val delegate = PlaceDetailsSheet(context, settingsManager)

    fun build(
        candidate: PlaceCandidate,
        onDirections: () -> Unit,
        onClose: () -> Unit,
        onGo: (() -> Unit)? = null,
        category: String? = null,
        metadata: Map<String, String> = emptyMap(),
        startWithDetails: Boolean = false
    ): View = delegate.build(
        candidate = candidate,
        onDirections = onDirections,
        onClose = onClose,
        onGo = onGo,
        category = category,
        metadata = metadata,
        startWithDetails = startWithDetails
    )
}

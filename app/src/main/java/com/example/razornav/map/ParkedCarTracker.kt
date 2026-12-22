package com.example.razornav.map

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.location.Location
import androidx.core.content.edit
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import com.example.razornav.data.SettingsManager
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.PlaceCandidate
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

data class ParkedCarPin(
    val location: GeoPoint,
    val savedAtMs: Long
)

/**
 * Local-only parked car persistence. A pin is created only when the user taps
 * Save here, and is cleared after sustained driving above ~20 mph for more
 * than 15 seconds.
 */
class ParkedCarTracker(
    context: Context,
    private val settingsManager: SettingsManager
) {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )
    private var pin: ParkedCarPin? = loadPin()
    private var fastDrivingStartMs: Long = 0L

    init {
        if (!settingsManager.parkedCarPinEnabled) {
            pin = null
            prefs.edit { clear() }
        }
    }

    fun currentPin(): ParkedCarPin? {
        if (!settingsManager.parkedCarPinEnabled) return null
        if (pin == null) pin = loadPin()
        return pin
    }

    /** Tracks speed only to clear a manually saved pin when driving resumes. */
    fun observeLocation(location: Location?, nowMs: Long = System.currentTimeMillis()): ParkedCarPin? {
        if (!settingsManager.parkedCarPinEnabled) {
            if (pin != null) clear(nowMs)
            return null
        }
        val speedMps = if (location?.hasSpeed() == true) location.speed.toDouble() else 0.0

        if (speedMps >= FAST_DRIVE_CLEAR_SPEED_MPS) {
            if (fastDrivingStartMs == 0L) fastDrivingStartMs = nowMs
            if (nowMs - fastDrivingStartMs > FAST_DRIVE_CLEAR_DURATION_MS) {
                clear(nowMs)
            }
            return currentPin()
        }
        fastDrivingStartMs = 0L
        return currentPin()
    }

    /** Disconnecting Android Auto no longer creates a parked pin. */
    @Suppress("UNUSED_PARAMETER")
    fun onAndroidAutoDisconnected(
        location: Location?,
        nowMs: Long = System.currentTimeMillis()
    ): ParkedCarPin? = currentPin()

    fun save(
        latitude: Double,
        longitude: Double,
        nowMs: Long = System.currentTimeMillis(),
        subtitle: String = "Parked car"
    ): ParkedCarPin? {
        if (!settingsManager.parkedCarPinEnabled) return null
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
        val location = GeoPoint(latitude, longitude)
        settingsManager.parkedLocation = PlaceCandidate(
            id = "parked",
            title = "Parked car",
            subtitle = subtitle,
            location = location
        )
        val saved = ParkedCarPin(location, nowMs)
        pin = saved
        prefs.edit {
            putLong(KEY_LAT, java.lang.Double.doubleToRawLongBits(latitude))
            putLong(KEY_LON, java.lang.Double.doubleToRawLongBits(longitude))
            putLong(KEY_SAVED_AT_MS, nowMs)
        }
        return saved
    }

    fun clear(nowMs: Long = System.currentTimeMillis()) {
        pin = null
        fastDrivingStartMs = 0L
        prefs.edit { clear() }
        if (settingsManager.parkedLocation?.id == "parked") {
            settingsManager.parkedLocation = null
        }
    }

    private fun loadPin(): ParkedCarPin? {
        if (!settingsManager.parkedCarPinEnabled) return null
        val savedPlace = settingsManager.parkedLocation
        if (savedPlace == null) {
            if (prefs.contains(KEY_LAT) || prefs.contains(KEY_LON)) {
                prefs.edit { clear() }
            }
            return null
        }
        if (isLegacyAutoSaved(savedPlace.subtitle)) {
            settingsManager.parkedLocation = null
            prefs.edit { clear() }
            return null
        }
        val savedAt = prefs.getLong(KEY_SAVED_AT_MS, 0L)
        return ParkedCarPin(savedPlace.location, savedAt)
    }

    private fun isLegacyAutoSaved(subtitle: String): Boolean {
        val clean = subtitle.trim()
        return clean.equals("Saved when driving ended", ignoreCase = true) ||
            clean.equals("Saved when Android Auto disconnected", ignoreCase = true)
    }

    companion object {
        private const val PREFS_NAME = "razornav_parked_car"
        private const val KEY_LAT = "lat_bits"
        private const val KEY_LON = "lon_bits"
        private const val KEY_SAVED_AT_MS = "saved_at_ms"
        private const val FAST_DRIVE_CLEAR_SPEED_MPS = 8.9
        private const val FAST_DRIVE_CLEAR_DURATION_MS = 15_000L
        private const val STOP_SPEED_MPS = 0.2
    }
}

/** Draws the parked car map pin and re-creates its runtime layer on style loads. */
object ParkedCarPinRenderer {
    const val ICON_ID = "razornav-parked-car-icon"
    const val SOURCE_ID = "razornav-parked-car-source"
    const val LAYER_ID = "razornav-parked-car-layer"

    fun installOrUpdate(style: Style, pin: ParkedCarPin?) {
        if (style.getImage(ICON_ID) == null) {
            style.addImage(ICON_ID, createParkedCarBitmap())
        }
        val feature = pin?.let {
            Feature.fromGeometry(
                Point.fromLngLat(it.location.longitude, it.location.latitude)
            )
        }
        val collection = FeatureCollection.fromFeatures(listOfNotNull(feature))
        val existingSource = style.getSourceAs<GeoJsonSource>(SOURCE_ID)
        if (existingSource != null) {
            existingSource.setGeoJson(collection)
        } else {
            style.addSource(GeoJsonSource(SOURCE_ID, collection))
        }
        if (style.getLayerAs<SymbolLayer>(LAYER_ID) == null) {
            val layer = SymbolLayer(LAYER_ID, SOURCE_ID).withProperties(
                PropertyFactory.iconImage(ICON_ID),
                PropertyFactory.iconSize(0.90f),
                PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
            style.addLayer(layer)
        }
    }

    private fun createParkedCarBitmap(): Bitmap {
        val width = 72
        val height = 92
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        val cx = width / 2f
        val cy = 34f
        val radius = 28f

        val tail = Path().apply {
            moveTo(cx - radius * 0.58f, cy + radius * 0.52f)
            lineTo(cx, height - 6f)
            lineTo(cx + radius * 0.58f, cy + radius * 0.52f)
            close()
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#0F766E".toColorInt()
            style = Paint.Style.FILL
        }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 4.5f
        }
        canvas.drawPath(tail, fill)
        canvas.drawPath(tail, stroke)
        canvas.drawCircle(cx, cy, radius, fill)
        canvas.drawCircle(cx, cy, radius, stroke)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 34f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        val baseline = cy - (text.descent() + text.ascent()) / 2f
        canvas.drawText("P", cx, baseline, text)
        return bitmap
    }
}

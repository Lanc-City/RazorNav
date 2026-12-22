package com.example.razornav.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import com.example.razornav.routing.WazeAlertCategory
import com.example.razornav.routing.WazeLiveAlert
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/** Draws Waze live road alert badges on the shared phone and car map. */
class WazeAlertOverlay {
    private var alerts: List<WazeLiveAlert> = emptyList()

    fun updateAlerts(alerts: List<WazeLiveAlert>, style: Style?) {
        this.alerts = alerts
        style?.let { installOrUpdate(it) }
    }

    fun clear(style: Style?) {
        alerts = emptyList()
        style?.let { installOrUpdate(it) }
    }

    fun installOrUpdate(style: Style) {
        ensureIcon(style, ICON_POLICE, "#1565FF", "P", police = true)
        ensureIcon(style, ICON_CRASH, "#DC2626", "!")
        ensureIcon(style, ICON_HAZARD, "#EA580C", "!")
        ensureIcon(style, ICON_WEATHER, "#7C3AED", "W")
        ensureIcon(style, ICON_ROADWORKS, "#D97706", "R")
        ensureIcon(style, ICON_CLOSURE, "#B91C1C", "X")
        ensureIcon(style, ICON_SPEED_CAMERA, "#D32F2F", "C")
        ensureIcon(style, ICON_RED_LIGHT_CAMERA, "#1E40AF", "L")

        val features = buildAlertFeatures(alerts)
        val collection = FeatureCollection.fromFeatures(features)
        val existingSource = style.getSourceAs<GeoJsonSource>(SOURCE_ID)
        if (existingSource != null) {
            existingSource.setGeoJson(collection)
        } else {
            style.addSource(GeoJsonSource(SOURCE_ID, collection))
        }

        val iconExpression = Expression.match(
            Expression.get(PROP_CATEGORY),
            Expression.literal(ICON_HAZARD),
            Expression.stop(WazeAlertCategory.POLICE.name, ICON_POLICE),
            Expression.stop(WazeAlertCategory.CRASH.name, ICON_CRASH),
            Expression.stop(WazeAlertCategory.HAZARD.name, ICON_HAZARD),
            Expression.stop(WazeAlertCategory.WEATHER.name, ICON_WEATHER),
            Expression.stop(WazeAlertCategory.ROADWORKS.name, ICON_ROADWORKS),
            Expression.stop(WazeAlertCategory.CLOSURE.name, ICON_CLOSURE),
            Expression.stop(WazeAlertCategory.SPEED_CAMERA.name, ICON_SPEED_CAMERA),
            Expression.stop(WazeAlertCategory.RED_LIGHT_CAMERA.name, ICON_RED_LIGHT_CAMERA)
        )
        val iconSizeExpression = Expression.match(
            Expression.get(PROP_CATEGORY),
            Expression.literal(ICON_SIZE_DEFAULT),
            Expression.stop(WazeAlertCategory.POLICE.name, ICON_SIZE_POLICE),
            Expression.stop(WazeAlertCategory.HAZARD.name, ICON_SIZE_HAZARD)
        )
        val allowOverlapExpression = allowOverlapExpression()
        val layerFilter = visibilityFilter()
        val existingLayer = style.getLayerAs<SymbolLayer>(LAYER_ID)
        if (existingLayer != null) {
            existingLayer.setFilter(layerFilter)
            existingLayer.setProperties(
                PropertyFactory.iconImage(iconExpression),
                PropertyFactory.iconSize(iconSizeExpression),
                PropertyFactory.iconAllowOverlap(allowOverlapExpression),
                PropertyFactory.iconIgnorePlacement(allowOverlapExpression)
            )
        } else {
            val layer = SymbolLayer(LAYER_ID, SOURCE_ID).withProperties(
                PropertyFactory.iconImage(iconExpression),
                PropertyFactory.iconSize(iconSizeExpression),
                PropertyFactory.iconAllowOverlap(allowOverlapExpression),
                PropertyFactory.iconIgnorePlacement(allowOverlapExpression)
            )
            layer.setFilter(layerFilter)
            val anchorId = listOf(
                "road-label",
                "settlement-subdivision-label",
                "settlement-label"
            ).firstOrNull { style.getLayer(it) != null }
            if (anchorId != null) {
                style.addLayerBelow(layer, anchorId)
            } else {
                style.addLayer(layer)
            }
        }
        Log.d(
            "WazeLiveAlerts",
            "overlay mounted alerts=${alerts.size} icons=registered layer=$LAYER_ID " +
                "zOrder=${style.layers.indexOfLast { it.id == LAYER_ID }}/${style.layers.size - 1}"
        )
    }

    private fun ensureIcon(
        style: Style,
        iconId: String,
        colorHex: String,
        glyph: String,
        police: Boolean = false
    ) {
        if (style.getImage(iconId) == null) {
            val bitmap = if (police) {
                createPoliceBitmap(colorHex.toColorInt(), glyph)
            } else {
                createAlertBitmap(colorHex.toColorInt(), glyph)
            }
            style.addImage(iconId, bitmap)
        }
    }

    private fun createPoliceBitmap(bgColor: Int, glyph: String): Bitmap {
        val size = 60
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val cx = size / 2f
        val cy = size / 2f

        val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bgColor
            style = Paint.Style.FILL
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 32f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }

        // Bright blue badge with a thick white rim so police stand out from
        // yellow hazard dots and orange traffic lines.
        canvas.drawRoundRect(
            cx - size * 0.44f,
            cy - size * 0.44f,
            cx + size * 0.44f,
            cy + size * 0.44f,
            size * 0.24f,
            size * 0.24f,
            outerPaint
        )
        canvas.drawRoundRect(
            cx - size * 0.38f,
            cy - size * 0.38f,
            cx + size * 0.38f,
            cy + size * 0.38f,
            size * 0.20f,
            size * 0.20f,
            fillPaint
        )
        val textY = cy - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(glyph, cx, textY, textPaint)
        return bitmap
    }

    private fun createAlertBitmap(bgColor: Int, glyph: String): Bitmap {
        val size = 60
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val cx = size / 2f
        val cy = size / 2f

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bgColor
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 4.5f
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 30f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }

        canvas.drawCircle(cx, cy, size * 0.40f, fillPaint)
        canvas.drawCircle(cx, cy, size * 0.40f, borderPaint)
        val textY = cy - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(glyph, cx, textY, textPaint)
        return bitmap
    }

    companion object {
        const val SOURCE_ID = "razornav-waze-alerts-source"
        const val LAYER_ID = "razornav-waze-alerts-layer"
        const val PROP_CATEGORY = "category"
        const val PROP_CONFIDENCE = "confidence"
        const val PROP_RELIABILITY = "reliability"
        const val HAZARD_MIN_ZOOM = 13.5
        const val HAZARD_MIN_CONFIDENCE = 1
        const val HAZARD_MIN_RELIABILITY = 6
        private const val ICON_POLICE = "razornav-waze-icon-police"
        private const val ICON_CRASH = "razornav-waze-icon-crash"
        private const val ICON_HAZARD = "razornav-waze-icon-hazard"
        private const val ICON_WEATHER = "razornav-waze-icon-weather"
        private const val ICON_ROADWORKS = "razornav-waze-icon-roadworks"
        private const val ICON_CLOSURE = "razornav-waze-icon-closure"
        private const val ICON_SPEED_CAMERA = "razornav-waze-icon-speed-camera"
        private const val ICON_RED_LIGHT_CAMERA = "razornav-waze-icon-red-light-camera"
        private const val PROP_ID = "id"
        private const val PROP_LABEL = "label"
        private const val ICON_SIZE_DEFAULT = 0.72f
        private const val ICON_SIZE_POLICE = 0.84f
        private const val ICON_SIZE_HAZARD = 0.62f

        val HIGH_PRIORITY_CATEGORIES: Set<WazeAlertCategory> = setOf(
            WazeAlertCategory.POLICE,
            WazeAlertCategory.CRASH,
            WazeAlertCategory.CLOSURE,
            WazeAlertCategory.ROADWORKS,
            WazeAlertCategory.WEATHER
        )

        fun isHighPriority(category: WazeAlertCategory): Boolean =
            category in HIGH_PRIORITY_CATEGORIES

        fun allowsIconOverlap(category: WazeAlertCategory): Boolean =
            category != WazeAlertCategory.HAZARD

        /** High-priority pins stay visible at all zooms; low-confidence hazards wait for close zoom. */
        fun shouldShowAlert(alert: WazeLiveAlert, zoom: Double): Boolean {
            if (alert.category != WazeAlertCategory.HAZARD) return true
            if (zoom >= HAZARD_MIN_ZOOM) return true
            if ((alert.confidence ?: 0) >= HAZARD_MIN_CONFIDENCE) return true
            return (alert.reliability ?: 0) >= HAZARD_MIN_RELIABILITY
        }

        fun visibleAlerts(alerts: List<WazeLiveAlert>, zoom: Double): List<WazeLiveAlert> =
            alerts.filter { shouldShowAlert(it, zoom) }

        fun buildAlertFeatures(
            alerts: List<WazeLiveAlert>,
            zoom: Double? = null
        ): List<Feature> {
            val source = if (zoom != null) visibleAlerts(alerts, zoom) else alerts
            return source.map { alert ->
                Feature.fromGeometry(
                    Point.fromLngLat(alert.location.longitude, alert.location.latitude)
                ).apply {
                    addStringProperty(PROP_ID, alert.id)
                    addStringProperty(PROP_CATEGORY, alert.category.name)
                    addNumberProperty(PROP_CONFIDENCE, alert.confidence ?: 0)
                    addNumberProperty(PROP_RELIABILITY, alert.reliability ?: 0)
                    alert.title?.let { addStringProperty(PROP_LABEL, it) }
                }
            }
        }

        fun visibilityFilter(): Expression = Expression.any(
            Expression.neq(
                Expression.coalesce(Expression.get(PROP_CATEGORY), Expression.literal("")),
                Expression.literal(WazeAlertCategory.HAZARD.name)
            ),
            Expression.gte(
                Expression.zoom(),
                Expression.literal(HAZARD_MIN_ZOOM)
            ),
            Expression.gte(
                Expression.coalesce(Expression.get(PROP_CONFIDENCE), Expression.literal(0)),
                Expression.literal(HAZARD_MIN_CONFIDENCE)
            ),
            Expression.gte(
                Expression.coalesce(Expression.get(PROP_RELIABILITY), Expression.literal(0)),
                Expression.literal(HAZARD_MIN_RELIABILITY)
            )
        )

        fun allowOverlapExpression(): Expression = Expression.neq(
            Expression.coalesce(Expression.get(PROP_CATEGORY), Expression.literal("")),
            Expression.literal(WazeAlertCategory.HAZARD.name)
        )
    }
}

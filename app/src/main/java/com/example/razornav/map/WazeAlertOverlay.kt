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
        ensureIcon(style, ICON_POLICE, "#1D4ED8", "P")
        ensureIcon(style, ICON_CRASH, "#DC2626", "!")
        ensureIcon(style, ICON_HAZARD, "#EA580C", "!")
        ensureIcon(style, ICON_WEATHER, "#7C3AED", "W")
        ensureIcon(style, ICON_ROADWORKS, "#D97706", "R")
        ensureIcon(style, ICON_CLOSURE, "#B91C1C", "X")
        ensureIcon(style, ICON_SPEED_CAMERA, "#D32F2F", "C")
        ensureIcon(style, ICON_RED_LIGHT_CAMERA, "#1E40AF", "L")

        val features = alerts.map { alert ->
            Feature.fromGeometry(
                Point.fromLngLat(alert.location.longitude, alert.location.latitude)
            ).apply {
                addStringProperty(PROP_ID, alert.id)
                addStringProperty(PROP_CATEGORY, alert.category.name)
                alert.title?.let { addStringProperty(PROP_LABEL, it) }
            }
        }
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
        val existingLayer = style.getLayerAs<SymbolLayer>(LAYER_ID)
        if (existingLayer != null) {
            existingLayer.setProperties(
                PropertyFactory.iconImage(iconExpression),
                PropertyFactory.iconSize(0.88f),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
        } else {
            val layer = SymbolLayer(LAYER_ID, SOURCE_ID).withProperties(
                PropertyFactory.iconImage(iconExpression),
                PropertyFactory.iconSize(0.88f),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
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

    private fun ensureIcon(style: Style, iconId: String, colorHex: String, glyph: String) {
        if (style.getImage(iconId) == null) {
            style.addImage(iconId, createAlertBitmap(colorHex.toColorInt(), glyph))
        }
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
        private const val ICON_POLICE = "razornav-waze-icon-police"
        private const val ICON_CRASH = "razornav-waze-icon-crash"
        private const val ICON_HAZARD = "razornav-waze-icon-hazard"
        private const val ICON_WEATHER = "razornav-waze-icon-weather"
        private const val ICON_ROADWORKS = "razornav-waze-icon-roadworks"
        private const val ICON_CLOSURE = "razornav-waze-icon-closure"
        private const val ICON_SPEED_CAMERA = "razornav-waze-icon-speed-camera"
        private const val ICON_RED_LIGHT_CAMERA = "razornav-waze-icon-red-light-camera"
        private const val PROP_ID = "id"
        private const val PROP_CATEGORY = "category"
        private const val PROP_LABEL = "label"
    }
}

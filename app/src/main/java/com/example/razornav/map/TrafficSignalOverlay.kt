package com.example.razornav.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import com.example.razornav.routing.GeoPoint
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

class TrafficSignalOverlay(
    private val distanceMeters: (GeoPoint, GeoPoint) -> Double
) {
    private var signalPoints: List<GeoPoint> = emptyList()

    fun updateSignals(signals: List<GeoPoint>, anchor: GeoPoint, style: Style?) {
        if (signals.isEmpty()) {
            val farFromAll = signalPoints.isEmpty() ||
                    signalPoints.all { distanceMeters(anchor, it) > HOLD_RADIUS_METERS }
            if (!farFromAll) {
                style?.let { installOrUpdate(it) }
                return
            }
        }
        signalPoints = signals
        style?.let { installOrUpdate(it) }
    }

    fun clearSignals(style: Style?) {
        signalPoints = emptyList()
        style?.let { installOrUpdate(it) }
    }

    fun installOrUpdate(style: Style) {
        if (style.getImage(ICON_ID) == null) {
            style.addImage(ICON_ID, createSignalBitmap())
        }

        val dedupedSignals = buildList {
            for (pt in signalPoints) {
                if (none { existing -> distanceMeters(existing, pt) < DEDUP_DISTANCE_METERS }) {
                    add(pt)
                }
            }
        }

        val features = dedupedSignals.map { pt ->
            Feature.fromGeometry(Point.fromLngLat(pt.longitude, pt.latitude))
        }
        val collection = FeatureCollection.fromFeatures(features)

        val existingSource = style.getSourceAs<GeoJsonSource>(SOURCE_ID)
        if (existingSource != null) {
            existingSource.setGeoJson(collection)
        } else {
            style.addSource(GeoJsonSource(SOURCE_ID, collection))
        }

        val existingLayer = style.getLayerAs<SymbolLayer>(LAYER_ID)
        if (existingLayer != null) {
            existingLayer.setProperties(
                PropertyFactory.iconImage(ICON_ID),
                PropertyFactory.iconSize(1.05f),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
        } else {
            val layer = SymbolLayer(LAYER_ID, SOURCE_ID).withProperties(
                PropertyFactory.iconImage(ICON_ID),
                PropertyFactory.iconSize(1.05f),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
            style.addLayer(layer)
        }
    }

    private fun createSignalBitmap(): Bitmap {
        val width = 56
        val height = 116
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        val rect = RectF(4f, 4f, width - 4f, height - 4f)

        val housingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#1A202C".toColorInt()
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(rect, 16f, 16f, housingPaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#FFFFFF".toColorInt()
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        canvas.drawRoundRect(rect, 16f, 16f, borderPaint)

        val cx = width / 2f
        val lensRadius = 11f
        val redPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = "#EF4444".toColorInt() }
        val yellowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = "#FACC15".toColorInt() }
        val greenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = "#22C55E".toColorInt() }

        canvas.drawCircle(cx, 30f, lensRadius, redPaint)
        canvas.drawCircle(cx, 58f, lensRadius, yellowPaint)
        canvas.drawCircle(cx, 86f, lensRadius, greenPaint)
        return bitmap
    }

    companion object {
        const val ICON_ID = "razornav-traffic-signal-icon"
        const val SOURCE_ID = "razornav-traffic-signals-source"
        const val LAYER_ID = "razornav-traffic-signals-layer"
        private const val DEDUP_DISTANCE_METERS = 15.0
        private const val HOLD_RADIUS_METERS = 1500.0
    }
}
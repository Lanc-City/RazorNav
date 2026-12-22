package com.example.razornav.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.SpeedCameraGeo
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/**
 * Kite-style intersection traffic-light layer. Draws a crisp vertical
 * red/yellow/green signal bitmap for OpenStreetMap `highway=traffic_signals`
 * nodes. Signals come from [com.example.razornav.routing.TrafficSignals], not
 * from the camera alert list, so they never raise a camera warning banner.
 * The image, source and layer are installed again on every style load, and
 * the layer is added last so it sits above roads, casings and the route line.
 */
class TrafficSignalOverlay {
    private var enabled: Boolean = true
    private var signals: List<GeoPoint> = emptyList()
    private var activeStyle: Style? = null

    fun setEnabled(enabled: Boolean) {
        if (this.enabled == enabled) return
        this.enabled = enabled
        render()
    }

    fun setSignals(signals: List<GeoPoint>) {
        val next = dedupe(signals)
        if (next == this.signals) return
        this.signals = next
        render()
    }

    fun clear(style: Style?) {
        signals = emptyList()
        if (style != null) activeStyle = style
        render()
    }

    fun installOrUpdate(style: Style) {
        activeStyle = style
        if (style.getImage(ICON_ID) == null) {
            style.addImage(ICON_ID, createSignalBitmap())
        }
        if (style.getSourceAs<GeoJsonSource>(SOURCE_ID) == null) {
            style.addSource(
                GeoJsonSource(SOURCE_ID, FeatureCollection.fromFeatures(emptyList()))
            )
        }
        if (style.getLayerAs<SymbolLayer>(LAYER_ID) == null) {
            val layer = SymbolLayer(LAYER_ID, SOURCE_ID).apply {
                minZoom = MIN_ZOOM
                setProperties(
                    PropertyFactory.iconImage(ICON_ID),
                    PropertyFactory.iconSize(
                        Expression.interpolate(
                            Expression.linear(),
                            Expression.zoom(),
                            Expression.stop(14, 1.0f),
                            Expression.stop(17, 1.25f)
                        )
                    ),
                    PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true)
                )
            }
            style.addLayer(layer)
        }
        render()
    }

    private fun render() {
        val style = activeStyle ?: return
        val source = style.getSourceAs<GeoJsonSource>(SOURCE_ID) ?: return
        val features = if (!enabled) {
            emptyList()
        } else {
            signals.map { point ->
                val lngLat = lngLat(point)
                Feature.fromGeometry(Point.fromLngLat(lngLat[0], lngLat[1]))
            }
        }
        source.setGeoJson(FeatureCollection.fromFeatures(features))
        val layers = style.layers
        val index = layers.indexOfFirst { it.id == LAYER_ID }
        val topId = layers.lastOrNull()?.id
        Log.d(
            "TrafficSignals",
            "overlay enabled=$enabled signals=${signals.size} image=${style.getImage(ICON_ID) != null} " +
                "z=${if (index >= 0) index + 1 else 0}/${layers.size} top=$topId " +
                "aboveRoute=${isAbove(style, "razornav-route-layer")}"
        )
    }

    private fun isAbove(style: Style, otherLayerId: String): Boolean {
        val layers = style.layers
        val own = layers.indexOfFirst { it.id == LAYER_ID }
        val other = layers.indexOfFirst { it.id == otherLayerId }
        return own >= 0 && (other < 0 || own > other)
    }

    private fun dedupe(points: List<GeoPoint>): List<GeoPoint> {
        val out = ArrayList<GeoPoint>(points.size)
        for (point in points) {
            if (out.none { existing ->
                    SpeedCameraGeo.distanceMeters(existing, point) < DEDUP_DISTANCE_METERS
                }
            ) {
                out.add(point)
            }
        }
        return out
    }

    private fun createSignalBitmap(): Bitmap {
        val width = 56
        val height = 116
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        val outer = RectF(0f, 0f, width.toFloat(), height.toFloat())
        val white = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#FFFFFF".toColorInt()
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(outer, 18f, 18f, white)
        val housingRect = RectF(5f, 5f, width - 5f, height - 5f)
        val housing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#263238".toColorInt()
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(housingRect, 14f, 14f, housing)
        val cx = width / 2f
        val lensRadius = 11.5f
        val lenses = listOf(
            28f to "#FF3B30".toColorInt(),
            58f to "#FFB300".toColorInt(),
            88f to "#34C759".toColorInt()
        )
        for ((cy, color) in lenses) {
            val lens = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.FILL
            }
            canvas.drawCircle(cx, cy, lensRadius, lens)
        }
        return bitmap
    }

    companion object {
        const val ICON_ID = "razornav-traffic-signal-icon"
        const val SOURCE_ID = "razornav-traffic-signals-source"
        const val LAYER_ID = "razornav-traffic-signals-layer"
        private const val MIN_ZOOM = 14.0f
        private const val DEDUP_DISTANCE_METERS = 15.0

        /** GeoJSON coordinate order: [longitude, latitude]. */
        fun lngLat(point: GeoPoint): DoubleArray =
            doubleArrayOf(point.longitude, point.latitude)
    }
}

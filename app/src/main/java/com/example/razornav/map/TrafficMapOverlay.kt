package com.example.razornav.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.HazardKind
import com.example.razornav.routing.NearbyHazard
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

enum class TrafficSeverity {
    LIGHT,
    HEAVY
}

data class TrafficSlowdownMark(
    val id: String,
    val severity: TrafficSeverity,
    val points: List<GeoPoint>,
    val label: String? = null
)

class TrafficMapOverlay {

    private var currentSlowdowns: List<TrafficSlowdownMark> = emptyList()
    private var currentHazards: List<NearbyHazard> = emptyList()
    private var isDarkMode: Boolean = false

    fun setDarkMode(dark: Boolean) {
        isDarkMode = dark
    }

    fun updateTrafficMarks(
        style: Style?,
        slowdowns: List<TrafficSlowdownMark>,
        hazards: List<NearbyHazard> = currentHazards
    ) {
        currentSlowdowns = slowdowns
        currentHazards = hazards
        render(style)
    }

    fun updateHazards(
        style: Style?,
        hazards: List<NearbyHazard>
    ) {
        currentHazards = hazards
        render(style)
    }

    fun clear(style: Style?) {
        currentSlowdowns = emptyList()
        currentHazards = emptyList()
        render(style)
    }

    fun render(style: Style?) {
        val activeStyle = style ?: return
        ensureStyleObjects(activeStyle)

        val lineFeatures = buildSlowdownLineFeatures(currentSlowdowns)
        val markerFeatures = buildMarkerFeatures(currentSlowdowns, currentHazards)

        activeStyle.getSourceAs<GeoJsonSource>(SLOWDOWN_LINE_SOURCE_ID)
            ?.setGeoJson(FeatureCollection.fromFeatures(lineFeatures))
        activeStyle.getSourceAs<GeoJsonSource>(TRAFFIC_MARKER_SOURCE_ID)
            ?.setGeoJson(FeatureCollection.fromFeatures(markerFeatures))

        val haloColor = if (isDarkMode) "#0B1628".toColorInt() else Color.WHITE

        activeStyle.getLayerAs<LineLayer>(SLOWDOWN_LINE_LAYER_ID)?.setProperties(
            PropertyFactory.lineColor(
                Expression.match(
                    Expression.get(PROP_SEVERITY),
                    Expression.literal("#FF9100".toColorInt()),
                    Expression.stop(TrafficSeverity.HEAVY.name, "#FF3B30".toColorInt()),
                    Expression.stop(TrafficSeverity.LIGHT.name, "#FF9500".toColorInt())
                )
            ),
            PropertyFactory.lineWidth(9.5f),
            PropertyFactory.lineOpacity(0.96f)
        )
        activeStyle.getLayerAs<CircleLayer>(TRAFFIC_HALO_LAYER_ID)?.setProperties(
            PropertyFactory.circleColor(haloColor),
            PropertyFactory.circleRadius(14f),
            PropertyFactory.circleOpacity(0.90f)
        )
    }

    private fun ensureStyleObjects(style: Style) {
        if (style.getImage(ICON_TRAFFIC_HEAVY) == null) {
            style.addImage(ICON_TRAFFIC_HEAVY, createBadgeBitmap("#FF3B30".toColorInt(), "!"))
        }
        if (style.getImage(ICON_TRAFFIC_LIGHT) == null) {
            style.addImage(ICON_TRAFFIC_LIGHT, createBadgeBitmap("#FF9500".toColorInt(), "~"))
        }
        if (style.getImage(ICON_HAZARD) == null) {
            style.addImage(ICON_HAZARD, createBadgeBitmap("#FFB300".toColorInt(), "!"))
        }

        if (style.getSourceAs<GeoJsonSource>(SLOWDOWN_LINE_SOURCE_ID) == null) {
            style.addSource(
                GeoJsonSource(SLOWDOWN_LINE_SOURCE_ID, FeatureCollection.fromFeatures(emptyList()))
            )
        }
        if (style.getSourceAs<GeoJsonSource>(TRAFFIC_MARKER_SOURCE_ID) == null) {
            style.addSource(
                GeoJsonSource(TRAFFIC_MARKER_SOURCE_ID, FeatureCollection.fromFeatures(emptyList()))
            )
        }

        if (style.getLayer(SLOWDOWN_LINE_LAYER_ID) == null) {
            val lineLayer = LineLayer(SLOWDOWN_LINE_LAYER_ID, SLOWDOWN_LINE_SOURCE_ID).withProperties(
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineColor("#FF9500".toColorInt()),
                PropertyFactory.lineWidth(9.5f),
                PropertyFactory.lineOpacity(0.96f)
            )
            addLayerSafely(style, lineLayer)
        }

        if (style.getLayer(TRAFFIC_HALO_LAYER_ID) == null) {
            val haloLayer = CircleLayer(TRAFFIC_HALO_LAYER_ID, TRAFFIC_MARKER_SOURCE_ID).withProperties(
                PropertyFactory.circleRadius(14f),
                PropertyFactory.circleColor(Color.WHITE),
                PropertyFactory.circleOpacity(0.90f)
            )
            addLayerSafely(style, haloLayer)
        }

        if (style.getLayer(TRAFFIC_SYMBOL_LAYER_ID) == null) {
            val symbolLayer = SymbolLayer(TRAFFIC_SYMBOL_LAYER_ID, TRAFFIC_MARKER_SOURCE_ID).withProperties(
                PropertyFactory.iconImage(Expression.get(PROP_ICON)),
                PropertyFactory.iconSize(0.88f),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
            addLayerSafely(style, symbolLayer)
        }
    }

    private fun addLayerSafely(style: Style, layer: Layer) {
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

    private fun buildSlowdownLineFeatures(slowdowns: List<TrafficSlowdownMark>): List<Feature> {
        val features = mutableListOf<Feature>()
        for (mark in slowdowns) {
            if (mark.points.size >= 2) {
                val coords = mark.points.map { Point.fromLngLat(it.longitude, it.latitude) }
                val feature = Feature.fromGeometry(LineString.fromLngLats(coords)).apply {
                    addStringProperty(PROP_ID, mark.id)
                    addStringProperty(PROP_SEVERITY, mark.severity.name)
                    mark.label?.let { addStringProperty(PROP_LABEL, it) }
                }
                features.add(feature)
            }
        }
        return features
    }

    private fun buildMarkerFeatures(
        slowdowns: List<TrafficSlowdownMark>,
        hazards: List<NearbyHazard>
    ): List<Feature> {
        val features = mutableListOf<Feature>()

        for (mark in slowdowns) {
            val anchor = mark.points.getOrNull(mark.points.size / 2) ?: continue
            val iconName = when (mark.severity) {
                TrafficSeverity.HEAVY -> ICON_TRAFFIC_HEAVY
                TrafficSeverity.LIGHT -> ICON_TRAFFIC_LIGHT
            }
            val feature = Feature.fromGeometry(Point.fromLngLat(anchor.longitude, anchor.latitude)).apply {
                addStringProperty(PROP_ID, mark.id)
                addStringProperty(PROP_ICON, iconName)
                mark.label?.let { addStringProperty(PROP_LABEL, it) }
            }
            features.add(feature)
        }

        for (hazard in hazards) {
            val iconName = when (hazard.type) {
                HazardKind.SCHOOL_ZONE, HazardKind.RAILROAD_CROSSING -> ICON_HAZARD
            }
            val feature = Feature.fromGeometry(
                Point.fromLngLat(hazard.location.longitude, hazard.location.latitude)
            ).apply {
                addStringProperty(PROP_ID, hazard.id)
                addStringProperty(PROP_ICON, iconName)
                hazard.name?.let { addStringProperty(PROP_LABEL, it) }
            }
            features.add(feature)
        }

        return features
    }

    private fun createBadgeBitmap(bgColor: Int, glyph: String): Bitmap {
        val size = 56
        val bmp = createBitmap(size, size)
        val canvas = Canvas(bmp)
        val cx = size / 2f
        val cy = size / 2f

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bgColor
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 28f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }

        canvas.drawCircle(cx, cy, size * 0.4f, fillPaint)
        canvas.drawCircle(cx, cy, size * 0.4f, borderPaint)
        val textY = cy - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(glyph, cx, textY, textPaint)
        return bmp
    }

    fun toLatLngList(points: List<GeoPoint>): List<LatLng> =
        points.map { LatLng(it.latitude, it.longitude) }

    companion object {
        private const val SLOWDOWN_LINE_SOURCE_ID = "razornav-traffic-slowdown-line-source"
        private const val TRAFFIC_MARKER_SOURCE_ID = "razornav-traffic-marker-source"

        private const val SLOWDOWN_LINE_LAYER_ID = "razornav-traffic-slowdown-line-layer"
        private const val TRAFFIC_HALO_LAYER_ID = "razornav-traffic-halo-layer"
        private const val TRAFFIC_SYMBOL_LAYER_ID = "razornav-traffic-symbol-layer"

        private const val ICON_TRAFFIC_HEAVY = "razornav-icon-traffic-heavy"
        private const val ICON_TRAFFIC_LIGHT = "razornav-icon-traffic-light"
        private const val ICON_HAZARD = "razornav-icon-hazard"

        private const val PROP_ID = "id"
        private const val PROP_ICON = "icon"
        private const val PROP_SEVERITY = "severity"
        private const val PROP_LABEL = "label"
    }
}
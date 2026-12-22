package com.example.razornav.map

import com.example.razornav.routing.WazeTrafficJam
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/** Draws Waze traffic jam lines on the shared phone and car map. */
class WazeTrafficOverlay {
    private var jams: List<WazeTrafficJam> = emptyList()

    fun updateJams(jams: List<WazeTrafficJam>, style: Style?) {
        this.jams = jams
        style?.let { installOrUpdate(it) }
    }

    fun clear(style: Style?) {
        jams = emptyList()
        style?.let { installOrUpdate(it) }
    }

    fun installOrUpdate(style: Style) {
        val features = buildTrafficFeatures(jams)
        val collection = FeatureCollection.fromFeatures(features)
        val existingSource = style.getSourceAs<GeoJsonSource>(SOURCE_ID)
        if (existingSource != null) {
            existingSource.setGeoJson(collection)
        } else {
            style.addSource(GeoJsonSource(SOURCE_ID, collection))
        }

        // The hex string is stored directly on every feature, so the layer can
        // never fall back to black if a level value is missing or unexpected.
        val colorExpression = Expression.toColor(
            Expression.coalesce(
                Expression.get(PROP_COLOR),
                Expression.literal(RouteTrafficColors.AMBER_HEX)
            )
        )
        val existingLayer = style.getLayerAs<LineLayer>(LAYER_ID)
        if (existingLayer != null) {
            existingLayer.setProperties(
                PropertyFactory.lineColor(colorExpression),
                PropertyFactory.lineWidth(8.0f),
                PropertyFactory.lineOpacity(0.92f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
        } else {
            val layer = LineLayer(LAYER_ID, SOURCE_ID).withProperties(
                PropertyFactory.lineColor(colorExpression),
                PropertyFactory.lineWidth(8.0f),
                PropertyFactory.lineOpacity(0.92f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
            )
            addLayerAtProperZOrder(style, layer)
        }
    }

    private fun addLayerAtProperZOrder(style: Style, layer: LineLayer) {
        val routeAnchor = listOf(ROUTE_CASING_LAYER_ID, ROUTE_LAYER_ID)
            .firstOrNull { style.getLayer(it) != null }
        if (routeAnchor != null) {
            style.addLayerBelow(layer, routeAnchor)
            return
        }
        if (style.getLayer(WazeAlertOverlay.LAYER_ID) != null) {
            style.addLayerBelow(layer, WazeAlertOverlay.LAYER_ID)
            return
        }
        val labelAnchor = listOf(
            "road_label",
            "road-label",
            "settlement-subdivision-label",
            "settlement-label",
            "place_city_town",
            "poi_label"
        ).firstOrNull { style.getLayer(it) != null }
        if (labelAnchor != null) {
            style.addLayerBelow(layer, labelAnchor)
        } else {
            style.addLayer(layer)
        }
    }

    companion object {
        const val SOURCE_ID = "razornav-waze-traffic-source"
        const val LAYER_ID = "razornav-waze-traffic-layer"
        const val PROP_COLOR = "color"
        private const val ROUTE_CASING_LAYER_ID = "razornav-route-casing-layer"
        private const val ROUTE_LAYER_ID = "razornav-route-layer"
        private const val PROP_ID = "id"
        private const val PROP_LEVEL = "level"

        fun colorHexForLevel(level: Int): String? = when {
            level <= 0 -> null
            level <= 2 -> RouteTrafficColors.AMBER_HEX
            level == 3 -> RouteTrafficColors.ORANGE_HEX
            else -> RouteTrafficColors.RED_HEX
        }

        fun buildTrafficFeatures(jams: List<WazeTrafficJam>): List<Feature> = jams
            .filter { it.level > 0 && it.points.size >= 2 }
            .mapNotNull { jam ->
                val colorHex = colorHexForLevel(jam.level) ?: return@mapNotNull null
                val points = jam.points.map {
                    Point.fromLngLat(it.longitude, it.latitude)
                }
                Feature.fromGeometry(LineString.fromLngLats(points)).apply {
                    addStringProperty(PROP_ID, jam.id)
                    addNumberProperty(PROP_LEVEL, RouteTrafficColors.normalizedLevel(jam.level))
                    addStringProperty(PROP_COLOR, colorHex)
                }
            }
    }
}

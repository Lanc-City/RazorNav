package com.example.razornav.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.RoadFeature
import com.example.razornav.routing.RoadFeatureKind
import com.example.razornav.routing.SpeedCamera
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
 * Renders stop signs as clustered, approach-filtered map pins. Intersection
 * traffic lights use [TrafficSignalOverlay] instead, which draws all fetched
 * signals without a heading or approach filter. The runtime source and layer
 * are re-created on every MapLibre style load (Day, Dusk and Night).
 */
class IntersectionSignLayerController {
    private var enabled: Boolean = true
    private var controls: List<RoadFeature> = emptyList()
    private var vehicleLocation: GeoPoint? = null
    private var headingDeg: Double? = null
    private var speedMps: Float = 0f
    private var routeWaypoints: List<GeoPoint> = emptyList()
    private var isNavigating: Boolean = false
    private var activeStyle: Style? = null

    fun setEnabled(enabled: Boolean) {
        if (this.enabled == enabled) return
        this.enabled = enabled
        renderToStyle()
    }

    fun setControls(features: List<RoadFeature>) {
        val next = features.filter {
            it.kind == RoadFeatureKind.STOP_SIGN
        }
        if (next == controls) return
        controls = next
        renderToStyle()
    }

    fun updateApproach(
        location: GeoPoint?,
        headingDeg: Double?,
        speedMps: Float,
        routeWaypoints: List<GeoPoint>,
        isNavigating: Boolean
    ) {
        val changed = this.vehicleLocation != location ||
            this.headingDeg != headingDeg ||
            this.speedMps != speedMps ||
            this.routeWaypoints != routeWaypoints ||
            this.isNavigating != isNavigating
        if (!changed) return
        this.vehicleLocation = location
        this.headingDeg = headingDeg
        this.speedMps = speedMps
        this.routeWaypoints = routeWaypoints
        this.isNavigating = isNavigating
        renderToStyle()
    }

    fun clear(style: Style?) {
        activeStyle = style
        if (style != null) {
            style.getSourceAs<GeoJsonSource>(SOURCE_ID)
                ?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        }
    }

    /** Installs or re-attaches the runtime source, icon and layer. */
    fun installOrUpdate(style: Style) {
        activeStyle = style
        if (style.getImage(STOP_ICON_ID) == null) {
            style.addImage(STOP_ICON_ID, createStopSignBitmap())
        }
        if (style.getImage(SIGNAL_ICON_ID) == null) {
            style.addImage(SIGNAL_ICON_ID, createTrafficSignalBitmap())
        }

        val collection = FeatureCollection.fromFeatures(buildFeatures())
        val existingSource = style.getSourceAs<GeoJsonSource>(SOURCE_ID)
        if (existingSource != null) {
            existingSource.setGeoJson(collection)
        } else {
            style.addSource(GeoJsonSource(SOURCE_ID, collection))
        }

        val iconExpression = Expression.match(
            Expression.get(PROP_KIND),
            Expression.literal(SIGNAL_ICON_ID),
            Expression.stop(RoadFeatureKind.STOP_SIGN.name, STOP_ICON_ID),
            Expression.stop(RoadFeatureKind.TRAFFIC_SIGNAL.name, SIGNAL_ICON_ID)
        )
        val existingLayer = style.getLayerAs<SymbolLayer>(LAYER_ID)
        if (existingLayer != null) {
            existingLayer.setProperties(
                PropertyFactory.iconImage(iconExpression),
                PropertyFactory.iconSize(0.85f),
                PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
            existingLayer.minZoom = MIN_ZOOM
        } else {
            val layer = SymbolLayer(LAYER_ID, SOURCE_ID).apply {
                minZoom = MIN_ZOOM
                setProperties(
                    PropertyFactory.iconImage(iconExpression),
                    PropertyFactory.iconSize(0.85f),
                    PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true)
                )
            }
            style.addLayer(layer)
        }
    }

    private fun renderToStyle() {
        val style = activeStyle ?: return
        if (style.getSourceAs<GeoJsonSource>(SOURCE_ID) == null ||
            style.getLayerAs<SymbolLayer>(LAYER_ID) == null
        ) {
            installOrUpdate(style)
        } else if (!enabled) {
            style.getSourceAs<GeoJsonSource>(SOURCE_ID)
                ?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        } else {
            style.getSourceAs<GeoJsonSource>(SOURCE_ID)
                ?.setGeoJson(FeatureCollection.fromFeatures(buildFeatures()))
        }
    }

    private fun buildFeatures(): List<Feature> {
        if (!enabled) return emptyList()
        val location = vehicleLocation ?: return emptyList()
        val heading = headingDeg ?: return emptyList()

        val clustered = clusterTrafficSignals(controls)
        val maxDistance = if (speedMps >= HIGH_SPEED_THRESHOLD_MPS) {
            HIGH_SPEED_MAX_DISTANCE_METERS
        } else {
            LOW_SPEED_MAX_DISTANCE_METERS
        }

        val matches = mutableListOf<Pair<GeoPoint, RoadFeatureKind>>()
        for (control in clustered) {
            val distance = SpeedCameraGeo.distanceMeters(location, control.location)
            if (distance > maxDistance) continue
            val bearing = SpeedCameraGeo.bearingDegrees(location, control.location)
            if (SpeedCameraGeo.angularDifferenceDegrees(bearing, heading) >
                MAX_BEARING_ANGLE_DEGREES
            ) continue
            if (!passesDirectionFilter(control, heading)) continue
            if (isNavigating && routeWaypoints.size >= 2) {
                val corridor = SpeedCameraGeo.distanceToPolylineMeters(
                    control.location,
                    routeWaypoints
                )
                if (corridor > MAX_ROUTE_CORRIDOR_METERS) continue
            }
            matches.add(control.location to control.kind)
        }

        return matches
            .sortedBy { SpeedCameraGeo.distanceMeters(location, it.first) }
            .take(MAX_VISIBLE_PINS)
            .map { (point, kind) ->
                Feature.fromGeometry(Point.fromLngLat(point.longitude, point.latitude)).apply {
                    addStringProperty(PROP_KIND, kind.name)
                }
            }
    }

    private fun clusterTrafficSignals(features: List<RoadFeature>): List<RoadFeature> {
        val stopSigns = features.filter { it.kind == RoadFeatureKind.STOP_SIGN }
        val signals = features.filter { it.kind == RoadFeatureKind.TRAFFIC_SIGNAL }
        val clusters = mutableListOf<MutableList<RoadFeature>>()
        for (signal in signals) {
            val cluster = clusters.firstOrNull { group ->
                group.any {
                    SpeedCameraGeo.distanceMeters(it.location, signal.location) <=
                        SIGNAL_CLUSTER_RADIUS_METERS
                }
            }
            if (cluster != null) cluster.add(signal) else clusters.add(mutableListOf(signal))
        }
        val clusteredSignals = clusters.map { group ->
            if (group.size == 1) {
                group.first()
            } else {
                val lat = group.sumOf { it.location.latitude } / group.size
                val lon = group.sumOf { it.location.longitude } / group.size
                val directionSource = group.firstOrNull { it.directionDegrees != null }
                    ?: group.first()
                directionSource.copy(
                    id = group.minOf { it.id },
                    location = GeoPoint(lat, lon)
                )
            }
        }
        return stopSigns + clusteredSignals
    }

    private fun passesDirectionFilter(control: RoadFeature, headingDeg: Double): Boolean {
        val tag = control.directionTag?.trim()?.lowercase(java.util.Locale.US)
        if (tag.isNullOrBlank()) return true
        if (tag == "forward" || tag == "backward") {
            val wayDirection = control.wayDirectionDegrees ?: return true
            val targetDirection = if (tag == "forward") wayDirection else (wayDirection + 180.0) % 360.0
            return SpeedCameraGeo.angularDifferenceDegrees(targetDirection, headingDeg) <=
                MAX_DIRECTION_ANGLE_DEGREES
        }
        val parsed = control.directionDegrees
            ?: SpeedCamera.parseDirectionDegrees(control.directionTag)
            ?: return true
        return SpeedCameraGeo.angularDifferenceDegrees(parsed, headingDeg) <=
            MAX_DIRECTION_ANGLE_DEGREES
    }

    private fun createStopSignBitmap(): Bitmap {
        val size = 72
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        val cx = size / 2f
        val cy = size / 2f
        val radius = size * 0.40f
        val path = Path()
        for (i in 0 until 8) {
            val angle = Math.toRadians((22.5 + i * 45.0))
            val x = cx + (radius * kotlin.math.cos(angle)).toFloat()
            val y = cy + (radius * kotlin.math.sin(angle)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#DC2626".toColorInt()
            style = Paint.Style.FILL
        }
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        canvas.drawPath(path, fill)
        canvas.drawPath(path, border)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 17f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        val baseline = cy - (text.descent() + text.ascent()) / 2f
        canvas.drawText("STOP", cx, baseline, text)
        return bitmap
    }

    private fun createTrafficSignalBitmap(): Bitmap {
        val width = 56
        val height = 112
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        val rect = RectF(4f, 4f, width - 4f, height - 4f)
        val housing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = "#1A202C".toColorInt()
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(rect, 16f, 16f, housing)
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        canvas.drawRoundRect(rect, 16f, 16f, border)
        val cx = width / 2f
        val lensRadius = 11f
        val red = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = "#EF4444".toColorInt() }
        val yellow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = "#FACC15".toColorInt() }
        val green = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = "#22C55E".toColorInt() }
        canvas.drawCircle(cx, 30f, lensRadius, red)
        canvas.drawCircle(cx, 56f, lensRadius, yellow)
        canvas.drawCircle(cx, 82f, lensRadius, green)
        return bitmap
    }

    companion object {
        const val ICON_ID = "razornav-intersection-sign-icon"
        const val STOP_ICON_ID = "razornav-stop-sign-icon"
        const val SIGNAL_ICON_ID = "razornav-traffic-signal-icon"
        const val SOURCE_ID = "razornav-intersection-signs-source"
        const val LAYER_ID = "razornav-intersection-signs-layer"
        private const val PROP_KIND = "kind"
        private const val MIN_ZOOM = 15.0f
        private const val HIGH_SPEED_THRESHOLD_MPS = 15.6f
        private const val HIGH_SPEED_MAX_DISTANCE_METERS = 350.0
        private const val LOW_SPEED_MAX_DISTANCE_METERS = 180.0
        private const val MAX_BEARING_ANGLE_DEGREES = 35.0
        private const val MAX_DIRECTION_ANGLE_DEGREES = 45.0
        private const val MAX_ROUTE_CORRIDOR_METERS = 25.0
        private const val SIGNAL_CLUSTER_RADIUS_METERS = 25.0
        private const val MAX_VISIBLE_PINS = 6
    }
}

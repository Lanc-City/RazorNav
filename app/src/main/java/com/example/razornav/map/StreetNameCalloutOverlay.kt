package com.example.razornav.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import com.example.razornav.routing.GeoPoint
import com.example.razornav.routing.RouteStep
import com.example.razornav.routing.SpeedCameraGeo
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

/** Fixed look of the street callout box, shared by the renderer and tests. */
object StreetCalloutStyle {
    const val FILL_COLOR_HEX = "#0B0B0D"
    const val TEXT_COLOR_HEX = "#FFFFFF"
    const val HALO_COLOR_HEX = "#3B82F6"
    const val HALO_WIDTH = 2.0f
    const val HALO_BLUR = 0.2f
    const val CORNER_RADIUS = 9f
    const val ICON_OFFSET_X = 0f
    const val ICON_OFFSET_Y = 0f
    const val TEXT_SIZE = 15f
    const val TEXT_OFFSET_Y_EM = 0f
    const val PADDING_TOP = 6f
    const val PADDING_RIGHT = 12f
    const val PADDING_BOTTOM = 6f
    const val PADDING_LEFT = 12f
    const val TEXT_ANCHOR = "center"
    const val TEXT_JUSTIFY = "center"
    const val ICON_ANCHOR = "center"

    fun iconOffset(): Array<Float> = arrayOf(ICON_OFFSET_X, ICON_OFFSET_Y)

    // MapLibre textOffset uses em units (font-size multiples), not pixels.
    fun textOffset(): Array<Float> = arrayOf(0f, TEXT_OFFSET_Y_EM)

    fun iconTextFitPadding(): Array<Float> =
        arrayOf(PADDING_TOP, PADDING_RIGHT, PADDING_BOTTOM, PADDING_LEFT)
}

/** One upcoming turn with its street name and its point along the route. */
data class TurnCallout(
    val label: String,
    val location: GeoPoint,
    val progressMeters: Double
)

/** Pulls the next street name out of a turn instruction for the map callout pill. */
object StreetCalloutText {
    private val markers = listOf(" onto ", " on ", " toward ", " at ", " to ")
    private val spaces = Regex("\\s+")
    private const val METERS_PER_DEGREE_LAT = 111_320.0
    private const val CORNER_MIN_ANGLE_DEGREES = 25.0
    private const val CORNER_SNAP_METERS = 45.0
    private val streetTokenRegex = Regex("^([^A-Za-z]*)([A-Za-z]+)([^A-Za-z]*)$")
    private val streetAbbreviations = mapOf(
        "north" to "N",
        "south" to "S",
        "east" to "E",
        "west" to "W",
        "northeast" to "NE",
        "northwest" to "NW",
        "southeast" to "SE",
        "southwest" to "SW",
        "avenue" to "Ave",
        "street" to "St",
        "road" to "Rd",
        "drive" to "Dr",
        "boulevard" to "Blvd",
        "lane" to "Ln",
        "court" to "Ct",
        "circle" to "Cir",
        "place" to "Pl",
        "terrace" to "Ter",
        "parkway" to "Pkwy",
        "highway" to "Hwy",
        "turnpike" to "Tpke",
        "alley" to "Aly"
    )

    /**
     * Shortens direction words and common street suffixes for the map
     * callout. Case and punctuation around each word are kept.
     */
    fun abbreviateStreetName(raw: String?): String? {
        val text = raw
            ?.trim()
            ?.replace(spaces, " ")
            ?.takeIf { it.isNotBlank() }
            ?: return null
        return text.split(" ").joinToString(" ") { token ->
            val match = streetTokenRegex.matchEntire(token) ?: return@joinToString token
            val prefix = match.groupValues[1]
            val core = match.groupValues[2]
            val suffix = match.groupValues[3]
            val shortened = streetAbbreviations[core.lowercase(Locale.US)]
                ?: return@joinToString token
            prefix + shortened + suffix
        }
    }

    fun roadFromInstruction(raw: String?): String? {
        val text = raw
            ?.trim()
            ?.trimEnd('.')
            ?.replace(spaces, " ")
            ?.takeIf { it.isNotBlank() }
            ?: return null
        val lowerText = text.lowercase(Locale.US)
        // Depart, straight-continuation and arrival instructions name the
        // current road or the destination, not the street after the turn.
        if (lowerText.startsWith("head ") ||
            lowerText.startsWith("depart") ||
            lowerText.startsWith("continue") ||
            lowerText.startsWith("stay ") ||
            lowerText.startsWith("follow ") ||
            lowerText.startsWith("arrive") ||
            lowerText.contains("destination")
        ) return null
        for (marker in markers) {
            val at = text.lastIndexOf(marker, ignoreCase = true)
            if (at < 0) continue
            val candidate = text.substring(at + marker.length).trim().trimEnd('.')
            val lower = candidate.lowercase(Locale.US)
            if (lower.contains("destination") || lower.startsWith("arrive")) continue
            if (candidate.isNotBlank() && candidate.length <= 40) return candidate
        }
        return null
    }

    /** The name of the street entered by the upcoming turn, or null. */
    fun nextStreetName(raw: String?): String? = roadFromInstruction(raw)

    /**
     * Moves a turn point a short distance forward past the corner along the
     * approach road, so the callout floats above the signal without using
     * mismatched icon/text offsets.
     */
    fun offsetBeyondTurn(route: List<GeoPoint>, point: GeoPoint, meters: Double): GeoPoint {
        if (route.size < 2 || meters <= 0.0) return point
        var nearestIndex = 0
        var nearestDistance = Double.POSITIVE_INFINITY
        for (i in route.indices) {
            val distance = SpeedCameraGeo.distanceMeters(route[i], point)
            if (distance < nearestDistance) {
                nearestDistance = distance
                nearestIndex = i
            }
        }
        val from = if (nearestIndex >= 1) route[nearestIndex - 1] else route[0]
        val to = if (nearestIndex >= 1) point else route[1]
        val bearing = SpeedCameraGeo.bearingDegrees(from, to)
        val bearingRad = Math.toRadians(bearing)
        val lat = point.latitude + (meters * cos(bearingRad)) / METERS_PER_DEGREE_LAT
        val metersPerLon = METERS_PER_DEGREE_LAT *
            cos(Math.toRadians(point.latitude)).coerceAtLeast(0.2)
        val lon = point.longitude + (meters * sin(bearingRad)) / metersPerLon
        return GeoPoint(lat, lon)
    }

    /**
     * Finds the point on the route polyline where this maneuver happens.
     * Prefers the nearest route vertex that is an actual turn corner, so a
     * point slightly off the line still pins the pill at the route corner.
     * Falls back to the nearest projected point on the polyline.
     */
    fun turnPointOnRoute(route: List<GeoPoint>, maneuver: GeoPoint): GeoPoint {
        if (route.isEmpty()) return maneuver
        if (route.size == 1) return route.first()
        var bestCorner: GeoPoint? = null
        var bestDistance = CORNER_SNAP_METERS
        for (i in 1 until route.lastIndex) {
            val prev = route[i - 1]
            val current = route[i]
            val next = route[i + 1]
            val distance = SpeedCameraGeo.distanceMeters(current, maneuver)
            if (distance > bestDistance) continue
            if (SpeedCameraGeo.distanceMeters(prev, current) < 2.0 ||
                SpeedCameraGeo.distanceMeters(current, next) < 2.0
            ) continue
            val before = SpeedCameraGeo.bearingDegrees(prev, current)
            val after = SpeedCameraGeo.bearingDegrees(current, next)
            if (SpeedCameraGeo.angularDifferenceDegrees(before, after) >= CORNER_MIN_ANGLE_DEGREES) {
                bestCorner = current
                bestDistance = distance
            }
        }
        return bestCorner ?: nearestPointOnPolyline(route, maneuver)
    }

    /** Distance along the route polyline to the point nearest [point]. */
    fun routeProgressMeters(route: List<GeoPoint>, point: GeoPoint): Double? {
        if (route.isEmpty()) return null
        if (route.size == 1) return 0.0
        val metersPerLon = METERS_PER_DEGREE_LAT * cos(Math.toRadians(point.latitude)).coerceAtLeast(0.2)
        var cumulative = 0.0
        var bestDistance = Double.POSITIVE_INFINITY
        var bestProgress = 0.0
        for (i in 0 until route.lastIndex) {
            val a = route[i]
            val b = route[i + 1]
            val ax = (a.longitude - point.longitude) * metersPerLon
            val ay = (a.latitude - point.latitude) * METERS_PER_DEGREE_LAT
            val bx = (b.longitude - point.longitude) * metersPerLon
            val by = (b.latitude - point.latitude) * METERS_PER_DEGREE_LAT
            val dx = bx - ax
            val dy = by - ay
            val lengthSquared = dx * dx + dy * dy
            val length = sqrt(lengthSquared)
            val t = if (lengthSquared <= 1e-9) {
                0.0
            } else {
                (-(ax * dx + ay * dy) / lengthSquared).coerceIn(0.0, 1.0)
            }
            val px = ax + t * dx
            val py = ay + t * dy
            val distance = sqrt(px * px + py * py)
            if (distance < bestDistance) {
                bestDistance = distance
                bestProgress = cumulative + t * length
            }
            cumulative += length
        }
        return bestProgress
    }

    /** Builds the ordered list of upcoming turn corners with street names. */
    fun buildTurnCallouts(route: List<GeoPoint>, steps: List<RouteStep>): List<TurnCallout> {
        if (route.size < 2 || steps.isEmpty()) return emptyList()
        val out = ArrayList<TurnCallout>()
        for (step in steps) {
            if (!TurnBannerStepSelector.isRealTurn(step)) continue
            val label = nextStreetName(step.instruction) ?: continue
            val corner = turnPointOnRoute(route, step.maneuverLocation)
            val progress = routeProgressMeters(route, corner) ?: continue
            val previous = out.lastOrNull()
            if (previous != null &&
                previous.label.equals(label, ignoreCase = true) &&
                abs(previous.progressMeters - progress) < 5.0
            ) continue
            out.add(TurnCallout(label, corner, progress))
        }
        return out
    }

    /**
     * Returns the first turn callout that is still ahead of [current] along
     * [route], or null when there is no upcoming turn.
     */
    fun upcomingTurn(
        turns: List<TurnCallout>,
        route: List<GeoPoint>,
        current: GeoPoint?,
        minAheadMeters: Double = 5.0
    ): TurnCallout? {
        if (turns.isEmpty()) return null
        val currentProgress = current?.let { routeProgressMeters(route, it) } ?: return turns.firstOrNull()
        return turns.firstOrNull { it.progressMeters > currentProgress + minAheadMeters }
    }

    private fun nearestPointOnPolyline(route: List<GeoPoint>, point: GeoPoint): GeoPoint {
        val metersPerLon = METERS_PER_DEGREE_LAT * cos(Math.toRadians(point.latitude)).coerceAtLeast(0.2)
        var bestDistanceSquared = Double.POSITIVE_INFINITY
        var bestX = 0.0
        var bestY = 0.0
        for (i in 0 until route.lastIndex) {
            val a = route[i]
            val b = route[i + 1]
            val ax = (a.longitude - point.longitude) * metersPerLon
            val ay = (a.latitude - point.latitude) * METERS_PER_DEGREE_LAT
            val bx = (b.longitude - point.longitude) * metersPerLon
            val by = (b.latitude - point.latitude) * METERS_PER_DEGREE_LAT
            val dx = bx - ax
            val dy = by - ay
            val lengthSquared = dx * dx + dy * dy
            val t = if (lengthSquared <= 1e-9) {
                0.0
            } else {
                (-(ax * dx + ay * dy) / lengthSquared).coerceIn(0.0, 1.0)
            }
            val px = ax + t * dx
            val py = ay + t * dy
            val distanceSquared = px * px + py * py
            if (distanceSquared < bestDistanceSquared) {
                bestDistanceSquared = distanceSquared
                bestX = px
                bestY = py
            }
        }
        return GeoPoint(
            latitude = point.latitude + bestY / METERS_PER_DEGREE_LAT,
            longitude = point.longitude + bestX / metersPerLon
        )
    }
}

/**
 * Kite-style rounded street-name pill drawn just above the upcoming turn
 * corner. Its own GeoJson source and SymbolLayer, with iconTextFit padding so
 * the label never clips inside the pill border. It is not shown in free drive
 * or idle: the black current-road chip under the puck shows the current road.
 */
class StreetNameCalloutOverlay {
    private var style: Style? = null
    private var label: String? = null
    private var location: GeoPoint? = null

    fun currentLabel(): String? = label

    fun currentLocation(): GeoPoint? = location

    fun update(label: String?, location: GeoPoint?) {
        this.label = label
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.let { StreetCalloutText.abbreviateStreetName(it) ?: it }
        this.location = if (this.label != null) location else null
        render()
    }

    fun clear() {
        label = null
        location = null
        render()
    }

    fun installOrUpdate(style: Style) {
        this.style = style
        if (style.getImage(ICON_ID) == null) {
            style.addImage(ICON_ID, createPillBitmap())
        }
        render()
    }

    private fun render() {
        val style = style ?: return
        val label = label
        val location = location
        val features = if (label != null && location != null) {
            listOf(
                Feature.fromGeometry(
                    Point.fromLngLat(location.longitude, location.latitude)
                ).apply {
                    addStringProperty(PROP_LABEL, label)
                }
            )
        } else {
            emptyList()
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
            val layers = style.layers
            val ownIndex = layers.indexOfFirst { it.id == LAYER_ID }
            if (ownIndex == layers.lastIndex) {
                applyProperties(existingLayer)
            } else {
                // Rebuild the layer by ID so the callout stays above the
                // traffic signal icon at the top of the style stack.
                style.removeLayer(LAYER_ID)
                val layer = SymbolLayer(LAYER_ID, SOURCE_ID)
                applyProperties(layer)
                style.addLayer(layer)
            }
        } else {
            val layer = SymbolLayer(LAYER_ID, SOURCE_ID)
            applyProperties(layer)
            style.addLayer(layer)
        }
    }

    private fun applyProperties(layer: SymbolLayer) {
        layer.setProperties(
            PropertyFactory.iconImage(ICON_ID),
            PropertyFactory.iconTextFit(Property.ICON_TEXT_FIT_BOTH),
            PropertyFactory.iconTextFitPadding(StreetCalloutStyle.iconTextFitPadding()),
            PropertyFactory.iconAnchor(StreetCalloutStyle.ICON_ANCHOR),
            PropertyFactory.iconOffset(StreetCalloutStyle.iconOffset()),
            PropertyFactory.textAnchor(StreetCalloutStyle.TEXT_ANCHOR),
            PropertyFactory.textJustify(StreetCalloutStyle.TEXT_JUSTIFY),
            PropertyFactory.textField(Expression.get(PROP_LABEL)),
            PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
            PropertyFactory.textSize(StreetCalloutStyle.TEXT_SIZE),
            PropertyFactory.textColor(StreetCalloutStyle.TEXT_COLOR_HEX.toColorInt()),
            PropertyFactory.textHaloColor(StreetCalloutStyle.HALO_COLOR_HEX.toColorInt()),
            PropertyFactory.textHaloWidth(StreetCalloutStyle.HALO_WIDTH),
            PropertyFactory.textHaloBlur(StreetCalloutStyle.HALO_BLUR),
            PropertyFactory.textOffset(StreetCalloutStyle.textOffset()),
            PropertyFactory.textPitchAlignment(Property.TEXT_PITCH_ALIGNMENT_VIEWPORT),
            PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
            PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
            PropertyFactory.textRotationAlignment(Property.TEXT_ROTATION_ALIGNMENT_VIEWPORT),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.textAllowOverlap(true),
            PropertyFactory.textIgnorePlacement(true)
        )
    }

    private fun createPillBitmap(): Bitmap {
        val width = 60
        val height = 52
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = StreetCalloutStyle.FILL_COLOR_HEX.toColorInt()
            style = Paint.Style.FILL
        }
        val radius = StreetCalloutStyle.CORNER_RADIUS
        canvas.drawRoundRect(
            RectF(0f, 0f, width.toFloat(), height.toFloat()),
            radius,
            radius,
            fill
        )
        return bitmap
    }

    companion object {
        const val ICON_ID = "razornav-road-callout-pill"
        const val SOURCE_ID = "razornav-road-callout-source"
        const val LAYER_ID = "razornav-road-callout-layer"
        private const val PROP_LABEL = "label"
    }
}
